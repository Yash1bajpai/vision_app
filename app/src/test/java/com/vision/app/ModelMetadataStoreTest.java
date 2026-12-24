package com.vision.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The store's rules: flag gating, atomic publication, refusal to overwrite what it
 * could not read, and delete ordering. Storage is a fake so every failure path can
 * be forced; org.json comes from the Android runtime, so these run under Robolectric.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelMetadataStoreTest {

    static final String SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";

    static InstalledModel model(String id, String fileName, long size) {
        return new InstalledModel(id, "Model " + id, fileName, size, SHA,
                InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1_800_000_000_000L);
    }

    static InstalledModel qwen() {
        return model("qwen2.5-1.5b-instruct-q4_k_m", "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117320736L);
    }

    static InstalledModel llama() {
        return model("llama-3.2-1b-instruct-q4_k_m", "Llama-3.2-1B-Instruct-Q4_K_M.gguf", 807694464L);
    }

    static final class FakeStorage implements ModelMetadataStore.Storage {
        String document;
        boolean readFails, writeFails, deleteFails;
        int reads, writes, deletes;
        final Set<String> files = new HashSet<>();

        @Override public String read() throws IOException {
            reads++;
            if (readFails) throw new IOException("read failed");
            return document;
        }

        @Override public void writeAtomic(String value) throws IOException {
            writes++;
            if (writeFails) throw new IOException("write failed");
            document = value;
        }

        @Override public void deleteFile(String fileName) throws IOException {
            deletes++;
            if (deleteFails) throw new IOException("delete failed");
            files.remove(fileName);
        }

        @Override public boolean fileExists(String fileName) {
            return files.contains(fileName);
        }
    }

    static ModelMetadataStore enabled(FakeStorage storage) {
        return new ModelMetadataStore(storage, true);
    }

    static ModelMetadataStore disabled(FakeStorage storage) {
        return new ModelMetadataStore(storage, false);
    }

    @Test public void theShippedFlagIsOffAndTheStoreHonoursIt() {
        FakeStorage storage = new FakeStorage();
        storage.document = InstalledModelRegistry.toDocument(Arrays.asList(qwen()));
        ModelMetadataStore store = new ModelMetadataStore(storage);
        assertFalse(store.isEnabled());
        assertFalse(LocalModelFeature.METADATA_STORE_ENABLED);
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.DISABLED, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertFalse(snapshot.isUsable());
        assertEquals(0, storage.reads);
        assertEquals(0, storage.writes);

        try {
            store.install(llama());
            fail("install must be refused while the flag is off");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        } catch (IOException unexpected) {
            fail("disabled install should not reach storage");
        }
        try {
            store.delete(qwen().id);
            fail("delete must be refused while the flag is off");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        } catch (IOException unexpected) {
            fail("disabled delete should not reach storage");
        }
        assertEquals(0, storage.writes);
        assertEquals(0, storage.deletes);
        assertFalse(store.isInstalled(qwen().id));
    }

    @Test public void absentDocumentReportsAbsentAndNothingInstalled() {
        ModelMetadataStore.Snapshot snapshot = enabled(new FakeStorage()).list();
        assertEquals(ModelMetadataStore.Status.ABSENT, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertNull(snapshot.problem);
        assertTrue(snapshot.isUsable());
    }

    @Test public void installPublishesOneRecordThatListsBack() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        assertEquals(1, storage.writes);
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.OK, snapshot.status);
        assertEquals(1, snapshot.models.size());
        assertEquals(qwen().id, snapshot.models.get(0).id);
        assertEquals(qwen().fileName, snapshot.models.get(0).fileName);
        assertEquals(qwen().sizeBytes, snapshot.models.get(0).sizeBytes);
        assertEquals(qwen().sha256, snapshot.models.get(0).sha256);
        assertTrue(store.isInstalled(qwen().id));
        assertFalse(store.isInstalled(llama().id));
    }

    @Test public void installingASecondModelKeepsBothAndReplacesBySameId() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        store.install(llama());
        assertEquals(2, store.list().models.size());

        InstalledModel bigger = model(qwen().id, qwen().fileName, 1_200_000_000L);
        store.install(bigger);
        List<InstalledModel> models = store.list().models;
        assertEquals(2, models.size());
        assertEquals(1_200_000_000L, models.get(0).sizeBytes);
        assertEquals(qwen().id, models.get(0).id);
    }

    @Test public void aRejectedDocumentIsNeverOverwritten() throws Exception {
        FakeStorage storage = new FakeStorage();
        storage.document = "{\"version\":\"1\",\"models\":[{\"id\":\"x\"";
        ModelMetadataStore store = enabled(storage);
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.REJECTED, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertNotNull(snapshot.problem);
        assertFalse(snapshot.isUsable());

        try {
            store.install(qwen());
            fail("install must not overwrite a document it could not read");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("rejected"));
        }
        assertEquals(0, storage.writes);
        assertEquals(storage.document, "{\"version\":\"1\",\"models\":[{\"id\":\"x\"");

        try {
            store.delete("anything");
            fail("delete must not overwrite a document it could not read");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("rejected"));
        }
        assertEquals(0, storage.writes);
    }

    @Test public void unreadableStorageIsReportedAndBlocksWrites() throws Exception {
        FakeStorage storage = new FakeStorage();
        storage.readFails = true;
        ModelMetadataStore store = enabled(storage);
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.UNAVAILABLE, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertNotNull(snapshot.problem);
        assertFalse(snapshot.isUsable());
        try {
            store.install(qwen());
            fail("install must not write when storage cannot be read");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("could not be read"));
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aFailedPublicationLeavesThePreviousDocumentReadable() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        String previous = storage.document;

        storage.writeFails = true;
        try {
            store.install(llama());
            fail("a failed publication should be reported");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(previous, storage.document);

        storage.writeFails = false;
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.OK, snapshot.status);
        assertEquals(1, snapshot.models.size());
        assertEquals(qwen().id, snapshot.models.get(0).id);
    }

    @Test public void deleteRemovesTheRecordThenTheArtifact() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        store.install(llama());
        storage.files.add(qwen().fileName);
        storage.files.add(llama().fileName);

        store.delete(qwen().id);
        assertEquals(1, storage.deletes);
        assertFalse(storage.files.contains(qwen().fileName));
        List<InstalledModel> models = store.list().models;
        assertEquals(1, models.size());
        assertEquals(llama().id, models.get(0).id);
    }

    @Test public void deletingAnUnknownModelWritesNothing() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        int writes = storage.writes;
        try {
            store.delete("no-such-model");
            fail("deleting an unknown model should be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("no-such-model"));
        }
        assertEquals(writes, storage.writes);
        assertEquals(0, storage.deletes);
    }

    @Test public void aFailedArtifactDeleteStillRemovesTheRecordAndSaysWhatRemains() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        storage.deleteFails = true;
        try {
            store.delete(qwen().id);
            fail("a failed artifact delete should be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("unreferenced"));
            assertTrue(expected.getMessage(), expected.getMessage().contains(qwen().fileName));
        }
        assertTrue(store.list().models.isEmpty());
        assertFalse(store.isInstalled(qwen().id));
    }

    @Test public void nullInputsAreRefused() {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        try {
            store.install(null);
            fail("a null record should be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        } catch (IOException unexpected) {
            fail("a null record should not reach storage");
        }
        assertEquals(0, storage.writes);
        assertFalse(store.isInstalled(null));
        try {
            new ModelMetadataStore(null, true);
            fail("null storage should be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test public void aDocumentHoldingOneBadRecordReportsNothingAtAll() throws Exception {
        String good = qwen().toJson().toString();
        String bad = llama().toJson().toString().replace("\"catalog\"", "\"downloaded\"");
        FakeStorage storage = new FakeStorage();
        storage.document = "{\"version\":\"1\",\"models\":[" + good + "," + bad + "]}";
        ModelMetadataStore.Snapshot snapshot = enabled(storage).list();
        assertEquals(ModelMetadataStore.Status.REJECTED, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
    }

    @Test public void listingNeverThrowsAndKeepsItsRecordsImmutable() throws Exception {
        FakeStorage storage = new FakeStorage();
        ModelMetadataStore store = enabled(storage);
        store.install(qwen());
        List<InstalledModel> models = store.list().models;
        assertEquals(1, models.size());
        try {
            models.add(llama());
            fail("the reported list should not be mutable");
        } catch (UnsupportedOperationException expected) {
            assertNotNull(expected);
        }
        List<InstalledModel> copy = new ArrayList<>(models);
        assertEquals(1, copy.size());
    }
}
