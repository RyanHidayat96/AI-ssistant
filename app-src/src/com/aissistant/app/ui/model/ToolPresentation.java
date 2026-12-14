package com.aissistant.app.ui.model;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade + DTO over Rust {@code runtime-fenced-parser-rs} tool presentation engine.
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

        public String headline() {
            if (target.isEmpty()) return verb;
            if (verb.isEmpty()) return target;
            return verb + " " + target;
        }

        public String durationLabel() {
            return AissistantCoreNative.callString("runtime-fenced-parser-rs", "durationLabel", durationMs);
        }

        public String inlineOutputSnippet(int maxLines, int maxChars) {
            return AissistantCoreNative.callString(
                    "runtime-fenced-parser-rs", "inlineOutputSnippet",
                    rawOutputPreview, maxLines, maxChars);
        }

        public String inspectBody() {
            return AissistantCoreNative.callString(
                    "runtime-fenced-parser-rs", "inspectBody", toRustEntryJson());
        }

        public String compactRowLabel() {
            return AissistantCoreNative.callString(
                    "runtime-fenced-parser-rs", "compactRowLabel", toRustEntryJson());
        }

        private String toRustEntryJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("toolName", toolName);
                obj.put("verb", verb);
                obj.put("target", target);
                obj.put("targetPath", targetPath);
                obj.put("detail", detail);
                obj.put("kind", kind);
                obj.put("ok", ok);
                obj.put("exitCode", exitCode);
                obj.put("durationMs", durationMs);
                obj.put("diffAdd", diffAdd);
                obj.put("diffDel", diffDel);
                obj.put("hasDiff", hasDiff);
                obj.put("internalOnly", internalOnly);
                obj.put("displayVerb", displayVerb);
                obj.put("displayTarget", displayTarget);
                obj.put("rawCommand", rawCommand);
                obj.put("rawOutputPreview", rawOutputPreview);
            } catch (Exception ignored) { }
            return obj.toString();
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
        return AissistantCoreNative.callBoolean(
                "runtime-fenced-parser-rs", "isInternalRuntimeDirective", text);
    }

    public static Entry fromToolCall(String toolName, JSONObject args, String rawResult, long durationMs) {
        String raw = AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "fromToolCall",
                toolName, args == null ? null : args.toString(), rawResult, durationMs);
        return entryFromJson(raw);
    }

    public static Entry fromBubbleJson(JSONObject bubble) {
        String raw = AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "fromBubbleJson",
                bubble == null ? null : bubble.toString());
        return entryFromJson(raw);
    }

    public static boolean looksLikeUnifiedDiff(String text) {
        return AissistantCoreNative.callBoolean(
                "runtime-fenced-parser-rs", "looksLikeUnifiedDiff", text);
    }

    public static int[] countDiffLines(String text) {
        String raw = AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "countDiffLines", text);
        try {
            JSONArray arr = new JSONArray(raw);
            return new int[] { arr.optInt(0, 0), arr.optInt(1, 0) };
        } catch (Throwable ignored) {
            return new int[] { 0, 0 };
        }
    }

    public static String extractDiffBody(String text) {
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "extractDiffBody", text);
    }

    public static String basenameOf(String path) {
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "basenameOf", path);
    }

    public static String inFlightLabel(String toolName, JSONObject args) {
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "inFlightLabel",
                toolName, args == null ? null : args.toString());
    }

    public static String[] summarizeShell(String cmd) {
        String raw = AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "summarizeShell", cmd);
        try {
            JSONArray arr = new JSONArray(raw);
            return new String[] {
                    arr.optString(0, "Run"),
                    arr.optString(1, ""),
                    arr.optString(2, "Running")
            };
        } catch (Throwable ignored) {
            return new String[] { "Run", "", "Running" };
        }
    }

    public static String humanizeReaOp(String op, boolean progressive) {
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "humanizeReaOp", op, progressive);
    }

    public static String shortenAndroidPaths(String text) {
        return AissistantCoreNative.callString(
                "runtime-fenced-parser-rs", "shortenAndroidPaths", text);
    }

    private static Entry entryFromJson(String json) {
        try {
            JSONObject o = new JSONObject(json);
            return new Entry(
                    o.optString("toolName", ""),
                    o.optString("verb", "Tool"),
                    o.optString("target", ""),
                    o.optString("targetPath", ""),
                    o.optString("detail", ""),
                    o.optString("kind", KIND_OTHER),
                    o.optBoolean("ok", true),
                    o.optInt("exitCode", -1),
                    o.optLong("durationMs", 0L),
                    o.optInt("diffAdd", 0),
                    o.optInt("diffDel", 0),
                    o.optBoolean("hasDiff", false),
                    o.optBoolean("internalOnly", false),
                    o.optString("displayVerb", ""),
                    o.optString("displayTarget", ""),
                    o.optString("rawCommand", ""),
                    o.optString("rawOutputPreview", "")
            );
        } catch (Throwable ignored) {
            return new Entry("", "Output", "", "", "", KIND_OTHER, true, -1, 0L, 0, 0, false, false);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
