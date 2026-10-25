package com.aissistant.app.runtime;

import com.aissistant.app.data.SessionMetadata;
import org.json.JSONArray;
import org.json.JSONObject;

/** Durable FIFO queue stored beside one session transcript. UI submits; coordinator dispatches. */
public final class ComposerIntentQueue {
    private static final String KEY = "composer_intents";
    private static final int MAX_RETAINED = 128;

    private ComposerIntentQueue() { }

    public static synchronized boolean enqueue(JSONObject session, ComposerIntent intent) {
        if (session == null || intent == null) return false;
        JSONArray entries = entries(session);
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent old = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (intent.intentId().equals(old.intentId()) || intent.clientMessageId().equals(old.clientMessageId())) return false;
        }
        entries.put(intent.withState(ComposerIntent.STATE_QUEUED).toJson());
        trim(entries);
        return true;
    }

    /** Marks one queued intent in-flight. A restart makes in-flight rows dispatchable again. */
    public static synchronized ComposerIntent dispatch(JSONObject session, String intentId) {
        JSONArray entries = entries(session);
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent intent = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (!intent.intentId().equals(intentId) || !ComposerIntent.STATE_QUEUED.equals(intent.state())) continue;
            ComposerIntent dispatched = intent.withState(ComposerIntent.STATE_DISPATCHING);
            replace(entries, i, dispatched); return dispatched;
        }
        return null;
    }

    public static synchronized ComposerIntent dispatchNext(JSONObject session) {
        JSONArray entries = entries(session);
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent intent = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (ComposerIntent.STATE_QUEUED.equals(intent.state())) return dispatch(session, intent.intentId());
        }
        return null;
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

    /** Process death can happen after dispatch but before model request; replay from durable queue once. */
    public static synchronized int recoverInFlight(JSONObject session) {
        JSONArray entries = entries(session); int restored = 0;
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent intent = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (!ComposerIntent.STATE_DISPATCHING.equals(intent.state())) continue;
            replace(entries, i, intent.withState(ComposerIntent.STATE_QUEUED)); restored++;
        }
        return restored;
    }

    public static synchronized int queuedCount(JSONObject session) {
        JSONArray entries = entries(session); int count = 0;
        for (int i = 0; i < entries.length(); i++) {
            if (ComposerIntent.STATE_QUEUED.equals(ComposerIntent.fromJson(entries.optJSONObject(i)).state())) count++;
        }
        return count;
    }

    /** Branch replacement invalidates undispatched controls, never prior transcript rows. */
    public static synchronized int cancelPending(JSONObject session) {
        JSONArray entries = entries(session); int cancelled = 0;
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent intent = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (!ComposerIntent.STATE_QUEUED.equals(intent.state())
                    && !ComposerIntent.STATE_DISPATCHING.equals(intent.state())) continue;
            replace(entries, i, intent.withState(ComposerIntent.STATE_CANCELLED)); cancelled++;
        }
        trim(entries); return cancelled;
    }

    private static boolean transition(JSONObject session, String intentId, String state) {
        JSONArray entries = entries(session);
        for (int i = 0; i < entries.length(); i++) {
            ComposerIntent intent = ComposerIntent.fromJson(entries.optJSONObject(i));
            if (!intent.intentId().equals(intentId)) continue;
            replace(entries, i, intent.withState(state)); trim(entries); return true;
        }
        return false;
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

    private static void replace(JSONArray entries, int index, ComposerIntent intent) {
        try { entries.put(index, intent.toJson()); } catch (Throwable ignored) { }
    }

    private static void trim(JSONArray entries) {
        while (entries.length() > MAX_RETAINED) {
            boolean removed = false;
            for (int i = 0; i < entries.length(); i++) {
                String state = ComposerIntent.fromJson(entries.optJSONObject(i)).state();
                if (ComposerIntent.STATE_COMPLETED.equals(state) || ComposerIntent.STATE_CANCELLED.equals(state)
                        || ComposerIntent.STATE_ACKNOWLEDGED.equals(state)) {
                    entries.remove(i); removed = true; break;
                }
            }
            if (!removed) return;
        }
    }
}
