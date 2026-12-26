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
import static org.junit.Assert.*;

/**
 * Staging and publication of an incoming artifact on a real directory: part file,
 * atomic rename, no overwrite, and no partial file under the final name.
 */
public class ModelArtifactStagingTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static byte[] bytes(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) data[i] = (byte) (i * 17);
        return data;
    }

    ModelArtifactStaging staging() {
        return new ModelArtifactStaging(folder.getRoot());
    }

    @Test public void aStagedArtifactIsPublishedWithItsExactBytes() throws Exception {
        byte[] data = bytes(200_000);
        ModelArtifactStaging staging = staging();
        File part = staging.stage(new ByteArrayInputStream(data), "model.gguf", data.length);
        assertTrue(part.isFile());
        assertEquals("model.gguf" + ModelArtifactStaging.PART_SUFFIX, part.getName());
        assertFalse(staging.finalFile("model.gguf").exists());

        File published = staging.commit("model.gguf");
        assertTrue(published.isFile());
        assertEquals("model.gguf", published.getName());
        assertArrayEquals(data, Files.readAllBytes(published.toPath()));
        assertFalse("the part file must not survive publication", part.exists());
    }

    @Test public void anExistingModelIsNeverOverwritten() throws Exception {
        File existing = new File(folder.getRoot(), "model.gguf");
        Files.write(existing.toPath(), "installed model".getBytes(StandardCharsets.UTF_8));
        ModelArtifactStaging staging = staging();

        try {
            staging.stage(new ByteArrayInputStream(bytes(1024)), "model.gguf", 1024);
            fail("staging must not start when the final name is taken");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("model.gguf"));
        }
        assertArrayEquals("installed model".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(existing.toPath()));
        assertFalse(staging.partFile("model.gguf").exists());
    }

    @Test public void aStreamLargerThanAllowedIsRefusedAndLeavesNothing() throws Exception {
        ModelArtifactStaging staging = staging();
        try {
            staging.stage(new ByteArrayInputStream(bytes(2048)), "model.gguf", 1024);
            fail("an oversized stream must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("larger"));
        }
        assertFalse(staging.partFile("model.gguf").exists());
        assertFalse(staging.finalFile("model.gguf").exists());
    }

    @Test public void aStreamThatFailsMidTransferLeavesNoPartFile() throws Exception {
        InputStream broken = new InputStream() {
            private int served;
            @Override public int read() throws IOException { return read(new byte[1], 0, 1) == -1 ? -1 : 0; }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (served > 0) throw new IOException("connection dropped");
                served++;
                java.util.Arrays.fill(buffer, offset, offset + length, (byte) 3);
                return length;
            }
        };
        ModelArtifactStaging staging = staging();
        try {
            staging.stage(broken, "model.gguf", 1024L * 1024L);
            fail("a failing stream must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("connection dropped"));
        }
        assertFalse(staging.partFile("model.gguf").exists());
    }

    @Test public void committingWithoutAStagedFileIsRefused() throws Exception {
        try {
            staging().commit("model.gguf");
            fail("there is nothing to commit");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("nothing was staged"));
        }
    }

    @Test public void committingOntoAnExistingNameIsRefusedAndKeepsThePart() throws Exception {
        ModelArtifactStaging staging = staging();
        byte[] data = bytes(4096);
        staging.stage(new ByteArrayInputStream(data), "model.gguf", data.length);
        Files.write(new File(folder.getRoot(), "model.gguf").toPath(),
                "other".getBytes(StandardCharsets.UTF_8));
        try {
            staging.commit("model.gguf");
            fail("an existing file must not be replaced");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("already"));
        }
        assertTrue("the staged bytes are kept for a retry", staging.partFile("model.gguf").isFile());
    }

    @Test public void discardRemovesAPartFileAndIgnoresBadNames() throws Exception {
        ModelArtifactStaging staging = staging();
        byte[] data = bytes(1024);
        staging.stage(new ByteArrayInputStream(data), "model.gguf", data.length);
        assertTrue(staging.partFile("model.gguf").isFile());
        staging.discard("model.gguf");
        assertFalse(staging.partFile("model.gguf").exists());
        staging.discard("model.gguf");
        for (String name : new String[] {null, "", "../model.gguf", "a/model.gguf", "model.bin"}) {
            staging.discard(name);
        }
    }

    @Test public void unusableNamesAreRefusedEverywhere() throws Exception {
        ModelArtifactStaging staging = staging();
        for (String name : new String[] {null, "", "../model.gguf", "sub/model.gguf", "/model.gguf",
                "model.bin", "model.gguf.part"}) {
            try {
                staging.stage(new ByteArrayInputStream(bytes(16)), name, 16);
                fail("name should have been refused: " + name);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
            try {
                staging.commit(name);
                fail("name should have been refused: " + name);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test public void theModelsDirectoryIsCreatedWhenMissing() throws Exception {
        File nested = new File(folder.getRoot(), "nested/models");
        ModelArtifactStaging staging = new ModelArtifactStaging(nested);
        byte[] data = bytes(1024);
        staging.stage(new ByteArrayInputStream(data), "model.gguf", data.length);
        assertTrue(staging.commit("model.gguf").isFile());
    }

    @Test public void nullArgumentsAreRefused() throws Exception {
        try {
            new ModelArtifactStaging(null);
            fail("a null directory must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            staging().stage(null, "model.gguf", 10);
            fail("a null source must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            staging().stage(new ByteArrayInputStream(bytes(4)), "model.gguf", 0);
            fail("a zero limit must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
