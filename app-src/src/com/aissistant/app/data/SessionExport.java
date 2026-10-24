package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Produces one portable, lossless debugging snapshot for a single chat session. */
public final class SessionExport {
    public static final String FORMAT = "ai-ssistant.session-export";
    public static final int SCHEMA_VERSION = 1;

    private SessionExport() { }

    public static JSONObject create(JSONObject session, JSONArray durableRuns,
                                    String packageName, String versionName, long exportedAtMs) {
        JSONObject out = new JSONObject();
        try {
            JSONObject sessionCopy = copyObject(session);
            JSONArray runsCopy = copyArray(durableRuns);
            out.put("format", FORMAT);
            out.put("schema_version", SCHEMA_VERSION);
            out.put("exported_at_ms", exportedAtMs);
            out.put("app", new JSONObject().put("package", safe(packageName))
                    .put("version", safe(versionName)));
            out.put("session", sessionCopy);
            out.put("durable_runs", runsCopy);
            out.put("bubble_count", sessionCopy.optJSONArray("bubbles") == null
                    ? 0 : sessionCopy.optJSONArray("bubbles").length());
            out.put("run_count", runsCopy.length());
            out.put("scope", "Complete saved chat transcript and retained durable task records, including user, assistant, progress, command, tool-output, plan, evidence, and recovery fields.");
            out.put("privacy", "Provider configuration, API keys, and app-lock material are not exported.");
        } catch (Throwable ignored) { }
        return out;
    }

    public static String fileName(String title, long exportedAtMs) {
        String clean = safe(title).replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("_+", "_");
        if (clean.isEmpty()) clean = "session";
        if (clean.length() > 48) clean = clean.substring(0, 48);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date(exportedAtMs));
        return "ai-ssistant-" + clean + "-" + stamp + ".json";
    }

    private static JSONObject copyObject(JSONObject value) {
        try { return value == null ? new JSONObject() : new JSONObject(value.toString()); }
        catch (Throwable ignored) { return new JSONObject(); }
    }

    private static JSONArray copyArray(JSONArray value) {
        try { return value == null ? new JSONArray() : new JSONArray(value.toString()); }
        catch (Throwable ignored) { return new JSONArray(); }
    }

    private static String safe(String value) { return value == null ? "" : value.trim(); }
}
