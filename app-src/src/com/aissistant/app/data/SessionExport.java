package com.aissistant.app.data;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Produces one portable, lossless debugging snapshot for a single chat session. */
public final class SessionExport {
    public static final String FORMAT = "ai-ssistant.session-export";
    public static final int SCHEMA_VERSION = 2;

    private SessionExport() { }

    public static JSONObject create(JSONObject session, JSONArray durableRuns,
                                    String packageName, String versionName, long exportedAtMs) {
        JSONObject out = new JSONObject();
        try {
            JSONObject sessionCopy = redactObject(copyObject(session));
            JSONArray runsCopy = redactArray(copyArray(durableRuns));
            JSONArray orderedEvents = orderedEvents(sessionCopy);
            JSONArray evidenceIndex = evidenceIndex(runsCopy);
            JSONObject hashes = new JSONObject().put("algorithm", "SHA-256")
                    .put("session", sha256(sessionCopy.toString()))
                    .put("durable_runs", sha256(runsCopy.toString()))
                    .put("ordered_events", sha256(orderedEvents.toString()));
            JSONObject manifest = new JSONObject().put("format", FORMAT)
                    .put("schema_version", SCHEMA_VERSION).put("exported_at_ms", exportedAtMs)
                    .put("app", new JSONObject().put("package", safe(packageName)).put("version", safe(versionName)))
                    .put("hashes", hashes)
                    .put("limitations", new JSONArray().put("Credential-like values are redacted.")
                            .put("External files and raw evidence paths are references, not copied artifacts.")
                            .put("Truncated journal fields remain marked as truncated."));
            out.put("format", FORMAT);
            out.put("schema_version", SCHEMA_VERSION);
            out.put("exported_at_ms", exportedAtMs);
            out.put("app", manifest.getJSONObject("app"));
            out.put("manifest", manifest);
            out.put("session", sessionCopy);
            out.put("durable_runs", runsCopy);
            out.put("ordered_events", orderedEvents);
            out.put("evidence_index", evidenceIndex);
            out.put("truncation_markers", truncationMarkers(sessionCopy, runsCopy));
            out.put("bubble_count", sessionCopy.optJSONArray("bubbles") == null
                    ? 0 : sessionCopy.optJSONArray("bubbles").length());
            out.put("run_count", runsCopy.length());
            out.put("scope", "Complete saved transcript and retained durable task records, including user, assistant, progress, command, tool-output, plan, evidence, recovery fields, and ordered event references.");
            out.put("privacy", "Provider configuration, API keys, app-lock material, and credential-like values are excluded or redacted.");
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

    /** Parses a portable bundle and validates v2 immutable payload hashes. */
    public static ImportBundle read(String raw) throws Exception {
        JSONObject bundle = new JSONObject(raw == null ? "" : raw);
        if (!FORMAT.equals(bundle.optString("format", ""))) throw new IllegalArgumentException("Unsupported export format");
        int version = bundle.optInt("schema_version", 1);
        JSONObject session = copyObject(bundle.optJSONObject("session"));
        JSONArray runs = copyArray(bundle.optJSONArray("durable_runs"));
        if (version >= 2) {
            JSONObject manifest = bundle.optJSONObject("manifest");
            JSONObject hashes = manifest == null ? null : manifest.optJSONObject("hashes");
            JSONArray events = copyArray(bundle.optJSONArray("ordered_events"));
            if (hashes == null || !sha256(session.toString()).equals(hashes.optString("session", ""))
                    || !sha256(runs.toString()).equals(hashes.optString("durable_runs", ""))
                    || !sha256(events.toString()).equals(hashes.optString("ordered_events", ""))
                    || !validChronology(session, events)) {
                throw new IllegalArgumentException("Export integrity check failed");
            }
        }
        return new ImportBundle(session, runs, version);
    }

    /** Derived only after JSON export exists; Markdown is never an import source. */
    public static String markdown(JSONObject bundle) {
        if (bundle == null) return "# AI-ssistant session export\n\nInvalid bundle.";
        JSONObject session = bundle.optJSONObject("session");
        JSONArray events = bundle.optJSONArray("ordered_events");
        StringBuilder out = new StringBuilder("# AI-ssistant session export\n\n");
        out.append("- Schema: ").append(bundle.optInt("schema_version", 1)).append('\n');
        out.append("- Session: ").append(session == null ? "" : session.optString("title", "")).append('\n');
        out.append("- Events: ").append(events == null ? 0 : events.length()).append("\n\n## Timeline\n");
        if (events != null) for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event != null) out.append("- `").append(event.optString("event_id", ""))
                    .append("` ").append(event.optString("role", "note")).append('\n');
        }
        return out.toString();
    }

