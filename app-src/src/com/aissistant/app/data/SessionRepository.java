package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Owns loading, recovery, ordering, and durable persistence of chat-session records. */
public final class SessionRepository {

    private static final AtomicLong NEXT_SESSION_ID = new AtomicLong(0L);

    public static final class State {
        public final JSONArray sessions;
        public final JSONObject current;

        State(JSONArray sessions, JSONObject current) {
            this.sessions = sessions;
            this.current = current;
        }
    }

    private final SessionStore store;
    private final SessionLog journal;
    private long lastBackupMs;

    public SessionRepository(SessionStore store, SessionLog journal) {
        this.store = store;
        this.journal = journal;
    }

    /** Restores metadata, migrates the legacy transcript once, and replays durable journal rows. */
    public State load(String untitledTitle, String recoveredTitle, String legacyTitle) {
        JSONArray sessions = readStoredSessions();
        migrateLegacyHistory(sessions, untitledTitle, legacyTitle);
        normalizeMetadata(sessions);
        JSONObject current = findById(sessions, store.activeId());
        if (current == null) {
            current = sessions.length() > 0 ? sessions.optJSONObject(0) : null;
            if (current == null) {
                current = newSession(untitledTitle);
                sessions.put(current);
            }
        }
        recoverJournal(sessions, untitledTitle, recoveredTitle);
        store.setActiveId(current.optString("id", ""));
        store.saveSessions(sessions.toString());
        if (journal != null) journal.backup(sessions.toString());
        return new State(sessions, current);
    }

