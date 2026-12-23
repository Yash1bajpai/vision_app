package com.vision.app;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import static org.junit.Assert.*;

/**
 * The shipped catalog and the fail-closed parse. org.json comes from the Android
 * runtime, so these run under Robolectric. Nothing here touches native code,
 * the network or the file system beyond reading the bundled asset.
 */
@RunWith(RobolectricTestRunner.class)
public class ModelCatalogTest {

    static String shipped() throws Exception {
        try (InputStream is = RuntimeEnvironment.getApplication().getAssets()
                .open("models/catalog.json")) {
            byte[] buf = new byte[ModelCatalog.MAX_JSON_LENGTH];
            int n = 0, read;
            while (n < buf.length && (read = is.read(buf, n, buf.length - n)) != -1) n += read;
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        }
    }

    static String entry(String id, String sha256, String downloadUrl) {
        return "{\"id\":\"" + id + "\",\"displayName\":\"Test model\",\"fileName\":\"test-model.gguf\","
                + "\"sizeBytes\":1117320736,\"sha256\":\"" + sha256 + "\","
                + "\"downloadUrl\":\"" + downloadUrl + "\",\"upstreamRepo\":\"Qwen/Qwen2.5-1.5B-Instruct-GGUF\","
                + "\"upstreamCommit\":\"91cad51170dc346986eccefdc2dd33a9da36ead9\","
                + "\"licenseSpdx\":\"Apache-2.0\",\"licenseUrl\":\"https://www.apache.org/licenses/LICENSE-2.0\","
                + "\"templateHint\":\"chatml\",\"defaultCtx\":1024}";
    }

    static final String GOOD_SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";
    static final String GOOD_URL = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/x.gguf";

