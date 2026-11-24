package com.aissistant.app.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rustanything.AissistantCoreNative;

/** Pure parsing and compact presentation for shell commands shown in the transcript. */
public final class CommandText {
    /** Only an explicitly labelled shell fence is executable. Plain fences often quote tool output. */
    private static final Pattern FENCED_SHELL = Pattern.compile("```(?:sh|shell|bash)\\s*\\n([\\s\\S]*?)```");
    private static final Pattern DSML_SHELL = Pattern.compile(
            "(?s)<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke[^>]*name=[\"'](?:shell|run_shell)[\"'][^>]*>\\s*"
                    + "<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*parameter[^>]*name=[\"']command[\"'][^>]*>([\\s\\S]*?)</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*parameter>\\s*"
                    + "</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke>");
    private static final Pattern XML_INVOKE_SHELL = Pattern.compile(
            "(?s)<invoke[^>]*name=[\"'](?:shell|run_shell)[\"'][^>]*>\\s*"
                    + "<parameter[^>]*name=[\"']command[\"'][^>]*>([\\s\\S]*?)</parameter>\\s*"
                    + "</invoke>");
    private static final Pattern ALL_DSML_BLOCKS = Pattern.compile(
            "(?s)<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*calls>[\\s\\S]*?</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*calls>");
    private static final Pattern ALL_INVOKE_BLOCKS = Pattern.compile(
            "(?s)<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke[^>]*>[\\s\\S]*?</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke>");
    private static final Pattern RESIDUAL_DSML_TAGS = Pattern.compile(
            "(?s)</?(?:[\\uFF5C|]{2})?(?:DSML(?:[\\uFF5C|]{2})?)?\\s*(?:calls|invoke|parameter)[^>]*>");

    private static final Pattern RUNTIME_ASSIGNMENT = Pattern.compile(
            "(?m)^\\s*(?:export\\s+)?(?:PATH|LD_LIBRARY_PATH|TMPDIR|JAVA_HOME|ANDROID_HOME|ANDROID_SDK_ROOT|TERMUX|PREFIX|WD|P|RT|TOOLS)=[^;\\r\\n]*(?:;\\s*|\\r?\\n)");
    /** Tool output often contains source references; never reinterpret one as legacy shell syntax. */
    private static final Pattern SOURCE_REFERENCE = Pattern.compile(
            "(?i)^(?:[a-z]:)?[^\\s:]+\\.(?:smali|java|kt|xml|c|cc|cpp|h|py|js|ts|json):\\d+(?::.*)?$");

    private CommandText() { }

    /** Extract executable shell blocks, DSML/XML invocations, and legacy RUN lines, preserving order. */
    public static List<String> extractCommands(String text) {
        if (AissistantCoreNative.canUseNative(text)) {
            return AissistantCoreNative.callStringList("runtime-command-rs", "extractCommands", text);
        }
        List<String> commands = new ArrayList<>();
        if (text == null) return commands;

        // 1. Check standard markdown code fences
        Matcher matcher = FENCED_SHELL.matcher(text);
        while (matcher.find()) {
            String command = matcher.group(1).trim();
            if (!command.isEmpty()) commands.add(command);
        }

        // 2. Check DeepSeek DSML tool calls (<｜｜DSML｜｜ invoke name="shell">...)
        Matcher dsmlMatcher = DSML_SHELL.matcher(text);
        while (dsmlMatcher.find()) {
            String command = dsmlMatcher.group(1).trim();
            if (!command.isEmpty() && !commands.contains(command)) commands.add(command);
        }

        // 3. Check generic XML invoke calls (<invoke name="shell">...)
        Matcher xmlMatcher = XML_INVOKE_SHELL.matcher(text);
        while (xmlMatcher.find()) {
            String command = xmlMatcher.group(1).trim();
            if (!command.isEmpty() && !commands.contains(command)) commands.add(command);
        }

        if (!commands.isEmpty()) return commands;

        // 4. Check legacy RUN: lines
        for (String line : text.split("\\n")) {
            String value = line.trim();
            if (!value.startsWith("RUN:")) continue;
            String command = value.substring(4).trim();
            if (!command.isEmpty() && !SOURCE_REFERENCE.matcher(command).matches()) commands.add(command);
        }
        return commands;
    }

