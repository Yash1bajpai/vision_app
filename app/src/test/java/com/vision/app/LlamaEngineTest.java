package com.vision.app;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The engine's Java side: what it passes to the native library, how it maps native
 * outcomes to exceptions, and that a build without the library refuses instead of
 * crashing. No native code runs here; the library surface is faked.
 */
@RunWith(RobolectricTestRunner.class)
public class LlamaEngineTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static CatalogEntry entry() {
        return new CatalogEntry("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                "model.gguf", 1_117_320_736L,
                "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
                "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/model.gguf",
                "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "91cad51170dc346986eccefdc2dd33a9da36ead9",
                "Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", "chatml", 1024);
    }

    static final class FakeNative implements LlamaEngine.Native {
        boolean available = true;
        long handle = 77L;
        IOException failure;
        int opens;
        int closes;
        String path;
        int context;
        int threads;

        @Override public boolean available() { return available; }

        @Override public long open(String path, int contextTokens, int threads) throws IOException {
            opens++;
            this.path = path;
            this.context = contextTokens;
            this.threads = threads;
            if (failure != null) throw failure;
            return handle;
        }

        @Override public void close(long handle) { closes++; }

        String answer = "an answer";
        boolean answerNull;
        int generates;
        String seenPrompt;
        int seenMaxTokens;
        int seenTimeoutMillis;

        String[] pieces = {"an ", "answer"};

        @Override public String generate(long handle, String prompt, int maxTokens,
                int timeoutMillis, LocalModelRuntime.TokenSink sink) {
            generates++;
            seenPrompt = prompt;
            seenMaxTokens = maxTokens;
            seenTimeoutMillis = timeoutMillis;
            if (answerNull) return null;
            if (sink != null) {
                for (String piece : pieces) sink.onToken(piece);
            }
            return answer;
        }
    }

    File artifact() throws IOException {
        File file = new File(folder.getRoot(), "model.gguf");
        java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3});
        return file;
    }

    @Test public void anAvailableLibraryLoadsTheModelWithTheEntrySettings() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        File artifact = artifact();

        LocalModelRuntime.Handle handle = engine.open(entry(), artifact);

        assertNotNull(handle);
        assertEquals("qwen2.5-1.5b-instruct-q4_k_m", handle.id());
        assertEquals(1, library.opens);
        assertEquals(artifact.getAbsolutePath(), library.path);
        assertEquals("the catalog's default context is what the engine gets", 1024, library.context);
        assertEquals(4, library.threads);
    }

    @Test public void aBuildWithoutTheLibraryRefusesAndNeverCrashes() throws Exception {
        FakeNative library = new FakeNative();
        library.available = false;
        LlamaEngine engine = new LlamaEngine(library, 4);
        assertFalse(engine.isAvailable());
        try {
            engine.open(entry(), artifact());
            fail("a missing library must refuse");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not in this build"));
        }
        assertEquals(0, library.opens);
    }

    @Test public void theRealEngineOnAPlainJvmReportsItselfUnavailable() {
        LlamaEngine engine = new LlamaEngine();
        assertFalse("there is no vision_llama library on a JVM test classpath", engine.isAvailable());
        try {
            engine.open(entry(), new File(folder.getRoot(), "model.gguf"));
            fail("opening without the library must refuse");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not in this build"));
        }
    }

    @Test public void aZeroHandleIsAFailureNotALoadedModel() throws Exception {
        FakeNative library = new FakeNative();
        library.handle = 0L;
        LlamaEngine engine = new LlamaEngine(library, 4);
        try {
            engine.open(entry(), artifact());
            fail("a zero handle means the engine could not load the model");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("could not load"));
        }
    }

    @Test public void aNativeFailureIsReportedWithItsReason() throws Exception {
        FakeNative library = new FakeNative();
        library.failure = new IOException("not enough memory for 1117320736 bytes");
        LlamaEngine engine = new LlamaEngine(library, 4);
        try {
            engine.open(entry(), artifact());
            fail("a native failure must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not enough memory"));
        }
    }

    @Test public void closingAHandleReleasesItExactlyOnce() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());
        handle.close();
        handle.close();
        assertEquals(1, library.closes);
    }

    @Test public void generatePassesTheQuestionAndItsLimitsToTheLibrary() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());

        String answer = engine.generate(handle, "what is six times seven?", 64, 8000);

        assertEquals("an answer", answer);
        assertEquals(1, library.generates);
        assertEquals("what is six times seven?", library.seenPrompt);
        assertEquals(64, library.seenMaxTokens);
        assertEquals(8000, library.seenTimeoutMillis);
        assertEquals(77L, library.handle);
    }

    @Test public void generateHandsEveryPieceToTheSinkAndStillReturnsTheWholeAnswer() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());
        final StringBuilder streamed = new StringBuilder();

        String answer = engine.generate(handle, "hello", 64, 8000, streamed::append);

        assertEquals("an answer", answer);
        assertEquals("an answer", streamed.toString());
        assertEquals(1, library.generates);
    }

    @Test public void generateWithoutASinkTakesThePlainPath() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());

        assertEquals("an answer", engine.generate(handle, "hello", 64, 8000));
        assertEquals(1, library.generates);
    }

    @Test public void generateRefusesAHandleThisEngineDidNotOpen() throws Exception {
        LlamaEngine engine = new LlamaEngine(new FakeNative(), 4);
        LocalModelRuntime.Handle foreign = new LocalModelRuntime.Handle() {
            @Override public String id() { return "someone-else"; }
            @Override public void close() { }
        };
        try {
            engine.generate(foreign, "hello", 64, 8000);
            fail("a foreign handle must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("did not open"));
        }
    }

    @Test public void generateRefusesWhenTheLibraryIsMissing() throws Exception {
        FakeNative library = new FakeNative();
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());
        library.available = false;

        try {
            engine.generate(handle, "hello", 64, 8000);
            fail("a missing library must refuse");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not in this build"));
        }
        assertEquals(0, library.generates);
    }

    @Test public void aNativeNullAnswerReachesTheRuntimeAsAFailure() throws Exception {
        FakeNative library = new FakeNative();
        library.answerNull = true;
        LlamaEngine engine = new LlamaEngine(library, 4);
        LocalModelRuntime.Handle handle = engine.open(entry(), artifact());

        assertNull(engine.generate(handle, "hello", 64, 8000));
        assertEquals(1, library.generates);
    }

    @Test public void threadCountIsBounded() {
        assertEquals(1, LlamaEngine.MIN_THREADS);
        assertEquals(8, LlamaEngine.MAX_THREADS);
        assertEquals(4, LlamaEngine.DEFAULT_THREADS);
        for (int bad : new int[] {0, -1, 9, 100}) {
            try {
                new LlamaEngine(new FakeNative(), bad);
                fail("thread count should have been refused: " + bad);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        new LlamaEngine(new FakeNative(), LlamaEngine.MIN_THREADS);
        new LlamaEngine(new FakeNative(), LlamaEngine.MAX_THREADS);
    }

    @Test public void nullArgumentsAreRefused() throws Exception {
        LlamaEngine engine = new LlamaEngine(new FakeNative(), 4);
        try {
            engine.open(null, artifact());
            fail("a null entry must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            engine.open(entry(), null);
            fail("a null artifact must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LlamaEngine(null, 4);
            fail("a null library must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test public void theRuntimeMapsAMissingLibraryToATypedRefusal() throws Exception {
        FakeNative library = new FakeNative();
        library.available = false;
        LlamaEngine engine = new LlamaEngine(library, 4);
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = new ModelMetadataStore(storage, true);
        byte[] bytes = ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
        String sha = ArtifactVerifierTest.sha(bytes);
        java.nio.file.Files.write(new File(folder.getRoot(), "model.gguf").toPath(), bytes);
        store.install(new InstalledModel("qwen2.5-1.5b-instruct-q4_k_m", "Qwen", "model.gguf",
                bytes.length, sha, InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1L));
        CatalogEntry pinned = new CatalogEntry("qwen2.5-1.5b-instruct-q4_k_m", "Qwen", "model.gguf",
                bytes.length, sha, "https://huggingface.co/Qwen/x/resolve/main/model.gguf",
                "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "91cad51170dc346986eccefdc2dd33a9da36ead9",
                "Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", "chatml", 1024);
        LocalModelRuntime runtime = new LocalModelRuntime(store, folder.getRoot(), engine,
                java.util.Arrays.asList(pinned), true);

        LocalModelRuntime.LoadResult result = runtime.load("qwen2.5-1.5b-instruct-q4_k_m");

        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
        assertTrue(result.message, result.message.contains("not in this build"));
        assertFalse(runtime.isLoaded());
    }
}
