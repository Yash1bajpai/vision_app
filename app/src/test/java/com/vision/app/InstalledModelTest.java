package com.vision.app;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

/**
 * The installed-model record and its field rules. org.json comes from the Android
 * runtime, so these run under Robolectric. No file system is touched.
 */
@RunWith(RobolectricTestRunner.class)
public class InstalledModelTest {

    static final String SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";

    static InstalledModel catalogModel() {
        return new InstalledModel("qwen2.5-1.5b-instruct-q4_k_m", "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117320736L, SHA, InstalledModel.SOURCE_CATALOG,
                "Apache-2.0", "chatml", 1_800_000_000_000L);
    }

    static void rejects(String id, String displayName, String fileName, long size, String sha,
            String source, String license, String template, long addedAt) {
        try {
            new InstalledModel(id, displayName, fileName, size, sha, source, license, template, addedAt);
            fail("record should have been rejected: " + id + " / " + fileName + " / " + size);
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
            assertTrue(expected.getMessage(), expected.getMessage().startsWith("invalid installed model field:"));
        }
    }

    @Test public void validCatalogRecordIsAccepted() {
        InstalledModel model = catalogModel();
        assertEquals("qwen2.5-1.5b-instruct-q4_k_m", model.id);
        assertEquals(1117320736L, model.sizeBytes);
        assertEquals(SHA, model.sha256);
        assertEquals(InstalledModel.SOURCE_CATALOG, model.source);
    }

    @Test public void importRecordWithoutPinnedHashIsAccepted() {
        InstalledModel imported = new InstalledModel("import-1800000000000", "My model",
                "import-1800000000000-my-model.gguf", 2_000_000_000L, null, InstalledModel.SOURCE_IMPORT,
                "custom", "chatml", 1_800_000_000_000L);
        assertNull(imported.sha256);
    }

    @Test public void idMustBeBoundedLowercaseCharset() {
        InstalledModel good = catalogModel();
        for (String bad : new String[] {"", "Qwen", "qwen model", "../qwen", "qwen/2", "-qwen",
                "q".repeat(65)}) {
            rejects(bad, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
        // A dot, dash and underscore are the only separators allowed.
        new InstalledModel("qwen-2.5_1b.q4", good.displayName, good.fileName, good.sizeBytes, good.sha256,
                good.source, good.licenseSpdx, good.templateHint, good.addedAtMillis);
    }

    @Test public void displayNameMustBePresentAndBounded() {
        InstalledModel good = catalogModel();
        for (String bad : new String[] {"", "   ", "x".repeat(81)}) {
            rejects(good.id, bad, good.fileName, good.sizeBytes, good.sha256, good.source,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
    }

    @Test public void fileNameMustBeABareGgufName() {
        InstalledModel good = catalogModel();
        for (String bad : new String[] {"", "model.bin", "model.gguf.part", "../model.gguf",
                "sub/model.gguf", "/data/model.gguf", "model.gguf\u0000", "x".repeat(97) + ".gguf"}) {
            rejects(good.id, good.displayName, bad, good.sizeBytes, good.sha256, good.source,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
    }

    @Test public void sizeMustBeWithinModelBounds() {
        InstalledModel good = catalogModel();
        for (long bad : new long[] {0L, -1L, InstalledModel.MIN_SIZE_BYTES - 1,
                InstalledModel.MAX_SIZE_BYTES + 1}) {
            rejects(good.id, good.displayName, good.fileName, bad, good.sha256, good.source,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
        new InstalledModel(good.id, good.displayName, good.fileName, InstalledModel.MIN_SIZE_BYTES,
                good.sha256, good.source, good.licenseSpdx, good.templateHint, good.addedAtMillis);
        new InstalledModel(good.id, good.displayName, good.fileName, InstalledModel.MAX_SIZE_BYTES,
                good.sha256, good.source, good.licenseSpdx, good.templateHint, good.addedAtMillis);
    }

    @Test public void hashMustBeLowercaseSha256OrAbsent() {
        InstalledModel good = catalogModel();
        for (String bad : new String[] {"", SHA.toUpperCase(java.util.Locale.ROOT), SHA.substring(1),
                SHA + "0", "not-a-hash"}) {
            rejects(good.id, good.displayName, good.fileName, good.sizeBytes, bad, good.source,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
    }

    @Test public void sourceMustBeCatalogOrImport() {
        InstalledModel good = catalogModel();
        for (String bad : new String[] {"", "download", "CATALOG", "catalog "}) {
            rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, bad,
                    good.licenseSpdx, good.templateHint, good.addedAtMillis);
        }
    }

    @Test public void licenceAndTemplateAndTimestampAreChecked() {
        InstalledModel good = catalogModel();
        rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                "", good.templateHint, good.addedAtMillis);
        rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                "Apache 2.0", good.templateHint, good.addedAtMillis);
        rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                good.licenseSpdx, "", good.addedAtMillis);
        rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                good.licenseSpdx, "mistral", good.addedAtMillis);
        rejects(good.id, good.displayName, good.fileName, good.sizeBytes, good.sha256, good.source,
                good.licenseSpdx, good.templateHint, 0L);
    }

    @Test public void jsonRoundTripKeepsEveryFieldIncludingAnAbsentHash() throws Exception {
        InstalledModel model = catalogModel();
        InstalledModel read = InstalledModel.fromJson(new JSONObject(model.toJson().toString()));
        assertEquals(model.id, read.id);
        assertEquals(model.displayName, read.displayName);
        assertEquals(model.fileName, read.fileName);
        assertEquals(model.sizeBytes, read.sizeBytes);
        assertEquals(model.sha256, read.sha256);
        assertEquals(model.source, read.source);
        assertEquals(model.licenseSpdx, read.licenseSpdx);
        assertEquals(model.templateHint, read.templateHint);
        assertEquals(model.addedAtMillis, read.addedAtMillis);

        InstalledModel imported = new InstalledModel("import-1800000000000", "My model",
                "import-1800000000000-my-model.gguf", 2_000_000_000L, null, InstalledModel.SOURCE_IMPORT,
                "custom", "chatml", 1_800_000_000_000L);
        InstalledModel importedRead = InstalledModel.fromJson(new JSONObject(imported.toJson().toString()));
        assertNull(importedRead.sha256);
    }

    @Test public void unknownOrMissingFieldsAreRejected() throws Exception {
        JSONObject good = catalogModel().toJson();
        JSONObject withExtra = new JSONObject(good.toString());
        withExtra.put("active", true);
        try {
            InstalledModel.fromJson(withExtra);
            fail("unknown field should have been rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("active"));
        }
        for (String key : new String[] {"id", "fileName", "sizeBytes", "sha256", "source",
                "licenseSpdx", "templateHint", "addedAtMillis"}) {
            JSONObject missing = new JSONObject(good.toString());
            missing.remove(key);
            try {
                InstalledModel.fromJson(missing);
                fail("missing " + key + " should have been rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(key));
            }
        }
    }

    @Test public void malformedTypesAreRejected() throws Exception {
        JSONObject good = catalogModel().toJson();
        good.put("sizeBytes", "not a number");
        try {
            InstalledModel.fromJson(good);
            fail("non-numeric size should have been rejected");
        } catch (Exception expected) {
            assertNotNull(expected);
        }
    }
}
