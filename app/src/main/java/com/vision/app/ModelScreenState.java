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
 * reported as a sentence rather than thrown at the screen. The activity renders this
 * and nothing else.
 */
public final class ModelScreenState {
    /** One catalog entry as the screen shows it. */
    public static final class Row {
        public final String id;
        public final String title;
        public final String sizeLabel;
        public final boolean installed;

        Row(CatalogEntry entry, boolean installed) {
            this.id = entry.id;
            this.title = entry.displayName;
            this.sizeLabel = sizeLabel(entry.sizeBytes);
            this.installed = installed;
        }
    }

    /** How a status line should read: plain information, a success, or a problem. */
    public enum StatusKind { NONE, INFO, GOOD, BAD }

    private final LocalModelManager manager;
    private String status = "";
    private StatusKind kind = StatusKind.NONE;
    private boolean busy;

    public ModelScreenState(LocalModelManager manager) {
        if (manager == null) throw new IllegalArgumentException("manager is null");
        this.manager = manager;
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

    /** The catalog, with whether each entry is installed. */
    public List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        for (CatalogEntry entry : manager.catalog()) {
            rows.add(new Row(entry, manager.isInstalled(entry.id)));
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
