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
        public final String displayVerb;
        public final String displayTarget;
        public final String rawCommand;
        public final String rawOutputPreview;

        public Entry(String toolName, String verb, String target, String targetPath, String detail,
                     String kind, boolean ok, int exitCode, long durationMs,
                     int diffAdd, int diffDel, boolean hasDiff, boolean internalOnly) {
            this(toolName, verb, target, targetPath, detail, kind, ok, exitCode, durationMs,
                    diffAdd, diffDel, hasDiff, internalOnly, verb, target, "", "");
        }

        public Entry(String toolName, String verb, String target, String targetPath, String detail,
                     String kind, boolean ok, int exitCode, long durationMs,
                     int diffAdd, int diffDel, boolean hasDiff, boolean internalOnly,
                     String displayVerb, String displayTarget, String rawCommand, String rawOutputPreview) {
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
            this.displayVerb = nonNull(displayVerb).isEmpty() ? this.verb : nonNull(displayVerb);
            this.displayTarget = nonNull(displayTarget).isEmpty() ? this.target : nonNull(displayTarget);
            this.rawCommand = nonNull(rawCommand);
            this.rawOutputPreview = nonNull(rawOutputPreview);
        }

        public String displayVerb() {
            return displayVerb.isEmpty() ? verb : displayVerb;
        }

        public String displayTarget() {
            return displayTarget.isEmpty() ? target : displayTarget;
        }

        public String displayHeadline() {
            String v = displayVerb();
            String t = displayTarget();
            if (t.isEmpty()) return v;
            if (v.isEmpty()) return t;
            return v + " \u00B7 " + t;
        }

        public String inspectBody() {
            StringBuilder md = new StringBuilder();
            md.append("## ").append(displayHeadline()).append("\n\n");
            md.append("- Status: **").append(ok ? "Completed" : "Failed").append("**");
            if (exitCode >= 0) md.append(" (exit `").append(exitCode).append("`)");
            String dur = durationLabel();
            if (!dur.isEmpty()) md.append(" \u00B7 Duration: `").append(dur).append("`");
            if (hasDiff && (diffAdd > 0 || diffDel > 0)) {
                md.append(" \u00B7 Diff: `+").append(diffAdd).append(" -").append(diffDel).append("`");
            }
            if (!detail.isEmpty() && !hasDiff) md.append(" \u00B7 ").append(detail);
            md.append("\n");
            if (!rawCommand.isEmpty()) {
                md.append("\n### Command / Target\n```sh\n").append(rawCommand.trim()).append("\n```\n");
            }
            if (!rawOutputPreview.isEmpty()) {
                md.append("\n### Output\n```\n").append(rawOutputPreview.trim()).append("\n```\n");
            }
            return md.toString();
        }

        public String inlineOutputSnippet(int maxLines, int maxChars) {
            String src = rawOutputPreview.trim();
            if (src.isEmpty()) return "";
            String[] lines = src.split("\\r?\\n");
            StringBuilder sb = new StringBuilder();
            int limitLines = Math.max(1, maxLines);
            int limitChars = Math.max(40, maxChars);
            int shown = 0;
            for (int i = 0; i < lines.length && shown < limitLines; i++) {
                String line = lines[i];
                if (sb.length() > 0) sb.append('\n');
                int remain = limitChars - sb.length();
                if (remain <= 0) break;
                if (line.length() > remain) {
                    sb.append(line, 0, remain).append("\u2026");
                    shown++;
                    break;
                }
                sb.append(line);
                shown++;
            }
            if (lines.length > shown && sb.length() + 4 < limitChars && !sb.toString().endsWith("\u2026")) {
                sb.append("\n\u2026 (+").append(lines.length - shown).append(" lines)");
            }
            return sb.toString();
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
                if (!displayVerb.isEmpty() && !displayVerb.equals(verb)) obj.put("display_verb", displayVerb);
                if (!displayTarget.isEmpty() && !displayTarget.equals(target)) obj.put("display_target", displayTarget);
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
            String cmdStr = path.isEmpty() ? "" : (range.isEmpty() ? path : path + " (" + range + ")");
            return new Entry(name, "Read", basenameOf(path), path, range, KIND_FILE, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Read", basenameOf(path), cmdStr, capPreview(result, 4000));
        }

        if ("edit_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : extractEditedPathFromResult(result);
            int[] counts = countDiffLines(result);
            boolean hasDiff = looksLikeUnifiedDiff(result) || counts[0] > 0 || counts[1] > 0;
            String det = hasDiff ? ("+" + counts[0] + " -" + counts[1]) : "";
            return new Entry(name, "Edited", basenameOf(path), path, det, KIND_EDIT, ok, exitCode, durationMs,
                    counts[0], counts[1], hasDiff, internalOnly,
                    "Edited", basenameOf(path), path, capPreview(result, 4000));
        }

        if ("write_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String verb = result.startsWith("Overwrote ") ? "Overwrote" : "Created";
            String det = "";
            int paren = result.indexOf('(');
            int close = result.indexOf(')', paren + 1);
            if (paren >= 0 && close > paren) det = result.substring(paren + 1, close);
            return new Entry(name, verb, basenameOf(path), path, det, KIND_EDIT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, verb, basenameOf(path), path, capPreview(result, 4000));
        }

        if ("revert_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            if (path.isEmpty()) path = extractEditedPathFromResult(result);
            return new Entry(name, "Reverted", basenameOf(path), path, "", KIND_EDIT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Reverted", basenameOf(path), path, capPreview(result, 4000));
        }

        if ("grep_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            String target = pat.isEmpty() ? "" : ("\"" + compact(pat, 36) + "\"");
            return new Entry(name, "Search", target, "", extractCountDetail(result), KIND_SEARCH, ok, exitCode,
                    durationMs, 0, 0, false, internalOnly,
                    "Search", target, pat, capPreview(result, 4000));
        }

        if ("glob_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            return new Entry(name, "Find", compact(pat, 44), "", extractCountDetail(result), KIND_SEARCH, ok, exitCode,
                    durationMs, 0, 0, false, internalOnly,
                    "Find", compact(pat, 44), pat, capPreview(result, 4000));
        }

        if ("run_shell".equals(name)) {
            String cmd = args != null ? args.optString("command", "") : "";
            String det = exitCode > 0 ? ("exit " + exitCode) : (ok ? "" : "failed");
            String[] shellSummary = summarizeShell(cmd);
            return new Entry(name, "Run", compactCommand(cmd, 64), "", det, KIND_SHELL, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, shellSummary[0], shellSummary[1],
                    stripShellBoilerplate(cmd), capPreview(result, 4000));
        }

        if ("observe_app".equals(name)) {
            String pkg = args != null ? args.optString("package", "") : "";
            return new Entry(name, "Observe UI", pkg.isEmpty() ? "active window" : compact(pkg, 42), "", "",
                    KIND_UI, ok, exitCode, durationMs, 0, 0, false, internalOnly,
                    "Observe UI", pkg.isEmpty() ? "active window" : compact(pkg, 36), "", capPreview(result, 4000));
        }

        if ("act_app".equals(name)) {
            String action = args != null ? args.optString("action", "act") : "act";
            String node = args != null ? args.optString("node", "") : "";
            String target = action + (node.isEmpty() ? "" : " \u00B7 " + compact(node, 32));
            return new Entry(name, "UI", target, "", "", KIND_UI, ok, exitCode, durationMs,
                    0, 0, false, internalOnly,
                    "UI " + compact(action, 18), compact(node, 36), "", capPreview(result, 2000));
        }

        if ("scroll_app".equals(name)) {
            String dir = args != null ? args.optString("direction", "forward") : "forward";
            int dur = args != null ? args.optInt("duration_ms", 0) : 0;
            String target = dir + (dur > 0 ? " \u00B7 " + dur + "ms" : "");
            return new Entry(name, "Scroll UI", target, "", "", KIND_UI, ok, exitCode, durationMs,
                    0, 0, false, internalOnly,
                    "Scroll UI", target, "", capPreview(result, 2000));
        }

        if ("rea_dispatch".equals(name) || name.startsWith("rea_")) {
            String op = args != null ? args.optString("op", args.optString("tool", name)) : name;
            String target = args != null
                    ? args.optString("target", args.optString("path", args.optString("package",
                    args.optString("className", args.optString("class_name", args.optString("method", ""))))))
                    : "";
            String label = op + (target.isEmpty() ? "" : " \u00B7 " + basenameOf(target));
            String cleanVerb = humanizeReaOp(op, false);
            String cleanTarget = semanticReaTarget(args, target);
            return new Entry(name, "REA", compact(label, 52), target, "", KIND_REA, ok, exitCode, durationMs,
                    0, 0, false, internalOnly,
                    cleanVerb, cleanTarget,
                    op + (cleanTarget.isEmpty() ? "" : " " + cleanTarget), capPreview(result, 4000));
        }

        if ("delegate_explore".equals(name)) {
            String focus = args != null ? args.optString("focus", args.optString("prompt", "")) : "";
            return new Entry(name, "Explore", compact(focus, 48), "", "", KIND_SUBAGENT, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Explore", compact(focus, 44), focus, capPreview(result, 4000));
        }

        if ("spawn_teammate".equals(name)) {
            String tmName = args != null ? args.optString("name", "") : "";
            String role = args != null ? args.optString("role", "") : "";
            boolean fork = args != null && args.optBoolean("inherit_context", false);
            String target = role.isEmpty() ? tmName : (tmName + " (" + role + ")");
            if (fork) target = target + " \u00B7 fork";
            String brief = args != null ? args.optString("brief", "") : "";
            return new Entry(name, "Teammate", compact(target, 48), "", "", KIND_TEAM, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Teammate", compact(target, 44), brief, capPreview(result, 4000));
        }

        if (name.startsWith("team_")) {
            String verb = "team_wait".equals(name) ? "Team Wait"
                    : "team_board_read".equals(name) ? "Team Board"
                    : "team_message".equals(name) ? "Team Msg"
                    : "team_interrupt".equals(name) ? "Interrupt"
                    : "Team Task";
            String act = args != null ? args.optString("action", "").trim() : "";
            String rawTarget = args != null
                    ? args.optString("title", args.optString("task_id",
                    args.optString("name", args.optString("to", ""))))
                    : "";
            String target = !act.isEmpty() && !rawTarget.isEmpty() ? (act + " " + rawTarget) : rawTarget;
            return new Entry(name, verb, compact(target, 44), "", "", KIND_TEAM, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, verb, compact(target, 44), target, capPreview(result, 4000));
        }

        if ("update_plan".equals(name)) {
            return new Entry(name, "Plan", "updated steps", "", "", KIND_OTHER, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Plan", "updated steps", "", capPreview(result, 2000));
        }

        if ("save_checkpoint".equals(name) || "save_learning".equals(name)) {
            String sum = args != null ? args.optString("summary", "") : "";
            return new Entry(name, "Checkpoint", compact(sum, 44), "", "", KIND_OTHER, ok, exitCode, durationMs,
                    0, 0, false, internalOnly, "Checkpoint", compact(sum, 44), sum, capPreview(result, 2000));
        }

        int[] diffCounts = looksLikeUnifiedDiff(result) ? countDiffLines(result) : new int[] {0, 0};
        boolean hasDiff = diffCounts[0] > 0 || diffCounts[1] > 0;
        String verb = name.isEmpty() ? "Tool" : name;
        return new Entry(name, verb, "", "", "", KIND_OTHER, ok, exitCode, durationMs,
                diffCounts[0], diffCounts[1], hasDiff, internalOnly,
                humanizeSnakeCase(verb, false), "", args == null ? "" : args.toString(), capPreview(result, 4000));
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
            String tv = bubble.optString("tool_verb", toolName);
            String tt = bubble.optString("tool_target", "");
            return new Entry(
                    toolName,
                    tv,
                    tt,
                    bubble.optString("tool_target_path", ""),
                    bubble.optString("tool_detail", ""),
                    bubble.optString("tool_kind", KIND_OTHER),
                    bubble.optBoolean("tool_ok", !TaskRunPolicy.failed(text)),
                    bubble.optInt("tool_exit_code", -1),
                    bubble.optLong("tool_duration_ms", 0L),
                    bubble.optInt("diff_add", 0),
                    bubble.optInt("diff_del", 0),
                    bubble.optBoolean("has_diff", false),
                    internalOnly,
                    bubble.optString("display_verb", tv),
                    bubble.optString("display_target", tt),
                    "",
                    capPreview(text, 4000)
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
                if (seg.isEmpty() || isBoilerplateSegment(seg)
                        || (!atEnd && (seg.equalsIgnoreCase("echo") || seg.toLowerCase(Locale.US).startsWith("echo "))
                        && !normalized.substring(nextStart).trim().isEmpty())) {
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

    /** Human-readable progressive status label while a tool call is currently executing. */
    public static String inFlightLabel(String toolName, JSONObject args) {
        String name = toolName == null ? "" : toolName.trim();
        if ("read_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String base = basenameOf(path);
            return base.isEmpty() ? "Reading file\u2026" : "Reading " + base;
        }
        if ("edit_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String base = basenameOf(path);
            return base.isEmpty() ? "Editing file\u2026" : "Editing " + base;
        }
        if ("write_file".equals(name)) {
            String path = args != null ? args.optString("path", "") : "";
            String base = basenameOf(path);
            return base.isEmpty() ? "Writing file\u2026" : "Writing " + base;
        }
        if ("grep_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            return pat.isEmpty() ? "Searching codebase\u2026" : "Searching \"" + compact(pat, 28) + "\"";
        }
        if ("glob_files".equals(name)) {
            String pat = args != null ? args.optString("pattern", "") : "";
            return pat.isEmpty() ? "Finding files\u2026" : "Finding " + compact(pat, 30);
        }
        if ("observe_app".equals(name)) {
            String pkg = args != null ? args.optString("package", "") : "";
            return pkg.isEmpty() ? "Observing screen\u2026" : "Observing " + compact(pkg, 32);
        }
        if ("act_app".equals(name)) {
            String action = args != null ? args.optString("action", "") : "";
            return action.isEmpty() ? "Interacting with UI\u2026" : "Interacting \u00B7 " + compact(action, 24);
        }
        if ("scroll_app".equals(name)) {
            return "Scrolling screen\u2026";
        }
        if ("rea_dispatch".equals(name) || name.startsWith("rea_")) {
            String op = args != null ? args.optString("op", args.optString("tool", name)) : name;
            String target = args != null
                    ? args.optString("target", args.optString("path", args.optString("package",
                    args.optString("className", args.optString("class_name", args.optString("method", ""))))))
                    : "";
            String verb = humanizeReaOp(op, true);
            String cleanTarget = semanticReaTarget(args, target);
            return cleanTarget.isEmpty() ? verb + "\u2026" : verb + " \u00B7 " + cleanTarget;
        }
        if ("run_shell".equals(name)) {
            String cmd = args != null ? args.optString("command", "") : "";
            String[] summary = summarizeShell(cmd);
            if (summary[1].isEmpty()) return summary[2] + "\u2026";
            return summary[2] + " " + compact(summary[1], 36);
        }
        if ("delegate_explore".equals(name)) {
            String focus = args != null ? args.optString("focus", args.optString("prompt", "")) : "";
            return focus.isEmpty() ? "Exploring\u2026" : "Exploring \u00B7 " + compact(focus, 32);
        }
        if ("spawn_teammate".equals(name) || name.startsWith("team_")) {
            return "Coordinating team\u2026";
        }
        if (name.isEmpty()) return "Working\u2026";
        return humanizeSnakeCase(name, true) + "\u2026";
    }

    /** General semantic shell command summarizer: [nounVerb, compactTarget, progressiveVerb]. */
    public static String[] summarizeShell(String cmd) {
        String clean = stripShellBoilerplate(cmd);
        if (clean.isEmpty()) clean = nonNull(cmd).trim();
        if (clean.isEmpty()) return new String[] {"Run", "", "Running"};
        // Inspect the first substantive segment before any trailing pipe if needed, or whole short cmd
        java.util.List<String> tokens = splitShellTokens(clean);
        if (tokens.isEmpty()) return new String[] {"Run", shortenAndroidPaths(compact(clean, 48)), "Running"};
        String bin = basenameOf(tokens.get(0)).toLowerCase(Locale.US);

        if ("cp".equals(bin) || "mv".equals(bin)) {
            boolean isMove = "mv".equals(bin);
            java.util.List<String> paths = new java.util.ArrayList<>();
            for (int i = 1; i < tokens.size(); i++) {
                String tok = tokens.get(i);
                if ("&&".equals(tok) || ";".equals(tok) || "|".equals(tok)) break;
                if (tok.startsWith("-")) continue;
                paths.add(tok);
            }
            String chosen = "";
            if (paths.size() >= 2) {
                String dst = paths.get(paths.size() - 1);
                String src = paths.get(paths.size() - 2);
                String dstBase = basenameOf(dst);
                String srcBase = basenameOf(src);
                // Prefer destination name if it is a filename (has extension and isn't trailing slash/dir), else source basename
                boolean dstIsFile = !dst.endsWith("/") && dstBase.contains(".");
                chosen = dstIsFile ? dstBase : (!srcBase.isEmpty() ? srcBase : dstBase);
            } else if (!paths.isEmpty()) {
                chosen = basenameOf(paths.get(0));
            }
            return new String[] {
                    isMove ? "Move" : "Copy",
                    compact(shortenAndroidPaths(chosen), 44),
                    isMove ? "Moving" : "Copying"
            };
        }

        if ("pm".equals(bin) && tokens.size() >= 2) {
            String sub = tokens.get(1).toLowerCase(Locale.US);
            if ("path".equals(sub)) {
                String pkg = tokens.size() >= 3 ? tokens.get(2) : "";
                return new String[] {"Locate APK", compact(pkg, 42), "Locating APK"};
            }
            if ("list".equals(sub)) {
                String arg = tokens.size() >= 4 ? tokens.get(tokens.size() - 1) : "";
                return new String[] {"List packages", arg.startsWith("-") ? "" : compact(arg, 36), "Listing packages"};
            }
            if ("install".equals(sub)) {
                String arg = tokens.get(tokens.size() - 1);
                return new String[] {"Install APK", basenameOf(arg), "Installing APK"};
            }
        }

        if ("unzip".equals(bin)) {
            String archive = "";
            for (int i = 1; i < tokens.size(); i++) {
                String tok = tokens.get(i);
                if (tok.startsWith("-")) {
                    if ("-d".equals(tok) && i + 1 < tokens.size()) i++;
                    continue;
                }
                if (tok.endsWith(".apk") || tok.endsWith(".zip") || tok.endsWith(".apkm") || tok.endsWith(".jar")) {
                    archive = basenameOf(tok);
                    break;
                }
            }
            return new String[] {"Extract", compact(archive, 42), "Extracting"};
        }

        if ("dumpsys".equals(bin)) {
            String svc = tokens.size() >= 2 && !tokens.get(1).startsWith("-") ? tokens.get(1) : "system";
            return new String[] {"Inspect system", compact(svc, 36), "Inspecting"};
        }

        if ("am".equals(bin) && tokens.size() >= 2) {
            String sub = tokens.get(1).toLowerCase(Locale.US);
            if ("start".equals(sub) || "force-stop".equals(sub)) {
                String target = "";
                for (int i = 2; i < tokens.size(); i++) {
                    if ("-n".equals(tokens.get(i)) && i + 1 < tokens.size()) { target = tokens.get(i + 1); break; }
                    if (!tokens.get(i).startsWith("-")) target = tokens.get(i);
                }
                boolean stop = "force-stop".equals(sub);
                return new String[] {
                        stop ? "Stop app" : "Launch app",
                        compact(target, 40),
                        stop ? "Stopping app" : "Launching app"
                };
            }
        }

        if ("ls".equals(bin) || "find".equals(bin)) {
            String pathArg = "";
            for (int i = 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if ("|".equals(t) || ";".equals(t) || "&&".equals(t) || "||".equals(t)) break;
                if (t.contains(">") || t.contains("<")) continue;
                if (!t.startsWith("-") && !t.startsWith("!")) { pathArg = t; break; }
            }
            return new String[] {"Browse", compact(shortenAndroidPaths(pathArg), 42), "Browsing"};
        }

        if ("grep".equals(bin) || "rg".equals(bin)) {
            String pat = "";
            for (int i = 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (!t.startsWith("-")) { pat = t; break; }
            }
            return new String[] {"Search", compact(pat, 38), "Searching"};
        }

        if ("rm".equals(bin)) {
            String pathArg = "";
            for (int i = 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (!t.startsWith("-")) { pathArg = basenameOf(t); break; }
            }
            return new String[] {"Remove", compact(pathArg, 38), "Removing"};
        }

        return new String[] {"Run", shortenAndroidPaths(compactCommand(clean, 52)), "Running"};
    }

    public static String humanizeReaOp(String op, boolean progressive) {
        String key = nonNull(op).trim().toLowerCase(Locale.US);
        if (key.equals("inspect_android_package") || key.equals("inspect_adb_package") || key.equals("android_inspect")) {
            return progressive ? "Inspecting APK" : "Inspect APK";
        }
        if (key.equals("search_android_classes")) return progressive ? "Searching classes" : "Search classes";
        if (key.equals("inspect_android_class")) return progressive ? "Inspecting class" : "Inspect class";
        if (key.equals("inspect_android_method")) return progressive ? "Disassembling method" : "Disassemble method";
        if (key.equals("trace_android_references")) return progressive ? "Tracing references" : "Trace refs";
        if (key.equals("project_android_application_graph")) return progressive ? "Mapping app graph" : "Map app graph";
        if (key.equals("decode_android_resources")) return progressive ? "Decoding resources" : "Decode resources";
        if (key.equals("instrument_with_frida")) return progressive ? "Running Frida hook" : "Frida hook";
        if (key.equals("open_binary") || key.equals("inspect_elf_sections")) return progressive ? "Analyzing binary" : "Analyze binary";
        if (key.equals("disassemble_binary_function")) return progressive ? "Disassembling binary" : "Disassemble binary";
        if (key.equals("patch_binary_bytes")) return progressive ? "Patching binary" : "Patch binary";
        return humanizeSnakeCase(key, progressive);
    }

    private static String semanticReaTarget(JSONObject args, String fallbackTarget) {
        if (args != null) {
            JSONObject opts = args.optJSONObject("options");
            String cls = pickNonEmpty(opts, args, "class", "class_name", "className");
            String method = pickNonEmpty(opts, args, "method", "method_name", "methodName", "symbol");
            String query = pickNonEmpty(opts, args, "query", "keyword", "q");
            if (!cls.isEmpty() && !method.isEmpty()) {
                return compact(shortClassName(cls) + "." + method, 42);
            }
            if (!cls.isEmpty()) {
                return compact(shortClassName(cls), 42);
            }
            if (!query.isEmpty()) {
                return "\"" + compact(query, 32) + "\"";
            }
            if (!method.isEmpty()) {
                return compact(method, 40);
            }
        }
        return compactReaTarget(fallbackTarget);
    }

    private static String pickNonEmpty(JSONObject opts, JSONObject top, String... keys) {
        for (String k : keys) {
            if (opts != null) {
                String v = opts.optString(k, "").trim();
                if (!v.isEmpty()) return v;
            }
            if (top != null) {
                String v = top.optString(k, "").trim();
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static String shortClassName(String cls) {
        String c = nonNull(cls).trim();
        if (c.startsWith("L") && c.endsWith(";")) {
            c = c.substring(1, c.length() - 1).replace('/', '.');
        }
        int dot = c.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < c.length()) return c.substring(dot + 1);
        return c;
    }

    private static String compactReaTarget(String target) {
        String t = nonNull(target).trim();
        if (t.isEmpty()) return "";
        if (t.contains("/") || t.contains("\\")) return compact(basenameOf(t), 40);
        // Compact long Java class descriptor e.g. Lcom/foo/bar/VipManager; -> VipManager
        if (t.startsWith("L") && t.endsWith(";") && t.contains("/")) {
            int slash = t.lastIndexOf('/');
            return compact(t.substring(slash + 1, t.length() - 1), 40);
        }
        return compact(t, 40);
    }

    private static String humanizeSnakeCase(String s, boolean progressive) {
        String clean = nonNull(s).trim().replaceFirst("^rea_", "");
        if (clean.isEmpty()) return progressive ? "Working" : "Action";
        String[] parts = clean.split("[_-]+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            if (i == 0 && progressive) {
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            } else if (i == 0) {
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            } else {
                sb.append(p);
            }
        }
        return sb.length() == 0 ? (progressive ? "Working" : "Action") : sb.toString();
    }

    public static String shortenAndroidPaths(String text) {
        if (text == null || text.isEmpty()) return "";
        String out = text.replaceAll("/data/app/~~[^/\\s\"']+/([^/\\s\"']+)/", "$1/");
        out = out.replaceAll("/data/user/\\d+/[^/\\s\"']+/files/agent-work/", "<work>/");
        out = out.replaceAll("/data/user/\\d+/[^/\\s\"']+/files/", "<app>/");
        out = out.replace("/data/local/tmp/", "<tmp>/");
        return out;
    }

    private static java.util.List<String> splitShellTokens(String cmd) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (cmd == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean inSq = false;
        boolean inDq = false;
        boolean esc = false;
        int n = cmd.length();
        for (int i = 0; i < n; i++) {
            char ch = cmd.charAt(i);
            if (esc) { cur.append(ch); esc = false; continue; }
            if (ch == '\\' && !inSq) { esc = true; continue; }
            if (ch == '\'' && !inDq) { inSq = !inSq; continue; }
            if (ch == '"' && !inSq) { inDq = !inDq; continue; }
            if (!inSq && !inDq) {
                if (Character.isWhitespace(ch)) {
                    if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
                    continue;
                }
                if (ch == ';' || ch == '|' || ch == '&') {
                    if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
                    if ((ch == '&' || ch == '|') && i + 1 < n && cmd.charAt(i + 1) == ch) {
                        out.add(ch == '&' ? "&&" : "||");
                        i++;
                    } else {
                        out.add(String.valueOf(ch));
                    }
                    continue;
                }
            }
            cur.append(ch);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String capPreview(String text, int maxChars) {
        if (text == null || text.isEmpty()) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, maxChars) + "\n\u2026 [truncated]";
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
