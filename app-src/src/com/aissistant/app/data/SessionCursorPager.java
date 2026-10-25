package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

/** Stable newest-first cursor paging over one session's append-only transcript. */
public final class SessionCursorPager {
    private SessionCursorPager() { }

    public static Page latest(JSONObject session, int limit) { return before(session, -1, limit); }

    /** Cursor is an exclusive transcript index. -1 means newest page. */
    public static Page before(JSONObject session, int cursorExclusive, int limit) {
        JSONArray all = SessionRepository.bubblesOf(session);
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int end = cursorExclusive < 0 ? all.length() : Math.min(Math.max(0, cursorExclusive), all.length());
        int start = Math.max(0, end - safeLimit);
        JSONArray rows = new JSONArray();
        for (int i = start; i < end; i++) {
            JSONObject row = all.optJSONObject(i);
            if (row != null) rows.put(copy(row));
        }
        return new Page(rows, start, end, start > 0 ? start : -1, all.length());
    }

    private static JSONObject copy(JSONObject source) {
        try { return new JSONObject(source.toString()); } catch (Throwable ignored) { return new JSONObject(); }
    }

    public static final class Page {
        public final JSONArray rows;
        public final int fromInclusive;
        public final int toExclusive;
        public final int olderCursor;
        public final int totalCount;

        Page(JSONArray rows, int fromInclusive, int toExclusive, int olderCursor, int totalCount) {
            this.rows = rows;
            this.fromInclusive = fromInclusive;
            this.toExclusive = toExclusive;
            this.olderCursor = olderCursor;
            this.totalCount = totalCount;
        }

        public boolean hasOlder() { return olderCursor >= 0; }
    }
}
