package com.vision.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Installed-model metadata: list, publish atomically, delete.
 *
 * This is the only thing that reads or writes {@code models.json}. Publication is
 * atomic: a complete document is written to a temporary file in the same directory
 * and then moved over {@code models.json} in one rename, so a reader sees either
 * the whole previous document or the whole new one, never a half-written file. A
 * document that cannot be parsed is reported, never repaired and never overwritten
 * by a later write, so a damaged file can not silently lose the records it holds.
 *
 * Every method is gated by {@link LocalModelFeature#METADATA_STORE_ENABLED}. While
 * the flag is off, listing reports {@link Status#DISABLED} without touching storage
 * and every mutation throws, so nothing here can change the device yet.
 *
 * Nothing in the app constructs this class yet.
 */
public final class ModelMetadataStore {
    public enum Status {
        /** The document was read and every record is usable. */
        OK,
        /** No document exists yet: nothing has been installed. */
        ABSENT,
        /** A document exists but was rejected as a whole; its records are not reported. */
        REJECTED,
        /** Storage could not be read at all. */
        UNAVAILABLE,
        /** The local-model runtime is switched off, so nothing was read. */
        DISABLED
    }

    /** What the store could read, and why it could not read it when that is the case. */
    public static final class Snapshot {
        public final List<InstalledModel> models;
        public final Status status;
        public final String problem;

        Snapshot(List<InstalledModel> models, Status status, String problem) {
            this.models = Collections.unmodifiableList(new ArrayList<>(models));
            this.status = status;
            this.problem = problem;
        }

        public boolean isUsable() {
            return status == Status.OK || status == Status.ABSENT;
        }
    }

    /** The file operations this store needs. Kept small so tests can simulate every failure. */
    public interface Storage {
        /** The current document, or null when none exists. */
        String read() throws IOException;

        /** Replace the document in one step; a reader must never see a partial write. */
        void writeAtomic(String document) throws IOException;

        /** Delete one model artifact by its bare file name. */
        void deleteFile(String fileName) throws IOException;

        /** Whether the artifact for one bare file name is present. */
        boolean fileExists(String fileName);
    }

    /** Serializes read-modify-write and publication within this process. */
    private static final Object PUBLICATION_LOCK = new Object();

    private final Storage storage;
    private final boolean enabled;

    public ModelMetadataStore(Storage storage) {
        this(storage, LocalModelFeature.METADATA_STORE_ENABLED);
    }

    /** Test seam: exercises the enabled path that the flag keeps closed on a device. */
    ModelMetadataStore(Storage storage, boolean enabled) {
        if (storage == null) throw new IllegalArgumentException("storage is null");
        this.storage = storage;
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Never throws: a store that cannot read reports why instead. */
    public Snapshot list() {
        if (!enabled) {
            return new Snapshot(Collections.<InstalledModel>emptyList(), Status.DISABLED,
                    "local model runtime is disabled");
        }
        final String document;
        try {
            document = storage.read();
        } catch (IOException e) {
            return new Snapshot(Collections.<InstalledModel>emptyList(), Status.UNAVAILABLE,
                    "models.json could not be read: " + e.getMessage());
        }
        if (document == null) {
            return new Snapshot(Collections.<InstalledModel>emptyList(), Status.ABSENT, null);
        }
        try {
            return new Snapshot(InstalledModelRegistry.parse(document), Status.OK, null);
        } catch (IllegalArgumentException e) {
            return new Snapshot(Collections.<InstalledModel>emptyList(), Status.REJECTED,
                    "models.json was rejected: " + e.getMessage());
        }
    }

    public boolean isInstalled(String id) {
        if (id == null) return false;
        for (InstalledModel model : list().models) {
            if (id.equals(model.id)) return true;
        }
        return false;
    }

    /** Add a record, replacing any record with the same id. */
    public void install(InstalledModel model) throws IOException {
        requireEnabled();
        if (model == null) throw new IllegalArgumentException("installed model is null");
        synchronized (PUBLICATION_LOCK) {
            List<InstalledModel> models = mutableRecords();
            boolean replaced = false;
            for (int i = 0; i < models.size(); i++) {
                if (models.get(i).id.equals(model.id)) {
                    models.set(i, model);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) models.add(model);
            publish(models);
        }
    }

    /**
     * Remove one record, then delete its artifact.
     *
     * The record is removed from the published document first: a crash between the
     * two steps leaves an unreferenced file, which a later sweep can reclaim, rather
     * than a record pointing at a file that is already gone.
     */
    public void delete(String id) throws IOException {
        requireEnabled();
        if (id == null) throw new IllegalArgumentException("model id is null");
        final String fileName;
        synchronized (PUBLICATION_LOCK) {
            List<InstalledModel> models = mutableRecords();
            InstalledModel removed = null;
            for (int i = 0; i < models.size(); i++) {
                if (models.get(i).id.equals(id)) {
                    removed = models.remove(i);
                    break;
                }
            }
            if (removed == null) throw new IllegalArgumentException("no installed model with id: " + id);
            fileName = removed.fileName;
            publish(models);
        }
        try {
            storage.deleteFile(fileName);
        } catch (IOException e) {
            throw new IOException("record for " + id + " was removed but its file could not be deleted,"
                    + " so the artifact remains unreferenced at " + fileName, e);
        }
    }

    /** The records as a mutable copy, refusing to proceed over a document it could not read. */
    private List<InstalledModel> mutableRecords() throws IOException {
        Snapshot snapshot = list();
        if (!snapshot.isUsable()) {
            throw new IOException("refusing to write models.json: " + snapshot.problem);
        }
        return new ArrayList<>(snapshot.models);
    }

    private void publish(List<InstalledModel> models) throws IOException {
        storage.writeAtomic(InstalledModelRegistry.toDocument(models));
    }

    private void requireEnabled() {
        if (!enabled) throw new IllegalStateException("local model runtime is disabled");
    }
}
