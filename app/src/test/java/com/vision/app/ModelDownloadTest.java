package com.vision.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The download route: a pinned catalog entry, a transport, and the intake behind it.
 * The transport is faked so no network is involved; Robolectric because the store
 * parses its document with the Android org.json.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelDownloadTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    static final String SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";

    static byte[] artifact() {
        return ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
    }

    static String sha(byte[] bytes) throws Exception {
        return ArtifactVerifierTest.sha(bytes);
    }

    static CatalogEntry entry(byte[] bytes, String sha) {
        return new CatalogEntry("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                "model.gguf", bytes.length, sha,
                "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/model.gguf",
                "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "91cad51170dc346986eccefdc2dd33a9da36ead9",
                "Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", "chatml", 1024);
    }

    static final class FakeTransport implements ModelDownload.Transport {
        final List<String> urls = new ArrayList<>();
        byte[] bytes;
        IOException failure;
        boolean nullStream;
        boolean closed;

        @Override public InputStream open(String url) throws IOException {
            urls.add(url);
            if (failure != null) throw failure;
            if (nullStream) return null;
            return new ByteArrayInputStream(bytes) {
                @Override public void close() throws IOException {
                    closed = true;
                    super.close();
                }
            };
        }
    }

    static ModelMetadataStore store(ModelMetadataStoreTest.FakeStorage storage, boolean enabled) {
        return new ModelMetadataStore(storage, enabled);
    }

    @Test public void aDownloadedModelIsVerifiedAndRecorded() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;

        InstalledModel published = new ModelDownload(store, folder.getRoot(), transport)
                .download(entry(bytes, sha(bytes)), 1_800_000_000_000L);

        assertEquals(sha(bytes), published.sha256);
        assertEquals(InstalledModel.SOURCE_CATALOG, published.source);
        assertEquals(1_800_000_000_000L, published.addedAtMillis);
        assertEquals(1, store.list().models.size());
        File file = new File(folder.getRoot(), "model.gguf");
        assertTrue(file.isFile());
        assertEquals(bytes.length, file.length());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
        assertTrue("the transport stream is closed", transport.closed);
    }

    @Test public void theTransportIsAskedForTheCatalogUrlOnly() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        CatalogEntry entry = entry(bytes, sha(bytes));

        new ModelDownload(store(storage, true), folder.getRoot(), transport)
                .download(entry, 1_800_000_000_000L);

        assertEquals(1, transport.urls.size());
        assertEquals(entry.downloadUrl, transport.urls.get(0));
    }

    @Test public void aTransportFailureLeavesNothing() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.failure = new IOException("connection reset");

        try {
            new ModelDownload(store, folder.getRoot(), transport).download(entry(bytes, sha(bytes)), 1L);
            fail("a transport failure must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("connection reset"));
        }
        assertEquals(0, storage.writes);
        assertTrue(store.list().models.isEmpty());
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
    }

    @Test public void aTransportThatReturnsNothingIsRefused() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        FakeTransport transport = new FakeTransport();
        transport.nullStream = true;
        try {
            new ModelDownload(store(storage, true), folder.getRoot(), transport)
                    .download(entry(bytes, sha(bytes)), 1L);
            fail("a missing stream must be reported");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("no stream"));
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
    }

    @Test public void bytesThatDoNotMatchThePinAreRemovedAndNotRecorded() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;

        try {
            new ModelDownload(store, folder.getRoot(), transport)
                    .download(entry(bytes, "0".repeat(64)), 1L);
            fail("a hash mismatch must not record a model");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.HASH_MISMATCH, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertTrue(store.list().models.isEmpty());
        assertFalse("a rejected download is removed", new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void bytesThatAreNotGgufAreRemovedAndNotRecorded() throws Exception {
        byte[] bytes = artifact();
        bytes[0] = 'X';
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        try {
            new ModelDownload(store, folder.getRoot(), transport).download(entry(bytes, sha(bytes)), 1L);
            fail("a non-GGUF download must not record a model");
        } catch (ArtifactRejectedException expected) {
            assertEquals(ArtifactVerifier.Failure.BAD_MAGIC, expected.failure);
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
    }

    @Test public void aStreamLargerThanThePinnedSizeIsRefused() throws Exception {
        byte[] whole = artifact();
        byte[] longer = new byte[whole.length + 1];
        System.arraycopy(whole, 0, longer, 0, whole.length);
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = longer;
        try {
            new ModelDownload(store, folder.getRoot(), transport).download(entry(whole, sha(whole)), 1L);
            fail("an oversized download must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("larger"));
        }
        assertEquals(0, storage.writes);
        assertFalse(new File(folder.getRoot(), "model.gguf").exists());
        assertFalse(new File(folder.getRoot(), "model.gguf" + ModelArtifactStaging.PART_SUFFIX).exists());
    }

    @Test public void aDisabledStoreNeverOpensTheTransport() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore disabled = store(storage, false);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        try {
            new ModelDownload(disabled, folder.getRoot(), transport).download(entry(bytes, sha(bytes)), 1L);
            fail("a disabled store must refuse a download");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, transport.urls.size());
        assertEquals(0, storage.writes);
    }

    @Test public void aRecordCarriesEveryFieldOfTheCatalogEntry() throws Exception {
        byte[] bytes = artifact();
        CatalogEntry entry = entry(bytes, sha(bytes));
        InstalledModel record = ModelDownload.recordFor(entry, 1_800_000_000_000L);
        assertEquals(entry.id, record.id);
        assertEquals(entry.displayName, record.displayName);
        assertEquals(entry.fileName, record.fileName);
        assertEquals(entry.sizeBytes, record.sizeBytes);
        assertEquals(entry.sha256, record.sha256);
        assertEquals(InstalledModel.SOURCE_CATALOG, record.source);
        assertEquals(entry.licenseSpdx, record.licenseSpdx);
        assertEquals(entry.templateHint, record.templateHint);
        assertEquals(1_800_000_000_000L, record.addedAtMillis);
    }

    @Test public void onlyHttpsUrlsAreAccepted() {
        ModelDownload.requireHttps("https://huggingface.co/x/model.gguf");
        ModelDownload.requireHttps("HTTPS://huggingface.co/x/model.gguf");
        for (String bad : new String[] {null, "", "http://huggingface.co/x/model.gguf",
                "ftp://huggingface.co/x/model.gguf", "file:///data/model.gguf", "https://",
                " https://huggingface.co/x/model.gguf"}) {
            try {
                ModelDownload.requireHttps(bad);
                fail("URL should have been refused: " + bad);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test public void nullArgumentsAreRefused() throws Exception {
        byte[] bytes = artifact();
        ModelMetadataStoreTest.FakeStorage storage = new ModelMetadataStoreTest.FakeStorage();
        ModelMetadataStore store = store(storage, true);
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        ModelDownload download = new ModelDownload(store, folder.getRoot(), transport);
        try {
            download.download(null, 1L);
            fail("a null entry must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelDownload(null, folder.getRoot(), transport);
            fail("a null store must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelDownload(store, null, transport);
            fail("a null directory must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            new ModelDownload(store, folder.getRoot(), null);
            fail("a null transport must be refused");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(0, storage.writes);
    }
}
