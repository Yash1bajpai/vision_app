package com.vision.app;

import java.util.Locale;
import java.util.Map;

/**
 * Local explicit values only: an optional response_style enum and an optional preferred name.
 * Never supplies model input, recipients, action authority or conversation history.
 *
 * Record schema 2 (schema 1 records are read and upgraded, never rejected):
 * {"version":"2","enabled":"true","response_style":"","style_saved_at":"0",
 *  "style_expires_at":"0","preferred_name":"","name_saved_at":"0",
 *  "name_expires_at":"0","observed_at":"0"}
 *
 * Each stored value carries its own save and expiry timestamps so forgetting or
 * expiring one value never shortens the other's retention.
 */
public final class SavedPreferenceMemory {
    public static final long TTL_MILLIS = 30L * 24 * 60 * 60 * 1000;
    public static final int MAX_NAME_LENGTH = 32;
    static final int MAX_RECORD_LENGTH = 512;
    interface Storage {
        String read() throws Exception;
        void write(String record) throws Exception;
        void clear() throws Exception;
    }
    private final Storage storage;
    private boolean enabled;
    private String style;
    private long styleSavedAt, styleExpiresAt;
    private String name;
    private long nameSavedAt, nameExpiresAt;
    private long observedAt;
    private boolean failed;

    SavedPreferenceMemory(Storage storage) { this.storage = storage; }

