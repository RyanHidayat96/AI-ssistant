package com.aissistant.app.ui.drawer;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin JNI facade over Rust {@code ui-markdown-inline-rs} session chronological grouping & filtering.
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
        return AissistantCoreNative.callString(
                "ui-markdown-inline-rs", "categorizeWithOffsets",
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
        String raw = AissistantCoreNative.callString(
                "ui-markdown-inline-rs", "groupSessions", arr.toString(), referenceNowMs, rOff);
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
                arr.put(desc);
            } catch (Throwable ignored) { }
        }
        String raw = AissistantCoreNative.callString(
                "ui-markdown-inline-rs", "filterSessions", arr.toString(), query);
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
