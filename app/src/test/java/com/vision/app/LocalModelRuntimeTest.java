package com.vision.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The runtime contract: what may be loaded, in what order, and what a refusal leaves
 * behind. The engine is faked, so nothing native runs; Robolectric because the store
 * parses its document with the Android org.json.
 */
@RunWith(RobolectricTestRunner.class)
public class LocalModelRuntimeTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static byte[] artifact() {
        return ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
    }

    static String sha(byte[] bytes) throws Exception {
        return ArtifactVerifierTest.sha(bytes);
    }

    static CatalogEntry entry(String id, String fileName, byte[] bytes, String sha) {
        return new CatalogEntry(id, "Model " + id, fileName, bytes.length, sha,
                "https://huggingface.co/Qwen/" + id + "/resolve/main/" + fileName,
                "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "91cad51170dc346986eccefdc2dd33a9da36ead9",
                "Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", "chatml", 1024);
    }

    static class FakeHandle implements LocalModelRuntime.Handle {
        final String id;
        boolean closed;

        FakeHandle(String id) { this.id = id; }

        @Override public String id() { return id; }

        @Override public void close() throws IOException { closed = true; }
    }

    static final class FakeEngine implements LocalModelRuntime.Engine {
        int opens;
        CatalogEntry seenEntry;
        File seenArtifact;
        IOException failure;
        RuntimeException crash;
        boolean returnNull;
        FakeHandle handle;
        boolean closeThrows;

        String answer = "a short answer";
        IOException answerFailure;
        RuntimeException answerCrash;
        boolean answerNull;
        long answerDelayMillis;
        int generates;
        String seenPrompt;
        int seenMaxTokens;
        int seenTimeoutMillis;

        @Override public LocalModelRuntime.Handle open(CatalogEntry entry, File artifact) throws IOException {
            opens++;
            seenEntry = entry;
            seenArtifact = artifact;
            if (failure != null) throw failure;
            if (crash != null) throw crash;
            if (returnNull) return null;
            return handle == null ? new FakeHandle(entry.id) : handle;
        }

        @Override public String generate(LocalModelRuntime.Handle handle, String prompt,
                int maxNewTokens, int timeoutMillis, LocalModelRuntime.TokenSink sink)
                throws IOException {
            generates++;
            seenPrompt = prompt;
            seenMaxTokens = maxNewTokens;
            seenTimeoutMillis = timeoutMillis;
            if (answerDelayMillis > 0) {
                try {
                    Thread.sleep(answerDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (answerFailure != null) throw answerFailure;
            if (answerCrash != null) throw answerCrash;
            if (answerNull) return null;
            if (sink != null && answer != null) {
                for (int i = 0; i < answer.length(); i += 5) {
                    sink.onToken(answer.substring(i, Math.min(answer.length(), i + 5)));
                }
            }
            return answer;
        }
    }

    /** A store with one installed model and the file on disk. */
    static final class Fixture {
        final byte[] bytes;
        final ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        final ModelMetadataStore store;
        final List<CatalogEntry> catalog;
        final FakeEngine engine = new FakeEngine();

        Fixture(File modelsDir) throws Exception {
            bytes = artifact();
            store = new ModelMetadataStore(storage, true);
            catalog = Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes)),
                    entry("model-b", "model-b.gguf", bytes, sha(bytes)));
            store.install(new InstalledModel("model-a", "Model model-a", "model-a.gguf", bytes.length,
                    sha(bytes), InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1L));
            try (FileOutputStream out = new FileOutputStream(new File(modelsDir, "model-a.gguf"))) {
                out.write(bytes);
            }
        }

        LocalModelRuntime runtime(File modelsDir, boolean enabled) {
            return new LocalModelRuntime(store, modelsDir, engine, catalog, enabled);
        }
    }

    @Test public void theShippedFlagIsOffAndNothingIsTouched() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, LocalModelFeature.RUNTIME_ENABLED);
        assertFalse(LocalModelFeature.RUNTIME_ENABLED);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.NOT_ENABLED, result.refusal);
        assertFalse(runtime.isLoaded());
        assertNull(runtime.loadedId());
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void aLoadedModelAnswersOneQuestionInsideItsLimits() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.answer = "  forty-two  ";
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.GenerationResult result = runtime.generate("  what is six times seven?  ");

        assertTrue(result.message, result.ok());
        assertEquals("forty-two", result.text);
        assertFalse(result.timedOut);
        assertEquals(1, fixture.engine.generates);
        assertEquals("what is six times seven?", fixture.engine.seenPrompt);
        assertEquals(LocalModelRuntime.MAX_NEW_TOKENS, fixture.engine.seenMaxTokens);
        assertEquals(LocalModelRuntime.TIMEOUT_MILLIS, fixture.engine.seenTimeoutMillis);
    }

    @Test public void thePiecesOfAnAnswerArriveAsTheyAreProduced() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.answer = "forty-two, said the model";
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());
        final StringBuilder streamed = new StringBuilder();
        final int[] calls = {0};

        LocalModelRuntime.GenerationResult result = runtime.generate("six times seven?",
                piece -> {
                    calls[0]++;
                    streamed.append(piece);
                });

        assertTrue(result.message, result.ok());
        assertEquals(result.text, streamed.toString());
        assertTrue("the answer must arrive in more than one piece", calls[0] > 1);
    }

    @Test public void aQuestionWithNothingLoadedIsRefused() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);

        LocalModelRuntime.GenerationResult result = runtime.generate("hello");

        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.NOT_LOADED, result.refusal);
        assertEquals(0, fixture.engine.generates);
    }

    @Test public void anEmptyOrOversizedQuestionIsRefusedBeforeTheEngine() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.GenerationResult empty = runtime.generate("   ");
        assertFalse(empty.ok());
        assertEquals(LocalModelRuntime.Refusal.PROMPT_INVALID, empty.refusal);

        StringBuilder long_ = new StringBuilder();
        for (int i = 0; i < LocalModelRuntime.MAX_PROMPT_CHARS + 1; i++) long_.append('x');
        LocalModelRuntime.GenerationResult oversized = runtime.generate(long_.toString());
        assertFalse(oversized.ok());
        assertEquals(LocalModelRuntime.Refusal.PROMPT_INVALID, oversized.refusal);
        assertEquals(0, fixture.engine.generates);
    }

    @Test public void anEngineThatCannotAnswerKeepsItsOwnWords() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.answerFailure = new IOException("out of memory");
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.GenerationResult result = runtime.generate("hello");

        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
        assertTrue(result.message, result.message.contains("out of memory"));
        assertTrue(runtime.isLoaded());
    }

    @Test public void anEngineThatAnswersWithNothingIsAFailureNotAnEmptyAnswer() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.answerNull = true;
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.GenerationResult result = runtime.generate("hello");

        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
    }

    @Test public void anAnswerThatRunsPastTheBudgetIsReportedAsCutShort() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.answer = "half an ans";
        fixture.engine.answerDelayMillis = 40L;
        LocalModelRuntime runtime = new LocalModelRuntime(fixture.store, modelsDir,
                fixture.engine, fixture.catalog, true, 10);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.GenerationResult result = runtime.generate("hello");

        assertTrue(result.ok());
        assertTrue(result.timedOut);
        assertEquals("half an ans", result.text);
        assertEquals(10, fixture.engine.seenTimeoutMillis);
    }

    @Test public void generationIsOffWithTheRuntimeOff() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, LocalModelFeature.RUNTIME_ENABLED);

        LocalModelRuntime.GenerationResult result = runtime.generate("hello");

        assertFalse(result.ok());
        assertEquals(LocalModelRuntime.Refusal.NOT_ENABLED, result.refusal);
        assertEquals(0, fixture.engine.generates);
    }

    @Test public void theModelScreenFactoryCarriesTheLoadSwitchAndTheDefaultDoesNot() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);

        LocalModelRuntime plain = new LocalModelRuntime(fixture.store, modelsDir, fixture.engine,
                fixture.catalog);
        assertFalse(plain.isEnabled());
        assertFalse(plain.load("model-a").ok());

        LocalModelRuntime screen = LocalModelRuntime.forModelScreenLoad(fixture.store, modelsDir,
                fixture.engine, fixture.catalog);
        assertEquals(LocalModelFeature.LOAD_ACTION_ENABLED, screen.isEnabled());
        assertTrue(LocalModelFeature.LOAD_ACTION_ENABLED);
        LocalModelRuntime.LoadResult result = screen.load("model-a");
        assertTrue(result.message, result.ok());
        assertEquals("model-a", screen.loadedId());
    }

    @Test public void anInstalledVerifiedModelLoads() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);

        LocalModelRuntime.LoadResult result = runtime.load("model-a");

        assertTrue(result.message, result.ok());
        assertNull(result.refusal);
        assertEquals("model-a", result.handle.id());
        assertTrue(runtime.isLoaded());
        assertEquals("model-a", runtime.loadedId());
        assertEquals(1, fixture.engine.opens);
        assertEquals("model-a", fixture.engine.seenEntry.id);
        assertEquals(new File(modelsDir, "model-a.gguf"), fixture.engine.seenArtifact);
    }

    @Test public void anUnknownIdIsRefusedBeforeStorageOrEngine() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        int reads = fixture.storage.reads;

        LocalModelRuntime.LoadResult result = runtime.load("model-z");

        assertEquals(LocalModelRuntime.Refusal.NOT_IN_CATALOG, result.refusal);
        assertEquals(reads, fixture.storage.reads);
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void aModelThatIsNotInstalledIsRefused() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-b");
        assertEquals(LocalModelRuntime.Refusal.NOT_INSTALLED, result.refusal);
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void anUnreadableStoreIsRefusedRatherThanTreatedAsEmpty() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.storage.document = "{\"version\":\"1\",\"models\":[{\"id\":\"x\"";
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertEquals(LocalModelRuntime.Refusal.STORE_UNREADABLE, result.refusal);
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void aMissingFileIsRefused() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        assertTrue(new File(modelsDir, "model-a.gguf").delete());
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertEquals(LocalModelRuntime.Refusal.ARTIFACT_MISSING, result.refusal);
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void aFileThatNoLongerMatchesItsRecordIsRefused() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        byte[] tampered = fixture.bytes.clone();
        tampered[tampered.length - 1] = 42;
        Files.write(new File(modelsDir, "model-a.gguf").toPath(), tampered);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);

        LocalModelRuntime.LoadResult result = runtime.load("model-a");

        assertEquals(LocalModelRuntime.Refusal.ARTIFACT_INVALID, result.refusal);
        assertTrue(result.message, result.message.contains("no longer matches"));
        assertEquals("the engine must not see a file that failed verification", 0, fixture.engine.opens);
        assertFalse(runtime.isLoaded());
    }

    @Test public void anEngineFailureLeavesNothingLoadedAndCanBeRetried() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.failure = new IOException("out of memory");
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);

        LocalModelRuntime.LoadResult result = runtime.load("model-a");

        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
        assertTrue(result.message, result.message.contains("out of memory"));
        assertFalse(runtime.isLoaded());
        assertNull(runtime.loadedId());

        fixture.engine.failure = null;
        assertTrue("a clean retry must work", runtime.load("model-a").ok());
        assertTrue(runtime.isLoaded());
        assertEquals(2, fixture.engine.opens);
    }

    @Test public void anEngineThatCrashesIsRefusedNotThrown() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.crash = new IllegalStateException("native library missing");
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
        assertFalse(runtime.isLoaded());
    }

    @Test public void anEngineThatReturnsNothingIsRefused() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.returnNull = true;
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertEquals(LocalModelRuntime.Refusal.ENGINE_FAILED, result.refusal);
        assertFalse(runtime.isLoaded());
    }

    @Test public void noEngineIsItsOwnRefusal() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = new LocalModelRuntime(fixture.store, modelsDir, null,
                fixture.catalog, true);
        LocalModelRuntime.LoadResult result = runtime.load("model-a");
        assertEquals(LocalModelRuntime.Refusal.NO_ENGINE, result.refusal);
    }

    @Test public void aSecondLoadIsRefusedUntilTheFirstIsUnloaded() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        FakeHandle handle = new FakeHandle("model-a");
        fixture.engine.handle = handle;
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());

        LocalModelRuntime.LoadResult second = runtime.load("model-b");

        assertEquals(LocalModelRuntime.Refusal.ALREADY_LOADED, second.refusal);
        assertEquals(1, fixture.engine.opens);

        runtime.unload();
        assertFalse(runtime.isLoaded());
        assertTrue("unload closes the handle", handle.closed);
        assertTrue("the same model can be loaded again after unload", runtime.load("model-a").ok());
        assertEquals(2, fixture.engine.opens);
    }

    @Test public void closingTheRuntimeUnloadsAndIsSafeToRepeat() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        FakeHandle handle = new FakeHandle("model-a");
        fixture.engine.handle = handle;
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());
        runtime.close();
        assertFalse(runtime.isLoaded());
        assertTrue(handle.closed);
        runtime.close();
        runtime.unload();
        assertFalse(runtime.isLoaded());
    }

    @Test public void aHandleThatFailsToCloseStillLeavesTheRuntimeUnloaded() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        fixture.engine.handle = new FakeHandle("model-a") {
            @Override public void close() throws IOException {
                throw new IOException("close failed");
            }
        };
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertTrue(runtime.load("model-a").ok());
        runtime.unload();
        assertFalse(runtime.isLoaded());
        assertNull(runtime.loadedId());
    }

    @Test public void anEmptyOrNullIdIsACallerBug() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        for (String bad : new String[] {null, "", "   "}) {
            try {
                runtime.load(bad);
                fail("id should have been refused: " + bad);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        assertEquals(0, fixture.engine.opens);
    }

    @Test public void constructorArgumentsAreChecked() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        try {
            new LocalModelRuntime(null, modelsDir, fixture.engine, fixture.catalog, true);
            fail("a null store must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelRuntime(fixture.store, null, fixture.engine, fixture.catalog, true);
            fail("a null directory must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelRuntime(fixture.store, modelsDir, fixture.engine, null, true);
            fail("a null catalog must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelRuntime(fixture.store, modelsDir, fixture.engine,
                    Arrays.asList(fixture.catalog.get(0), null), true);
            fail("a null entry must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelRuntime(fixture.store, modelsDir, fixture.engine,
                    Arrays.asList(fixture.catalog.get(0), fixture.catalog.get(0)), true);
            fail("a duplicate id must be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("duplicate"));
        }
    }

    @Test public void theCatalogIdsAreListed() throws Exception {
        File modelsDir = folder.newFolder("models");
        Fixture fixture = new Fixture(modelsDir);
        LocalModelRuntime runtime = fixture.runtime(modelsDir, true);
        assertEquals(Arrays.asList("model-a", "model-b"), runtime.catalogIds());
        assertTrue(runtime.catalogIds() instanceof ArrayList);
        List<String> ids = runtime.catalogIds();
        ids.clear();
        assertEquals("the returned list is a copy", 2, runtime.catalogIds().size());
    }
}
