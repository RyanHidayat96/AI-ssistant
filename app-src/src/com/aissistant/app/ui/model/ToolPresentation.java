package com.aissistant.app.ui.model;

import com.aissistant.app.runtime.TaskRunPolicy;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java semantic presenter for agent tool calls and tool outputs.
 * Maps raw tool invocations (coding, shell, accessibility UI, REA, teamwork)
 * into structured display entries and filters internal runtime directives.
 */
public final class ToolPresentation {

    public static final String KIND_FILE = "file";
    public static final String KIND_EDIT = "edit";
    public static final String KIND_SHELL = "shell";
    public static final String KIND_SEARCH = "search";
    public static final String KIND_UI = "ui";
    public static final String KIND_REA = "rea";
    public static final String KIND_TEAM = "team";
    public static final String KIND_SUBAGENT = "subagent";
    public static final String KIND_OTHER = "other";

    private static final Pattern EXIT_CODE_PATTERN = Pattern.compile(
            "(?i)(?:\\[\\s*exit\\s*(?:code\\s*)?[=:\\s]?(-?\\d+)\\s*\\]|\\bexit(?:\\s+code)?[=:\\s]+(-?\\d+)\\b)");
    private static final Pattern LINE_RANGE_PATTERN = Pattern.compile(
            "\\[(?:EOF|Shown)\\s+lines\\s+(\\d+-\\d+)(?:\\s+of\\s+(\\d+))?");
    private static final Pattern MATCH_COUNT_PATTERN = Pattern.compile(
            "(?i)\\b(\\d+)\\s+(?:matches?|files?)\\b");

    public static final class Entry {
        public final String toolName;
        public final String verb;
        public final String target;
        public final String targetPath;
        public final String detail;
        public final String kind;
        public final boolean ok;
        public final int exitCode;
        public final long durationMs;
        public final int diffAdd;
        public final int diffDel;
        public final boolean hasDiff;
        public final boolean internalOnly;

        public Entry(String toolName, String verb, String target, String targetPath, String detail,
                     String kind, boolean ok, int exitCode, long durationMs,
                     int diffAdd, int diffDel, boolean hasDiff, boolean internalOnly) {
            this.toolName = nonNull(toolName);
            this.verb = nonNull(verb);
            this.target = nonNull(target);
            this.targetPath = nonNull(targetPath);
            this.detail = nonNull(detail);
            this.kind = nonNull(kind).isEmpty() ? KIND_OTHER : kind;
            this.ok = ok;
            this.exitCode = exitCode;
            this.durationMs = Math.max(0L, durationMs);
            this.diffAdd = Math.max(0, diffAdd);
            this.diffDel = Math.max(0, diffDel);
            this.hasDiff = hasDiff;
            this.internalOnly = internalOnly;
        }

        public String headline() {
            if (target.isEmpty()) return verb;
            if (verb.isEmpty()) return target;
            return verb + " " + target;
        }

        public String durationLabel() {
            if (durationMs <= 0L) return "";
            if (durationMs < 1000L) return durationMs + "ms";
            double sec = durationMs / 1000.0;
            if (sec < 10.0) return String.format(Locale.US, "%.1fs", sec);
            long whole = Math.round(sec);
            if (whole < 60L) return whole + "s";
            return (whole / 60L) + "m " + (whole % 60L) + "s";
        }

