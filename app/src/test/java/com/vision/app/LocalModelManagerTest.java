package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.File;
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
 * The manager a caller would use: list, download, delete, and the refusals that keep
 * each of them honest when the flag is off or the argument is wrong.
 */
@RunWith(RobolectricTestRunner.class)
public class LocalModelManagerTest {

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
        final List<String> urls = new ArrayList<>();
        byte[] bytes;
        IOException failure;

        @Override public InputStream open(String url) throws IOException {
            urls.add(url);
            if (failure != null) throw failure;
            return new ByteArrayInputStream(bytes == null ? new byte[0] : bytes);
        }
    }

    static ModelMetadataStore store(ModelMetadataStoreTest.FakeStorage storage, boolean enabled) {
        return new ModelMetadataStore(storage, enabled);
    }

    @Test public void installedReportsDisabledWithoutTouchingStorageWhenTheFlagIsOff() {
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        LocalModelManager manager = new LocalModelManager(store(storage, false), folder.getRoot(),
                new FakeTransport(), new ArrayList<CatalogEntry>());
        assertFalse(manager.isAvailable());
        ModelMetadataStore.Snapshot snapshot = manager.installed();
        assertEquals(ModelMetadataStore.Status.DISABLED, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertEquals(0, storage.reads);
        assertFalse(manager.isInstalled("anything"));
    }

    @Test public void downloadAndDeleteRefuseWhenTheFlagIsOff() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store(storage, false), folder.getRoot(),
                transport, Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));

        try {
            manager.download("model-a", 1L);
            fail("a disabled manager must refuse a download");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            manager.delete("model-a");
            fail("a disabled manager must refuse a delete");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, transport.urls.size());
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model-a.gguf").exists());
    }

    @Test public void aDownloadedModelIsListedWithItsVerifiedFacts() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), transport,
                Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));

        assertTrue(manager.isAvailable());
        InstalledModel published = manager.download("model-a", 1_800_000_000_000L);

        assertEquals("model-a", published.id);
        assertEquals(sha(bytes), published.sha256);
        ModelMetadataStore.Snapshot snapshot = manager.installed();
        assertEquals(ModelMetadataStore.Status.OK, snapshot.status);
        assertEquals(1, snapshot.models.size());
        assertEquals("model-a", snapshot.models.get(0).id);
        assertEquals(bytes.length, snapshot.models.get(0).sizeBytes);
        assertTrue(manager.isInstalled("model-a"));
        assertTrue(new File(folder.getRoot(), "model-a.gguf").isFile());
        assertEquals(1, transport.urls.size());
    }

    @Test public void twoCatalogModelsCanBothBeInstalled() throws Exception {
        byte[] first = artifact();
        byte[] second = artifact();
        second[second.length - 1] = 7;
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), transport,
                Arrays.asList(entry("model-a", "model-a.gguf", first, sha(first)),
                        entry("model-b", "model-b.gguf", second, sha(second))));

        transport.bytes = first;
        manager.download("model-a", 1L);
        transport.bytes = second;
        manager.download("model-b", 2L);

        assertEquals(2, manager.installed().models.size());
        assertTrue(manager.isInstalled("model-a"));
        assertTrue(manager.isInstalled("model-b"));
    }

    @Test public void anUnknownCatalogIdIsRefusedBeforeAnythingIsFetched() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store(storage, true), folder.getRoot(),
                transport, Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));

        try {
            manager.download("model-z", 1L);
            fail("an unknown catalog id must be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("model-z"));
        }
        assertEquals(0, transport.urls.size());
        assertEquals(0, storage.writes);
    }

    @Test public void anEmptyIdIsRefusedForBothOperations() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store(storage, true), folder.getRoot(),
                transport, Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));

        for (String bad : new String[] {null, "", "   "}) {
            try {
                manager.download(bad, 1L);
                fail("id should have been refused: " + bad);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
            try {
                manager.delete(bad);
                fail("id should have been refused: " + bad);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        assertEquals(0, transport.urls.size());
        assertEquals(0, storage.writes);
    }

    @Test public void downloadingAnInstalledModelIsRefusedUntilItIsDeleted() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), transport,
                Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));
        manager.download("model-a", 1L);
        int writes = storage.writes;

        try {
            manager.download("model-a", 2L);
            fail("an installed model must not be downloaded again");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("already installed"));
        }
        assertEquals(1, transport.urls.size());
        assertEquals(writes, storage.writes);
    }

    @Test public void aDeleteRemovesTheRecordAndTheFile() throws Exception {
        byte[] bytes = artifact();
        // The real store on a real directory, so the file delete is real too.
        ModelMetadataStore store = new ModelMetadataStore(
                new FileModelMetadataStorage(folder.getRoot()), true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), transport,
                Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes))));
        manager.download("model-a", 1L);
        File file = new File(folder.getRoot(), "model-a.gguf");
        assertTrue(file.isFile());

        manager.delete("model-a");

        assertFalse(file.exists());
        assertTrue(manager.installed().models.isEmpty());
        assertFalse(manager.isInstalled("model-a"));
        // A fresh download is allowed again now that the file is gone.
        manager.download("model-a", 2L);
        assertTrue(manager.isInstalled("model-a"));
    }

    @Test public void deletingSomethingThatIsNotInstalledIsRefused() throws Exception {
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), new FakeTransport(),
                new ArrayList<CatalogEntry>());
        try {
            manager.delete("model-a");
            fail("deleting a model that is not installed must be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("model-a"));
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aDownloadThatFailsVerificationRecordsNothingAndLeavesNoFile() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        LocalModelManager manager = new LocalModelManager(store, folder.getRoot(), transport,
                Arrays.asList(entry("model-a", "model-a.gguf", bytes, "0".repeat(64))));

        try {
            manager.download("model-a", 1L);
            fail("a hash mismatch must not record a model");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.HASH_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertTrue(manager.installed().models.isEmpty());
        assertFalse(new File(folder.getRoot(), "model-a.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model-a.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void theCatalogIsExposedReadOnlyAndInOrder() throws Exception {
        byte[] bytes = artifact();
        List<CatalogEntry> catalog = new ArrayList<>(Arrays.asList(
                entry("model-a", "model-a.gguf", bytes, sha(bytes)),
                entry("model-b", "model-b.gguf", bytes, sha(bytes))));
        LocalModelManager manager = new LocalModelManager(store(new ModelMetadataStoreTest.FakeStorage(), true),
                folder.getRoot(), new FakeTransport(), catalog);
        assertEquals(2, manager.catalog().size());
        assertEquals("model-a", manager.catalog().get(0).id);
        assertEquals("model-b", manager.catalog().get(1).id);
        try {
            manager.catalog().clear();
            fail("the catalog view should not be mutable");
        } catch (UnsupportedOperationException expected) {
            assertNotNull(expected);
        }
        catalog.clear();
        assertEquals("the manager keeps its own copy", 2, manager.catalog().size());
    }

    @Test public void constructorArgumentsAreChecked() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStore store = store(new ModelMetadataStoreTest.FakeStorage(), true);
        List<CatalogEntry> catalog = Arrays.asList(entry("model-a", "model-a.gguf", bytes, sha(bytes)));
        try {
            new LocalModelManager(null, folder.getRoot(), new FakeTransport(), catalog);
            fail("a null store must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelManager(store, null, new FakeTransport(), catalog);
            fail("a null directory must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelManager(store, folder.getRoot(), null, catalog);
            fail("a null transport must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelManager(store, folder.getRoot(), new FakeTransport(), null);
            fail("a null catalog must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelManager(store, folder.getRoot(), new FakeTransport(),
                    Arrays.asList(catalog.get(0), null));
            fail("a null catalog entry must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new LocalModelManager(store, folder.getRoot(), new FakeTransport(),
                    Arrays.asList(catalog.get(0), catalog.get(0)));
            fail("a duplicate catalog id must be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("duplicate"));
        }
    }
}
