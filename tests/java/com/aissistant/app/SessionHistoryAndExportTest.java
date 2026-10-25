package com.aissistant.app;

import com.aissistant.app.data.SessionCursorPager;
import com.aissistant.app.data.SessionExport;
import com.aissistant.app.data.SessionMetadata;
import com.aissistant.app.data.SessionSearch;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** Phase 6 regression gates: metadata, cursors, scoped search, portable export. */
public final class SessionHistoryAndExportTest {
    private SessionHistoryAndExportTest() { }

    public static void run() throws Exception {
        JSONObject session = sampleSession();
        testMetadata(session);
        testCursorPagination(session);
        testScopedSearch(session);
        testPortableExport(session);
        System.out.println("SessionHistoryAndExportTest: PASS");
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

    private static void testCursorPagination(JSONObject session) {
        SessionCursorPager.Page latest = SessionCursorPager.latest(session, 2);
        check(latest.rows.length() == 2 && latest.fromInclusive == 2 && latest.toExclusive == 4 && latest.hasOlder(),
                "latest page loads bounded tail with older cursor");
        SessionCursorPager.Page older = SessionCursorPager.before(session, latest.olderCursor, 2);
        check(older.rows.length() == 2 && older.fromInclusive == 0 && !older.hasOlder(),
                "older cursor returns remaining chronology without duplicates");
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
