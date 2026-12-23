package com.vision.app;

import org.json.JSONObject;

/**
 * One pinned entry in the bundled model catalog.
 *
 * Every field that decides what gets downloaded, what it must hash to and under
 * which licence is required. An entry that does not satisfy {@link #validate()}
 * is rejected as a whole; nothing is repaired, defaulted or half-accepted.
 *
 * Nothing in the app reads this class yet: the catalog is data plus validation
 * only. No download, import, inference or UI is attached to it.
 */
public final class CatalogEntry {
    public static final long MIN_SIZE_BYTES = 1L << 20;          // 1 MiB
    public static final long MAX_SIZE_BYTES = 4L << 30;          // 4 GiB
    public static final int MIN_DEFAULT_CTX = 512;
    public static final int MAX_DEFAULT_CTX = 8192;

    public final String id;
    public final String displayName;
    public final String fileName;
    public final long sizeBytes;
    public final String sha256;
    public final String downloadUrl;
    public final String upstreamRepo;
    public final String upstreamCommit;
    public final String licenseSpdx;
    public final String licenseUrl;
    public final String templateHint;
    public final int defaultCtx;

    public CatalogEntry(
            String id,
            String displayName,
            String fileName,
            long sizeBytes,
            String sha256,
            String downloadUrl,
            String upstreamRepo,
            String upstreamCommit,
            String licenseSpdx,
            String licenseUrl,
            String templateHint,
            int defaultCtx) {
        this.id = id;
        this.displayName = displayName;
        this.fileName = fileName;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.downloadUrl = downloadUrl;
        this.upstreamRepo = upstreamRepo;
        this.upstreamCommit = upstreamCommit;
        this.licenseSpdx = licenseSpdx;
        this.licenseUrl = licenseUrl;
        this.templateHint = templateHint;
        this.defaultCtx = defaultCtx;
    }

    /** Every key is required; a missing or non-string key fails closed. */
    public static CatalogEntry fromJson(JSONObject obj) throws org.json.JSONException {
        if (obj == null) throw new IllegalArgumentException("entry is null");
        CatalogEntry entry = new CatalogEntry(
                obj.getString("id"),
                obj.getString("displayName"),
                obj.getString("fileName"),
                obj.getLong("sizeBytes"),
                obj.getString("sha256"),
                obj.getString("downloadUrl"),
                obj.getString("upstreamRepo"),
                obj.getString("upstreamCommit"),
                obj.getString("licenseSpdx"),
                obj.getString("licenseUrl"),
                obj.getString("templateHint"),
                obj.getInt("defaultCtx"));
        entry.validate();
        return entry;
    }

    /**
     * Rejects anything that would let the catalog point at an unpinned or
     * unsafe artifact. Throws IllegalArgumentException naming the field.
     */
    public void validate() {
        require(id != null && id.matches("[a-z0-9][a-z0-9._-]{0,63}"), "id");
        require(displayName != null && !displayName.trim().isEmpty()
                && displayName.length() <= 80, "displayName");
        // A bare file name only: no separators, no traversal, and it must be a GGUF.
        require(fileName != null && fileName.matches("[A-Za-z0-9._-]{1,96}\\.gguf"), "fileName");
        require(sizeBytes >= MIN_SIZE_BYTES && sizeBytes <= MAX_SIZE_BYTES, "sizeBytes");
        require(sha256 != null && sha256.matches("[0-9a-f]{64}"), "sha256");
        require(isHttpsUrl(downloadUrl), "downloadUrl");
        require(upstreamRepo != null && upstreamRepo.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+"), "upstreamRepo");
        require(upstreamCommit != null && upstreamCommit.matches("[0-9a-f]{40}"), "upstreamCommit");
        require(licenseSpdx != null && licenseSpdx.matches("[A-Za-z0-9.+-]{1,40}"), "licenseSpdx");
        require(isHttpsUrl(licenseUrl), "licenseUrl");
        require("chatml".equals(templateHint) || "llama3".equals(templateHint), "templateHint");
        require(defaultCtx >= MIN_DEFAULT_CTX && defaultCtx <= MAX_DEFAULT_CTX, "defaultCtx");
    }

    private static void require(boolean condition, String field) {
        if (!condition) throw new IllegalArgumentException("invalid catalog field: " + field);
    }

    private static boolean isHttpsUrl(String value) {
        if (value == null || value.length() > 512) return false;
        try {
            java.net.URI uri = new java.net.URI(value);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null && !uri.getHost().isEmpty()
                    && uri.getUserInfo() == null;
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }
}
