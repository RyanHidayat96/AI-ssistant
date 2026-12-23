package com.aissistant.app.runtime;

import java.util.Locale;

/**
 * Pure Java parser for composer slash commands (`/plan`, `/compact`).
 * Zero Android imports so it can be unit-tested directly on the desktop JVM.
 */
public final class ComposerSlashCommand {
    public enum Kind {
        NONE,
        PLAN,
        COMPACT
    }

    public static final class Parsed {
        public final Kind kind;
        public final String argument;

        public Parsed(Kind kind, String argument) {
            this.kind = kind == null ? Kind.NONE : kind;
            this.argument = argument == null ? "" : argument;
        }
    }

    /** Prefix match for an inline slash command token rendered inside the composer or user bubble. */
    public static final class TokenMatch {
        public final Kind kind;
        public final int end;

        public TokenMatch(Kind kind, int end) {
            this.kind = kind == null ? Kind.NONE : kind;
            this.end = end;
        }

        public String label() {
            return kind == Kind.COMPACT ? "compact" : (kind == Kind.PLAN ? "plan" : "");
        }
    }

    private ComposerSlashCommand() { }

    /**
     * Parses a composer submission into a known slash command and its trimmed argument.
     * Unrecognized prefixes (including filesystem paths like `/etc/hosts`) return {@link Kind#NONE}.
     */
    public static Parsed parse(String raw) {
        if (raw == null) return new Parsed(Kind.NONE, "");
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '/') {
            return new Parsed(Kind.NONE, raw);
        }
        int split = -1;
        for (int i = 1; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                split = i;
                break;
            }
        }
        String head = (split < 0 ? trimmed : trimmed.substring(0, split)).toLowerCase(Locale.ENGLISH);
        String rest = split < 0 ? "" : trimmed.substring(split).trim();
        if ("/plan".equals(head)) return new Parsed(Kind.PLAN, rest);
        if ("/compact".equals(head)) return new Parsed(Kind.COMPACT, rest);
        return new Parsed(Kind.NONE, raw);
    }

    /**
     * Matches a leading `/plan ` or `/compact ` token terminated by whitespace so typing
     * or restoring a draft converts the command into an inline Antigravity-style chip.
     */
    public static TokenMatch matchInlineToken(CharSequence text) {
        if (text == null) return null;
        int len = text.length();
        if (len >= 6 && startsWithIgnoreCase(text, "/plan") && isTokenTerminator(text.charAt(5))) {
            return new TokenMatch(Kind.PLAN, 5);
        }
        if (len >= 9 && startsWithIgnoreCase(text, "/compact") && isTokenTerminator(text.charAt(8))) {
            return new TokenMatch(Kind.COMPACT, 8);
        }
        return null;
    }

    /**
     * Returns true when the composer holds a valid submittable message:
     * `/plan` requires non-empty request text after it, whereas `/compact` may run with or without a focus topic.
     */
    public static boolean hasNonEmptySubmission(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        Parsed parsed = parse(raw);
        if (parsed.kind == Kind.PLAN) return !parsed.argument.isEmpty();
        return true;
    }

    private static boolean isTokenTerminator(char c) {
        return c == ' ' || c == '\n' || c == '\t';
    }

    private static boolean startsWithIgnoreCase(CharSequence text, String lowerPrefix) {
        int plen = lowerPrefix.length();
        if (text.length() < plen) return false;
        for (int i = 0; i < plen; i++) {
            if (Character.toLowerCase(text.charAt(i)) != lowerPrefix.charAt(i)) return false;
        }
        return true;
    }

    /**
     * Returns true only when the user types a single leading `/` in an empty composer,
     * so file paths or mid-sentence slashes never trigger the command picker.
     */
    public static boolean shouldTriggerSlashPicker(CharSequence text, int start, int before, int count) {
        return text != null
                && start == 0
                && before == 0
                && count == 1
                && text.length() == 1
                && text.charAt(0) == '/';
    }
}
