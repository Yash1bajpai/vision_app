package com.vision.app;

import java.io.File;
import java.io.IOException;

/**
 * The Java side of the on-device engine: turns a verified model file into a loaded
 * handle through the native library, and turns every native outcome into an exception
 * the runtime can map to a typed refusal.
 *
 * The library is loaded once, lazily, and a build without it is not an error: the
 * engine reports itself unavailable and every open refuses with a plain message. That
 * matters because the native build lands separately from this class, and an app must
 * never crash because a shared object is missing.
 *
 * The JNI surface is a seam so the mapping can be tested without native code:
 * {@code open} returns a non-zero handle or throws, {@code close} releases it, and
 * {@code generate} returns an answer or null.
 *
 * Nothing in the app constructs this class yet, and
 * {@link LocalModelFeature#RUNTIME_ENABLED} is false.
 */
public final class LlamaEngine implements LocalModelRuntime.Engine {
    public static final String LIBRARY_NAME = "vision_llama";
    public static final int MIN_THREADS = 1;
    public static final int MAX_THREADS = 8;
    public static final int DEFAULT_THREADS = 4;

    /** The JNI surface. One instance per library, so a test can stand in for it. */
    interface Native {
        boolean available();

        /** Returns a non-zero handle, or 0 when the model could not be loaded. */
        long open(String path, int contextTokens, int threads) throws IOException;

        void close(long handle);

        /** Returns the answer, which may be empty, or null when the model could not answer. */
        String generate(long handle, String prompt, int maxTokens, int timeoutMillis,
                LocalModelRuntime.TokenSink sink) throws IOException;
    }

    /** The real library, loaded at most once per process. */
    static final class LibraryNative implements Native {
        private static volatile Boolean loaded;

        static boolean load() {
            Boolean state = loaded;
            if (state == null) {
                synchronized (LibraryNative.class) {
                    state = loaded;
                    if (state == null) {
                        try {
                            System.loadLibrary(LIBRARY_NAME);
                            state = Boolean.TRUE;
                        } catch (UnsatisfiedLinkError e) {
                            state = Boolean.FALSE;
                        }
                        loaded = state;
                    }
                }
            }
            return state;
        }

        @Override public boolean available() {
            return load();
        }

        @Override public long open(String path, int contextTokens, int threads) throws IOException {
            return nativeOpen(path, contextTokens, threads);
        }

        @Override public void close(long handle) {
            nativeClose(handle);
        }

        @Override public String generate(long handle, String prompt, int maxTokens,
                int timeoutMillis, LocalModelRuntime.TokenSink sink) throws IOException {
            if (sink == null) return nativeGenerate(handle, prompt, maxTokens, timeoutMillis);
            return nativeGenerateStream(handle, prompt, maxTokens, timeoutMillis, sink);
        }
    }

    /** Implemented in app/src/main/cpp; present only in a build that compiles it. */
    private static native long nativeOpen(String path, int contextTokens, int threads) throws IOException;

    private static native void nativeClose(long handle);

    /** Implemented in app/src/main/cpp; returns null when the model could not answer. */
    private static native String nativeGenerate(long handle, String prompt, int maxTokens,
            int timeoutMillis);

    /** The same, handing every piece to the sink as it is produced. */
    private static native String nativeGenerateStream(long handle, String prompt, int maxTokens,
            int timeoutMillis, LocalModelRuntime.TokenSink sink);

    private final Native library;
    private final int threads;

    public LlamaEngine() {
        this(new LibraryNative(), DEFAULT_THREADS);
    }

    public LlamaEngine(int threads) {
        this(new LibraryNative(), threads);
    }

    /** Test seam: exercises the mapping without the native library. */
    LlamaEngine(Native library, int threads) {
        if (library == null) throw new IllegalArgumentException("native library is null");
        if (threads < MIN_THREADS || threads > MAX_THREADS) {
            throw new IllegalArgumentException("threads must be between " + MIN_THREADS
                    + " and " + MAX_THREADS + ", was " + threads);
        }
        this.library = library;
        this.threads = threads;
    }

    public boolean isAvailable() {
        return library.available();
    }

    @Override public LocalModelRuntime.Handle open(CatalogEntry entry, File artifact) throws IOException {
        if (entry == null) throw new IllegalArgumentException("catalog entry is null");
        if (artifact == null) throw new IllegalArgumentException("artifact is null");
        if (!library.available()) {
            throw new IOException("the on-device engine library is not in this build");
        }
        long handle = library.open(artifact.getAbsolutePath(), entry.defaultCtx, threads);
        if (handle == 0L) {
            throw new IOException("the engine could not load " + entry.fileName);
        }
        return new LlamaHandle(entry.id, handle, library);
    }

    /** Answers without streaming: the whole text arrives at once. */
    public String generate(LocalModelRuntime.Handle handle, String prompt,
            int maxNewTokens, int timeoutMillis) throws IOException {
        return generate(handle, prompt, maxNewTokens, timeoutMillis, null);
    }

    @Override public String generate(LocalModelRuntime.Handle handle, String prompt,
            int maxNewTokens, int timeoutMillis, LocalModelRuntime.TokenSink sink)
            throws IOException {
        if (!(handle instanceof LlamaHandle)) {
            throw new IOException("this engine did not open that model");
        }
        if (!library.available()) {
            throw new IOException("the on-device engine library is not in this build");
        }
        long nativeHandle = ((LlamaHandle) handle).nativeHandle();
        if (nativeHandle == 0L) {
            throw new IOException("the model is no longer loaded");
        }
        return library.generate(nativeHandle, prompt, maxNewTokens, timeoutMillis, sink);
    }

    /** A loaded model. Closing it releases the native handle exactly once. */
    static final class LlamaHandle implements LocalModelRuntime.Handle {
        private final String id;
        private final Native library;
        private long handle;

        LlamaHandle(String id, long handle, Native library) {
            this.id = id;
            this.handle = handle;
            this.library = library;
        }

        @Override public String id() {
            return id;
        }

        /** The native handle, or 0 once it has been released. */
        synchronized long nativeHandle() {
            return handle;
        }

        @Override public synchronized void close() throws IOException {
            long open = handle;
            if (open == 0L) return;
            handle = 0L;
            library.close(open);
        }
    }
}
