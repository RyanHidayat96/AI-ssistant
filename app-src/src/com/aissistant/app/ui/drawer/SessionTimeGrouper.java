package com.aissistant.app.ui.drawer;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin JNI facade over Rust {@code aissistant-ui} session chronological grouping & filtering.
 */
public final class SessionTimeGrouper {

    public static final String GROUP_TODAY = "Hari Ini";
    public static final String GROUP_YESTERDAY = "Kemarin";
    public static final String GROUP_PREVIOUS_7_DAYS = "7 Hari Terakhir";
    public static final String GROUP_OLDER = "Lebih Lama";

    public static final long ONE_DAY_MS = 86_400_000L;
    public static final long SEVEN_DAYS_MS = 7 * ONE_DAY_MS;

    private SessionTimeGrouper() { }

    private static int offsetSeconds(long ms, ZoneId zone) {
        return zone.getRules().getOffset(Instant.ofEpochMilli(Math.max(0L, ms))).getTotalSeconds();
    }

    public static String categorize(long sessionUpdatedAtMs, long referenceNowMs) {
        return categorize(sessionUpdatedAtMs, referenceNowMs, ZoneId.systemDefault());
    }

    public static String categorize(long sessionUpdatedAtMs, long referenceNowMs, ZoneId zoneId) {
        ZoneId zone = zoneId == null ? ZoneId.systemDefault() : zoneId;
        int sOff = offsetSeconds(sessionUpdatedAtMs, zone);
        int rOff = offsetSeconds(referenceNowMs, zone);
        return NativeCore.callString(
                "ui.inline_markdown", "categorizeWithOffsets",
                sessionUpdatedAtMs, sOff, referenceNowMs, rOff);
    }

    public static Map<String, List<SessionItem>> groupByTime(List<SessionItem> items, long referenceNowMs) {
        return groupByTime(items, referenceNowMs, ZoneId.systemDefault());
    }

