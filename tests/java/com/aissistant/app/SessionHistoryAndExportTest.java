package com.aissistant.app;

import com.aissistant.app.data.SessionExport;
import com.aissistant.app.data.SessionMetadata;
import com.aissistant.app.data.SessionRepository;
import com.aissistant.app.data.SessionSearch;
import com.aissistant.app.data.SessionStore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** Phase 6 regression gates: metadata, cursors, scoped search, portable export. */
public final class SessionHistoryAndExportTest {
    private SessionHistoryAndExportTest() { }

    public static void run() throws Exception {
        JSONObject session = sampleSession();
        testMetadata(session);
        testScopedSearch(session);
        testPortableExport(session);
        testBulkDeleteSessions();
        System.out.println("SessionHistoryAndExportTest: PASS");
    }

    private static void testBulkDeleteSessions() {
        final String[] saved = new String[]{"[]"};
        final String[] activeId = new String[]{""};
        SessionStore memStore = new SessionStore() {
            @Override public String sessionsJson() { return saved[0]; }
            @Override public void saveSessions(String json) { saved[0] = json; }
            @Override public String activeId() { return activeId[0]; }
            @Override public void setActiveId(String id) { activeId[0] = id; }
            @Override public String legacyHistory() { return ""; }
            @Override public void clearLegacyHistory() { }
        };
        SessionRepository repo = new SessionRepository(memStore, null);
        JSONObject s1 = new JSONObject().put("id", "s1").put("title", "One").put("bubbles", new JSONArray());
        JSONObject s2 = new JSONObject().put("id", "s2").put("title", "Two").put("bubbles", new JSONArray());
        JSONObject s3 = new JSONObject().put("id", "s3").put("title", "Three").put("bubbles", new JSONArray());
        JSONArray all = new JSONArray().put(s1).put(s2).put(s3);

        SessionRepository.State noop = repo.deleteMany(all, s1, java.util.Collections.<String>emptyList(), "New chat");
        check(noop.sessions.length() == 3 && "s1".equals(noop.current.optString("id")),
                "empty bulk delete is a no-op");

        SessionRepository.State partial = repo.deleteMany(all, s1, java.util.Arrays.asList("s1", "s3"), "New chat");
        check(partial.sessions.length() == 1 && "s2".equals(partial.current.optString("id"))
                        && "s2".equals(activeId[0]),
                "bulk deleting active + another session activates remaining session");

        SessionRepository.State wipe = repo.deleteMany(partial.sessions, partial.current,
                java.util.Collections.singletonList("s2"), "New chat");
        check(wipe.sessions.length() == 1 && wipe.current != null
                        && !"s2".equals(wipe.current.optString("id"))
                        && "New chat".equals(wipe.current.optString("title")),
                "bulk deleting all remaining sessions creates a fresh empty session");
    }

    private static JSONObject sampleSession() {
        JSONObject session = new JSONObject().put("id", "session-1").put("title", "Repair target")
                .put("bubbles", new JSONArray()
                        .put(new JSONObject().put("role", "user").put("text", "Open target").put("t", 10L))
                        .put(new JSONObject().put("role", "assistant").put("text", "I found cause").put("t", 20L))
                        .put(new JSONObject().put("role", "tool").put("text", "$ logcat -d").put("t", 30L))
                        .put(new JSONObject().put("role", "run_activity").put("phase", "VERIFY")
                                .put("latest", "Evidence captured").put("evidence_count", 2)
                                .put("files", new JSONArray().put("app/src/Main.java")).put("t", 40L)));
        SessionMetadata.setDraft(session, "unfinished text");
        SessionMetadata.setPinned(session, true);
        SessionMetadata.setTags(session, new JSONArray().put("android").put("repair"));
        SessionMetadata.markOpened(session, 3, 2, 50L);
        return session;
    }

