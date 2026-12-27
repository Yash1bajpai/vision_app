package com.vision.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Downloads one pinned catalog model into the models directory.
 *
 * The URL comes from the catalog entry, never from a caller, and the record is built
 * from the same entry, so the bytes being fetched and the rules they must satisfy are
 * decided in one place. The transfer runs through {@link ModelIntake}: stage into a
 * part file, publish atomically, verify size, GGUF header and sha256, and only then
 * record. Nothing reaches {@link ModelInstaller} without passing
 * {@link ArtifactVerifier}, and nothing appears under the final file name before the
 * bytes are complete.
 *
 * The transport is an interface so the network stays out of the tests; the real one
 * is {@link HttpModelTransport}. Nothing in the app constructs this class yet.
 */
public final class ModelDownload {
    /** Opens the bytes for a URL. The caller owns closing the returned stream. */
    public interface Transport {
        InputStream open(String url) throws IOException;
    }

    private final ModelMetadataStore store;
    private final ModelIntake intake;
    private final Transport transport;

    public ModelDownload(ModelMetadataStore store, File modelsDirectory, Transport transport) {
        if (store == null) throw new IllegalArgumentException("store is null");
        if (modelsDirectory == null) throw new IllegalArgumentException("models directory is null");
        if (transport == null) throw new IllegalArgumentException("transport is null");
        this.store = store;
        this.intake = new ModelIntake(store, modelsDirectory);
        this.transport = transport;
    }

    /**
     * Downloads {@code entry} and records it once the bytes are verified.
     *
     * @param nowMillis the install timestamp for the record, supplied by the caller so
     *                  the record is deterministic in tests
     * @return the record that was published
     * @throws ArtifactRejectedException when the downloaded bytes failed verification;
     *                                   the file is removed and nothing is recorded
     * @throws IOException when the transport, the publication or the store failed
     */
    public InstalledModel download(CatalogEntry entry, long nowMillis) throws IOException {
        if (entry == null) throw new IllegalArgumentException("catalog entry is null");
        if (!store.isEnabled()) throw new IllegalStateException("local model runtime is disabled");
        requireHttps(entry.downloadUrl);
        InstalledModel record = recordFor(entry, nowMillis);
        InputStream source = transport.open(entry.downloadUrl);
        if (source == null) throw new IOException("transport returned no stream for " + entry.id);
        try {
            return intake.install(record, source);
        } finally {
            try {
                source.close();
            } catch (IOException ignored) {
                // The install result is what matters; a failing close after a completed
                // transfer or a completed rejection does not change it.
            }
        }
    }

    /** The record a catalog entry becomes, before any bytes have arrived. */
    static InstalledModel recordFor(CatalogEntry entry, long nowMillis) {
        return new InstalledModel(entry.id, entry.displayName, entry.fileName, entry.sizeBytes,
                entry.sha256, InstalledModel.SOURCE_CATALOG, entry.licenseSpdx, entry.templateHint,
                nowMillis);
    }

    /** Only https is fetched, whatever a catalog entry claims. */
    static void requireHttps(String url) {
        if (url == null) throw new IllegalArgumentException("download URL is null");
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") || lower.length() <= "https://".length()) {
            throw new IllegalArgumentException("download URL must be an https URL");
        }
    }
}
