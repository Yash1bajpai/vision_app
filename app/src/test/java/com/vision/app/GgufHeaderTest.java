package com.vision.app;

import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

/** The fixed GGUF header check. Pure Java, no Android runtime involved. */
public class GgufHeaderTest {

    static byte[] header(String magic, long version, long tensors, long metadata) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < magic.length(); i++) out.write((byte) magic.charAt(i));
        for (int i = 0; i < 4; i++) out.write((byte) ((version >>> (8 * i)) & 0xff));
        for (int i = 0; i < 8; i++) out.write((byte) ((tensors >>> (8 * i)) & 0xff));
        for (int i = 0; i < 8; i++) out.write((byte) ((metadata >>> (8 * i)) & 0xff));
        return out.toByteArray();
    }

    static byte[] valid() {
        return header("GGUF", 3, 150, 24);
    }

    static GgufHeader.Result parse(byte[] bytes) {
        return GgufHeader.parse(bytes);
    }

    @Test public void aVersionThreeHeaderIsAccepted() {
        GgufHeader.Result result = parse(valid());
        assertTrue(result.ok);
        assertNull(result.failure);
        assertEquals(3, result.version);
        assertEquals(150L, result.tensorCount);
        assertEquals(24L, result.metadataCount);
    }

    @Test public void aVersionTwoHeaderIsAccepted() {
        GgufHeader.Result result = parse(header("GGUF", 2, 1, 1));
        assertTrue(result.ok);
        assertEquals(2, result.version);
    }

    @Test public void aHeaderShorterThanTwentyFourBytesIsRejected() {
        byte[] whole = valid();
        for (int length : new int[] {0, 1, 3, 4, 7, 8, 23}) {
            byte[] shortHeader = new byte[length];
            System.arraycopy(whole, 0, shortHeader, 0, Math.min(length, whole.length));
            GgufHeader.Result result = parse(shortHeader);
            assertFalse("length " + length, result.ok);
            assertEquals(GgufHeader.Failure.TOO_SHORT, result.failure);
        }
        assertFalse(parse(null).ok);
        assertEquals(GgufHeader.Failure.TOO_SHORT, parse(null).failure);
    }

    @Test public void aWrongMagicIsRejected() {
        for (String magic : new String[] {"GGML", "gguf", "GGUF".substring(0, 3) + "X", "LUGG"}) {
            GgufHeader.Result result = parse(header(magic, 3, 150, 24));
            assertFalse(magic, result.ok);
            assertEquals(magic, GgufHeader.Failure.BAD_MAGIC, result.failure);
        }
    }

    @Test public void anUnsupportedVersionIsRejected() {
        for (long version : new long[] {0L, 1L, 4L, 99L, 0xffffffffL}) {
            GgufHeader.Result result = parse(header("GGUF", version, 150, 24));
            assertFalse("version " + version, result.ok);
            assertEquals("version " + version, GgufHeader.Failure.BAD_VERSION, result.failure);
        }
    }

    @Test public void impossibleCountsAreRejected() {
        assertFalse(parse(header("GGUF", 3, 0, 24)).ok);
        assertFalse(parse(header("GGUF", 3, 150, 0)).ok);
        assertEquals(GgufHeader.Failure.BAD_COUNT, parse(header("GGUF", 3, 0, 24)).failure);
        assertEquals(GgufHeader.Failure.BAD_COUNT, parse(header("GGUF", 3, 150, 0)).failure);
        assertFalse(parse(header("GGUF", 3, GgufHeader.MAX_TENSORS + 1, 24)).ok);
        assertFalse(parse(header("GGUF", 3, 150, GgufHeader.MAX_METADATA_ENTRIES + 1)).ok);
        // A count whose top bit is set reads as a negative long and is refused.
        assertFalse(parse(header("GGUF", 3, Long.MIN_VALUE, 24)).ok);
    }

    @Test public void countsAtTheCeilingAreAccepted() {
        GgufHeader.Result result = parse(header("GGUF", 3, GgufHeader.MAX_TENSORS, GgufHeader.MAX_METADATA_ENTRIES));
        assertTrue(result.ok);
        assertEquals(GgufHeader.MAX_TENSORS, result.tensorCount);
        assertEquals(GgufHeader.MAX_METADATA_ENTRIES, result.metadataCount);
    }

    @Test public void extraBytesBeyondTheHeaderDoNotMatter() {
        byte[] longer = new byte[GgufHeader.HEADER_LENGTH + 4096];
        System.arraycopy(valid(), 0, longer, 0, GgufHeader.HEADER_LENGTH);
        assertTrue(parse(longer).ok);
    }
}