    /** Removes executable shell blocks and DSML/XML tags from model prose before it becomes an assistant bubble. */
    public static String stripFences(String text) {
        if (AissistantCoreNative.canUseNative(text)) {
            return AissistantCoreNative.callString("runtime-command-rs", "stripFences", text);
        }
        if (text == null) return "";
        String s = FENCED_SHELL.matcher(text).replaceAll("");
        s = ALL_DSML_BLOCKS.matcher(s).replaceAll("");
        s = DSML_SHELL.matcher(s).replaceAll("");
        s = ALL_INVOKE_BLOCKS.matcher(s).replaceAll("");
        s = RESIDUAL_DSML_TAGS.matcher(s).replaceAll("");
        return s.trim();
    }

    /** Runtime/bootstrap setup is execution plumbing; transcript cards show the action. */
    public static String display(String command) {
        if (AissistantCoreNative.canUseNative(command)) {
            return AissistantCoreNative.callString("runtime-command-rs", "display", command);
        }
        if (command == null) return "";
        String shown = command.replace("\r\n", "\n").replace('\r', '\n').trim();
        // The shell wrapper changes per device. It is not user-facing work, so remove it even
        // when its exports are chained after an initial working-directory change.
        shown = shown.replaceAll("(?m)^\\s*cd\\s+(?:\\\"[^\\\"]+\\\"|'[^']+'|[^;&\\r\\n]+)\\s*&&\\s*", "");
        shown = shown.replaceAll("(?i)\\b(?:export\\s+)?(?:PATH|LD_LIBRARY_PATH|TMPDIR|JAVA_HOME|ANDROID_HOME|ANDROID_SDK_ROOT|TERMUX|PREFIX|WD|P|RT|TOOLS)=[^;\\r\\n]*(?:;\\s*)?", "");
        shown = shown.replaceAll("(?i)\\bunset\\s+(?:LD_PRELOAD|LD_LIBRARY_PATH)(?:;\\s*)?", "");
        shown = RUNTIME_ASSIGNMENT.matcher(shown).replaceAll("");
        shown = shown.replaceAll("(?m)^\\s*#.*(?:\\r?\\n|$)", "");
        shown = shown.replaceAll("(?m)^\\s*export PATH=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*unset LD_PRELOAD;\\s*unset LD_LIBRARY_PATH;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export TERMUX=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export LD_LIBRARY_PATH=\\$TERMUX/lib;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*export JAVA_HOME=[^;\\n]+;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*cd \\\"?\\$WD\\\"?;\\s*", "");
        shown = shown.replaceAll("(?m)^\\s*(?:&&|;)+\\s*", "");
        shown = shown.replaceAll("(?:\\s*(?:&&|;)\\s*){2,}", " ; ");
        // Newlines are shell separators. Preserve that boundary in the compact transcript preview.
        shown = shown.replaceAll("[\\t\\x0B\\f ]+", " ");
        shown = shown.replaceAll(" *\\n *", "  \u00b7  ").trim();
        if (shown.length() > 280) {
            shown = shown.substring(0, 220).trim() + " ... " + shown.substring(shown.length() - 52).trim();
        }
        return shown.isEmpty() ? firstLine(command) : shown;
    }

    public static String firstLine(String text) {
        if (AissistantCoreNative.canUseNative(text)) {
            return AissistantCoreNative.callString("runtime-command-rs", "firstLine", text);
        }
        if (text == null) return "";
        String line = text.split("\\n", 2)[0].trim();
        return line.length() > 60 ? line.substring(0, 60) + "\u2026" : line;
    }
}
