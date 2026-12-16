package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns persistence and journal I/O for chat sessions, delegating pure ordering,
 * deletion, forking, legacy migration, and journal merging to Rust {@code aissistant-data}.
 */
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

    public State persist(JSONArray sessions, JSONObject current, String title) {
        if (sessions == null || current == null) {
            return new State(sessions == null ? new JSONArray() : sessions, current);
        }
        if (current.optBoolean("temporary", false)) {
            return new State(sessions, current);
        }
        try {
            long now = System.currentTimeMillis();
            current.put("title", title == null ? "" : title);
            current.put("updated", now);
            SessionMetadata.ensure(current);
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "sessionReorderPersist",
                    sessions.toString(), current.toString(), title, now));
            JSONArray ordered = res.optJSONArray("sessions");
            if (ordered == null) ordered = sessions;
            else if (ordered.length() > 0) ordered.put(0, current);

            String id = current.optString("id", "");
            store.saveSessions(ordered.toString());
            store.setActiveId(id);
            if (journal != null) {
                journal.sync(id, bubblesOf(current), titleOf(current, title));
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

    public State delete(JSONArray sessions, JSONObject current, String id, String untitledTitle) {
        if (journal != null) journal.delete(id);
        long now = System.currentTimeMillis();
        String freshId = nextId();
        JSONArray remaining = new JSONArray();
        JSONObject next = current;
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "sessionDelete",
                    (sessions == null ? new JSONArray() : sessions).toString(),
                    current == null ? null : current.optString("id", ""),
                    id,
                    untitledTitle == null ? "" : untitledTitle,
                    freshId,
                    now));
            JSONArray parsed = res.optJSONArray("sessions");
            if (parsed != null) remaining = parsed;
            if (res.optBoolean("created_fresh", false) && remaining.length() > 0) {
                SessionMetadata.ensure(remaining.optJSONObject(remaining.length() - 1));
            }
            boolean wasCurrent = current != null && id != null && id.equals(current.optString("id", ""));
            if (wasCurrent) {
                String nextId = res.optString("next_id", "");
                next = findById(remaining, nextId);
                if (next == null && remaining.length() > 0) next = remaining.optJSONObject(0);
            }
        } catch (Throwable ignored) { }
        if (next != null) store.setActiveId(next.optString("id", ""));
        store.saveSessions(remaining.toString());
        return new State(remaining, next);
    }

    public State deleteMany(JSONArray sessions, JSONObject current, Collection<String> ids, String untitledTitle) {
        LinkedHashSet<String> uniqueIds = new LinkedHashSet<>();
        if (ids != null) {
            for (String raw : ids) {
                if (raw == null) continue;
                String trimmed = raw.trim();
                if (!trimmed.isEmpty()) uniqueIds.add(trimmed);
            }
        }
        if (uniqueIds.isEmpty()) {
            return new State(sessions == null ? new JSONArray() : sessions, current);
        }
        if (journal != null) {
            for (String id : uniqueIds) journal.delete(id);
        }
        long now = System.currentTimeMillis();
        String freshId = nextId();
        JSONArray remaining = new JSONArray();
        JSONObject next = current;
        try {
            JSONArray idArr = new JSONArray();
            for (String id : uniqueIds) idArr.put(id);
            String currentId = current == null ? null : current.optString("id", "");
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "sessionDeleteMany",
                    (sessions == null ? new JSONArray() : sessions).toString(),
                    currentId,
                    idArr.toString(),
                    untitledTitle == null ? "" : untitledTitle,
                    freshId,
                    now));
            JSONArray parsed = res.optJSONArray("sessions");
            if (parsed != null) remaining = parsed;
            if (res.optBoolean("created_fresh", false) && remaining.length() > 0) {
                SessionMetadata.ensure(remaining.optJSONObject(remaining.length() - 1));
            }
            boolean wasCurrent = currentId != null && uniqueIds.contains(currentId);
            if (wasCurrent || next == null) {
                String nextId = res.optString("next_id", "");
                next = findById(remaining, nextId);
                if (next == null && remaining.length() > 0) next = remaining.optJSONObject(0);
            }
        } catch (Throwable ignored) { }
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
        long now = System.currentTimeMillis();
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "sessionFork",
                    source.toString(), inclusiveEndIndex, branchPrefix, nextId(), now));
            if (res.optBoolean("ok", false)) {
                JSONObject forked = res.optJSONObject("session");
                SessionMetadata.ensure(forked);
                return persist(base, forked, res.optString("title", ""));
            }
        } catch (Throwable ignored) { }
        return new State(base, null);
    }

    public static JSONObject newSession(String untitledTitle) {
        JSONObject session = new JSONObject();
        try {
            session.put("id", nextId());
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

    private static String nextId() {
        return String.valueOf(NEXT_SESSION_ID.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1L)));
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
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "sessionMigrateLegacy",
                    legacy, untitledTitle == null ? "" : untitledTitle, legacyTitle, nextId(), System.currentTimeMillis()));
            if (res.optBoolean("ok", false)) {
                JSONObject session = res.optJSONObject("session");
                if (session != null) {
                    SessionMetadata.ensure(session);
                    sessions.put(session);
                    store.clearLegacyHistory();
                }
            }
        } catch (Throwable ignored) { }
    }

    private void recoverJournal(JSONArray sessions, String untitledTitle, String recoveredTitle) {
        if (journal == null) return;
        try {
            List<String> ids = journal.ids();
            String currentStr = sessions.toString();
            boolean changed = false;
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                JSONArray log = journal.read(id);
                if (log.length() == 0) continue;
                JSONObject res = new JSONObject(NativeCore.callString(
                        "data.domain", "sessionMergeJournal",
                        currentStr, id, log.toString(),
                        untitledTitle == null ? "" : untitledTitle,
                        recoveredTitle == null ? "" : recoveredTitle,
                        System.currentTimeMillis()));
                if (res.optBoolean("changed", false)) {
                    JSONArray merged = res.optJSONArray("sessions");
                    if (merged != null) {
                        currentStr = merged.toString();
                        changed = true;
                    }
                }
            }
            if (changed) {
                JSONArray merged = new JSONArray(currentStr);
                while (sessions.length() > 0) sessions.remove(sessions.length() - 1);
                for (int i = 0; i < merged.length(); i++) {
                    JSONObject s = merged.optJSONObject(i);
                    if (s != null) {
                        SessionMetadata.ensure(s);
                        sessions.put(s);
                    }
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
}
