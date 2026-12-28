package com.vision.app;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one object a caller needs to work with on-device models: what is installed,
 * download a pinned catalog entry, delete an installed one.
 *
 * It ties the pieces together and adds nothing of its own beyond refusals: every
 * download resolves the entry from the catalog this manager was built with, so a
 * caller can only fetch what is pinned, and every mutation goes through the store and
 * the intake that already enforce verification and atomic publication.
 *
 * All three operations are gated by {@link LocalModelFeature#METADATA_STORE_ENABLED}
 * through the store. While the flag is off, listing reports DISABLED without touching
 * storage and download and delete throw, so nothing here can change the device.
 *
 * Nothing in the app constructs this class yet.
 */
public final class LocalModelManager {
    private final ModelMetadataStore store;
    private final ModelDownload downloader;
    private final List<CatalogEntry> catalog;
    private final Map<String, CatalogEntry> byId;

    public LocalModelManager(ModelMetadataStore store, File modelsDirectory,
            ModelDownload.Transport transport, List<CatalogEntry> catalog) {
        if (store == null) throw new IllegalArgumentException("store is null");
        if (modelsDirectory == null) throw new IllegalArgumentException("models directory is null");
        if (transport == null) throw new IllegalArgumentException("transport is null");
        if (catalog == null) throw new IllegalArgumentException("catalog is null");
        Map<String, CatalogEntry> entries = new LinkedHashMap<>();
        for (CatalogEntry entry : catalog) {
            if (entry == null) throw new IllegalArgumentException("catalog entry is null");
            if (entries.put(entry.id, entry) != null) {
                throw new IllegalArgumentException("duplicate catalog id: " + entry.id);
            }
        }
        this.store = store;
        this.downloader = new ModelDownload(store, modelsDirectory, transport);
        this.catalog = Collections.unmodifiableList(new ArrayList<>(catalog));
        this.byId = Collections.unmodifiableMap(entries);
    }

    /** Whether the local model runtime is switched on. */
    public boolean isAvailable() {
        return store.isEnabled();
    }

    /** The catalog this manager will download from. */
    public List<CatalogEntry> catalog() {
        return catalog;
    }

    /** What is installed. Never throws: a store that cannot read reports why. */
    public ModelMetadataStore.Snapshot installed() {
        return store.list();
    }

    public boolean isInstalled(String id) {
        return id != null && store.isInstalled(id);
    }

    /**
     * Downloads one pinned catalog entry and records it once the bytes are verified.
     *
     * @param catalogId the id of an entry in the catalog this manager was built with
     * @throws IllegalArgumentException for an unknown or empty id
     * @throws IOException when the model is already installed, the transfer failed, or
     *                     the bytes did not pass verification (nothing is recorded)
     */
    public InstalledModel download(String catalogId, long nowMillis) throws IOException {
        requireEnabled();
        CatalogEntry entry = entry(catalogId);
        if (store.isInstalled(catalogId)) {
            throw new IOException("model is already installed: " + catalogId + "; delete it first");
        }
        return downloader.download(entry, nowMillis);
    }

    /**
     * Deletes one installed model: its record first, then its file.
     *
     * @throws IllegalArgumentException for an empty id or one that is not installed
     * @throws IOException when the record could not be published or the file could not
     *                     be deleted, with the remaining file named in the error
     */
    public void delete(String id) throws IOException {
        requireEnabled();
        requireId(id);
        if (!store.isInstalled(id)) throw new IllegalArgumentException("no installed model with id: " + id);
        store.delete(id);
    }

    private CatalogEntry entry(String catalogId) {
        requireId(catalogId);
        CatalogEntry entry = byId.get(catalogId);
        if (entry == null) throw new IllegalArgumentException("no catalog entry with id: " + catalogId);
        return entry;
    }

    private static void requireId(String id) {
        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("model id is null or empty");
        }
    }

    private void requireEnabled() {
        if (!store.isEnabled()) throw new IllegalStateException("local model runtime is disabled");
    }
}
