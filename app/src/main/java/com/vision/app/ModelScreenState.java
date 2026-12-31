package com.vision.app;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The model screen's state: what the catalog offers, what is installed, and one line
 * of status. No Android types, so every rule here is testable without a device.
 *
 * Every action goes through {@link LocalModelManager}, which means the pinned catalog
 * is the only source, the bytes are verified before a record exists, and a refusal is
 * reported as a sentence rather than thrown at the screen. Loading goes through
 * {@link LocalModelRuntime}, which re-verifies the file and then asks the engine for a
 * handle; a refusal keeps its own words, so the screen says what actually went wrong.
 * The activity renders this and nothing else.
 */
public final class ModelScreenState {
    /** One catalog entry as the screen shows it. */
    public static final class Row {
        public final String id;
        public final String title;
        public final String sizeLabel;
        public final boolean installed;
        public final boolean loaded;

        Row(CatalogEntry entry, boolean installed, boolean loaded) {
            this.id = entry.id;
            this.title = entry.displayName;
            this.sizeLabel = sizeLabel(entry.sizeBytes);
            this.installed = installed;
            this.loaded = loaded;
        }
    }

    /** How a status line should read: plain information, a success, or a problem. */
    public enum StatusKind { NONE, INFO, GOOD, BAD }

    /** The longest question the screen will send. The runtime caps the templated text. */
    static final int MAX_QUESTION_CHARS = 400;

    private final LocalModelManager manager;
    private final LocalModelRuntime runtime;
    private String reply = "";
    private String status = "";
    private StatusKind kind = StatusKind.NONE;
    private boolean busy;

    public ModelScreenState(LocalModelManager manager) {
        this(manager, null);
    }

    /**
     * @param runtime the runtime the Load action may use, or null when the screen was
     *                built without one, in which case no row offers to load
     */
    public ModelScreenState(LocalModelManager manager, LocalModelRuntime runtime) {
        if (manager == null) throw new IllegalArgumentException("manager is null");
        this.manager = manager;
        this.runtime = runtime;
    }

    public boolean isAvailable() {
        return manager.isAvailable();
    }

    public boolean isBusy() {
        return busy;
    }

    public String status() {
        return status;
    }

    public StatusKind statusKind() {
        return kind;
    }

    /** Whether this screen may open a model in memory: the load switch and a runtime both present. */
    public boolean canLoad() {
        return runtime != null && runtime.isEnabled();
    }

    /** The last answer, or an empty string when there is none to show. */
    public String reply() {
        return reply;
    }

    /** The id of the loaded model, or null when nothing is loaded. */
    public String loadedId() {
        return runtime == null ? null : runtime.loadedId();
    }

    /** The catalog, with whether each entry is installed and whether it is the loaded one. */
    public List<Row> rows() {
        String loaded = loadedId();
        List<Row> rows = new ArrayList<>();
        for (CatalogEntry entry : manager.catalog()) {
            rows.add(new Row(entry, manager.isInstalled(entry.id), entry.id.equals(loaded)));
        }
        return rows;
    }

    /** Re-reads what is installed and reports anything wrong with the stored record. */
    public void refresh() {
        if (!manager.isAvailable()) {
            set("Model screen is off.", StatusKind.INFO);
            return;
        }
        ModelMetadataStore.Snapshot snapshot = manager.installed();
        switch (snapshot.status) {
            case OK:
                set(snapshot.models.isEmpty() ? "No models installed yet." : "", StatusKind.INFO);
                break;
            case ABSENT:
                set("No models installed yet.", StatusKind.INFO);
                break;
            case DISABLED:
                set("Model screen is off.", StatusKind.INFO);
                break;
            case REJECTED:
                set("The saved model list could not be read, so nothing is shown as installed.",
                        StatusKind.BAD);
                break;
            case UNAVAILABLE:
            default:
                set("The saved model list is not readable right now.", StatusKind.BAD);
                break;
        }
    }

    /** Downloads one catalog model. Returns whether it is installed now. */
    public boolean download(String id, long nowMillis) {
        if (busy) return false;
        Row row = row(id);
        busy = true;
        try {
            manager.download(id, nowMillis);
            set("Installed " + (row == null ? id : row.title) + ".", StatusKind.GOOD);
            return true;
        } catch (IllegalStateException e) {
            set("Model screen is off.", StatusKind.INFO);
            return false;
        } catch (IllegalArgumentException e) {
            set("That model is not in the catalog.", StatusKind.BAD);
            return false;
        } catch (IOException e) {
            set("Could not install " + (row == null ? id : row.title) + ": " + message(e), StatusKind.BAD);
            return false;
        } finally {
            busy = false;
        }
    }

    /** Deletes one installed model and its file. Returns whether it is gone. */
    public boolean delete(String id) {
        if (busy) return false;
        Row row = row(id);
        if (runtime != null && id != null && id.equals(runtime.loadedId())) {
            set("Unload " + (row == null ? id : row.title) + " before deleting it.", StatusKind.BAD);
            return false;
        }
        busy = true;
        try {
            manager.delete(id);
            set("Deleted " + (row == null ? id : row.title) + ".", StatusKind.GOOD);
            return true;
        } catch (IllegalStateException e) {
            set("Model screen is off.", StatusKind.INFO);
            return false;
        } catch (IllegalArgumentException e) {
            set("That model is not installed.", StatusKind.BAD);
            return false;
        } catch (IOException e) {
            set("Could not delete " + (row == null ? id : row.title) + ": " + message(e), StatusKind.BAD);
            return false;
        } finally {
            busy = false;
        }
    }

