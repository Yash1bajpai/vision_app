package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Artifact verification: exact size, GGUF header, sha256. Pure Java on a real
 * temporary directory, plus streams for the cases a file can not easily express.
 */
public class ArtifactVerifierTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static byte[] artifact(long version, long tensors, long metadata, int payloadBytes) {
        byte[] header = GgufHeaderTest.header("GGUF", version, tensors, metadata);
        byte[] all = new byte[header.length + payloadBytes];
        System.arraycopy(header, 0, all, 0, header.length);
        for (int i = header.length; i < all.length; i++) all[i] = (byte) (i * 31);
        return all;
    }

    static byte[] valid() {
        return artifact(3, 150, 24, 4096);
    }

    static String sha(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder();
        for (byte b : digest) out.append(String.format("%02x", b & 0xff));
        return out.toString();
    }

    File file(String name, byte[] content) throws IOException {
        File target = new File(folder.getRoot(), name);
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(content);
        }
        return target;
    }

    static void assertFailure(ArtifactVerifier.Failure expected, ArtifactVerifier.Result result) {
        assertFalse("expected failure " + expected + " but verification passed", result.ok);
        assertEquals(expected, result.failure);
        assertNotNull(result.message);
    }

    @Test public void aMatchingArtifactPassesAndReportsItsHash() throws Exception {
        byte[] bytes = valid();
        ArtifactVerifier.Result result = ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes));
        assertTrue(result.message, result.ok);
        assertNull(result.failure);
        assertEquals(bytes.length, result.sizeBytes);
        assertEquals(sha(bytes), result.sha256);
    }

    @Test public void aWrongHashIsRejectedAndTheComputedHashIsReported() throws Exception {
        byte[] bytes = valid();
        String wrong = "0".repeat(64);
        ArtifactVerifier.Result result = ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, wrong);
        assertFailure(ArtifactVerifier.Failure.HASH_MISMATCH, result);
        assertEquals(sha(bytes), result.sha256);
        assertEquals(bytes.length, result.sizeBytes);
    }

    @Test public void anUppercaseRecordedHashDoesNotMatch() throws Exception {
        byte[] bytes = valid();
        ArtifactVerifier.Result result = ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes).toUpperCase(java.util.Locale.ROOT));
        assertFailure(ArtifactVerifier.Failure.HASH_MISMATCH, result);
    }

    @Test public void aRecordWithNoPinnedHashIsVerifiedBySizeAndHeaderOnly() throws Exception {
        byte[] bytes = valid();
        ArtifactVerifier.Result result = ArtifactVerifier.verify(file("model.gguf", bytes), bytes.length, null);
        assertTrue(result.message, result.ok);
        assertEquals(sha(bytes), result.sha256);
    }

    @Test public void aSizeThatDoesNotMatchIsRejectedBothWays() throws Exception {
        byte[] bytes = valid();
        assertFailure(ArtifactVerifier.Failure.SIZE_MISMATCH, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length + 1L, sha(bytes)));
        assertFailure(ArtifactVerifier.Failure.SIZE_MISMATCH, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length - 1L, sha(bytes)));
    }

    @Test public void aMissingArtifactIsReportedNotThrown() throws Exception {
        assertFailure(ArtifactVerifier.Failure.MISSING, ArtifactVerifier.verify(
                new File(folder.getRoot(), "absent.gguf"), 100L, null));
        assertFailure(ArtifactVerifier.Failure.MISSING, ArtifactVerifier.verify((File) null, 100L, null));
        assertFailure(ArtifactVerifier.Failure.MISSING, ArtifactVerifier.verify((InputStream) null, 100L, null));
    }

    @Test public void aDirectoryIsNotAnArtifact() throws Exception {
        File directory = folder.newFolder("models");
        assertFailure(ArtifactVerifier.Failure.NOT_A_FILE,
                ArtifactVerifier.verify(directory, 100L, null));
    }

    @Test public void aFileThatIsNotGgufIsRejected() throws Exception {
        byte[] bytes = valid();
        bytes[0] = 'X';
        assertFailure(ArtifactVerifier.Failure.BAD_MAGIC, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes)));
    }

    @Test public void anUnsupportedVersionIsRejected() throws Exception {
        byte[] bytes = artifact(1, 150, 24, 1024);
        assertFailure(ArtifactVerifier.Failure.BAD_VERSION, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes)));
    }

    @Test public void aFileShorterThanTheHeaderIsRejected() throws Exception {
        byte[] bytes = new byte[] {'G', 'G', 'U', 'F', 3, 0, 0, 0};
        assertFailure(ArtifactVerifier.Failure.BAD_HEADER, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes)));
    }

    @Test public void anImpossibleHeaderCountIsRejected() throws Exception {
        byte[] bytes = artifact(3, 0, 24, 1024);
        assertFailure(ArtifactVerifier.Failure.BAD_HEADER, ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes)));
    }

    @Test public void aRecordedSizeAboveTheLimitIsRefusedWithoutReading() throws Exception {
        byte[] bytes = valid();
        assertFailure(ArtifactVerifier.Failure.TOO_LARGE, ArtifactVerifier.verify(
                file("model.gguf", bytes), ArtifactVerifier.MAX_ARTIFACT_BYTES + 1L, null));
    }

    @Test public void aStreamLongerThanTheRecordedSizeStopsEarly() {
        InputStream endless = new InputStream() {
            @Override public int read() { return 0; }
            @Override public int read(byte[] buffer, int offset, int length) {
                java.util.Arrays.fill(buffer, offset, offset + length, (byte) 0);
                return length;
            }
        };
        assertFailure(ArtifactVerifier.Failure.SIZE_MISMATCH,
                ArtifactVerifier.verify(endless, 1024L, null));
    }

    @Test public void anEmptyStreamIsRejected() {
        assertFailure(ArtifactVerifier.Failure.SIZE_MISMATCH,
                ArtifactVerifier.verify(new ByteArrayInputStream(new byte[0]), 24L, null));
        assertFailure(ArtifactVerifier.Failure.BAD_HEADER,
                ArtifactVerifier.verify(new ByteArrayInputStream(new byte[0]), 0L, null));
    }

    @Test public void aStreamThatFailsMidReadIsReportedNotThrown() {
        InputStream broken = new InputStream() {
            private int served;
            @Override public int read() throws IOException { return read(new byte[1], 0, 1) == -1 ? -1 : 0; }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (served > 0) throw new IOException("device went away");
                served++;
                java.util.Arrays.fill(buffer, offset, offset + length, (byte) 7);
                return length;
            }
        };
        assertFailure(ArtifactVerifier.Failure.IO_ERROR,
                ArtifactVerifier.verify(broken, 10L * 1024L * 1024L, null));
    }

    @Test public void aHeaderOnlyArtifactWithTheExactSizeIsAccepted() throws Exception {
        byte[] bytes = artifact(3, 150, 24, 0);
        ArtifactVerifier.Result result = ArtifactVerifier.verify(
                file("model.gguf", bytes), bytes.length, sha(bytes));
        assertTrue(result.message, result.ok);
        assertEquals(GgufHeader.HEADER_LENGTH, result.sizeBytes);
    }
}
