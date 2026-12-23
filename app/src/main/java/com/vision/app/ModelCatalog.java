package com.vision.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The bundled model catalog: pinned download targets and licence facts, nothing more.
 *
 * Fail-closed by construction. The whole catalog is rejected if it is oversized,
 * empty, not a JSON array of objects, contains an entry that fails
 * {@link CatalogEntry#validate()}, or repeats an id. Entries are never dropped
 * silently, so a broken pin can not hide behind a healthy neighbour.
 *
 * Nothing calls this yet. There is no downloader, importer, inference path or UI
 * attached to it, and no flag gates it because nothing can reach it.
 */
public final class ModelCatalog {
    /** Generous for two or three entries; anything larger is not this catalog. */
    public static final int MAX_JSON_LENGTH = 32 * 1024;
    public static final int MAX_ENTRIES = 16;

    private ModelCatalog() { }

    public static List<CatalogEntry> parse(String json) {
        if (json == null) throw new IllegalArgumentException("catalog is null");
        if (json.length() > MAX_JSON_LENGTH) throw new IllegalArgumentException("catalog is oversized");
        final JSONArray array;
        try {
            array = new JSONArray(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("catalog is not a JSON array", e);
        }
        if (array.length() == 0) throw new IllegalArgumentException("catalog is empty");
        if (array.length() > MAX_ENTRIES) throw new IllegalArgumentException("catalog has too many entries");
        List<CatalogEntry> entries = new ArrayList<>(array.length());
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj;
            try {
                obj = array.getJSONObject(i);
            } catch (Exception e) {
                throw new IllegalArgumentException("catalog entry " + i + " is not an object", e);
            }
            CatalogEntry entry;
            try {
                entry = CatalogEntry.fromJson(obj);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("catalog entry " + i + " is malformed", e);
            }
            if (!ids.add(entry.id)) {
                throw new IllegalArgumentException("duplicate catalog id: " + entry.id);
            }
            entries.add(entry);
        }
        return Collections.unmodifiableList(entries);
    }
}
