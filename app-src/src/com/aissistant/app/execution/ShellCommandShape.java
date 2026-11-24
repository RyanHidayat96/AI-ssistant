package com.aissistant.app.execution;

import rustanything.AissistantCoreNative;

/** Small shell-shape classifier shared by runtime guards. It never executes a command. */
public final class ShellCommandShape {
    private ShellCommandShape() { }

    /**
     * Detects a standalone shell background operator while ignoring quoted text, redirections
     * such as {@code 2>&1}, and the {@code &&} control operator.
     */
    public static boolean hasBackgroundProcess(String command) {
        if (AissistantCoreNative.canUseNative(command)) {
            return AissistantCoreNative.callBoolean("execution-rs", "hasBackgroundProcess", command);
        }
        if (command == null || command.trim().isEmpty()) return false;
        String text = command;
        String low = text.toLowerCase(java.util.Locale.US);
        if (low.matches("(?s).*\\b(?:nohup|setsid|disown)\\b.*")) return true;

        boolean singleQuote = false;
        boolean doubleQuote = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && !singleQuote) {
                escaped = true;
                continue;
            }
            if (c == '\'' && !doubleQuote) {
                singleQuote = !singleQuote;
                continue;
            }
            if (c == '"' && !singleQuote) {
                doubleQuote = !doubleQuote;
                continue;
            }
            if (singleQuote || doubleQuote || c != '&') continue;
            char previous = i == 0 ? '\0' : text.charAt(i - 1);
            char next = i + 1 >= text.length() ? '\0' : text.charAt(i + 1);
            boolean standalone = (i == 0 || Character.isWhitespace(previous))
                    && (i + 1 >= text.length() || Character.isWhitespace(next));
            if (standalone) return true;
        }
        return false;
    }
}