        public String compactRowLabel() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "\u2713 " : "\u2715 ");
            sb.append(headline());
            if (hasDiff && (diffAdd > 0 || diffDel > 0)) {
                sb.append(" (+").append(diffAdd).append(" -").append(diffDel).append(')');
            } else if (!detail.isEmpty()) {
                sb.append(" \u00B7 ").append(detail);
            }
            String dur = durationLabel();
            if (!dur.isEmpty()) {
                sb.append(" \u00B7 ").append(dur);
            }
            return sb.toString();
        }

        public JSONObject toMetadataJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("tool_name", toolName);
                obj.put("tool_verb", verb);
                obj.put("tool_target", target);
                if (!targetPath.isEmpty()) obj.put("tool_target_path", targetPath);
                if (!detail.isEmpty()) obj.put("tool_detail", detail);
                obj.put("tool_kind", kind);
                obj.put("tool_ok", ok);
                if (exitCode >= 0) obj.put("tool_exit_code", exitCode);
                if (durationMs > 0L) obj.put("tool_duration_ms", durationMs);
                if (hasDiff) {
                    obj.put("has_diff", true);
                    obj.put("diff_add", diffAdd);
                    obj.put("diff_del", diffDel);
                }
                if (internalOnly) obj.put("internal_only", true);
            } catch (Exception ignored) { }
            return obj;
        }
    }

    private ToolPresentation() { }

    public static boolean isInternalRuntimeDirective(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        return t.startsWith("[RUNTIME ")
                || t.startsWith("[RUNTIME:")
                || t.startsWith("[deferred:")
                || t.startsWith("[EVIDENCE LOOP STOPPED:")
                || t.startsWith("[RUNAWAY LOOP STOPPED:")
                || t.startsWith("[DUPLICATE COMMAND CACHED:")
                || t.startsWith("[not executed:");
    }

    public static Entry fromToolCall(String toolName, JSONObject args, String rawResult, long durationMs) {
        String name = toolName == null ? "" : toolName.trim();
        String result = rawResult == null ? "" : rawResult;
        boolean internalOnly = isInternalRuntimeDirective(result);
        int exitCode = parseExitCode(result);
        boolean failed = TaskRunPolicy.failed(result)
                || result.trim().startsWith("[TOOL ERROR:")
                || result.trim().startsWith("[TEAM_ERROR:")
                || result.trim().startsWith("[EXPLORE_SUBAGENT ERROR:")
                || (exitCode > 0);
        boolean ok = !failed;

        if ("read_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String range = parseLineRangeDetail(result, args);
            return new Entry(name, "Read", basenameOf(path), path, range, KIND_FILE, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("edit_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : extractEditedPathFromResult(result);
            int[] counts = countDiffLines(result);
            boolean hasDiff = looksLikeUnifiedDiff(result) || counts[0] > 0 || counts[1] > 0;
            String det = hasDiff ? ("+" + counts[0] + " -" + counts[1]) : "";
            return new Entry(name, "Edited", basenameOf(path), path, det, KIND_EDIT, ok, exitCode, durationMs,
                    counts[0], counts[1], hasDiff, internalOnly);
        }

        if ("write_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String verb = result.startsWith("Overwrote ") ? "Overwrote" : "Created";
            String det = "";
            int paren = result.indexOf('(');
            int close = result.indexOf(')', paren + 1);
            if (paren >= 0 && close > paren) det = result.substring(paren + 1, close);
            return new Entry(name, verb, basenameOf(path), path, det, KIND_EDIT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("revert_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            if (path.isEmpty()) path = extractEditedPathFromResult(result);
            return new Entry(name, "Reverted", basenameOf(path), path, "", KIND_EDIT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("grep_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            String target = pat.isEmpty() ? "" : ("\"" + compact(pat, 36) + "\"");
            return new Entry(name, "Search", target, "", extractCountDetail(result), KIND_SEARCH, ok, exitCode,
                    durationMs, 0, 0, false, internalOnly);
        }

        if ("glob_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            return new Entry(name, "Find", compact(pat, 44), "", extractCountDetail(result), KIND_SEARCH, ok, exitCode,
                    durationMs, 0, 0, false, internalOnly);
        }

        if ("run_shell".equals(name)) {
            String cmd = args != null ? args.optString("command", "") : "";
            String det = exitCode > 0 ? ("exit " + exitCode) : (ok ? "" : "failed");
            return new Entry(name, "Run", compactCommand(cmd, 64), "", det, KIND_SHELL, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("observe_app".equals(name)) {
            String pkg = args != null ? args.optString("package", "") : "";
            return new Entry(name, "Observe UI", pkg.isEmpty() ? "active window" : compact(pkg, 42), "", "",
                    KIND_UI, ok, exitCode, durationMs, 0, 0, false, internalOnly);
        }

        if ("act_app".equals(name)) {
            String action = args != null ? args.optString("action", "act") : "act";
            String node = args != null ? args.optString("node", "") : "";
            String target = action + (node.isEmpty() ? "" : " \u00B7 " + compact(node, 32));
            return new Entry(name, "UI", target, "", "", KIND_UI, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("scroll_app".equals(name)) {
            String dir = args != null ? args.optString("direction", "forward") : "forward";
            int dur = args != null ? args.optInt("duration_ms", 0) : 0;
            String target = dir + (dur > 0 ? " \u00B7 " + dur + "ms" : "");
            return new Entry(name, "Scroll UI", target, "", "", KIND_UI, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("rea_dispatch".equals(name) || name.startsWith("rea_")) {
            String op = args != null ? args.optString("op", args.optString("tool", name)) : name;
            String target = args != null
                    ? args.optString("target", args.optString("path", args.optString("package", "")))
                    : "";
            String label = op + (target.isEmpty() ? "" : " \u00B7 " + basenameOf(target));
            return new Entry(name, "REA", compact(label, 52), target, "", KIND_REA, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("delegate_explore".equals(name)) {
            String focus = args != null ? args.optString("focus", args.optString("prompt", "")) : "";
            return new Entry(name, "Explore", compact(focus, 48), "", "", KIND_SUBAGENT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("spawn_teammate".equals(name)) {
            String tmName = args != null ? args.optString("name", "") : "";
            String role = args != null ? args.optString("role", "") : "";
            String target = role.isEmpty() ? tmName : (tmName + " (" + role + ")");
            return new Entry(name, "Teammate", compact(target, 48), "", "", KIND_TEAM, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if (name.startsWith("team_")) {
            String verb = "team_wait".equals(name) ? "Team Wait"
                    : "team_board_read".equals(name) ? "Team Board"
                    : "team_message".equals(name) ? "Team Msg"
                    : "Team Task";
            String target = args != null
                    ? args.optString("title", args.optString("task_id", args.optString("to", "")))
                    : "";
            return new Entry(name, verb, compact(target, 44), "", "", KIND_TEAM, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("update_plan".equals(name)) {
            return new Entry(name, "Plan", "updated steps", "", "", KIND_OTHER, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        if ("save_checkpoint".equals(name) || "save_learning".equals(name)) {
            String sum = args != null ? args.optString("summary", "") : "";
            return new Entry(name, "Checkpoint", compact(sum, 44), "", "", KIND_OTHER, ok, exitCode, durationMs,
                    0, 0, false, internalOnly);
        }

        int[] diffCounts = looksLikeUnifiedDiff(result) ? countDiffLines(result) : new int[] {0, 0};
        boolean hasDiff = diffCounts[0] > 0 || diffCounts[1] > 0;
        String verb = name.isEmpty() ? "Tool" : name;
        return new Entry(name, verb, "", "", "", KIND_OTHER, ok, exitCode, durationMs,
                diffCounts[0], diffCounts[1], hasDiff, internalOnly);
    }

    /** Reconstructs an Entry from either stored metadata or raw historical bubble text. */
    public static Entry fromBubbleJson(JSONObject bubble) {
        if (bubble == null) {
            return new Entry("", "Output", "", "", "", KIND_OTHER, true, -1, 0L, 0, 0, false, false);
        }
        String text = bubble.optString("text", "");
        String toolName = bubble.optString("tool_name", "");
        if (!toolName.isEmpty() || !bubble.optString("tool_verb", "").isEmpty()) {
            boolean internalOnly = bubble.optBoolean("internal_only", false) || isInternalRuntimeDirective(text);
            return new Entry(
                    toolName,
                    bubble.optString("tool_verb", toolName),
                    bubble.optString("tool_target", ""),
                    bubble.optString("tool_target_path", ""),
                    bubble.optString("tool_detail", ""),
                    bubble.optString("tool_kind", KIND_OTHER),
                    bubble.optBoolean("tool_ok", !TaskRunPolicy.failed(text)),
                    bubble.optInt("tool_exit_code", -1),
                    bubble.optLong("tool_duration_ms", 0L),
                    bubble.optInt("diff_add", 0),
                    bubble.optInt("diff_del", 0),
                    bubble.optBoolean("has_diff", false),
                    internalOnly
            );
        }

        String trimmed = text.trim();
        boolean internalOnly = isInternalRuntimeDirective(trimmed);
        if (trimmed.startsWith("$ ")) {
            return new Entry("run_shell", "Command", compactCommand(trimmed.substring(2), 64), "", "",
                    KIND_SHELL, true, 0, 0L, 0, 0, false, false);
        }
        if (trimmed.startsWith("Edited ") || looksLikeUnifiedDiff(trimmed)) {
            int[] c = countDiffLines(trimmed);
            String path = trimmed.startsWith("Edited ") ? extractEditedPathFromResult(trimmed) : "";
            return new Entry("edit_file", "Edited", basenameOf(path), path, "+" + c[0] + " -" + c[1],
                    KIND_EDIT, true, 0, 0L, c[0], c[1], true, internalOnly);
        }
        int exit = parseExitCode(trimmed);
        boolean ok = !TaskRunPolicy.failed(trimmed) && exit <= 0;
        String detail = exit > 0 ? ("exit " + exit) : "";
        return new Entry("", "Output", "", "", detail, KIND_SHELL, ok, exit, 0L, 0, 0, false, internalOnly);
    }

    public static boolean looksLikeUnifiedDiff(String text) {
        if (text == null || text.isEmpty()) return false;
        return (text.contains("\n@@ ") || text.startsWith("@@ ")
                || text.contains("\n--- a/") || text.contains("\n+++ b/")
                || text.startsWith("--- a/"))
                && (text.contains("\n+") || text.contains("\n-"));
    }

    /** Counts '+' and '-' lines while ignoring '+++' and '---' file headers. */
    public static int[] countDiffLines(String text) {
        int add = 0;
        int del = 0;
        if (text == null || text.isEmpty()) return new int[] {0, 0};
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            if (line.startsWith("+++") || line.startsWith("---")) continue;
            if (line.startsWith("+")) add++;
            else if (line.startsWith("-")) del++;
        }
        return new int[] {add, del};
    }

    /** Extracts the diff section from tool output if prefixed by a status header like "Edited ...". */
    public static String extractDiffBody(String text) {
        if (text == null) return "";
        int hunk = text.indexOf("\n@@ ");
        if (hunk >= 0) return text.substring(hunk + 1);
        int hdr = text.indexOf("\n--- a/");
        if (hdr >= 0) return text.substring(hdr + 1);
        return text;
    }

    public static String basenameOf(String path) {
        if (path == null) return "";
        String norm = path.replace('\\', '/').trim();
        int slash = norm.lastIndexOf('/');
        return slash >= 0 && slash + 1 < norm.length() ? norm.substring(slash + 1) : norm;
    }

    private static int parseExitCode(String result) {
        if (result == null || result.isEmpty()) return -1;
        Matcher m = EXIT_CODE_PATTERN.matcher(result);
        if (m.find()) {
            String num = m.group(1) != null ? m.group(1) : m.group(2);
            try { return Integer.parseInt(num); } catch (NumberFormatException ignored) { }
        }
        return -1;
    }

    private static String parseLineRangeDetail(String result, JSONObject args) {
        if (result != null) {
            Matcher m = LINE_RANGE_PATTERN.matcher(result);
            if (m.find()) {
                return "L" + m.group(1);
            }
        }
        if (args != null && args.has("offset")) {
            int off = Math.max(1, args.optInt("offset", 1));
            int lim = Math.max(1, args.optInt("limit", 200));
            return "L" + off + "-" + (off + lim - 1);
        }
        return "";
    }

    private static String extractCountDetail(String result) {
        if (result == null || result.isEmpty()) return "";
        Matcher m = MATCH_COUNT_PATTERN.matcher(result);
        return m.find() ? m.group(0) : "";
    }

    private static String extractEditedPathFromResult(String result) {
        if (result == null) return "";
        String first = result.split("\\r?\\n", 2)[0].trim();
        if (first.startsWith("Edited ")) {
            int br = first.indexOf(" [");
            return (br > 7 ? first.substring(7, br) : first.substring(7)).trim();
        }
        if (first.startsWith("Created ") || first.startsWith("Overwrote ") || first.startsWith("Reverted ")) {
            int sp = first.indexOf(' ');
            int pr = first.indexOf(" (");
            if (sp > 0) return (pr > sp ? first.substring(sp + 1, pr) : first.substring(sp + 1)).trim();
        }
        return "";
    }

    private static final Pattern BOILERPLATE_ASSIGN = Pattern.compile(
            "^[A-Za-z_][A-Za-z0-9_]*=(?:\"[^\"]*\"|'[^']*'|[^\\s]+)$");

    private static String stripShellBoilerplate(String cmd) {
        if (cmd == null) return "";
        String normalized = cmd.replace('\r', '\n').trim();
        if (normalized.isEmpty()) return "";
        int len = normalized.length();
        boolean inSq = false;
        boolean inDq = false;
        boolean esc = false;
        int segStart = 0;
        int i = 0;
        while (i <= len) {
            boolean atEnd = i == len;
            char ch = atEnd ? '\0' : normalized.charAt(i);
            if (!atEnd && esc) {
                esc = false;
                i++;
                continue;
            }
            if (!atEnd && ch == '\\' && !inSq) {
                esc = true;
                i++;
                continue;
            }
            if (!atEnd && ch == '\'' && !inDq) {
                inSq = !inSq;
                i++;
                continue;
            }
            if (!atEnd && ch == '"' && !inSq) {
                inDq = !inDq;
                i++;
                continue;
            }
            boolean isAmp = !atEnd && !inSq && !inDq && ch == '&' && i + 1 < len && normalized.charAt(i + 1) == '&';
            boolean isSep = atEnd || (!inSq && !inDq && (ch == ';' || ch == '\n' || isAmp));
            if (isSep) {
                String seg = normalized.substring(segStart, i).trim();
                int nextStart = atEnd ? len : (isAmp ? i + 2 : i + 1);
                if (seg.isEmpty() || isBoilerplateSegment(seg)) {
                    segStart = nextStart;
                    if (isAmp) i += 2; else i++;
                    continue;
                }
                return normalized.substring(segStart).trim();
            }
            i++;
        }
        return normalized;
    }

    private static boolean isBoilerplateSegment(String seg) {
        String low = seg.toLowerCase(Locale.US);
        if (low.startsWith("export ") || low.startsWith("unset ") || low.startsWith("set -")) return true;
        if (low.startsWith("mkdir -p ") || "cd".equals(low) || low.startsWith("cd ")) return true;
        if (low.matches("^echo\\s+[\"']?[-=]{2,}.*")) return true;
        return BOILERPLATE_ASSIGN.matcher(seg).matches();
    }

    private static String compactCommand(String cmd, int max) {
        if (cmd == null) return "";
        String stripped = stripShellBoilerplate(cmd);
        String source = stripped.isEmpty() ? cmd : stripped;
        String one = source.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, Math.max(1, max - 1)).trim() + "\u2026";
    }

    private static String compact(String s, int max) {
        if (s == null) return "";
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, Math.max(1, max - 1)).trim() + "\u2026";
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
