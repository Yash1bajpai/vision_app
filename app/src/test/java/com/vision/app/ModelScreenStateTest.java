package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
 * The screen's state: rows, status lines and the download and delete paths. No
 * Android views here; the activity only renders what this returns.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelScreenStateTest {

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

    static final class FakeTransport implements ModelDownload.Transport {
        byte[] bytes;
        IOException failure;

        @Override public InputStream open(String url) throws IOException {
            if (failure != null) throw failure;
            return new ByteArrayInputStream(bytes == null ? new byte[0] : bytes);
        }
    }

    ModelScreenState state(byte[] bytes, ModelMetadataStoreTest.FakeStorage storage, boolean enabled,
            FakeTransport transport) throws Exception {
        List<CatalogEntry> catalog = Arrays.asList(
                entry("model-a", "model-a.gguf", bytes, sha(bytes)),
                entry("model-b", "model-b.gguf", bytes, sha(bytes)));
        LocalModelManager manager = new LocalModelManager(
                new ModelMetadataStore(storage, enabled), folder.getRoot(), transport, catalog);
        return new ModelScreenState(manager);
    }

    @Test public void rowsListTheCatalogAndWhatIsInstalled() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        ModelScreenState state = state(bytes, storage, true, transport);

        List<ModelScreenState.Row> rows = state.rows();
        assertEquals(2, rows.size());
        assertEquals("model-a", rows.get(0).id);
        assertEquals("Model model-a", rows.get(0).title);
        assertFalse(rows.get(0).installed);
        assertEquals("1 MB", rows.get(0).sizeLabel);

        assertTrue(state.download("model-a", 1L));
        assertTrue(state.rows().get(0).installed);
        assertFalse(state.rows().get(1).installed);
        assertFalse(state.isBusy());
    }

    @Test public void anEmptyStoreSaysSo() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), true,
                new FakeTransport());
        state.refresh();
        assertEquals("No models installed yet.", state.status());
        assertEquals(ModelScreenState.StatusKind.INFO, state.statusKind());
    }

    @Test public void aDamagedStoreIsReportedNotShownAsEmpty() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        storage.document = "{\"version\":\"1\",\"models\":[{\"id\":\"x\"";
        ModelScreenState state = state(bytes, storage, true, new FakeTransport());
        state.refresh();
        assertTrue(state.status(), state.status().contains("could not be read"));
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
    }

    @Test public void anUnreadableStoreIsReported() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        storage.readFails = true;
        ModelScreenState state = state(bytes, storage, true, new FakeTransport());
        state.refresh();
        assertTrue(state.status(), state.status().contains("not readable"));
    }

    @Test public void theScreenSaysItIsOffWhenTheFlagIsOff() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), false,
                new FakeTransport());
        assertFalse(state.isAvailable());
        state.refresh();
        assertEquals("Model screen is off.", state.status());
        assertFalse(state.download("model-a", 1L));
        assertEquals("Model screen is off.", state.status());
        assertFalse(state.delete("model-a"));
    }

    @Test public void aSuccessfulDownloadAndDeleteAreReportedByTitle() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        ModelScreenState state = state(bytes, storage, true, transport);

        assertTrue(state.download("model-a", 1L));
        assertEquals("Installed Model model-a.", state.status());
        assertEquals(ModelScreenState.StatusKind.GOOD, state.statusKind());
        assertTrue(state.delete("model-a"));
        assertEquals("Deleted Model model-a.", state.status());
        assertEquals(ModelScreenState.StatusKind.GOOD, state.statusKind());
        assertFalse(state.rows().get(0).installed);
    }

    @Test public void aFailedDownloadKeepsTheReasonInPlainWords() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.failure = new IOException("connection reset");
        ModelScreenState state = state(bytes, storage, true, transport);

        assertFalse(state.download("model-a", 1L));
        assertTrue(state.status(), state.status().startsWith("Could not install Model model-a:"));
        assertTrue(state.status(), state.status().contains("connection reset"));
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
        assertFalse(state.rows().get(0).installed);
        assertFalse(state.isBusy());
    }

    @Test public void aVerificationFailureIsReportedAndNothingIsInstalled() throws Exception {
        byte[] bytes = artifact();
        byte[] other = artifact();
        other[other.length - 1] = 9;
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = other;
        ModelScreenState state = state(bytes, storage, true, transport);

        assertFalse(state.download("model-a", 1L));
        assertTrue(state.status(), state.status().startsWith("Could not install"));
        assertFalse(state.rows().get(0).installed);
        assertEquals(0, storage.writes);
    }

    @Test public void deletingSomethingNotInstalledIsRefusedInPlainWords() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), true,
                new FakeTransport());
        assertFalse(state.delete("model-a"));
        assertEquals("That model is not installed.", state.status());
    }

    @Test public void anUnknownModelIsRefused() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), true,
                new FakeTransport());
        assertFalse(state.download("model-z", 1L));
        assertEquals("That model is not in the catalog.", state.status());
    }

    /** A store with model-a installed and its file on disk, plus a runtime over a fake engine. */
    ModelScreenState loadedState(ModelMetadataStoreTest.FakeStorage storage,
            LocalModelRuntimeTest.FakeEngine engine) throws Exception {
        return loadedState(storage, engine, LocalModelRuntime.TIMEOUT_MILLIS);
    }

    ModelScreenState loadedState(ModelMetadataStoreTest.FakeStorage storage,
            LocalModelRuntimeTest.FakeEngine engine, int timeoutMillis) throws Exception {
        byte[] bytes = artifact();
        String sha = sha(bytes);
        List<CatalogEntry> catalog = Arrays.asList(
                entry("model-a", "model-a.gguf", bytes, sha),
                entry("model-b", "model-b.gguf", bytes, sha));
        ModelMetadataStore store = new ModelMetadataStore(storage, true);
        store.install(new InstalledModel("model-a", "Model model-a", "model-a.gguf", bytes.length,
                sha, InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1L));
        try (FileOutputStream out = new FileOutputStream(new File(folder.getRoot(), "model-a.gguf"))) {
            out.write(bytes);
        }
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(),
                new FakeTransport(), catalog);
        LocalModelRuntime runtime = new LocalModelRuntime(store, folder.getRoot(), engine, catalog,
                true, timeoutMillis);
        return new ModelScreenState(manager, runtime);
    }

    @Test public void anInstalledModelLoadsThroughTheRuntimeAndSaysSoByTitle() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);

        assertTrue(state.canLoad());
        assertNull(state.loadedId());
        assertTrue(state.load("model-a"));
        assertEquals("Loaded Model model-a.", state.status());
        assertEquals(ModelScreenState.StatusKind.GOOD, state.statusKind());
        assertEquals("model-a", state.loadedId());
        assertTrue(state.rows().get(0).loaded);
        assertFalse(state.rows().get(1).loaded);
        assertEquals(1, engine.opens);
        assertEquals("model-a.gguf", engine.seenArtifact.getName());
        assertFalse(state.isBusy());
    }

    @Test public void aLoadTheEngineRefusesKeepsItsOwnWords() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.failure = new IOException("not enough memory");
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);

        assertFalse(state.load("model-a"));
        assertEquals("Could not load Model model-a: the engine could not open the model: "
                + "not enough memory.", state.status());
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
        assertNull(state.loadedId());
        assertFalse(state.rows().get(0).loaded);
    }

    @Test public void aFileThatNoLongerMatchesItsRecordIsRefusedBeforeTheEngine() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        byte[] truncated = artifact();
        try (FileOutputStream out = new FileOutputStream(new File(folder.getRoot(), "model-a.gguf"))) {
            out.write(truncated, 0, truncated.length - 16);
        }

        assertFalse(state.load("model-a"));
        assertTrue(state.status(), state.status().startsWith("Could not load Model model-a:"));
        assertTrue(state.status(), state.status().contains("no longer matches its record"));
        assertEquals(0, engine.opens);
    }

    @Test public void loadingSomethingThatIsNotInstalledIsRefusedInPlainWords() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);

        assertFalse(state.load("model-b"));
        assertEquals("Install Model model-b before loading it.", state.status());
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
        assertEquals(0, engine.opens);
    }

    @Test public void withNoRuntimeTheScreenOffersNoLoadAndSaysWhy() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), true,
                new FakeTransport());

        assertFalse(state.canLoad());
        assertFalse(state.load("model-a"));
        assertEquals("Loading a model is off.", state.status());
        assertFalse(state.unload());
    }

    @Test public void theLoadedModelCannotBeDeletedUntilItIsUnloaded() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));

        assertFalse(state.delete("model-a"));
        assertEquals("Unload Model model-a before deleting it.", state.status());
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
        assertTrue(state.rows().get(0).installed);

        assertTrue(state.unload());
        assertEquals("Unloaded Model model-a.", state.status());
        assertNull(state.loadedId());
        assertFalse(state.rows().get(0).loaded);
        assertFalse(state.unload());

        assertTrue(state.delete("model-a"));
        assertEquals("Deleted Model model-a.", state.status());
    }

    @Test public void anAnswerIsShownAndTheStatusSaysHowLongItTook() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "six times seven is forty-two.";
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));
        assertEquals("", state.reply());

        assertTrue(state.generate("what is six times seven?"));
        assertEquals("six times seven is forty-two.", state.reply());
        assertTrue(state.status(), state.status().startsWith("Answered in "));
        assertEquals(ModelScreenState.StatusKind.GOOD, state.statusKind());
        assertFalse(state.isBusy());
        assertTrue(engine.seenPrompt, engine.seenPrompt.startsWith("<|im_start|>user\n"));
        assertTrue(engine.seenPrompt, engine.seenPrompt.contains("what is six times seven?"));
    }

    @Test public void theAnswerArrivesPieceByPieceAndEndsAsTheSameText() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "six times seven is forty-two.";
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));
        final StringBuilder streamed = new StringBuilder();
        final int[] calls = {0};

        assertTrue(state.generate("what is six times seven?", piece -> {
            calls[0]++;
            streamed.append(piece);
        }));

        assertEquals("six times seven is forty-two.", state.reply());
        assertEquals(state.reply(), streamed.toString());
        assertTrue("the card must be able to fill in", calls[0] > 1);
    }

    @Test public void theScreenKnowsWhichModelAnswered() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertEquals("", state.loadedTitle());
        assertTrue(state.load("model-a"));
        assertEquals("Model model-a", state.loadedTitle());
        assertTrue(state.unload());
        assertEquals("", state.loadedTitle());
    }

    @Test public void anAnswerThatProducesNothingSaysSoInsteadOfShowingAnEmptyReply() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "   ";
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));

        assertFalse(state.generate("hello"));
        assertEquals("", state.reply());
        assertEquals("The model produced nothing usable. Try a shorter question.", state.status());
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
    }

    @Test public void anAnswerThatRunsOutOfTimeSaysSo() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "half an ans";
        engine.answerDelayMillis = 40L;
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine, 10);
        assertTrue(state.load("model-a"));

        assertTrue(state.generate("hello"));
        assertEquals("half an ans", state.reply());
        assertEquals("The model stopped at the time limit, so this answer is cut short.",
                state.status());
        assertEquals(ModelScreenState.StatusKind.INFO, state.statusKind());
    }

    @Test public void anEmptyAnswerThatRanOutOfTimeIsReportedAsATimeOut() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "";
        engine.answerDelayMillis = 40L;
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine, 10);
        assertTrue(state.load("model-a"));

        assertFalse(state.generate("hello"));
        assertEquals("", state.reply());
        assertEquals("The model did not finish in time. Try a shorter question.", state.status());
    }

    @Test public void askingWithNothingLoadedOrAnEmptyQuestionIsRefused() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);

        assertFalse(state.generate("hello"));
        assertEquals("Load a model before asking it anything.", state.status());

        assertTrue(state.load("model-a"));
        assertFalse(state.generate("   "));
        assertEquals("Type a question first.", state.status());
        assertEquals(0, engine.generates);
    }

    @Test public void aQuestionLongerThanTheScreenAllowsIsRefused() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));
        StringBuilder long_ = new StringBuilder();
        for (int i = 0; i < ModelScreenState.MAX_QUESTION_CHARS + 1; i++) long_.append('x');

        assertFalse(state.generate(long_.toString()));
        assertEquals("Keep the question under 400 characters.", state.status());
        assertEquals(0, engine.generates);
    }

    @Test public void anEngineThatCannotAnswerKeepsItsWordsOnTheScreen() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answerFailure = new IOException("not enough memory");
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));

        assertFalse(state.generate("hello"));
        assertEquals("Could not answer: the model could not answer: not enough memory.",
                state.status());
        assertEquals("", state.reply());
        assertEquals(ModelScreenState.StatusKind.BAD, state.statusKind());
    }

    @Test public void loadingAnotherModelClearsTheLastAnswer() throws Exception {
        LocalModelRuntimeTest.FakeEngine engine = new LocalModelRuntimeTest.FakeEngine();
        engine.answer = "an answer";
        ModelScreenState state = loadedState(new ModelMetadataStoreTest.FakeStorage(), engine);
        assertTrue(state.load("model-a"));
        assertTrue(state.generate("hello"));
        assertEquals("an answer", state.reply());

        assertTrue(state.unload());
        assertEquals("", state.reply());
        assertTrue(state.load("model-a"));
        assertEquals("", state.reply());
    }

    @Test public void sizesReadInDecimalUnits() {
        assertEquals("1 MB", ModelScreenState.sizeLabel(1_048_576L));
        assertEquals("808 MB", ModelScreenState.sizeLabel(807_694_464L));
        assertEquals("1.1 GB", ModelScreenState.sizeLabel(1_117_320_736L));
        assertEquals("0 MB", ModelScreenState.sizeLabel(0L));
        assertEquals("4.0 GB", ModelScreenState.sizeLabel(4_000_000_000L));
    }

    @Test public void theModelsDirectoryIsInsidePrivateStorage() throws Exception {
        File files = folder.newFolder("files");
        assertEquals(new File(files, "models"), ModelScreenState.modelsDirectory(files));
    }

    @Test public void aNullManagerIsRefused() {
        try {
            new ModelScreenState(null);
            fail("a null manager must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test public void rowsStayStableWhenNothingIsInstalled() throws Exception {
        byte[] bytes = artifact();
        ModelScreenState state = state(bytes, new ModelMetadataStoreTest.FakeStorage(), true,
                new FakeTransport());
        List<String> ids = new ArrayList<>();
        for (ModelScreenState.Row row : state.rows()) ids.add(row.id);
        assertEquals(Arrays.asList("model-a", "model-b"), ids);
    }
}
