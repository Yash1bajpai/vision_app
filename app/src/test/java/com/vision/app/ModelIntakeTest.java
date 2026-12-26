package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The intake route: stage, publish, verify, record. Robolectric because the store
 * parses its document with the Android org.json.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelIntakeTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static byte[] artifact() {
        return ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
    }

    static String sha(byte[] bytes) throws Exception {
        return ArtifactVerifierTest.sha(bytes);
    }

    static InstalledModel record(byte[] bytes, String sha) {
        return new InstalledModel("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                "model.gguf", bytes.length, sha, InstalledModel.SOURCE_CATALOG, "Apache-2.0",
                "chatml", 1_800_000_000_000L);
    }

    static InstalledModel importedRecord(byte[] bytes) {
        return new InstalledModel("import-1800000000000", "My model",
                "import-1800000000000-my-model.gguf", bytes.length, null, InstalledModel.SOURCE_IMPORT,
                "custom", "chatml", 1_800_000_000_000L);
    }

    ModelMetadataStore store(ModelMetadataStoreTest.FakeStorage storage) {
        return new ModelMetadataStore(storage, true);
    }

    @Test public void aValidStreamIsPublishedAndRecorded() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage);
        ModelIntake intake = new ModelIntake(store, folder.getRoot());

        InstalledModel published = intake.install(record(bytes, sha(bytes)), new ByteArrayInputStream(bytes));

        assertEquals(sha(bytes), published.sha256);
        assertEquals(1, store.list().models.size());
        File file = new File(folder.getRoot(), "model.gguf");
        assertTrue(file.isFile());
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void aHashMismatchRemovesTheFileAndPublishesNothing() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage);
        ModelIntake intake = new ModelIntake(store, folder.getRoot());

        try {
            intake.install(record(bytes, "0".repeat(64)), new ByteArrayInputStream(bytes));
            fail("a hash mismatch must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.HASH_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertTrue(store.list().models.isEmpty());
        assertFalse("a rejected artifact is removed", new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void aFileThatIsNotGgufIsRemovedAndPublishesNothing() throws Exception {
        byte[] bytes = artifact();
        bytes[0] = 'X';
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelIntake intake = new ModelIntake(store(storage), folder.getRoot());
        try {
            intake.install(record(bytes, sha(bytes)), new ByteArrayInputStream(bytes));
            fail("a non-GGUF stream must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.BAD_MAGIC, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
    }

    @Test public void aStreamShorterThanTheRecordIsRejectedAndRemoved() throws Exception {
        byte[] whole = artifact();
        byte[] shorter = new byte[whole.length - 1];
        System.arraycopy(whole, 0, shorter, 0, shorter.length);
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelIntake intake = new ModelIntake(store(storage), folder.getRoot());
        try {
            intake.install(record(whole, sha(whole)), new ByteArrayInputStream(shorter));
            fail("a short stream must not publish a record");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.SIZE_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
    }

    @Test public void aStreamLongerThanTheRecordStopsDuringStagingAndLeavesNothing() throws Exception {
        byte[] whole = artifact();
        byte[] longer = new byte[whole.length + 1];
        System.arraycopy(whole, 0, longer, 0, whole.length);
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage);
        ModelIntake intake = new ModelIntake(store, folder.getRoot());
        try {
            intake.install(record(whole, sha(whole)), new ByteArrayInputStream(longer));
            fail("an oversized stream must not publish a record");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("larger"));
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void aStreamThatFailsMidTransferLeavesNothing() throws Exception {
        InputStream broken = new InputStream() {
            private int served;
            @Override public int read() throws IOException { return read(new byte[1], 0, 1) == -1 ? -1 : 0; }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (served > 0) throw new IOException("download stopped");
                served++;
                java.util.Arrays.fill(buffer, offset, offset + length, (byte) 5);
                return length;
            }
        };
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelIntake intake = new ModelIntake(store(storage), folder.getRoot());
        try {
            intake.install(record(bytes, sha(bytes)), broken);
            fail("a failing stream must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("download stopped"));
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void anInstalledFileIsNotReplaced() throws Exception {
        byte[] bytes = artifact();
        File existing = new File(folder.getRoot(), "model.gguf");
        Files.write(existing.toPath(), "already here".getBytes(StandardCharsets.UTF_8));
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelIntake intake = new ModelIntake(store(storage), folder.getRoot());
        try {
            intake.install(record(bytes, sha(bytes)), new ByteArrayInputStream(bytes));
            fail("an existing model file must not be replaced");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("already"));
        }
        assertEquals(0, storage.writes);
        assertArrayEquals("already here".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(existing.toPath()));
    }

    @Test public void anImportIsRecordedWithTheHashOfTheBytesThatArrived() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage);
        ModelIntake intake = new ModelIntake(store, folder.getRoot());
        InstalledModel imported = importedRecord(bytes);

        InstalledModel published = intake.install(imported, new ByteArrayInputStream(bytes));

        assertEquals(sha(bytes), published.sha256);
        assertEquals(InstalledModel.SOURCE_IMPORT, published.source);
        assertEquals(sha(bytes), store.list().models.get(0).sha256);
        assertTrue(new File(folder.getRoot(), imported.fileName).isFile());
    }

    @Test public void aStoreThatCannotPublishKeepsTheVerifiedFile() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        storage.document = "{\"version\":\"1\",\"models\":[{\"id\":\"x\"";
        ModelIntake intake = new ModelIntake(store(storage), folder.getRoot());

        try {
            intake.install(record(bytes, sha(bytes)), new ByteArrayInputStream(bytes));
            fail("the store must not overwrite a document it could not read");
        } catch (ArtifactRejectedException unexpected) {
            fail("verification passed, so the refusal must come from the store");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("model.gguf"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("no record was published"));
        }
        assertTrue("verified bytes are kept for a retry", new File(folder.getRoot(), "model.gguf").isFile());
        assertEquals("{\"version\":\"1\",\"models\":[{\"id\":\"x\"", storage.document);
    }

    @Test public void aDisabledStoreRefusesBeforeWritingAnything() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore disabled = new ModelMetadataStore(storage, false);
        ModelIntake intake = new ModelIntake(disabled, folder.getRoot());
        try {
            intake.install(record(bytes, sha(bytes)), new ByteArrayInputStream(bytes));
            fail("a disabled store must refuse an intake");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void nullArgumentsAreRefused() throws Exception {
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage);
        ModelIntake intake = new ModelIntake(store, folder.getRoot());
        byte[] bytes = artifact();
        try {
            intake.install(null, new ByteArrayInputStream(bytes));
            fail("a null record must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            intake.install(record(bytes, sha(bytes)), null);
            fail("a null source must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelIntake(null, folder.getRoot());
            fail("a null store must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelIntake(store, null);
            fail("a null directory must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, storage.writes);
    }
}
