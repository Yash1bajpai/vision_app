package com.vision.app;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One installed on-device model, as recorded in {@code models.json}.
 *
 * A record is metadata only: which file, how large it is, what it must hash to,
 * where it came from and which chat template it expects. It carries no runtime
 * state (nothing here says a model is loaded) and grants nothing.
 *
 * Fail-closed by construction. Every field is checked in the constructor and an
 * invalid record cannot exist, so a store can never publish one. The field rules
 * are the catalog's rules where the fields overlap, so a record written from a
 * catalog entry validates against the same expectations.
 *
 * Nothing in the app reads this class yet.
 */
public final class InstalledModel {
    public static final String SOURCE_CATALOG = "catalog";
    public static final String SOURCE_IMPORT = "import";
    public static final long MIN_SIZE_BYTES = 1L << 20;          // 1 MiB
    public static final long MAX_SIZE_BYTES = 4L << 30;          // 4 GiB
    public static final int MAX_DISPLAY_NAME_LENGTH = 80;

    private static final Set<String> KEYS = new LinkedHashSet<>(java.util.Arrays.asList(
            "id", "displayName", "fileName", "sizeBytes", "sha256", "source",
            "licenseSpdx", "templateHint", "addedAtMillis"));

    public final String id;
    public final String displayName;
    public final String fileName;
    public final long sizeBytes;
    /** Lowercase sha256 of the artifact, or null for a user import whose hash is not pinned. */
    public final String sha256;
    public final String source;
    public final String licenseSpdx;
    public final String templateHint;
    public final long addedAtMillis;

    public InstalledModel(
            String id,
            String displayName,
            String fileName,
            long sizeBytes,
            String sha256,
            String source,
            String licenseSpdx,
            String templateHint,
            long addedAtMillis) {
        this.id = id;
        this.displayName = displayName;
        this.fileName = fileName;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.source = source;
        this.licenseSpdx = licenseSpdx;
        this.templateHint = templateHint;
        this.addedAtMillis = addedAtMillis;
        validate();
    }

    /** Rejects anything that would make the record unusable or unsafe to act on. */
    private void validate() {
        require(id != null && id.matches("[a-z0-9][a-z0-9._-]{0,63}"), "id");
        require(displayName != null && !displayName.trim().isEmpty()
                && displayName.length() <= MAX_DISPLAY_NAME_LENGTH, "displayName");
        require(isValidFileName(fileName), "fileName");
        require(sizeBytes >= MIN_SIZE_BYTES && sizeBytes <= MAX_SIZE_BYTES, "sizeBytes");
        require(sha256 == null || sha256.matches("[0-9a-f]{64}"), "sha256");
        require(SOURCE_CATALOG.equals(source) || SOURCE_IMPORT.equals(source), "source");
        require(licenseSpdx != null && licenseSpdx.matches("[A-Za-z0-9.+-]{1,40}"), "licenseSpdx");
        require("chatml".equals(templateHint) || "llama3".equals(templateHint), "templateHint");
        require(addedAtMillis > 0, "addedAtMillis");
    }

    private static void require(boolean condition, String field) {
        if (!condition) throw new IllegalArgumentException("invalid installed model field: " + field);
    }

    /**
     * A bare file name only: no separators, no traversal, and it must be a GGUF.
     * Shared with the staging path so a name that can be recorded is also the only
     * kind of name that can be written into the models directory.
     */
    static boolean isValidFileName(String fileName) {
        return fileName != null && fileName.matches("[A-Za-z0-9._-]{1,96}\\.gguf");
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("displayName", displayName);
        obj.put("fileName", fileName);
        obj.put("sizeBytes", sizeBytes);
        obj.put("sha256", sha256 == null ? JSONObject.NULL : sha256);
        obj.put("source", source);
        obj.put("licenseSpdx", licenseSpdx);
        obj.put("templateHint", templateHint);
        obj.put("addedAtMillis", addedAtMillis);
        return obj;
    }

    /**
     * Every key is required and unknown keys are rejected, so a record written by
     * a different schema cannot be read as if it were this one.
     */
    public static InstalledModel fromJson(JSONObject obj) throws JSONException {
        if (obj == null) throw new IllegalArgumentException("installed model is null");
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown installed model field: " + key);
            }
        }
        for (String key : KEYS) {
            if (!obj.has(key)) {
                throw new IllegalArgumentException("missing installed model field: " + key);
            }
        }
        String sha = obj.isNull("sha256") ? null : obj.getString("sha256");
        return new InstalledModel(
                obj.getString("id"),
                obj.getString("displayName"),
                obj.getString("fileName"),
                obj.getLong("sizeBytes"),
                sha,
                obj.getString("source"),
                obj.getString("licenseSpdx"),
                obj.getString("templateHint"),
                obj.getLong("addedAtMillis"));
    }

    @Override public String toString() {
        return "InstalledModel{" + id + ", " + fileName + ", " + sizeBytes + " bytes, " + source + "}";
    }
}
