package com.aissistant.app.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure parsing and compact presentation for shell commands shown in the transcript. */
public final class CommandText {
    private static final Pattern FENCED_SHELL = Pattern.compile("```(?:sh|shell|bash)?\\s*\\n([\\s\\S]*?)```");
    private static final Pattern RUNTIME_ASSIGNMENT = Pattern.compile(
            "(?m)^\\s*(?:export\\s+)?(?:PATH|LD_LIBRARY_PATH|TMPDIR|JAVA_HOME|ANDROID_HOME|ANDROID_SDK_ROOT|TERMUX|PREFIX|WD|P|RT|TOOLS)=[^;\\r\\n]*(?:;\\s*|\\r?\\n)");

    private CommandText() { }

    /** Extract executable shell blocks and legacy RUN lines, preserving their original order. */
    public static List<String> extractCommands(String text) {
        List<String> commands = new ArrayList<>();
        if (text == null) return commands;
        Matcher matcher = FENCED_SHELL.matcher(text);
        while (matcher.find()) {
            String command = matcher.group(1).trim();
            if (!command.isEmpty()) commands.add(command);
        }
        if (!commands.isEmpty()) return commands;
        for (String line : text.split("\\n")) {
            String value = line.trim();
            if (!value.startsWith("RUN:")) continue;
            String command = value.substring(4).trim();
            if (!command.isEmpty()) commands.add(command);
        }
        return commands;
    }

    /** Removes executable shell blocks from model prose before it becomes an assistant bubble. */
    public static String stripFences(String text) {
        if (text == null) return "";
        return FENCED_SHELL.matcher(text).replaceAll("").trim();
    }

    /** Runtime/bootstrap setup is execution plumbing; transcript cards show the action. */
    public static String display(String command) {
        if (command == null) return "";
        String shown = command.replace("\r\n", "\n").replace('\r', '\n').trim();
        shown = RUNTIME_ASSIGNMENT.matcher(shown).replaceAll("");
        shown = shown.replaceAll("(?m)^\\s*#.*(?:\\r?\\n|$)", "");
        shown = shown.replaceAll("(?m)^\\s*export PATH=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*unset LD_PRELOAD;\\s*unset LD_LIBRARY_PATH;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export TERMUX=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export LD_LIBRARY_PATH=\\$TERMUX/lib;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export JAVA_HOME=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*cd \\\"?\\$WD\\\"?;\\s*", "");
        // Newlines are shell separators. Preserve that boundary in the compact transcript preview.
        shown = shown.replaceAll("[\\t\\x0B\\f ]+", " ");
        shown = shown.replaceAll(" *\\n *", "  \u00b7  ").trim();
        if (shown.length() > 280) {
            shown = shown.substring(0, 220).trim() + " ... " + shown.substring(shown.length() - 52).trim();
        }
        return shown.isEmpty() ? firstLine(command) : shown;
    }

    public static String firstLine(String text) {
        if (text == null) return "";
        String line = text.split("\\n", 2)[0].trim();
        return line.length() > 60 ? line.substring(0, 60) + "\u2026" : line;
    }
}