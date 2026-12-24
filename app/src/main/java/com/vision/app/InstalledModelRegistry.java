package com.vision.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The {@code models.json} document: a schema version and the installed records.
 *
 * Fail-closed like the catalog. The whole document is rejected if it is oversized,
 * not an object, carries a version this code does not write, has no models array,
 * holds an element that is not an object, repeats an id, or contains one record
 * that fails {@link InstalledModel}. A rejected document yields no records at all:
 * a partially readable file is never half-applied, because acting on a subset of
 * the installed models would misreport what is on disk.
 *
 * Nothing in the app reads this class yet.
 */
public final class InstalledModelRegistry {
    public static final String VERSION = "1";
    public static final int MAX_DOCUMENT_LENGTH = 64 * 1024;
    public static final int MAX_MODELS = 16;

    private InstalledModelRegistry() { }

    public static String toDocument(List<InstalledModel> models) {
        if (models == null) throw new IllegalArgumentException("models are null");
        if (models.size() > MAX_MODELS) throw new IllegalArgumentException("too many installed models");
        JSONArray array = new JSONArray();
        Set<String> ids = new HashSet<>();
        for (InstalledModel model : models) {
            if (model == null) throw new IllegalArgumentException("installed model is null");
            if (!ids.add(model.id)) throw new IllegalArgumentException("duplicate installed model id: " + model.id);
            try {
                array.put(model.toJson());
            } catch (JSONException e) {
                throw new IllegalArgumentException("installed model could not be written: " + model.id, e);
            }
        }
        JSONObject document = new JSONObject();
        try {
            document.put("version", VERSION);
            document.put("models", array);
        } catch (JSONException e) {
            throw new IllegalArgumentException("installed model document could not be written", e);
        }
        return document.toString();
    }

    public static List<InstalledModel> parse(String document) {
        if (document == null) throw new IllegalArgumentException("models document is null");
        if (document.length() > MAX_DOCUMENT_LENGTH) {
            throw new IllegalArgumentException("models document is oversized");
        }
        final JSONObject root;
        try {
            root = new JSONObject(document);
        } catch (Exception e) {
            throw new IllegalArgumentException("models document is not a JSON object", e);
        }
        // A string only: a numeric 1 is not this schema, and org.json would coerce it.
        final Object version;
        try {
            version = root.get("version");
        } catch (Exception e) {
            throw new IllegalArgumentException("models document has no version", e);
        }
        if (!(version instanceof String) || !VERSION.equals(version)) {
            throw new IllegalArgumentException("unsupported models document version");
        }
        final JSONArray array;
        try {
            array = root.getJSONArray("models");
        } catch (Exception e) {
            throw new IllegalArgumentException("models document has no models array", e);
        }
        if (array.length() > MAX_MODELS) {
            throw new IllegalArgumentException("models document has too many records");
        }
        List<InstalledModel> models = new ArrayList<>(array.length());
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj;
            try {
                obj = array.getJSONObject(i);
            } catch (Exception e) {
                throw new IllegalArgumentException("installed model " + i + " is not an object", e);
            }
            InstalledModel model;
            try {
                model = InstalledModel.fromJson(obj);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("installed model " + i + " is malformed", e);
            }
            if (!ids.add(model.id)) {
                throw new IllegalArgumentException("duplicate installed model id: " + model.id);
            }
            models.add(model);
        }
        return Collections.unmodifiableList(models);
    }
}