    private static void testMetadata(JSONObject session) {
        JSONObject meta = session.optJSONObject(SessionMetadata.KEY);
        check(meta != null && meta.optBoolean("pinned") && "unfinished text".equals(meta.optString("draft", "")),
                "draft and pin persist beside transcript, not inside a bubble");
        check(meta.optInt("last_opened_index") == 3 && meta.optInt("selection") == 2
                        && session.getJSONArray("bubbles").length() == 4,
                "opening location and selection retain independent metadata");
    }

    private static void testScopedSearch(JSONObject session) {
        JSONArray sessions = new JSONArray().put(session);
        check(find(sessions, "summary:android").size() == 1, "summary search uses metadata tags");
        check(find(sessions, "user:open target").get(0).bubbleIndex == 0, "user scope finds user text");
        check(find(sessions, "assistant:found cause").get(0).bubbleIndex == 1, "assistant scope finds final text");
        check(find(sessions, "command:logcat").get(0).bubbleIndex == 2, "command scope scans command metadata only");
        check(find(sessions, "artifact:Main.java").get(0).bubbleIndex == 3, "artifact scope reads activity file metadata");
        check(find(sessions, "evidence:2").get(0).bubbleIndex == 3, "evidence scope reads activity evidence metadata");
    }

    private static void testPortableExport(JSONObject session) throws Exception {
        session.getJSONArray("bubbles").getJSONObject(1)
                .put("text", "api_key=secret-value [too large to log]");
        JSONArray runs = new JSONArray().put(new JSONObject().put("task_run", new JSONObject().put("run_id", "run-1"))
                .put("events", new JSONArray().put(new JSONObject().put("event_id", "run-1:e1:s1")
                        .put("run_id", "run-1").put("epoch", 1L).put("sequence", 1L)
                        .put("timestamp_ms", 25L).put("event_type", "TOOL_RESULT")
                        .put("payload_ref", "inline:run-1:e1:s1")))
                .put("evidence", new JSONArray().put(new JSONObject().put("evidence_id", "ev-1").put("sha256", "abc").put("relation", "OBSERVED"))));
        JSONObject bundle = SessionExport.create(session, runs, "com.aissistant.app", "1.0", 1000L);
        check(bundle.optInt("schema_version") == 2 && bundle.optJSONObject("manifest") != null
                        && bundle.optJSONArray("ordered_events").length() == 5 && bundle.optJSONArray("evidence_index").length() == 1
                        && bundle.optJSONArray("truncation_markers").length() == 1 && !bundle.toString().contains("secret-value"),
                "portable export contains transcript and durable-run chronology plus evidence index");
        SessionExport.ImportBundle parsed = SessionExport.read(bundle.toString());
        check(parsed.schemaVersion == 2 && parsed.session.getJSONArray("bubbles").length() == 4,
                "export import validates and preserves transcript chronology");
        check(SessionExport.markdown(bundle).contains("Timeline") && !bundle.toString().contains("unfinished text"),
                "markdown derives from JSON bundle and session draft never leaks into transcript export");
        bundle.getJSONObject("session").put("title", "tampered");
        boolean rejected = false;
        try { SessionExport.read(bundle.toString()); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "v2 import rejects altered payload hash");

        JSONObject fresh = SessionExport.create(session, runs, "com.aissistant.app", "1.0", 1000L);
        fresh.getJSONArray("ordered_events").getJSONObject(0).put("event_id", "bubble:99");
        rejected = false;
        try { SessionExport.read(fresh.toString()); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "v2 import rejects broken event chronology");

        JSONObject legacy = SessionExport.createLegacy(session, runs, "com.aissistant.app", "1.0", 1000L);
        check(legacy.optInt("schema_version") == 1 && SessionExport.read(legacy.toString()).schemaVersion == 1,
                "export rollback emits an importable v1 compatibility bundle");
    }

    private static List<SessionSearch.Match> find(JSONArray sessions, String query) {
        List<SessionSearch.Match> matches = SessionSearch.find(sessions, query);
        check(!matches.isEmpty(), "expected scoped match for " + query);
        return matches;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