    static void rejects(String json) {
        try {
            ModelCatalog.parse(json);
            fail("catalog should have been rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test public void shippedCatalogPinsTwoKnownEntries() throws Exception {
        List<CatalogEntry> entries = ModelCatalog.parse(shipped());
        assertEquals(2, entries.size());

        CatalogEntry llama = entries.get(0);
        assertEquals("llama-3.2-1b-instruct-q4_k_m", llama.id);
        assertEquals("Llama-3.2-1B-Instruct-Q4_K_M.gguf", llama.fileName);
        assertEquals(807694464L, llama.sizeBytes);
        assertEquals("6f85a640a97cf2bf5b8e764087b1e83da0fdb51d7c9fab7d0fece9385611df83", llama.sha256);
        assertEquals("llama3", llama.templateHint);
        assertEquals("llama3.2", llama.licenseSpdx);

        CatalogEntry qwen = entries.get(1);
        assertEquals("qwen2.5-1.5b-instruct-q4_k_m", qwen.id);
        assertEquals("qwen2.5-1.5b-instruct-q4_k_m.gguf", qwen.fileName);
        assertEquals(1117320736L, qwen.sizeBytes);
        assertEquals(GOOD_SHA, qwen.sha256);
        assertEquals("chatml", qwen.templateHint);
        assertEquals("Apache-2.0", qwen.licenseSpdx);
        assertEquals(1024, qwen.defaultCtx);
    }

    @Test public void everyShippedEntryIsHttpsAndFullyPinned() throws Exception {
        for (CatalogEntry entry : ModelCatalog.parse(shipped())) {
            assertTrue(entry.id, entry.downloadUrl.startsWith("https://"));
            assertEquals(entry.id, 64, entry.sha256.length());
            assertEquals(entry.id, 40, entry.upstreamCommit.length());
            assertTrue(entry.id, entry.sizeBytes > 0);
        }
    }

    @Test public void parseIsStableAcrossRepeatedReads() throws Exception {
        String json = shipped();
        List<CatalogEntry> first = ModelCatalog.parse(json);
        List<CatalogEntry> second = ModelCatalog.parse(json);
        assertEquals(first.size(), second.size());
        for (int i = 0; i < first.size(); i++) {
            assertEquals(first.get(i).id, second.get(i).id);
            assertEquals(first.get(i).sha256, second.get(i).sha256);
        }
        try {
            first.add(first.get(0));
            fail("parsed catalog must be unmodifiable");
        } catch (UnsupportedOperationException expected) { /* immutable by contract */ }
    }

    @Test public void singleValidEntryParses() {
        List<CatalogEntry> entries = ModelCatalog.parse("[" + entry("test-model", GOOD_SHA, GOOD_URL) + "]");
        assertEquals(1, entries.size());
        assertEquals("test-model", entries.get(0).id);
    }

    @Test public void structuralProblemsRejectTheWholeCatalog() {
        rejects(null);
        rejects("");
        rejects("not json");
        rejects("{}");
        rejects("[]");
        rejects("[\"string\"]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL) + ","
                + entry("test-model", GOOD_SHA, GOOD_URL) + "]");           // duplicate id
        rejects("[" + entry("Bad Id", GOOD_SHA, GOOD_URL) + "]");           // id charset
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL) + ",{\"id\":\"x\"}]"); // missing keys
        rejects("[" + GOOD_SHA + "]");
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < ModelCatalog.MAX_ENTRIES + 1; i++) {
            if (i > 0) many.append(',');
            many.append(entry("m" + i, GOOD_SHA, GOOD_URL));
        }
        rejects(many.append(']').toString());
        StringBuilder huge = new StringBuilder("[");
        while (huge.length() <= ModelCatalog.MAX_JSON_LENGTH) huge.append(' ');
        rejects(huge.toString());
    }

    @Test public void unpinnedOrUnsafeEntriesAreRejected() {
        rejects("[" + entry("test-model", GOOD_SHA, "http://example.com/x.gguf") + "]");   // not https
        rejects("[" + entry("test-model", GOOD_SHA, "https://user:pw@example.com/x.gguf") + "]"); // credentials
        rejects("[" + entry("test-model", GOOD_SHA, "https:///x.gguf") + "]");             // no host
        rejects("[" + entry("test-model", GOOD_SHA, "not a url") + "]");
        rejects("[" + entry("test-model", GOOD_SHA.toUpperCase(), GOOD_URL) + "]");        // sha case
        rejects("[" + entry("test-model", GOOD_SHA.substring(1), GOOD_URL) + "]");         // short sha
        rejects("[" + entry("test-model", "zz" + GOOD_SHA.substring(2), GOOD_URL) + "]");  // non-hex
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"sizeBytes\":1117320736", "\"sizeBytes\":0") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"sizeBytes\":1117320736", "\"sizeBytes\":999999999999") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("test-model.gguf", "../escape.gguf") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("test-model.gguf", "model.bin") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"templateHint\":\"chatml\"", "\"templateHint\":\"guess\"") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"defaultCtx\":1024", "\"defaultCtx\":64") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"upstreamCommit\":\"91cad51170dc346986eccefdc2dd33a9da36ead9\"",
                        "\"upstreamCommit\":\"main\"") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"upstreamRepo\":\"Qwen/Qwen2.5-1.5B-Instruct-GGUF\"",
                        "\"upstreamRepo\":\"no-slash\"") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"licenseSpdx\":\"Apache-2.0\"", "\"licenseSpdx\":\"\"") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"licenseUrl\":\"https://www.apache.org/licenses/LICENSE-2.0\"",
                        "\"licenseUrl\":\"http://www.apache.org/licenses/LICENSE-2.0\"") + "]");
        rejects("[" + entry("test-model", GOOD_SHA, GOOD_URL)
                .replace("\"displayName\":\"Test model\"", "\"displayName\":\"  \"") + "]");
    }

    @Test public void oneBrokenEntryRejectsAHealthyNeighbour() {
        String healthy = entry("good-model", GOOD_SHA, GOOD_URL);
        String broken = entry("bad-model", GOOD_SHA, "http://example.com/x.gguf");
        rejects("[" + healthy + "," + broken + "]");
        rejects("[" + broken + "," + healthy + "]");
    }

    @Test public void entryFromJsonRejectsMissingKeys() {
        try {
            CatalogEntry.fromJson(new JSONObject());
            fail("empty object must be rejected");
        } catch (Exception expected) {
            assertNotNull(expected);
        }
        try {
            CatalogEntry.fromJson(null);
            fail("null must be rejected");
        } catch (Exception expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
    }

    @Test public void catalogIsInertNoBehaviourIsAttached() throws Exception {
        // Guards the slice boundary: the catalog is data only. If a future change
        // wires a downloader, importer or provider to it, this test is where the
        // author must consciously revisit the "nothing calls it" claim.
        String json = shipped();
        JSONArray array = new JSONArray(json);
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.getJSONObject(i);
            assertFalse(obj.has("downloadOnStart"));
            assertFalse(obj.has("autoImport"));
            assertFalse(obj.has("enabledByDefault"));
        }
    }
}