    private static JSONArray orderedEvents(JSONObject session) {
        JSONArray events = new JSONArray();
        JSONArray bubbles = session.optJSONArray("bubbles");
        if (bubbles == null) return events;
        for (int i = 0; i < bubbles.length(); i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null) continue;
            try {
                events.put(new JSONObject().put("event_id", "bubble:" + i).put("sequence", i)
                        .put("role", bubble.optString("role", "note")).put("timestamp_ms", bubble.optLong("t", 0L))
                        .put("payload_ref", "session.bubbles[" + i + "]"));
            } catch (Throwable ignored) { }
        }
        return events;
    }

    private static JSONArray evidenceIndex(JSONArray runs) {
        JSONArray index = new JSONArray();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            JSONObject task = run.optJSONObject("task_run");
            JSONArray evidence = run.optJSONArray("evidence");
            if (evidence == null) continue;
            for (int j = 0; j < evidence.length(); j++) {
                JSONObject item = evidence.optJSONObject(j);
                if (item != null) try {
                    index.put(new JSONObject().put("run_id", task == null ? "" : task.optString("run_id", ""))
                            .put("evidence_id", item.optString("evidence_id", "")).put("sha256", item.optString("sha256", ""))
                            .put("relation", item.optString("relation", "")).put("payload_ref", "durable_runs[" + i + "].evidence[" + j + "]"));
                } catch (Throwable ignored) { }
            }
        }
        return index;
    }

    /** Event references are immutable transcript positions, never inferred from display order. */
    private static boolean validChronology(JSONObject session, JSONArray events) {
        JSONArray bubbles = session.optJSONArray("bubbles");
        int count = bubbles == null ? 0 : bubbles.length();
        if (events == null || events.length() != count) return false;
        for (int i = 0; i < count; i++) {
            JSONObject event = events.optJSONObject(i);
            JSONObject bubble = bubbles.optJSONObject(i);
            if (event == null || bubble == null || event.optInt("sequence", -1) != i
                    || !("bubble:" + i).equals(event.optString("event_id", ""))
                    || !("session.bubbles[" + i + "]").equals(event.optString("payload_ref", ""))
                    || !bubble.optString("role", "note").equals(event.optString("role", "note"))) return false;
        }
        return true;
    }

    private static JSONArray truncationMarkers(JSONObject session, JSONArray runs) {
        JSONArray out = new JSONArray();
        scanMarkers(session, "session", out); scanMarkers(runs, "durable_runs", out);
        return out;
    }

    private static void scanMarkers(Object value, String path, JSONArray out) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) { String key = keys.next(); scanMarkers(object.opt(key), path + "." + key, out); }
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) scanMarkers(array.opt(i), path + "[" + i + "]", out);
        } else if (value instanceof String && ((String) value).contains("[too large to log]")) out.put(path);
    }

    private static JSONObject redactObject(JSONObject input) {
        JSONObject out = new JSONObject();
        java.util.Iterator<String> keys = input.keys();
        while (keys.hasNext()) {
            String key = keys.next(); Object value = input.opt(key);
            try {
                if (key.toLowerCase(Locale.US).matches(".*(?:api.?key|password|secret|token|credential|draft).*")) out.put(key, "[REDACTED]");
                else if (value instanceof JSONObject) out.put(key, redactObject((JSONObject) value));
                else if (value instanceof JSONArray) out.put(key, redactArray((JSONArray) value));
                else if (value instanceof String) out.put(key, UntrustedDataBoundary.redactSensitiveData((String) value));
                else out.put(key, value);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static JSONArray redactArray(JSONArray input) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < input.length(); i++) {
            Object value = input.opt(i);
            if (value instanceof JSONObject) out.put(redactObject((JSONObject) value));
            else if (value instanceof JSONArray) out.put(redactArray((JSONArray) value));
            else if (value instanceof String) out.put(UntrustedDataBoundary.redactSensitiveData((String) value));
            else out.put(value);
        }
        return out;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (Throwable ignored) { return ""; }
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

    public static final class ImportBundle {
        public final JSONObject session;
        public final JSONArray durableRuns;
        public final int schemaVersion;
        ImportBundle(JSONObject session, JSONArray durableRuns, int schemaVersion) {
            this.session = session; this.durableRuns = durableRuns; this.schemaVersion = schemaVersion;
        }
    }
}
