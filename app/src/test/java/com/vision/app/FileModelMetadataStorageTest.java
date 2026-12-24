package com.vision.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * Atomic publication on a real directory: the temporary file, the rename, the
 * leftover-temp case and the refusal of a name that escapes the models directory.
 * Robolectric only because the document is parsed with the Android org.json.
 */
@RunWith(RobolectricTestRunner.class)
public class FileModelMetadataStorageTest {

    static final String SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static InstalledModel qwen() {
        return new InstalledModel("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117320736L, SHA,
                InstalledModel.SOURCE_CATALOG, "Apache-2.0", "chatml", 1_800_000_000_000L);
    }

    static void write(File file, String content) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    ModelMetadataStore store(File directory) {
        return new ModelMetadataStore(new FileModelMetadataStorage(directory), true);
    }

    @Test public void absentFileReadsAsNull() throws Exception {
        FileModelMetadataStorage storage = new FileModelMetadataStorage(folder.getRoot());
        assertNull(storage.read());
        assertEquals(ModelMetadataStore.Status.ABSENT, store(folder.getRoot()).list().status);
    }

    @Test public void publicationLeavesNoTemporaryFileAndReadsBack() throws Exception {
        File directory = folder.getRoot();
        ModelMetadataStore store = store(directory);
        store.install(qwen());

        File document = new File(directory, FileModelMetadataStorage.FILE_NAME);
        File temp = new File(directory, FileModelMetadataStorage.TEMP_FILE_NAME);
        assertTrue(document.isFile());
        assertFalse("the temporary file must not survive a successful publication", temp.exists());

        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.OK, snapshot.status);
        assertEquals(1, snapshot.models.size());
        assertEquals(qwen().id, snapshot.models.get(0).id);
    }

    @Test public void aLeftoverTemporaryFileIsIgnoredByReaders() throws Exception {
        File directory = folder.getRoot();
        ModelMetadataStore store = store(directory);
        store.install(qwen());
        write(new File(directory, FileModelMetadataStorage.TEMP_FILE_NAME), "{\"version\":\"1\",\"mod");

        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.OK, snapshot.status);
        assertEquals(1, snapshot.models.size());
    }

    @Test public void aHalfWrittenDocumentIsRejectedRatherThanPartlyApplied() throws Exception {
        File directory = folder.getRoot();
        File document = new File(directory, FileModelMetadataStorage.FILE_NAME);
        String whole = InstalledModelRegistry.toDocument(java.util.Arrays.asList(qwen()));
        write(document, whole.substring(0, whole.length() / 2));

        ModelMetadataStore store = store(directory);
        ModelMetadataStore.Snapshot snapshot = store.list();
        assertEquals(ModelMetadataStore.Status.REJECTED, snapshot.status);
        assertTrue(snapshot.models.isEmpty());
        assertNotNull(snapshot.problem);
        try {
            store.install(qwen());
            fail("a half-written document must not be overwritten");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("rejected"));
        }
        assertEquals(whole.substring(0, whole.length() / 2),
                new String(java.nio.file.Files.readAllBytes(document.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void anOversizedDocumentIsRejectedWithoutReadingAllOfIt() throws Exception {
        File directory = folder.getRoot();
        File document = new File(directory, FileModelMetadataStorage.FILE_NAME);
        StringBuilder huge = new StringBuilder("{\"version\":\"1\",\"models\":[");
        while (huge.length() <= InstalledModelRegistry.MAX_DOCUMENT_LENGTH) huge.append(' ');
        huge.append("]}");
        write(document, huge.toString());
        assertEquals(ModelMetadataStore.Status.REJECTED, store(directory).list().status);
    }

    @Test public void deleteRemovesTheRecordAndTheArtifact() throws Exception {
        File directory = folder.getRoot();
        ModelMetadataStore store = store(directory);
        File artifact = new File(directory, qwen().fileName);
        write(artifact, "gguf bytes");
        store.install(qwen());
        assertTrue(artifact.isFile());

        store.delete(qwen().id);
        assertFalse(artifact.exists());
        assertTrue(store.list().models.isEmpty());
    }

    @Test public void deletingAnAlreadyMissingArtifactStillRemovesTheRecord() throws Exception {
        File directory = folder.getRoot();
        ModelMetadataStore store = store(directory);
        store.install(qwen());
        store.delete(qwen().id);
        assertTrue(store.list().models.isEmpty());
    }

    @Test public void aNameOutsideTheModelsDirectoryIsRefused() throws Exception {
        File directory = folder.newFolder("models");
        FileModelMetadataStorage storage = new FileModelMetadataStorage(directory);
        File outside = new File(folder.getRoot(), "outside.gguf");
        write(outside, "keep me");

        for (String name : new String[] {"../outside.gguf", "sub/inside.gguf", ""}) {
            try {
                storage.deleteFile(name);
                fail("name should have been refused: " + name);
            } catch (IOException expected) {
                assertNotNull(expected.getMessage());
            }
            assertFalse(storage.fileExists(name));
        }
        assertTrue("a refused name must not delete anything", outside.isFile());
    }

    @Test public void publicationCreatesTheDirectoryWhenItIsMissing() throws Exception {
        File directory = new File(folder.getRoot(), "nested/models");
        assertFalse(directory.exists());
        store(directory).install(qwen());
        assertTrue(new File(directory, FileModelMetadataStorage.FILE_NAME).isFile());
    }

    @Test public void aWriteThroughAFileInPlaceOfTheDirectoryFails() throws Exception {
        File notADirectory = folder.newFile("models");
        ModelMetadataStore store = store(notADirectory);
        try {
            store.install(qwen());
            fail("publication into a path that is a file should fail");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
        assertTrue(notADirectory.isFile());
    }
}