    public static Map<String, List<SessionItem>> groupByTime(List<SessionItem> items, long referenceNowMs,
                                                               ZoneId zoneId) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyMap();
        }
        ZoneId zone = zoneId == null ? ZoneId.systemDefault() : zoneId;
        int rOff = offsetSeconds(referenceNowMs, zone);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            SessionItem item = items.get(i);
            if (item == null) continue;
            JSONObject desc = new JSONObject();
            try {
                desc.put("index", i);
                desc.put("updatedAtMs", item.updatedAtMs());
                desc.put("offsetSec", offsetSeconds(item.updatedAtMs(), zone));
                arr.put(desc);
            } catch (Throwable ignored) { }
        }
        String raw = NativeCore.callString(
                "ui.inline_markdown", "groupSessions", arr.toString(), referenceNowMs, rOff);
        Map<String, List<SessionItem>> result = new LinkedHashMap<>();
        try {
            JSONArray buckets = new JSONArray(raw);
            for (int i = 0; i < buckets.length(); i++) {
                JSONObject b = buckets.optJSONObject(i);
                if (b == null) continue;
                String group = b.optString("group", "");
                JSONArray idxs = b.optJSONArray("indices");
                if (group.isEmpty() || idxs == null) continue;
                List<SessionItem> list = new ArrayList<>();
                for (int j = 0; j < idxs.length(); j++) {
                    int itemIdx = idxs.optInt(j, -1);
                    if (itemIdx >= 0 && itemIdx < items.size() && items.get(itemIdx) != null) {
                        list.add(items.get(itemIdx));
                    }
                }
                if (!list.isEmpty()) {
                    result.put(group, Collections.unmodifiableList(list));
                }
            }
        } catch (Throwable ignored) { }
        return Collections.unmodifiableMap(result);
    }

    public static final class DrawerRow {
        public final SessionItem item;
        public final boolean showDot;
        public final String ageLabel;

        public DrawerRow(SessionItem item, boolean showDot, String ageLabel) {
            this.item = item;
            this.showDot = showDot;
            this.ageLabel = ageLabel == null ? "" : ageLabel;
        }
    }

    public static final class ProjectGroup {
        public final String workspacePath;
        public final String workspaceLabel;
        public final List<DrawerRow> rows;

        public ProjectGroup(String workspacePath, String workspaceLabel, List<DrawerRow> rows) {
            this.workspacePath = workspacePath == null ? "" : workspacePath;
            this.workspaceLabel = workspaceLabel == null ? "" : workspaceLabel;
            this.rows = rows == null ? Collections.emptyList() : Collections.unmodifiableList(rows);
        }
    }

    public static final class DrawerSections {
        public final List<ProjectGroup> projects;
        public final List<DrawerRow> conversations;

        public DrawerSections(List<ProjectGroup> projects, List<DrawerRow> conversations) {
            this.projects = projects == null ? Collections.emptyList() : Collections.unmodifiableList(projects);
            this.conversations = conversations == null ? Collections.emptyList() : Collections.unmodifiableList(conversations);
        }

        public boolean isEmpty() {
            return projects.isEmpty() && conversations.isEmpty();
        }
    }

    public static DrawerSections groupDrawerSections(List<SessionItem> items, long referenceNowMs) {
        if (items == null || items.isEmpty()) {
            return new DrawerSections(Collections.emptyList(), Collections.emptyList());
        }
        JSONArray arr = new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            SessionItem item = items.get(i);
            if (item == null) continue;
            JSONObject desc = new JSONObject();
            try {
                desc.put("index", i);
                desc.put("updatedAtMs", item.updatedAtMs());
                desc.put("isActive", item.isActive());
                desc.put("isPinned", item.isPinned());
                desc.put("status", item.status());
                desc.put("workspacePath", item.workspacePath());
                desc.put("workspaceLabel", item.workspaceLabel());
                arr.put(desc);
            } catch (Throwable ignored) { }
        }
        String raw = NativeCore.callString(
                "ui.inline_markdown", "groupDrawerSections", arr.toString(), referenceNowMs);
        List<ProjectGroup> projects = new ArrayList<>();
        List<DrawerRow> conversations = new ArrayList<>();
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray projArr = obj.optJSONArray("projects");
            if (projArr != null) {
                for (int i = 0; i < projArr.length(); i++) {
                    JSONObject p = projArr.optJSONObject(i);
                    if (p == null) continue;
                    String wsPath = p.optString("workspacePath", "");
                    String wsLabel = p.optString("workspaceLabel", "");
                    List<DrawerRow> rows = parseRows(p.optJSONArray("items"), items);
                    projects.add(new ProjectGroup(wsPath, wsLabel, rows));
                }
            }
            conversations.addAll(parseRows(obj.optJSONArray("conversations"), items));
        } catch (Throwable ignored) { }
        return new DrawerSections(projects, conversations);
    }

    private static List<DrawerRow> parseRows(JSONArray arr, List<SessionItem> items) {
        List<DrawerRow> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            int idx = r.optInt("index", -1);
            if (idx >= 0 && idx < items.size() && items.get(idx) != null) {
                out.add(new DrawerRow(
                        items.get(idx),
                        r.optBoolean("showDot", false),
                        r.optString("ageLabel", "")));
            }
        }
        return out;
    }

    public static List<SessionItem> filterSessions(List<SessionItem> items, String query) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) return Collections.unmodifiableList(items);

        JSONArray arr = new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            SessionItem item = items.get(i);
            if (item == null) continue;
            JSONObject desc = new JSONObject();
            try {
                desc.put("index", i);
                desc.put("title", item.title());
                desc.put("preview", item.previewSnippet());
                desc.put("workspaceLabel", item.workspaceLabel());
                desc.put("workspacePath", item.workspacePath());
                arr.put(desc);
            } catch (Throwable ignored) { }
        }
        String raw = NativeCore.callString(
                "ui.inline_markdown", "filterSessions", arr.toString(), query);
        List<SessionItem> filtered = new ArrayList<>();
        try {
            JSONArray idxs = new JSONArray(raw);
            for (int i = 0; i < idxs.length(); i++) {
                int itemIdx = idxs.optInt(i, -1);
                if (itemIdx >= 0 && itemIdx < items.size() && items.get(itemIdx) != null) {
                    filtered.add(items.get(itemIdx));
                }
            }
        } catch (Throwable ignored) { }
        return Collections.unmodifiableList(filtered);
    }
}
