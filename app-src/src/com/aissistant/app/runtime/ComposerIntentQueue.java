package com.aissistant.app.runtime;

import com.aissistant.app.data.SessionMetadata;
import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code runtime-orchestrator-rs} durable composer intent queue.
 */
public final class ComposerIntentQueue {
    private static final String KEY = "composer_intents";

    private ComposerIntentQueue() { }

    public static synchronized boolean enqueue(JSONObject session, ComposerIntent intent) {
        if (session == null || intent == null) return false;
        JSONArray entries = entries(session);
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueEnqueue",
                entries.toString(), intent.toJson().toString());
        try {
            JSONObject res = new JSONObject(raw);
            boolean accepted = res.optBoolean("accepted", false);
            if (accepted) writeEntries(session, res.optJSONArray("entries"));
            return accepted;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static synchronized ComposerIntent dispatch(JSONObject session, String intentId) {
        if (session == null) return null;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueDispatch",
                entries(session).toString(), intentId);
        return handleDispatchResult(session, raw);
    }

    public static synchronized ComposerIntent dispatchNext(JSONObject session) {
        if (session == null) return null;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueDispatchNext",
                entries(session).toString());
        return handleDispatchResult(session, raw);
    }

    public static synchronized boolean acknowledge(JSONObject session, String intentId) {
        return transition(session, intentId, ComposerIntent.STATE_ACKNOWLEDGED);
    }

    public static synchronized boolean complete(JSONObject session, String intentId) {
        return transition(session, intentId, ComposerIntent.STATE_COMPLETED);
    }

    public static synchronized boolean cancel(JSONObject session, String intentId) {
        return transition(session, intentId, ComposerIntent.STATE_CANCELLED);
    }

    public static synchronized int recoverInFlight(JSONObject session) {
        if (session == null) return 0;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueRecoverInFlight",
                entries(session).toString());
        return handleCountResult(session, raw);
    }

    public static synchronized int queuedCount(JSONObject session) {
        if (session == null) return 0;
        return AissistantCoreNative.callInt(
                "runtime-orchestrator-rs", "queueQueuedCount",
                entries(session).toString());
    }

    public static synchronized int cancelPending(JSONObject session) {
        if (session == null) return 0;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueCancelPending",
                entries(session).toString());
        return handleCountResult(session, raw);
    }

    private static boolean transition(JSONObject session, String intentId, String state) {
        if (session == null) return false;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "queueTransition",
                entries(session).toString(), intentId, state);
        try {
            JSONObject res = new JSONObject(raw);
            boolean changed = res.optBoolean("changed", false);
            if (changed) writeEntries(session, res.optJSONArray("entries"));
            return changed;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static ComposerIntent handleDispatchResult(JSONObject session, String raw) {
        try {
            JSONObject res = new JSONObject(raw);
            JSONObject intentObj = res.optJSONObject("intent");
            if (intentObj == null) return null;
            writeEntries(session, res.optJSONArray("entries"));
            return ComposerIntent.fromJson(intentObj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int handleCountResult(JSONObject session, String raw) {
        try {
            JSONObject res = new JSONObject(raw);
            int count = res.optInt("count", 0);
            if (count > 0) writeEntries(session, res.optJSONArray("entries"));
            return count;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static JSONArray entries(JSONObject session) {
        JSONObject meta = SessionMetadata.ensure(session);
        JSONArray rows = meta.optJSONArray(KEY);
        if (rows == null) {
            rows = new JSONArray();
            try { meta.put(KEY, rows); } catch (Throwable ignored) { }
        }
        return rows;
    }

    private static void writeEntries(JSONObject session, JSONArray updated) {
        if (updated == null) return;
        try {
            SessionMetadata.ensure(session).put(KEY, updated);
        } catch (Throwable ignored) { }
    }
}
