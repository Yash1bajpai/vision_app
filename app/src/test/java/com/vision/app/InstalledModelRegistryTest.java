package com.vision.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The models.json document: version, record list, and whole-document rejection.
 * org.json comes from the Android runtime, so these run under Robolectric.
 */
@RunWith(RobolectricTestRunner.class)
public class InstalledModelRegistryTest {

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

    static void rejects(String document) {
        try {
            InstalledModelRegistry.parse(document);
            fail("document should have been rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test public void roundTripPreservesRecordsAndOrder() {
        List<InstalledModel> models = Arrays.asList(llama(), qwen());
        List<InstalledModel> read = InstalledModelRegistry.parse(InstalledModelRegistry.toDocument(models));
        assertEquals(2, read.size());
        assertEquals(llama().id, read.get(0).id);
        assertEquals(llama().fileName, read.get(0).fileName);
        assertEquals(llama().sizeBytes, read.get(0).sizeBytes);
        assertEquals(qwen().id, read.get(1).id);
        assertEquals(qwen().sha256, read.get(1).sha256);
    }

    @Test public void emptyDocumentIsValid() {
        assertTrue(InstalledModelRegistry.parse(InstalledModelRegistry.toDocument(
                new ArrayList<InstalledModel>())).isEmpty());
        assertTrue(InstalledModelRegistry.parse("{\"version\":\"1\",\"models\":[]}").isEmpty());
    }

    @Test public void documentShapeIsChecked() {
        rejects(null);
        rejects("");
        rejects("not json");
        rejects("[]");
        rejects("\"a string\"");
        rejects("{}");
        rejects("{\"version\":\"1\"}");
        rejects("{\"version\":\"2\",\"models\":[]}");
        rejects("{\"version\":\"\",\"models\":[]}");
        rejects("{\"version\":1,\"models\":[]}");
        rejects("{\"version\":\"1\",\"models\":{}}");
        rejects("{\"version\":\"1\",\"models\":\"none\"}");
        rejects("{\"version\":\"1\",\"models\":[1]}");
        rejects("{\"version\":\"1\",\"models\":[\"model\"]}");
        rejects("{\"version\":\"1\",\"models\":[{}]}");
    }

    @Test public void oversizedDocumentIsRejected() {
        StringBuilder huge = new StringBuilder();
        huge.append("{\"version\":\"1\",\"models\":[");
        while (huge.length() <= InstalledModelRegistry.MAX_DOCUMENT_LENGTH) {
            huge.append(' ');
        }
        huge.append("]}");
        rejects(huge.toString());
    }

    @Test public void duplicateIdsAreRejected() throws Exception {
        JSONObject entry = qwen().toJson();
        String document = "{\"version\":\"1\",\"models\":[" + entry + "," + entry + "]}";
        rejects(document);
        List<InstalledModel> duplicated = Arrays.asList(qwen(), qwen());
        try {
            InstalledModelRegistry.toDocument(duplicated);
            fail("duplicate ids should not be writable");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("duplicate"));
        }
    }

    @Test public void oneBadRecordRejectsTheWholeDocumentInEitherOrder() throws Exception {
        String good = qwen().toJson().toString();
        JSONObject bad = llama().toJson();
        bad.put("source", "download");
        String badEntry = bad.toString();
        rejects("{\"version\":\"1\",\"models\":[" + good + "," + badEntry + "]}");
        rejects("{\"version\":\"1\",\"models\":[" + badEntry + "," + good + "]}");
    }

    @Test public void tooManyRecordsAreRejected() throws Exception {
        List<InstalledModel> many = new ArrayList<>();
        for (int i = 0; i < InstalledModelRegistry.MAX_MODELS + 1; i++) {
            many.add(model("model-" + i, "model-" + i + ".gguf", 2_000_000_000L));
        }
        try {
            InstalledModelRegistry.toDocument(many);
            fail("too many records should not be writable");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        StringBuilder document = new StringBuilder("{\"version\":\"1\",\"models\":[");
        for (int i = 0; i < many.size(); i++) {
            if (i > 0) document.append(',');
            document.append(many.get(i).toJson());
        }
        document.append("]}");
        rejects(document.toString());
    }

    @Test public void nullInputsAreRejected() {
        try {
            InstalledModelRegistry.toDocument(null);
            fail("null list should be rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            InstalledModelRegistry.toDocument(Arrays.asList(qwen(), null));
            fail("null record should be rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
