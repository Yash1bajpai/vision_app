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
        ENGINE_FAILED
    }

    /** A loaded model. Closing it releases the engine's resources. */
    public interface Handle extends Closeable {
        String id();
    }

    /** The native inference code, whatever it turns out to be. */
    public interface Engine {
        Handle open(CatalogEntry entry, File artifact) throws IOException;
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

    private final ModelMetadataStore store;
    private final File modelsDirectory;
    private final Engine engine;
    private final Map<String, CatalogEntry> catalog = new LinkedHashMap<>();
    private final boolean enabled;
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
