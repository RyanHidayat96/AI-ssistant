package com.aissistant.app.data;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Produces one portable, lossless debugging snapshot for a single chat session, backed by Rust {@code data.session_export}. */
public final class SessionExport {
    public static final String FORMAT = "ai-ssistant.session-export";
    public static final int SCHEMA_VERSION = 2;

    private SessionExport() { }

    public static JSONObject create(JSONObject session, JSONArray durableRuns,
                                    String packageName, String versionName, long exportedAtMs) {
        try {
            String raw = NativeCore.callString(
                    "data.session_export", "create",
                    session == null ? "{}" : session.toString(),
                    durableRuns == null ? "[]" : durableRuns.toString(),
                    packageName == null ? "" : packageName,
                    versionName == null ? "" : versionName,
                    exportedAtMs);
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    /** Compatibility exporter retained while v2 rollout is disabled. Importer already reads v1. */
    public static JSONObject createLegacy(JSONObject session, JSONArray durableRuns,
                                          String packageName, String versionName, long exportedAtMs) {
        try {
            String raw = NativeCore.callString(
                    "data.session_export", "createLegacy",
                    session == null ? "{}" : session.toString(),
                    durableRuns == null ? "[]" : durableRuns.toString(),
                    packageName == null ? "" : packageName,
                    versionName == null ? "" : versionName,
                    exportedAtMs);
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static String fileName(String title, long exportedAtMs) {
        String clean = sanitizeFileNameTitle(title);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date(exportedAtMs));
        return "ai-ssistant-" + clean + "-" + stamp + ".json";
    }

    public static String sanitizeFileNameTitle(String title) {
        return NativeCore.callString(
                "data.session_export", "sanitizeFileNameTitle", title == null ? "" : title);
    }

    /** Parses a portable bundle and validates v2 immutable payload hashes. */
    public static ImportBundle read(String raw) throws Exception {
        String resRaw = NativeCore.callString(
                "data.session_export", "read", raw == null ? "" : raw);
        JSONObject res = new JSONObject(resRaw);
        if (!res.optBoolean("ok", false)) {
            String err = res.optString("error", "Invalid export JSON");
            if ("iae".equals(res.optString("kind", ""))) {
                throw new IllegalArgumentException(err);
            }
            throw new JSONException(err);
        }
        JSONObject session = res.optJSONObject("session");
        JSONArray runs = res.optJSONArray("durable_runs");
        return new ImportBundle(
                session != null ? session : new JSONObject(),
                runs != null ? runs : new JSONArray(),
                res.optInt("schema_version", 1));
    }

    /** Derived only after JSON export exists; Markdown is never an import source. */
    public static String markdown(JSONObject bundle) {
        return NativeCore.callString(
                "data.session_export", "markdown",
                bundle == null ? "" : bundle.toString());
    }

    public static boolean isSensitiveExportKey(String key) {
        if (key == null) return false;
        return NativeCore.callBoolean(
                "data.session_export", "isSensitiveExportKey", key);
    }

    public static String sha256Hex(String value) {
        return NativeCore.callString(
                "data.session_export", "sha256Hex", value == null ? "" : value);
    }

    public static final class ImportBundle {
        public final JSONObject session;
        public final JSONArray durableRuns;
        public final int schemaVersion;
        ImportBundle(JSONObject session, JSONArray durableRuns, int schemaVersion) {
            this.session = session; this.durableRuns = durableRuns; this.schemaVersion = schemaVersion;
        }
    }
}
