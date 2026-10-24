package com.aissistant.app.ui.composer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Logic and models for the @mention autocomplete popup in the chat composer:
 * Detects cursor @ prefix, matches against installed packages and agent tools/skills,
 * and performs in-place text replacement.
 */
public final class MentionAutocompletePopup {

    public enum MentionType {
        PACKAGE("📦", "App Package"),
        TOOL("🔧", "Agent Tool"),
        SKILL("📚", "Skill Guide");

        public final String icon;
        public final String typeLabel;

        MentionType(String icon, String typeLabel) {
            this.icon = icon;
            this.typeLabel = typeLabel;
        }
    }

    public static final class MentionItem {
        private final MentionType type;
        private final String identifier;
        private final String displayLabel;
        private final String description;

        public MentionItem(MentionType type, String identifier, String displayLabel, String description) {
            this.type = type == null ? MentionType.PACKAGE : type;
            this.identifier = identifier == null ? "" : identifier.trim();
            this.displayLabel = displayLabel == null ? this.identifier : displayLabel.trim();
            this.description = description == null ? "" : description.trim();
        }

        public MentionType type() { return type; }
        public String identifier() { return identifier; }
        public String displayLabel() { return displayLabel; }
        public String description() { return description; }

        public String mentionTag() {
            return identifier.startsWith("@") ? identifier : "@" + identifier;
        }
    }

    public static final class QueryContext {
        public final boolean isActive;
        public final String query;
        public final int atIndex;
        public final int cursorPosition;

        public QueryContext(boolean isActive, String query, int atIndex, int cursorPosition) {
            this.isActive = isActive;
            this.query = query == null ? "" : query;
            this.atIndex = atIndex;
            this.cursorPosition = cursorPosition;
        }
    }

    public static final class ReplacementResult {
        public final String updatedText;
        public final int newCursorPosition;

        public ReplacementResult(String updatedText, int newCursorPosition) {
            this.updatedText = updatedText;
            this.newCursorPosition = newCursorPosition;
        }
    }

    private MentionAutocompletePopup() { }

    /**
     * Inspects text and cursor position to detect if an @mention query is active.
     */
    public static QueryContext detectQuery(String text, int cursorPosition) {
        if (text == null || cursorPosition <= 0 || cursorPosition > text.length()) {
            return new QueryContext(false, "", -1, cursorPosition);
        }

        int atIndex = -1;
        for (int i = cursorPosition - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == '@') {
                if (i == 0 || Character.isWhitespace(text.charAt(i - 1))) {
                    atIndex = i;
                }
                break;
            } else if (Character.isWhitespace(c)) {
                break; // Break if space occurs before finding @
            }
        }

        if (atIndex == -1) {
            return new QueryContext(false, "", -1, cursorPosition);
        }

        String query = text.substring(atIndex + 1, cursorPosition);
        return new QueryContext(true, query, atIndex, cursorPosition);
    }

    /**
     * Filters candidate mentions by query matching name, label, or description.
     */
    public static List<MentionItem> filterMentions(List<MentionItem> candidates, String query, int limit) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        int max = limit <= 0 ? 10 : Math.min(limit, 50);

        if (query == null || query.trim().isEmpty()) {
            return Collections.unmodifiableList(candidates.subList(0, Math.min(max, candidates.size())));
        }

        String q = query.trim().toLowerCase(Locale.ENGLISH);
        List<MentionItem> filtered = new ArrayList<>();

        for (MentionItem item : candidates) {
            if (item.identifier().toLowerCase(Locale.ENGLISH).contains(q)
                    || item.displayLabel().toLowerCase(Locale.ENGLISH).contains(q)
                    || item.description().toLowerCase(Locale.ENGLISH).contains(q)) {
                filtered.add(item);
                if (filtered.size() >= max) break;
            }
        }
        return Collections.unmodifiableList(filtered);
    }

    /**
     * Replaces the active @query with the chosen mention tag followed by a space.
     */
    public static ReplacementResult applyMention(String text, QueryContext context, MentionItem chosen) {
        if (text == null || context == null || !context.isActive || chosen == null) {
            return new ReplacementResult(text == null ? "" : text, context != null ? context.cursorPosition : 0);
        }

        String beforeAt = text.substring(0, context.atIndex);
        String afterCursor = (context.cursorPosition < text.length()) ? text.substring(context.cursorPosition) : "";
        String inserted = chosen.mentionTag() + " ";

        String updated = beforeAt + inserted + afterCursor;
        int newCursor = beforeAt.length() + inserted.length();

        return new ReplacementResult(updated, newCursor);
    }
}
