package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Scoped session search; summary search never traverses large tool output. */
public final class SessionSearch {
    public enum Scope { SUMMARY, USER, ASSISTANT, PLAN, COMMAND, ARTIFACT, EVIDENCE }

    private SessionSearch() { }

    public static Query parse(String raw) {
        return new Query(Scope.valueOf(parseScopeName(raw)), parseTerm(raw));
    }

    public static String parseScopeName(String raw) {
        if (rustanything.AissistantCoreNative.canUseNative(raw)) {
            return rustanything.AissistantCoreNative.callString(
                    "data-session-search-rs", "parseScopeName", raw);
        }
        String text = raw == null ? "" : raw.trim();
        int split = text.indexOf(':');
        if (split > 0) {
            Scope scope = scope(text.substring(0, split));
            if (scope != null) return scope.name();
        }
        return Scope.SUMMARY.name();
    }

    public static String parseTerm(String raw) {
        if (rustanything.AissistantCoreNative.canUseNative(raw)) {
            return rustanything.AissistantCoreNative.callString(
                    "data-session-search-rs", "parseTerm", raw);
        }
        String text = raw == null ? "" : raw.trim();
        int split = text.indexOf(':');
        if (split > 0 && scope(text.substring(0, split)) != null) {
            return text.substring(split + 1).trim();
        }
        return text;
    }

    public static List<Match> find(JSONArray sessions, String rawQuery) {
        Query query = parse(rawQuery);
        if (sessions == null || query.term.isEmpty()) return Collections.emptyList();
        List<Match> matches = new ArrayList<>();
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject session = sessions.optJSONObject(i);
            if (session == null) continue;
            int index = firstMatch(session, query);
            if (index >= -1) matches.add(new Match(session.optString("id", ""), query.scope, index));
        }
        return Collections.unmodifiableList(matches);
    }

    private static int firstMatch(JSONObject session, Query query) {
        String needle = query.term.toLowerCase(Locale.US);
        if (query.scope == Scope.SUMMARY) {
            JSONObject meta = SessionMetadata.ensure(session);
            String summary = session.optString("title", "") + "\n" + session.optString("model", "")
                    + "\n" + meta.optString("status", "") + "\n" + meta.optJSONArray("tags");
            return summary.toLowerCase(Locale.US).contains(needle) ? -1 : Integer.MIN_VALUE;
        }
        JSONArray bubbles = SessionRepository.bubblesOf(session);
        for (int i = 0; i < bubbles.length(); i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble != null && matchesBubble(bubble, query.scope, needle)) return i;
        }
        return Integer.MIN_VALUE;
    }

    private static boolean matchesBubble(JSONObject bubble, Scope scope, String needle) {
        String role = bubble.optString("role", "");
        String text = bubble.optString("text", "");
        return matchesBubbleFields(
                scope.name(),
                role,
                text,
                bubble.optString("phase", ""),
                bubble.optString("latest", ""),
                String.valueOf(bubble.optJSONArray("files")),
                bubble.optInt("evidence_count", 0),
                needle
        );
    }

    public static boolean matchesBubbleFields(String scopeName, String role, String text,
                                              String phase, String latest, String filesStr,
                                              int evidenceCount, String needle) {
        if (rustanything.AissistantCoreNative.canUseNative(
                scopeName, role, text, phase, latest, filesStr, needle)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "data-session-search-rs", "matchesBubbleFields",
                    scopeName, role, text, phase, latest, filesStr, evidenceCount, needle);
        }
        if (needle == null) return false;
        if ("USER".equals(scopeName)) return "user".equals(role) && contains(text, needle);
        if ("ASSISTANT".equals(scopeName)) return "assistant".equals(role) && contains(text, needle);
        if ("PLAN".equals(scopeName)) return "run_activity".equals(role)
                && contains((phase == null ? "" : phase) + "\n" + (latest == null ? "" : latest), needle);
        if ("COMMAND".equals(scopeName)) return "tool".equals(role) && text != null && text.startsWith("$ ") && contains(text, needle);
        if ("ARTIFACT".equals(scopeName)) return "run_activity".equals(role) && contains(filesStr, needle);
        if ("EVIDENCE".equals(scopeName)) return "run_activity".equals(role)
                && (contains(latest, needle) || contains(String.valueOf(evidenceCount), needle));
        return false;
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.US).contains(needle);
    }

    private static Scope scope(String raw) {
        try { return Scope.valueOf(raw.trim().toUpperCase(Locale.US)); }
        catch (Throwable ignored) { return null; }
    }

    public static final class Query {
        public final Scope scope;
        public final String term;
        Query(Scope scope, String term) { this.scope = scope; this.term = term == null ? "" : term; }
    }

    public static final class Match {
        public final String sessionId;
        public final Scope scope;
        /** -1 denotes a metadata-only match. */
        public final int bubbleIndex;
        Match(String sessionId, Scope scope, int bubbleIndex) {
            this.sessionId = sessionId == null ? "" : sessionId;
            this.scope = scope;
            this.bubbleIndex = bubbleIndex;
        }
    }
}