    /**
     * Opens one installed model in memory through the runtime. Returns whether it is loaded now.
     *
     * A refusal keeps the runtime's own words, so a file that no longer matches its
     * record, an engine that is not in this build, or a device without the memory to hold
     * the model all reach the screen as the sentence that describes them.
     */
    public boolean load(String id) {
        if (busy) return false;
        Row row = row(id);
        String title = row == null ? id : row.title;
        if (!canLoad()) {
            set("Loading a model is off.", StatusKind.INFO);
            return false;
        }
        if (row == null || !row.installed) {
            set("Install " + title + " before loading it.", StatusKind.BAD);
            return false;
        }
        busy = true;
        try {
            LocalModelRuntime.LoadResult result = runtime.load(id);
            if (!result.ok()) {
                set("Could not load " + title + ": " + result.message + ".", StatusKind.BAD);
                return false;
            }
            reply = "";
            set("Loaded " + title + ".", StatusKind.GOOD);
            return true;
        } finally {
            busy = false;
        }
    }

    /** Releases the loaded model, if there is one. Returns whether something was released. */
    public boolean unload() {
        if (runtime == null || runtime.loadedId() == null) return false;
        Row row = row(runtime.loadedId());
        String title = row == null ? runtime.loadedId() : row.title;
        runtime.unload();
        reply = "";
        set("Unloaded " + title + ".", StatusKind.INFO);
        return true;
    }

    /**
     * Asks the loaded model one short question and keeps its answer for the screen.
     *
     * Nothing here can hang: the runtime bounds the answer in tokens and time, and every
     * outcome that is not a usable answer is a sentence in the status line rather than an
     * empty reply.
     */
    public boolean generate(String question) {
        return generate(question, null);
    }

    /** The title of the loaded model, or an empty string when nothing is loaded. */
    public String loadedTitle() {
        String loaded = loadedId();
        if (loaded == null) return "";
        Row row = row(loaded);
        return row == null ? loaded : row.title;
    }

    /**
     * Asks the loaded model one question, handing each piece to the sink as it is produced.
     *
     * The sink only decides when the screen repaints; the answer and its status still come
     * from the runtime, so a stream that stops early is reported exactly like a plain
     * answer that was cut short.
     */
    public boolean generate(String question, LocalModelRuntime.TokenSink sink) {
        if (busy) return false;
        if (!canLoad()) {
            set("Loading a model is off.", StatusKind.INFO);
            return false;
        }
        if (runtime.loadedId() == null) {
            set("Load a model before asking it anything.", StatusKind.BAD);
            return false;
        }
        String asked = question == null ? "" : question.trim();
        if (asked.isEmpty()) {
            set("Type a question first.", StatusKind.BAD);
            return false;
        }
        if (asked.length() > MAX_QUESTION_CHARS) {
            set("Keep the question under " + MAX_QUESTION_CHARS + " characters.", StatusKind.BAD);
            return false;
        }
        busy = true;
        try {
            String prompt = ChatPrompt.forHint(templateHint(runtime.loadedId()), asked);
            LocalModelRuntime.GenerationResult result = runtime.generate(prompt, sink);
            if (!result.ok()) {
                reply = "";
                set("Could not answer: " + result.message + ".", StatusKind.BAD);
                return false;
            }
            reply = result.text;
            if (reply.isEmpty()) {
                set(result.timedOut
                        ? "The model did not finish in time. Try a shorter question."
                        : "The model produced nothing usable. Try a shorter question.",
                        StatusKind.BAD);
                return false;
            }
            if (result.timedOut) {
                set("The model stopped at the time limit, so this answer is cut short.",
                        StatusKind.INFO);
                return true;
            }
            set("Answered in " + duration(result.elapsedMillis) + ".", StatusKind.GOOD);
            return true;
        } finally {
            busy = false;
        }
    }

    /** The catalog's template hint for a model id, or null when it has none. */
    private String templateHint(String id) {
        for (CatalogEntry entry : manager.catalog()) {
            if (entry.id.equals(id)) return entry.templateHint;
        }
        return null;
    }

    private static String duration(long millis) {
        if (millis < 1000L) return "under a second";
        return Math.round(millis / 1000.0) + " seconds";
    }

    private void set(String text, StatusKind statusKind) {
        this.status = text;
        this.kind = statusKind;
    }

    private Row row(String id) {
        for (Row row : rows()) {
            if (row.id.equals(id)) return row;
        }
        return null;
    }

    private static String message(Exception e) {
        String text = e.getMessage();
        return text == null || text.isEmpty() ? "unknown error" : text;
    }

    /** A size a person can read, in decimal units because model files are sold that way. */
    static String sizeLabel(long bytes) {
        if (bytes >= 1_000_000_000L) {
            return String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0);
        }
        return Math.round(bytes / 1_000_000.0) + " MB";
    }

    /** Where installed model files live: private app storage, no permission needed. */
    static File modelsDirectory(File filesDir) {
        return new File(filesDir, "models");
    }
}
