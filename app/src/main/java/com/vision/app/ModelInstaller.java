package com.vision.app;

import java.io.File;
import java.io.IOException;

/**
 * The one route from "a file is on disk" to "a record says a model is installed".
 *
 * An artifact is verified first and published second, in that order, so a record
 * can never describe bytes that failed the checksum or the GGUF header. A record
 * that pins no hash (a user import) is published with the hash computed from the
 * bytes that were just verified, so the published record is always complete and
 * the same file can be re-verified later.
 *
 * The artifact must already sit at its final name in the models directory; moving
 * or downloading it is a later slice. Nothing in the app constructs this class yet.
 */
public final class ModelInstaller {
    private final ModelMetadataStore store;

    public ModelInstaller(ModelMetadataStore store) {
        if (store == null) throw new IllegalArgumentException("store is null");
        this.store = store;
    }

    /**
     * Verifies {@code artifact} against {@code record} and publishes the record.
     *
     * @return the record that was published, which carries the verified hash
     * @throws ArtifactRejectedException when verification failed; nothing is published
     * @throws IOException when the store refused or could not publish
     */
    public InstalledModel install(InstalledModel record, File artifact) throws IOException {
        if (record == null) throw new IllegalArgumentException("installed model is null");
        if (artifact == null) throw new IllegalArgumentException("artifact is null");
        if (!artifact.getName().equals(record.fileName)) {
            throw new IllegalArgumentException("artifact name " + artifact.getName()
                    + " does not match the record's " + record.fileName);
        }
        if (!store.isEnabled()) throw new IllegalStateException("local model runtime is disabled");

        ArtifactVerifier.Result result = ArtifactVerifier.verify(artifact, record.sizeBytes, record.sha256);
        if (!result.ok) throw new ArtifactRejectedException(result.failure, result.message);

        InstalledModel published = record.sha256 == null ? withHash(record, result.sha256) : record;
        store.install(published);
        return published;
    }

    /** The same record with the hash of the verified bytes filled in. */
    static InstalledModel withHash(InstalledModel record, String sha256) {
        return new InstalledModel(record.id, record.displayName, record.fileName, record.sizeBytes,
                sha256, record.source, record.licenseSpdx, record.templateHint, record.addedAtMillis);
    }
}
