package com.aissistant.app.ui.drawer;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Categorizes chat sessions into chronological buckets for the slide-out navigation drawer:
 * "Hari Ini" (Today), "Kemarin" (Yesterday), "7 Hari Terakhir" (Previous 7 Days), and "Lebih Lama" (Older).
 */
public final class SessionTimeGrouper {

    public static final String GROUP_TODAY = "Hari Ini";
    public static final String GROUP_YESTERDAY = "Kemarin";
    public static final String GROUP_PREVIOUS_7_DAYS = "7 Hari Terakhir";
    public static final String GROUP_OLDER = "Lebih Lama";

    public static final long ONE_DAY_MS = 86_400_000L;
    public static final long SEVEN_DAYS_MS = 7 * ONE_DAY_MS;

    private SessionTimeGrouper() { }

    /**
     * Determines which time bucket a session belongs to based on reference timestamp.
     */
    public static String categorize(long sessionUpdatedAtMs, long referenceNowMs) {
        return categorize(sessionUpdatedAtMs, referenceNowMs, ZoneId.systemDefault());
    }

    /**
     * Calendar grouping, not elapsed-duration grouping. A chat from 23:59 yesterday must be
     * shown under "Kemarin" at 00:01 today rather than remaining "Hari Ini" for 24 hours.
     */
    public static String categorize(long sessionUpdatedAtMs, long referenceNowMs, ZoneId zoneId) {
        ZoneId zone = zoneId == null ? ZoneId.systemDefault() : zoneId;
        LocalDate sessionDay = Instant.ofEpochMilli(Math.max(0L, sessionUpdatedAtMs))
                .atZone(zone).toLocalDate();
        LocalDate today = Instant.ofEpochMilli(Math.max(0L, referenceNowMs))
                .atZone(zone).toLocalDate();
        long ageDays = java.time.temporal.ChronoUnit.DAYS.between(sessionDay, today);
        if (ageDays <= 0) {
            return GROUP_TODAY;
        } else if (ageDays == 1) {
            return GROUP_YESTERDAY;
        } else if (ageDays < 7) {
            return GROUP_PREVIOUS_7_DAYS;
        } else {
            return GROUP_OLDER;
        }
    }

    /**
     * Groups session items into chronologically ordered non-empty buckets.
     * Preserves newest-first ordering within each group.
     */
    public static Map<String, List<SessionItem>> groupByTime(List<SessionItem> items, long referenceNowMs) {
        return groupByTime(items, referenceNowMs, ZoneId.systemDefault());
    }

    public static Map<String, List<SessionItem>> groupByTime(List<SessionItem> items, long referenceNowMs,
                                                               ZoneId zoneId) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, List<SessionItem>> groups = new LinkedHashMap<>();
        groups.put(GROUP_TODAY, new ArrayList<SessionItem>());
        groups.put(GROUP_YESTERDAY, new ArrayList<SessionItem>());
        groups.put(GROUP_PREVIOUS_7_DAYS, new ArrayList<SessionItem>());
        groups.put(GROUP_OLDER, new ArrayList<SessionItem>());

        for (SessionItem item : items) {
            String bucket = categorize(item.updatedAtMs(), referenceNowMs, zoneId);
            groups.get(bucket).add(item);
        }

        // Prune empty groups while preserving insertion order
        Map<String, List<SessionItem>> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<SessionItem>> entry : groups.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Filters a list of session items by title or message preview snippet.
     */
    public static List<SessionItem> filterSessions(List<SessionItem> items, String query) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) return Collections.unmodifiableList(items);

        String q = query.trim().toLowerCase(Locale.ENGLISH);
        List<SessionItem> filtered = new ArrayList<>();
        for (SessionItem item : items) {
            if (item.title().toLowerCase(Locale.ENGLISH).contains(q)
                    || item.previewSnippet().toLowerCase(Locale.ENGLISH).contains(q)) {
                filtered.add(item);
            }
        }
        return Collections.unmodifiableList(filtered);
    }
}
