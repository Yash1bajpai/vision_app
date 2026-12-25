package com.vision.app;

/**
 * The fixed part of a GGUF file header, checked before an artifact is trusted.
 *
 * Layout (little-endian): the four magic bytes "GGUF", a 32-bit format version,
 * then two 64-bit counts (tensors, metadata entries), 24 bytes in total. The
 * counts are checked against generous ceilings so a corrupt or hostile header
 * cannot claim a shape a real model never has.
 *
 * Only the fixed header is read here. Nothing in the app reads this class yet.
 */
public final class GgufHeader {
    public static final int HEADER_LENGTH = 24;
    public static final int MIN_VERSION = 2;
    public static final int MAX_VERSION = 3;
    /** Far above any real model (Llama 3.2 1B has ~150 tensors). */
    public static final long MAX_TENSORS = 100_000L;
    /** Far above any real model (the same model carries a few hundred entries). */
    public static final long MAX_METADATA_ENTRIES = 100_000L;

    public enum Failure {
        TOO_SHORT,
        BAD_MAGIC,
        BAD_VERSION,
        BAD_COUNT
    }

    public static final class Result {
        public final boolean ok;
        public final int version;
        public final long tensorCount;
        public final long metadataCount;
        public final Failure failure;

        private Result(boolean ok, int version, long tensorCount, long metadataCount, Failure failure) {
            this.ok = ok;
            this.version = version;
            this.tensorCount = tensorCount;
            this.metadataCount = metadataCount;
            this.failure = failure;
        }

        static Result ok(int version, long tensorCount, long metadataCount) {
            return new Result(true, version, tensorCount, metadataCount, null);
        }

        static Result failed(Failure failure) {
            return new Result(false, 0, 0L, 0L, failure);
        }
    }

    private GgufHeader() { }

    /** Reads the fixed header from the first bytes of a file. Never throws. */
    public static Result parse(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER_LENGTH) return Result.failed(Failure.TOO_SHORT);
        if (bytes[0] != 'G' || bytes[1] != 'G' || bytes[2] != 'U' || bytes[3] != 'F') {
            return Result.failed(Failure.BAD_MAGIC);
        }
        long version = readUint32(bytes, 4);
        if (version < MIN_VERSION || version > MAX_VERSION) return Result.failed(Failure.BAD_VERSION);
        long tensorCount = readUint64(bytes, 8);
        long metadataCount = readUint64(bytes, 16);
        if (tensorCount < 1 || tensorCount > MAX_TENSORS) return Result.failed(Failure.BAD_COUNT);
        if (metadataCount < 1 || metadataCount > MAX_METADATA_ENTRIES) return Result.failed(Failure.BAD_COUNT);
        return Result.ok((int) version, tensorCount, metadataCount);
    }

    private static long readUint32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xffL)
                | ((bytes[offset + 1] & 0xffL) << 8)
                | ((bytes[offset + 2] & 0xffL) << 16)
                | ((bytes[offset + 3] & 0xffL) << 24);
    }

    private static long readUint64(byte[] bytes, int offset) {
        long value = 0L;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (bytes[offset + i] & 0xffL);
        }
        return value;
    }
}
