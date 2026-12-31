package com.vision.app;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads one installed model into memory, or refuses in a way the caller can act on.
 *
 * The runtime owns the order that makes a load safe: the feature must be on, the id
 * must be in the pinned catalog, the model must have a record, the file must still be
 * on disk, and the bytes are re-verified against the recorded size, GGUF header and
 * sha256 before the engine is asked to open anything. A file that was replaced or
 * truncated after installation is refused here, not loaded and discovered later.
 *
 * The engine itself is injected: this class decides what may be loaded and in what
 * order, and the native inference code lives behind {@link Engine}. With no engine,
 * every load refuses with {@link Refusal#NO_ENGINE}.
 *
 * One model at a time. A failed load leaves nothing behind: no handle is retained and
 * the runtime reports itself unloaded, so the next attempt starts clean.
 *
 * Nothing loads by default. {@link LocalModelFeature#RUNTIME_ENABLED} is false, so a
 * runtime built the ordinary way refuses every load with {@link Refusal#NOT_ENABLED}
 * before touching storage or the engine. The one way to get an enabled runtime is
 * {@link #forModelScreenLoad}, which carries the model screen's own switch
 * {@link LocalModelFeature#LOAD_ACTION_ENABLED}; the screen's Load button is the only
 * caller of it, so the switch turns on one action and not the rest of the path.
 */
public final class LocalModelRuntime implements Closeable {
    public enum Refusal {
        /** The runtime switch is off. */
        NOT_ENABLED,
        /** No inference engine is attached to this runtime. */
        NO_ENGINE,
        /** The id is not one of the pinned catalog entries. */
        NOT_IN_CATALOG,
        /** The model has no installed record. */
        NOT_INSTALLED,
        /** The installed record exists but the model file does not. */
        ARTIFACT_MISSING,
        /** The file no longer matches its record: wrong size, header or checksum. */
        ARTIFACT_INVALID,
        /** A model is already loaded. Unload it first. */
        ALREADY_LOADED,
        /** The stored model list could not be read. */
        STORE_UNREADABLE,
        /** The engine refused to open the file or failed while doing it. */
        ENGINE_FAILED,
        /** Nothing is loaded, so there is nothing to ask. */
        NOT_LOADED,
        /** The question is empty or longer than the runtime will send. */
        PROMPT_INVALID
    }

    /** A loaded model. Closing it releases the engine's resources. */
    public interface Handle extends Closeable {
        String id();
    }

    /** Where an answer goes while it is still being written. */
    public interface TokenSink {
        /** One piece of the answer, in the order the model produced it. */
        void onToken(String piece);
    }

    /** The native inference code, whatever it turns out to be. */
    public interface Engine {
        Handle open(CatalogEntry entry, File artifact) throws IOException;

        /**
         * Answers one question from a loaded model, bounded in tokens and time.
         *
         * @param maxNewTokens the most tokens the answer may contain
         * @param timeoutMillis the wall-clock budget the answer must fit in
         * @param sink where each piece goes as it is produced, or null to wait for the whole
         * @return the whole answer, which may be empty when the model had nothing to add
         * @throws IOException when the engine could not produce an answer at all
         */
        String generate(Handle handle, String prompt, int maxNewTokens, int timeoutMillis,
                TokenSink sink) throws IOException;
    }

    /** What one question produced: an answer, or a refusal with its own words. */
    public static final class GenerationResult {
        public final String text;
        public final Refusal refusal;
        public final String message;
        /** True when the answer stopped at the time budget rather than at its end. */
        public final boolean timedOut;
        public final long elapsedMillis;

        private GenerationResult(String text, Refusal refusal, String message,
                boolean timedOut, long elapsedMillis) {
            this.text = text;
            this.refusal = refusal;
            this.message = message;
            this.timedOut = timedOut;
            this.elapsedMillis = elapsedMillis;
        }

        public boolean ok() {
            return text != null;
        }

        static GenerationResult answered(String text, boolean timedOut, long elapsedMillis) {
            return new GenerationResult(text, null, null, timedOut, elapsedMillis);
        }

        static GenerationResult refused(Refusal refusal, String message) {
            return new GenerationResult(null, refusal, message, false, 0L);
        }
    }

    public static final class LoadResult {
        public final Handle handle;
        public final Refusal refusal;
        public final String message;

        private LoadResult(Handle handle, Refusal refusal, String message) {
            this.handle = handle;
            this.refusal = refusal;
            this.message = message;
        }

        public boolean ok() {
            return handle != null;
        }

        static LoadResult loaded(Handle handle) {
            return new LoadResult(handle, null, null);
        }

        static LoadResult refused(Refusal refusal, String message) {
            return new LoadResult(null, refusal, message);
        }
    }

    /** The most new tokens one answer may contain. */
    public static final int MAX_NEW_TOKENS = 64;
    /** The wall-clock budget one answer must fit in. */
    public static final int TIMEOUT_MILLIS = 8_000;
    /** The longest prompt this runtime will send, as a backstop under the screen's own cap. */
    public static final int MAX_PROMPT_CHARS = 1_024;

    private final ModelMetadataStore store;
    private final File modelsDirectory;
    private final Engine engine;
    private final Map<String, CatalogEntry> catalog = new LinkedHashMap<>();
    private final boolean enabled;
    private final int timeoutMillis;
    private Handle handle;

    public LocalModelRuntime(ModelMetadataStore store, File modelsDirectory, Engine engine,
            List<CatalogEntry> catalog) {
        this(store, modelsDirectory, engine, catalog, LocalModelFeature.RUNTIME_ENABLED);
    }

    /**
     * The one enabled runtime in the app: the model screen's Load action, on its own switch.
     *
     * Building it is not a decision to load anything; every rule in {@link #load} still
     * runs, and the switch keeps the whole path closed the moment it is turned off.
     */
    public static LocalModelRuntime forModelScreenLoad(ModelMetadataStore store,
            File modelsDirectory, Engine engine, List<CatalogEntry> catalog) {
        return new LocalModelRuntime(store, modelsDirectory, engine, catalog,
                LocalModelFeature.LOAD_ACTION_ENABLED);
    }

    /**
     * Scoped switch: a caller that owns its own flag passes it here. The model screen's
     * load action is the only production caller; tests pass true to exercise that path.
     */
    LocalModelRuntime(ModelMetadataStore store, File modelsDirectory, Engine engine,
            List<CatalogEntry> catalog, boolean enabled) {
        this(store, modelsDirectory, engine, catalog, enabled, TIMEOUT_MILLIS);
    }

    /** Scoped switch and time budget: tests use this to reach the cut-short path quickly. */
    LocalModelRuntime(ModelMetadataStore store, File modelsDirectory, Engine engine,
            List<CatalogEntry> catalog, boolean enabled, int timeoutMillis) {
        if (store == null) throw new IllegalArgumentException("store is null");
        if (modelsDirectory == null) throw new IllegalArgumentException("models directory is null");
        if (catalog == null) throw new IllegalArgumentException("catalog is null");
        for (CatalogEntry entry : catalog) {
            if (entry == null) throw new IllegalArgumentException("catalog entry is null");
            if (this.catalog.put(entry.id, entry) != null) {
                throw new IllegalArgumentException("duplicate catalog id: " + entry.id);
            }
        }
        this.store = store;
        this.modelsDirectory = modelsDirectory;
        this.engine = engine;
        this.enabled = enabled;
        this.timeoutMillis = timeoutMillis;
    }

    public boolean isLoaded() {
        return handle != null;
    }

    /** Whether this runtime was built with its switch on. */
    public boolean isEnabled() {
        return enabled;
    }

    /** The id of the loaded model, or null when nothing is loaded. */
    public String loadedId() {
        return handle == null ? null : handle.id();
    }

    /**
     * Loads one catalog model.
     *
     * @param catalogId an id from the pinned catalog, never a path or a URL
     * @throws IllegalArgumentException only for a null or empty id, which is a caller bug
     */
    public LoadResult load(String catalogId) {
        if (catalogId == null || catalogId.trim().isEmpty()) {
            throw new IllegalArgumentException("model id is null or empty");
        }
        if (!enabled) {
            return LoadResult.refused(Refusal.NOT_ENABLED, "local model runtime is off");
        }
        if (engine == null) {
            return LoadResult.refused(Refusal.NO_ENGINE, "no inference engine is attached");
        }
        if (handle != null) {
            return LoadResult.refused(Refusal.ALREADY_LOADED,
                    "a model is already loaded: " + handle.id());
        }
        CatalogEntry entry = catalog.get(catalogId);
        if (entry == null) {
            return LoadResult.refused(Refusal.NOT_IN_CATALOG, "not a catalog model: " + catalogId);
        }
        ModelMetadataStore.Snapshot snapshot = store.list();
        if (snapshot.status == ModelMetadataStore.Status.REJECTED
                || snapshot.status == ModelMetadataStore.Status.UNAVAILABLE) {
            return LoadResult.refused(Refusal.STORE_UNREADABLE, snapshot.problem);
        }
        InstalledModel record = null;
        for (InstalledModel model : snapshot.models) {
            if (model.id.equals(catalogId)) {
                record = model;
                break;
            }
        }
        if (record == null) {
            return LoadResult.refused(Refusal.NOT_INSTALLED, "model is not installed: " + catalogId);
        }
        File artifact = new File(modelsDirectory, record.fileName);
        if (!artifact.isFile()) {
            return LoadResult.refused(Refusal.ARTIFACT_MISSING,
                    "the model file is missing: " + record.fileName);
        }
        ArtifactVerifier.Result verified = ArtifactVerifier.verify(
                artifact, record.sizeBytes, record.sha256);
        if (!verified.ok) {
            return LoadResult.refused(Refusal.ARTIFACT_INVALID,
                    "the model file no longer matches its record: " + verified.message);
        }
        Handle opened;
        try {
            opened = engine.open(entry, artifact);
        } catch (IOException e) {
            return LoadResult.refused(Refusal.ENGINE_FAILED,
                    "the engine could not open the model: " + e.getMessage());
        } catch (RuntimeException e) {
            return LoadResult.refused(Refusal.ENGINE_FAILED,
                    "the engine failed while opening the model: " + e.getMessage());
        }
        if (opened == null) {
            return LoadResult.refused(Refusal.ENGINE_FAILED, "the engine returned no model");
        }
        handle = opened;
        return LoadResult.loaded(opened);
    }

    /**
     * Asks the loaded model one question, bounded in tokens and time.
     *
     * The engine is given {@link #MAX_NEW_TOKENS} and {@link #TIMEOUT_MILLIS}, and the
     * elapsed time is measured here as well: an engine that returns at or after its
     * budget is reported as cut short, even when it produced something, because the
     * caller must be able to say so rather than present a half answer as a whole one.
     */
    public GenerationResult generate(String prompt) {
        return generate(prompt, null);
    }

    /**
     * Asks the loaded model one question and hands each piece to the sink as it is produced.
     *
     * The bounds are the same as the plain call, and so is the reporting: the sink is a
     * convenience for showing progress, never a source of truth about the answer. The
     * result still carries the whole text and whether it was cut short.
     */
    public GenerationResult generate(String prompt, TokenSink sink) {
        if (!enabled) {
            return GenerationResult.refused(Refusal.NOT_ENABLED, "local model runtime is off");
        }
        Handle loaded = handle;
        if (loaded == null || engine == null) {
            return GenerationResult.refused(Refusal.NOT_LOADED, "no model is loaded");
        }
        String question = prompt == null ? "" : prompt.trim();
        if (question.isEmpty()) {
            return GenerationResult.refused(Refusal.PROMPT_INVALID, "type a question first");
        }
        if (question.length() > MAX_PROMPT_CHARS) {
            return GenerationResult.refused(Refusal.PROMPT_INVALID,
                    "the question is longer than " + MAX_PROMPT_CHARS + " characters");
        }
        long started = System.currentTimeMillis();
        String text;
        try {
            text = engine.generate(loaded, question, MAX_NEW_TOKENS, timeoutMillis, sink);
        } catch (IOException e) {
            return GenerationResult.refused(Refusal.ENGINE_FAILED,
                    "the model could not answer: " + e.getMessage());
        } catch (RuntimeException e) {
            return GenerationResult.refused(Refusal.ENGINE_FAILED,
                    "the model failed while answering: " + e.getMessage());
        }
        long elapsed = System.currentTimeMillis() - started;
        if (text == null) {
            return GenerationResult.refused(Refusal.ENGINE_FAILED, "the model returned nothing");
        }
        return GenerationResult.answered(text.trim(), elapsed >= timeoutMillis, elapsed);
    }

    /** Releases the loaded model, if there is one. */
    public void unload() {
        Handle loaded = handle;
        handle = null;
        if (loaded != null) {
            try {
                loaded.close();
            } catch (IOException ignored) {
                // The handle is already dropped; a failing close cannot resurrect it.
            }
        }
    }

    @Override public void close() {
        unload();
    }

    /** The catalog ids this runtime will accept. */
    public List<String> catalogIds() {
        return new ArrayList<>(catalog.keySet());
    }
}