    private void reset() {
        enabled = false;
        style = null; styleSavedAt = styleExpiresAt = 0;
        name = null; nameSavedAt = nameExpiresAt = 0;
        observedAt = 0;
    }
    private boolean failure() {
        reset(); failed = true;
        try { storage.clear(); } catch (Exception ignored) { /* no value is usable */ }
        return false;
    }
    private static long timestamp(String value) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,15}")) throw new IllegalArgumentException();
        return Long.parseLong(value);
    }
    /**
     * Accepts letters with single spaces, hyphens, apostrophes or full stops.
     * Anything else (digits, quotes, control characters, instruction-like text
     * with digits or symbols) is rejected rather than stored.
     */
    static String normalizeName(String raw) {
        if (raw == null) return null;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            // Control characters (newlines, tabs, escapes) are rejected before any collapsing,
            // so multi-line or injected input never becomes a stored name.
            if (ch < 0x20 || ch == 0x7f) return null;
        }
        String value = raw.trim().replaceAll("\\s+", " ");
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH) return null;
        if (!value.matches("[\\p{L}](?:[\\p{L} .'\\-]*[\\p{L}])?")) return null;
        return value;
    }
    private static boolean validFact(String value, long saved, long expiry, long seen) {
        if (value.isEmpty()) return saved == 0 && expiry == 0;
        if (saved > Long.MAX_VALUE - TTL_MILLIS || expiry != saved + TTL_MILLIS) return false;
        return seen >= saved;
    }
    private String record() {
        return "{\"version\":\"2\",\"enabled\":\"true\",\"response_style\":\""
                + (style == null ? "" : style) + "\",\"style_saved_at\":\"" + styleSavedAt
                + "\",\"style_expires_at\":\"" + styleExpiresAt + "\",\"preferred_name\":\""
                + (name == null ? "" : name) + "\",\"name_saved_at\":\"" + nameSavedAt
                + "\",\"name_expires_at\":\"" + nameExpiresAt + "\",\"observed_at\":\""
                + observedAt + "\"}";
    }
    private boolean write() {
        try { storage.write(record()); failed = false; return true; }
        catch (Exception e) { return failure(); }
    }
    private boolean refresh(long now) {
        if (failed) return false;
        if (now < 0 || now > Long.MAX_VALUE - TTL_MILLIS) return failure();
        try {
            String raw = storage.read();
            if (raw == null) { reset(); return !failed; }
            if (raw.length() > MAX_RECORD_LENGTH) return failure();
            Map<String, String> r = StrictJson.parseObject(raw);
            if (r == null || !"true".equals(r.get("enabled"))) return failure();
            String version = r.get("version");
            boolean legacy;
            if (r.size() == 9 && "2".equals(version)) legacy = false;
            else if (r.size() == 6 && "1".equals(version)) legacy = true;
            else return failure();
            if (!r.containsKey("response_style") || !r.containsKey("observed_at")) return failure();
            if (!legacy && (!r.containsKey("preferred_name") || !r.containsKey("style_saved_at")
                    || !r.containsKey("style_expires_at") || !r.containsKey("name_saved_at")
                    || !r.containsKey("name_expires_at"))) return failure();
            if (legacy && (!r.containsKey("saved_at") || !r.containsKey("expires_at"))) return failure();
            long seen = timestamp(r.get("observed_at"));
            if (seen > now) return failure();
            String styleValue = r.get("response_style");
            String nameValue = legacy ? "" : r.get("preferred_name");
            if (styleValue == null || nameValue == null) return failure();
            long styleSaved = timestamp(legacy ? r.get("saved_at") : r.get("style_saved_at"));
            long styleExpiry = timestamp(legacy ? r.get("expires_at") : r.get("style_expires_at"));
            long nameSaved = legacy ? 0 : timestamp(r.get("name_saved_at"));
            long nameExpiry = legacy ? 0 : timestamp(r.get("name_expires_at"));
            if (!validFact(styleValue, styleSaved, styleExpiry, seen)) return failure();
            if (!validFact(nameValue, nameSaved, nameExpiry, seen)) return failure();
            if (!styleValue.isEmpty() && !"concise".equals(styleValue) && !"standard".equals(styleValue)) return failure();
            if (!nameValue.isEmpty() && !nameValue.equals(normalizeName(nameValue))) return failure();
            enabled = true;
            style = styleValue.isEmpty() ? null : styleValue;
            styleSavedAt = styleSaved; styleExpiresAt = styleExpiry;
            name = nameValue.isEmpty() ? null : nameValue;
            nameSavedAt = nameSaved; nameExpiresAt = nameExpiry;
            observedAt = seen;
            boolean expired = false;
            if (style != null && now >= styleExpiresAt) { style = null; styleSavedAt = styleExpiresAt = 0; expired = true; }
            if (name != null && now >= nameExpiresAt) { name = null; nameSavedAt = nameExpiresAt = 0; expired = true; }
            // Persist the high-water clock and any upgrade or expiry, not a new retention period.
            if (legacy || expired || now != seen) { observedAt = now; return write(); }
            failed = false;
            return true;
        } catch (Exception e) { return failure(); }
    }
    private String unavailable() {
        return "SAVED PREFERENCE MEMORY UNAVAILABLE\n\nNo saved value will be used. Encrypted storage, record or clock validation failed. Enable again to retry, or use 60-second session preference memory.";
    }
    private static final String CONTROL_NOT_SAVED =
            "PREFERENCE NOT SAVED\n\nOnly save preference response_style concise or standard, remember my name is <name>, "
                    + "or save preference preferred_name <name> is supported. No free-text memory, recipients, approvals or tool results.";

    public String handle(String command, long now) {
        if (command == null) return null;
        String trimmed = command.trim();
        String c = trimmed.toLowerCase(Locale.ROOT);
        boolean control = c.startsWith("enable saved preference") || c.startsWith("disable saved preference")
                || c.startsWith("show saved preferences") || c.startsWith("clear saved preferences")
                || c.startsWith("forget saved preference") || c.startsWith("save preference")
                || c.startsWith("remember my name is") || c.equals("forget my name");
        if (!control) return null;
        if (c.equals("disable saved preference memory")) return disable();
        if (c.equals("enable saved preference memory") && failed) {
            try { storage.clear(); reset(); failed = false; }
            catch (Exception e) { return unavailable(); }
        }
        if (!refresh(now) && !c.equals("enable saved preference memory")) return unavailable();
        if (c.equals("enable saved preference memory")) {
            if (now < 0 || now > Long.MAX_VALUE - TTL_MILLIS) return unavailable();
            // Enabling does not copy a session value or renew an existing saved record.
            if (!enabled) { enabled = true; style = null; styleSavedAt = styleExpiresAt = 0; name = null; nameSavedAt = nameExpiresAt = 0; observedAt = now; }
            return write() ? "SAVED PREFERENCE MEMORY ON\n\nSeparate device opt-in. Only response_style concise/standard and an optional preferred name; encrypted locally for 30 days from each explicit save. No chat history, model input or action approvals. No session value copied.\nUse save preference response_style concise (or standard), or remember my name is <name>. View: show preferences. Delete: forget preference response_style, forget my name, or clear preferences. Disable: disable saved preference memory. Cloud keys are separate."
                    : unavailable();
        }
        if (c.equals("show saved preferences")) return inspect(now);
        if (c.equals("clear saved preferences")) return clear(now);
        if (c.equals("forget saved preference response_style")) return clearStyle(now);
        if (c.equals("forget my name") || c.equals("forget saved preference preferred_name")) return clearName(now);
        if (c.equals("save preference response_style concise") || c.equals("save preference response_style standard")) {
            if (!enabled) return "SAVED PREFERENCE MEMORY OFF\n\nType enable saved preference memory first. Session preferences are not copied.";
            if (now < 0 || now > Long.MAX_VALUE - TTL_MILLIS) return unavailable();
            style = c.endsWith(" concise") ? "concise" : "standard";
            styleSavedAt = observedAt = now; styleExpiresAt = now + TTL_MILLIS;
            return write() ? "PREFERENCE SAVED ON DEVICE\n\nresponse_style = " + style
                    + "\nEncrypted locally; expires " + date(styleExpiresAt) + ". Reads and restarts do not extend expiry. Battery/network/time wording only."
                    : unavailable();
        }
        if (c.startsWith("remember my name is") || c.startsWith("save preference preferred_name")) {
            if (!enabled) return "SAVED PREFERENCE MEMORY OFF\n\nType enable saved preference memory first. Session values are not copied.";
            if (now < 0 || now > Long.MAX_VALUE - TTL_MILLIS) return unavailable();
            String prefix = c.startsWith("remember my name is") ? "remember my name is" : "save preference preferred_name";
            String candidate = normalizeName(trimmed.substring(prefix.length()));
            if (candidate == null) return "NAME NOT SAVED\n\nUse letters with spaces, hyphens, apostrophes or full stops, up to "
                    + MAX_NAME_LENGTH + " characters. Nothing was stored.";
            name = candidate; nameSavedAt = observedAt = now; nameExpiresAt = now + TTL_MILLIS;
            return write() ? "NAME SAVED ON DEVICE\n\npreferred_name = " + name
                    + "\nEncrypted locally; expires " + date(nameExpiresAt) + ". Used only for the greeting on this device. No chat history, model input or approvals."
                    : unavailable();
        }
        return CONTROL_NOT_SAVED;
    }
    private static String date(long timestamp) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.ROOT);
        return f.format(new java.util.Date(timestamp));
    }
    public String inspect(long now) {
        if (!refresh(now)) return unavailable();
        return "SAVED DEVICE PREFERENCES\n\nMemory: " + (enabled ? "on" : "off")
                + "\nStorage: local encrypted only\nresponse_style: " + (style == null ? "not set" : style)
                + "\npreferred_name: " + (name == null ? "not set" : name)
                + "\nresponse_style expiry: " + (style == null ? "none" : date(styleExpiresAt))
                + "\npreferred_name expiry: " + (name == null ? "none" : date(nameExpiresAt))
                + "\n30 days from each explicit save; reads/restarts do not extend. Greeting wording only for the name. No model input or action approvals. Cloud keys unchanged.";
    }
    public String failureNotice() { return failed ? "\n\n" + unavailable() : ""; }
    public String style(long now) { return refresh(now) && enabled ? style : null; }
    /** Stored name after a full validation pass; null when unset, disabled, expired or failed. */
    public String preferredName(long now) { return refresh(now) && enabled ? name : null; }
    public String clearStyle(long now) {
        if (!refresh(now)) return unavailable();
        style = null; styleSavedAt = styleExpiresAt = 0; observedAt = now;
        if (enabled && !write()) return unavailable();
        return "SAVED PREFERENCE CLEARED\n\nresponse_style removed; saved opt-in and preferred_name unchanged. Cloud keys unchanged.";
    }
    public String clearName(long now) {
        if (!refresh(now)) return unavailable();
        name = null; nameSavedAt = nameExpiresAt = 0; observedAt = now;
        if (enabled && !write()) return unavailable();
        return "SAVED NAME CLEARED\n\npreferred_name removed; saved opt-in and response_style unchanged. Cloud keys unchanged.";
    }
    public String clear(long now) {
        if (!refresh(now)) return unavailable();
        style = null; styleSavedAt = styleExpiresAt = 0;
        name = null; nameSavedAt = nameExpiresAt = 0; observedAt = now;
        if (enabled && !write()) return unavailable();
        return "SAVED PREFERENCES CLEARED\n\nresponse_style and preferred_name removed; saved opt-in unchanged. Cloud keys unchanged.";
    }
    public String disable() {
        reset();
        try { storage.clear(); failed = false;
            return "SAVED PREFERENCE MEMORY OFF\n\nSaved values and opt-in deleted. Cloud keys unchanged.";
        } catch (Exception e) { failure(); return unavailable(); }
    }
}
