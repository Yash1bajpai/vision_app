package com.vision.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The install route: verified first, published second, nothing published when a
 * check fails. Robolectric because the store parses the document with org.json.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelInstallerTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    /** At least the 1 MiB a real record requires, so the record rules stay honest. */
    static byte[] artifact() {
        return ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
    }

    static String sha(byte[] bytes) throws Exception {
        return ArtifactVerifierTest.sha(bytes);
    }

    static InstalledModel catalogRecord(String fileName, long size, String sha) {
        return new InstalledModel("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                fileName, size, sha, InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1_800_000_000_000L);
    }

    File artifactFile(String name, byte[] content) throws IOException {
        File target = new File(folder.getRoot(), name);
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(content);
        }
        return target;
    }

    static ModelMetadataStore enabledStore(ModelMetadataStoreTest.FakeStorage storage) {
        return new ModelMetadataStore(storage, true);
    }

    @Test public void aVerifiedArtifactIsPublished() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = enabledStore(storage);
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));

        InstalledModel published = new ModelInstaller(store).install(
                record, artifactFile("model.gguf", bytes));

        assertEquals(record.id, published.id);
        assertEquals(sha(bytes), published.sha256);
        assertEquals(1, storage.writes);
        List<InstalledModel> listed = store.list().models;
        assertEquals(1, listed.size());
        assertEquals(sha(bytes), listed.get(0).sha256);
    }

    @Test public void aHashMismatchPublishesNothing() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        InstalledModel record = catalogRecord("model.gguf", bytes.length, "0".repeat(64));

        try {
            new ModelInstaller(enabledStore(storage)).install(record, artifactFile("model.gguf", bytes));
            fail("a hash mismatch must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.HASH_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertTrue(enabledStore(storage).list().models.isEmpty());
    }

    @Test public void aWrongSizePublishesNothing() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        InstalledModel record = catalogRecord("model.gguf", bytes.length + 10L, sha(bytes));
        try {
            new ModelInstaller(enabledStore(storage)).install(record, artifactFile("model.gguf", bytes));
            fail("a size mismatch must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.SIZE_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aFileThatIsNotGgufPublishesNothing() throws Exception {
        byte[] bytes = artifact();
        bytes[0] = 'X';
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));
        try {
            new ModelInstaller(enabledStore(storage)).install(record, artifactFile("model.gguf", bytes));
            fail("a non-GGUF artifact must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.BAD_MAGIC, expected.failure);
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aMissingArtifactPublishesNothing() throws Exception {
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        InstalledModel record = catalogRecord("model.gguf", 1024L * 1024L, null);
        try {
            new ModelInstaller(enabledStore(storage)).install(record, new File(folder.getRoot(), "model.gguf"));
            fail("a missing artifact must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.MISSING, expected.failure);
        }
        assertEquals(0, storage.writes);
    }

    @Test public void anImportIsPublishedWithTheHashOfTheVerifiedBytes() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = enabledStore(storage);
        InstalledModel imported = new InstalledModel("import-1800000000000", "My model",
                "import-1800000000000-my-model.gguf", bytes.length, null, InstalledModel.SOURCE_IMPORT,
                "custom", "chatml", 1_800_000_000_000L);

        InstalledModel published = new ModelInstaller(store).install(
                imported, artifactFile(imported.fileName, bytes));

        assertEquals(sha(bytes), published.sha256);
        assertEquals(InstalledModel.SOURCE_IMPORT, published.source);
        assertEquals(sha(bytes), store.list().models.get(0).sha256);
    }

    @Test public void anArtifactWhoseNameDoesNotMatchTheRecordIsRefused() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));
        try {
            new ModelInstaller(enabledStore(storage)).install(record, artifactFile("other.gguf", bytes));
            fail("a mismatched artifact name must be refused");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("other.gguf"));
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aDisabledStoreRefusesBeforeAnyVerificationWork() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore disabled = new ModelMetadataStore(storage, false);
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));
        try {
            new ModelInstaller(disabled).install(record, artifactFile("model.gguf", bytes));
            fail("a disabled store must refuse an install");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, storage.writes);
    }

    @Test public void aStoreThatCannotReadItsDocumentPublishesNothing() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        storage.document = "{\"version\":\"1\",\"models\":[{\"id\":\"x\"";
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));
        try {
            new ModelInstaller(enabledStore(storage)).install(record, artifactFile("model.gguf", bytes));
            fail("the store must not overwrite a document it could not read");
        } catch (ArtifactRejectedException unexpected) {
            fail("verification passed, so the refusal must come from the store");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("rejected"));
        }
        assertEquals(0, storage.writes);
        assertEquals("{\"version\":\"1\",\"models\":[{\"id\":\"x\"", storage.document);
    }

    @Test public void nullInputsAreRefused() throws Exception {
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelInstaller installer = new ModelInstaller(enabledStore(storage));
        try {
            installer.install(null, artifactFile("model.gguf", artifact()));
            fail("a null record must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            installer.install(catalogRecord("model.gguf", 1024L * 1024L, null), null);
            fail("a null artifact must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelInstaller(null);
            fail("a null store must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, storage.writes);
    }

    @Test public void anInstallOnARealDirectoryListsAndDeletes() throws Exception {
        File directory = folder.newFolder("models");
        byte[] bytes = artifact();
        ModelMetadataStore store = new ModelMetadataStore(new FileModelMetadataStorage(directory), true);
        InstalledModel record = catalogRecord("model.gguf", bytes.length, sha(bytes));
        new ModelInstaller(store).install(record, artifactFile("model.gguf", bytes));

        assertEquals(1, store.list().models.size());
        assertEquals(sha(bytes), store.list().models.get(0).sha256);
        store.delete(record.id);
        assertTrue(store.list().models.isEmpty());
        assertFalse(new File(directory, "model.gguf").exists());
    }
}
