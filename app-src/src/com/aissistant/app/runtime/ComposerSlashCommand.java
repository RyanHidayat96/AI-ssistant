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
