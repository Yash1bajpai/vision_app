package com.vision.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * The route an incoming model file takes into the models directory.
 *
 * Bytes are staged under a part name, published under the final name in one atomic
 * move, and only then handed to {@link ModelInstaller}, which verifies them before a
 * record exists. So a record can only ever describe a complete file that passed the
 * size, GGUF header and checksum checks, and a half-transferred file never sits under
 * the name a record would point at.
 *
 * What happens when verification fails: the published file is removed, so a bad
 * artifact does not stay on the phone taking up space, and no record is written. What
 * happens when the store refuses to publish: the verified file is kept and named in
 * the error, so the work is not thrown away and a later retry can record it.
 *
 * The download itself is not here: a caller supplies an open stream from wherever the
 * bytes come from. Nothing in the app constructs this class yet.
 */
public final class ModelIntake {
    private final ModelMetadataStore store;
    private final ModelArtifactStaging staging;
    private final ModelInstaller installer;

    public ModelIntake(ModelMetadataStore store, File modelsDirectory) {
        if (store == null) throw new IllegalArgumentException("store is null");
        if (modelsDirectory == null) throw new IllegalArgumentException("models directory is null");
        this.store = store;
        this.staging = new ModelArtifactStaging(modelsDirectory);
        this.installer = new ModelInstaller(store);
    }

    /**
     * Stages, publishes and verifies an artifact, then records it.
     *
     * @return the record that was published, carrying the verified hash
     * @throws ArtifactRejectedException when verification failed; the file is removed
     *                                   and nothing is published
     * @throws IOException when the transfer, the publication or the store failed
     */
    public InstalledModel install(InstalledModel record, InputStream source) throws IOException {
        if (record == null) throw new IllegalArgumentException("installed model is null");
        if (source == null) throw new IllegalArgumentException("source is null");
        if (!store.isEnabled()) throw new IllegalStateException("local model runtime is disabled");

        staging.stage(source, record.fileName, record.sizeBytes);
        File published = staging.commit(record.fileName);
        try {
            return installer.install(record, published);
        } catch (ArtifactRejectedException rejected) {
            if (!staging.discardPublished(record.fileName)) {
                throw new IOException("artifact failed verification (" + rejected.failure
                        + ") and could not be removed; it remains at " + published.getName(), rejected);
            }
            throw rejected;
        } catch (IOException storeFailure) {
            throw new IOException("artifact was verified and kept at " + published.getName()
                    + " but no record was published: " + storeFailure.getMessage(), storeFailure);
        }
    }
}
