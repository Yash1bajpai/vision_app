package com.vision.app;

import java.io.IOException;

/** An artifact failed verification, so nothing was published. */
public final class ArtifactRejectedException extends IOException {
    public final ArtifactVerifier.Failure failure;

    public ArtifactRejectedException(ArtifactVerifier.Failure failure, String message) {
        super(message);
        this.failure = failure;
    }
}