    /** Moves current session to the front before persisting it, preserving all other records. */
    public State persist(JSONArray sessions, JSONObject current, String title) {
        if (sessions == null || current == null) return new State(sessions == null ? new JSONArray() : sessions, current);
        if (current.optBoolean("temporary", false)) {
            return new State(sessions, current);
        }
        try {
            current.put("title", title == null ? "" : title);
            current.put("updated", System.currentTimeMillis());
            SessionMetadata.ensure(current);
            String id = current.optString("id", "");
            JSONArray ordered = new JSONArray();
            ordered.put(current);
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject candidate = sessions.optJSONObject(i);
                if (candidate != null && !id.equals(candidate.optString("id", ""))) ordered.put(candidate);
            }
            store.saveSessions(ordered.toString());
            store.setActiveId(id);
            if (journal != null) {
                journal.sync(id, bubblesOf(current), titleOf(current, title));
                long now = System.currentTimeMillis();
                if (now - lastBackupMs > 60_000L) {
                    lastBackupMs = now;
                    journal.backup(ordered.toString());
                }
            }
            return new State(ordered, current);
        } catch (Throwable ignored) {
            return new State(sessions, current);
        }
    }

    /** Removes a session and its durable journal. Creates a fresh current session if necessary. */
    public State delete(JSONArray sessions, JSONObject current, String id, String untitledTitle) {
        JSONArray remaining = new JSONArray();
        boolean wasCurrent = current != null && id != null && id.equals(current.optString("id", ""));
        if (sessions != null) {
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject candidate = sessions.optJSONObject(i);
                if (candidate == null || id != null && id.equals(candidate.optString("id", ""))) continue;
                remaining.put(candidate);
            }
        }
        if (journal != null) journal.delete(id);
        JSONObject next = current;
        if (wasCurrent) {
            next = remaining.length() > 0 ? remaining.optJSONObject(0) : null;
            if (next == null) {
                next = newSession(untitledTitle);
                remaining.put(next);
            }
        }
        if (next != null) store.setActiveId(next.optString("id", ""));
        store.saveSessions(remaining.toString());
        return new State(remaining, next);
    }

    public void save(JSONArray sessions) {
        store.saveSessions((sessions == null ? new JSONArray() : sessions).toString());
    }

    public void activate(JSONObject session) {
        if (session != null) store.setActiveId(session.optString("id", ""));
    }

    public State forkSession(JSONArray sessions, JSONObject source, int inclusiveEndIndex, String branchPrefix) {
        JSONArray base = sessions == null ? new JSONArray() : sessions;
        if (source == null) return new State(base, null);
        String srcTitle = source.optString("title", "").trim();
        String prefix = branchPrefix == null ? "" : branchPrefix.trim();
        String nextTitle = srcTitle.isEmpty()
                ? (prefix.isEmpty() ? "Branch" : prefix)
                : (prefix.isEmpty() ? srcTitle : (prefix + " " + srcTitle));
        if (nextTitle.length() > 48) nextTitle = nextTitle.substring(0, 48);
        JSONObject forked = newSession(nextTitle);
        try {
            JSONArray srcBubbles = bubblesOf(source);
            JSONArray copied = new JSONArray();
            int limit = Math.min(inclusiveEndIndex, srcBubbles.length() - 1);
            for (int i = 0; i <= limit; i++) {
                JSONObject row = srcBubbles.optJSONObject(i);
                if (row != null) copied.put(new JSONObject(row.toString()));
            }
            forked.put("bubbles", copied);
            forked.put("branchedFrom", source.optString("id", ""));
        } catch (Throwable ignored) { }
        return persist(base, forked, nextTitle);
    }

    public static JSONObject newSession(String untitledTitle) {
        JSONObject session = new JSONObject();
        try {
            long idNum = NEXT_SESSION_ID.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1L));
            session.put("id", String.valueOf(idNum));
            session.put("title", untitledTitle == null ? "" : untitledTitle);
            session.put("updated", System.currentTimeMillis());
            session.put("bubbles", new JSONArray());
            SessionMetadata.ensure(session);
        } catch (Throwable ignored) { }
        return session;
    }

    public static JSONArray bubblesOf(JSONObject session) {
        if (session == null) return new JSONArray();
        JSONArray bubbles = session.optJSONArray("bubbles");
        if (bubbles == null) {
            bubbles = new JSONArray();
            try { session.put("bubbles", bubbles); } catch (Throwable ignored) { }
        }
        return bubbles;
    }

    public static String titleOf(JSONObject session, String untitledTitle) {
        if (session == null) return untitledTitle == null ? "" : untitledTitle;
        String title = session.optString("title", "");
        return title.isEmpty() ? (untitledTitle == null ? "" : untitledTitle) : title;
    }

    private JSONArray readStoredSessions() {
        try {
            String raw = store.sessionsJson();
            return raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
        } catch (Throwable ignored) {
            try {
                String backup = journal == null ? "" : journal.readBackup();
                return backup == null || backup.isEmpty() ? new JSONArray() : new JSONArray(backup);
            } catch (Throwable ignoredAgain) {
                return new JSONArray();
            }
        }
    }

    private void migrateLegacyHistory(JSONArray sessions, String untitledTitle, String legacyTitle) {
        if (sessions.length() > 0) return;
        String legacy = store.legacyHistory();
        if (legacy == null || legacy.isEmpty()) return;
        try {
            JSONArray old = new JSONArray(legacy);
            JSONObject session = newSession(untitledTitle);
            JSONArray bubbles = bubblesOf(session);
            for (int i = 0; i < old.length(); i++) {
                JSONObject row = old.optJSONObject(i);
                if (row == null) continue;
                JSONObject bubble = new JSONObject();
                bubble.put("role", row.optString("role", "note"));
                bubble.put("text", row.optString("text", ""));
                bubble.put("t", 0);
                bubbles.put(bubble);
            }
            session.put("title", legacyTitle == null ? untitledTitle : legacyTitle);
            sessions.put(session);
            store.clearLegacyHistory();
        } catch (Throwable ignored) { }
    }

    private void recoverJournal(JSONArray sessions, String untitledTitle, String recoveredTitle) {
        if (journal == null) return;
        try {
            List<String> ids = journal.ids();
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                JSONArray log = journal.read(id);
                if (log.length() == 0) continue;
                JSONObject session = findById(sessions, id);
                JSONArray bubbles;
                if (session == null) {
                    session = new JSONObject();
                    session.put("id", id);
                    session.put("title", logTitle(log, recoveredTitle));
                    session.put("updated", System.currentTimeMillis());
                    bubbles = new JSONArray();
                    session.put("bubbles", bubbles);
                    SessionMetadata.ensure(session);
                    sessions.put(session);
                } else {
                    bubbles = bubblesOf(session);
                    SessionMetadata.ensure(session);
                }
                int have = bubbles.length();
                if (log.length() > have) {
                    for (int row = have; row < log.length(); row++) {
                        JSONObject bubble = log.optJSONObject(row);
                        if (bubble != null) bubbles.put(bubble);
                    }
                    if (untitledTitle.equals(titleOf(session, untitledTitle))) {
                        session.put("title", autoTitle(session, untitledTitle));
                    }
                    session.put("updated", System.currentTimeMillis());
                }
            }
        } catch (Throwable ignored) { }
    }

    private static JSONObject findById(JSONArray sessions, String id) {
        if (sessions == null || id == null || id.isEmpty()) return null;
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject session = sessions.optJSONObject(i);
            if (session != null && id.equals(session.optString("id", ""))) return session;
        }
        return null;
    }

    private static void normalizeMetadata(JSONArray sessions) {
        if (sessions == null) return;
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject session = sessions.optJSONObject(i);
            if (session != null) SessionMetadata.ensure(session);
        }
    }

    private static String logTitle(JSONArray bubbles, String recoveredTitle) {
        for (int i = 0; i < bubbles.length(); i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !"user".equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "").replace("\n", " ").trim();
            if (!text.isEmpty()) return text.length() > 40 ? text.substring(0, 40) + "…" : text;
        }
        return recoveredTitle == null ? "" : recoveredTitle;
    }

    private static String autoTitle(JSONObject session, String untitledTitle) {
        String title = session.optString("title", "");
        if (!title.isEmpty() && !untitledTitle.equals(title)) return title;
        JSONArray bubbles = bubblesOf(session);
        for (int i = 0; i < bubbles.length(); i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !"user".equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "").replace("\n", " ").trim();
            if (!text.isEmpty()) return text.length() > 40 ? text.substring(0, 40) + "…" : text;
        }
        return untitledTitle;
    }
}
