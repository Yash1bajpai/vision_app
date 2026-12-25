package com.vision.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Proves an artifact is the file a record claims before anything publishes it.
 *
 * Three checks, all fail-closed: the byte count must equal the recorded size
 * exactly, the first bytes must be a GGUF header this runtime accepts, and the
 * sha256 must equal the recorded hash when the record pins one. A user import with
 * no pinned hash is verified by the first two checks and reports the hash it
 * computed, so the published record can carry it.
 *
 * The hash is streamed, so verifying a 1 GiB artifact costs one sequential read and
 * a few seconds of CPU on a phone, and never holds the file in memory. Nothing in
 * the app reads this class yet.
 */
public final class ArtifactVerifier {
    public static final int BUFFER_BYTES = 64 * 1024;
    /** Hard ceiling for anything this runtime would ever load, the same bound the catalog uses. */
    public static final long MAX_ARTIFACT_BYTES = InstalledModel.MAX_SIZE_BYTES;

    public enum Failure {
        MISSING,
        NOT_A_FILE,
        TOO_LARGE,
        SIZE_MISMATCH,
        BAD_MAGIC,
        BAD_VERSION,
        BAD_HEADER,
        HASH_MISMATCH,
        IO_ERROR
    }

    public static final class Result {
        public final boolean ok;
        public final long sizeBytes;
        /** Lowercase hex of the bytes that were read, even when a later check failed. */
        public final String sha256;
        public final Failure failure;
        public final String message;

        private Result(boolean ok, long sizeBytes, String sha256, Failure failure, String message) {
            this.ok = ok;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.failure = failure;
            this.message = message;
        }

        static Result ok(long sizeBytes, String sha256) {
            return new Result(true, sizeBytes, sha256, null, null);
        }

        static Result failed(Failure failure, long sizeBytes, String sha256, String message) {
            return new Result(false, sizeBytes, sha256, failure, message);
        }
    }

    private ArtifactVerifier() { }

    /**
     * @param expectedSize the recorded byte count; a negative value skips the size check
     * @param expectedSha256 the recorded lowercase sha256, or null when the record pins none
     */
    public static Result verify(File artifact, long expectedSize, String expectedSha256) {
        if (artifact == null) return Result.failed(Failure.MISSING, 0L, null, "no artifact was given");
        if (!artifact.exists()) {
            return Result.failed(Failure.MISSING, 0L, null, "artifact is missing: " + artifact.getName());
        }
        if (!artifact.isFile()) {
            return Result.failed(Failure.NOT_A_FILE, 0L, null, "artifact is not a file: " + artifact.getName());
        }
        if (expectedSize > MAX_ARTIFACT_BYTES) {
            return Result.failed(Failure.TOO_LARGE, 0L, null,
                    "recorded size " + expectedSize + " is above the " + MAX_ARTIFACT_BYTES + " byte limit");
        }
        try (InputStream in = new FileInputStream(artifact)) {
            return verify(in, expectedSize, expectedSha256);
        } catch (IOException e) {
            return Result.failed(Failure.IO_ERROR, 0L, null, "artifact could not be read: " + e.getMessage());
        }
    }

    /**
     * Verifies the bytes of an open stream. The caller owns closing it. Reading stops
     * one byte past the recorded size, so an oversized artifact is reported without
     * hashing gigabytes that could never be accepted.
     */
    public static Result verify(InputStream in, long expectedSize, String expectedSha256) {
        if (in == null) return Result.failed(Failure.MISSING, 0L, null, "no stream was given");
        if (expectedSize > MAX_ARTIFACT_BYTES) {
            return Result.failed(Failure.TOO_LARGE, 0L, null,
                    "recorded size " + expectedSize + " is above the " + MAX_ARTIFACT_BYTES + " byte limit");
        }
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            return Result.failed(Failure.IO_ERROR, 0L, null, "SHA-256 is unavailable on this device");
        }
        byte[] buffer = new byte[BUFFER_BYTES];
        byte[] header = new byte[GgufHeader.HEADER_LENGTH];
        int headerBytes = 0;
        long total = 0L;
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (read == 0) continue;
                total += read;
                if (total > MAX_ARTIFACT_BYTES) {
                    return Result.failed(Failure.TOO_LARGE, total, null,
                            "artifact is larger than the " + MAX_ARTIFACT_BYTES + " byte limit");
                }
                if (expectedSize >= 0 && total > expectedSize) {
                    return Result.failed(Failure.SIZE_MISMATCH, total, null,
                            "artifact is larger than the recorded " + expectedSize + " bytes");
                }
                if (headerBytes < header.length) {
                    int take = Math.min(read, header.length - headerBytes);
                    System.arraycopy(buffer, 0, header, headerBytes, take);
                    headerBytes += take;
                }
                digest.update(buffer, 0, read);
            }
        } catch (IOException e) {
            return Result.failed(Failure.IO_ERROR, total, null, "artifact could not be read: " + e.getMessage());
        }
        String sha256 = hex(digest.digest());
        if (expectedSize >= 0 && total != expectedSize) {
            return Result.failed(Failure.SIZE_MISMATCH, total, sha256,
                    "artifact is " + total + " bytes, the record says " + expectedSize);
        }
        if (headerBytes < header.length) {
            return Result.failed(Failure.BAD_HEADER, total, sha256, "artifact is shorter than a GGUF header");
        }
        GgufHeader.Result headerResult = GgufHeader.parse(header);
        if (!headerResult.ok) {
            return Result.failed(failureOf(headerResult.failure), total, sha256,
                    "artifact header was rejected: " + headerResult.failure);
        }
        if (expectedSha256 != null && !expectedSha256.equals(sha256)) {
            return Result.failed(Failure.HASH_MISMATCH, total, sha256,
                    "artifact sha256 does not match the recorded hash");
        }
        return Result.ok(total, sha256);
    }

    private static Failure failureOf(GgufHeader.Failure failure) {
        switch (failure) {
            case BAD_MAGIC: return Failure.BAD_MAGIC;
            case BAD_VERSION: return Failure.BAD_VERSION;
            case TOO_SHORT:
            case BAD_COUNT:
            default: return Failure.BAD_HEADER;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0xf, 16));
            out.append(Character.forDigit(b & 0xf, 16));
        }
        return out.toString();
    }
}
