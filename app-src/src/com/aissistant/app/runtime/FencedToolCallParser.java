package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for fenced tool blocks ({@code ```tool} and valid tool {@code ```json} blocks).
 * Enables compact local models without native Jinja JSON tool-calling support (such as Gemma 2 2B)
 * to invoke the same runtime tools ({@code observe_app}, {@code scroll_app}, {@code act_app},
 * {@code run_shell}, etc.) without sending {@code tools} or {@code role:tool} to llama-server.
 */
public final class FencedToolCallParser {

    private static final int MAX_FENCED_CALLS = 8;

    private static final Set<String> KNOWN_TOOLS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "run_shell",
            "observe_app",
            "act_app",
            "scroll_app",
            "update_plan",
            "save_checkpoint",
            "save_learning",
            "read_learnings",
            "read_skill",
            "list_evidence",
            "read_evidence",
            "search_reference",
            "read_reference",
            "list_skills",
            "list_capabilities",
            "rea_dispatch",
            "read_file",
            "edit_file",
            "write_file",
            "revert_file",
            "glob_files",
            "grep_files",
            "delegate_explore",
            "team_task_create",
            "team_task_update",
            "team_board_read",
            "spawn_teammate",
            "team_wait",
            "team_message"
    )));

    private static final Pattern FENCED_BLOCK = Pattern.compile(
            "(?si)```(tool|json)\\s*\\r?\\n([\\s\\S]*?)```");

    private FencedToolCallParser() { }

    public static boolean isKnownTool(String name) {
        return name != null && KNOWN_TOOLS.contains(name.trim());
    }

    /**
     * Extracts valid tool invocations from fenced {@code ```tool} or {@code ```json} blocks in
     * {@code text}, normalized into OpenAI {@code tool_calls} JSON objects compatible with
     * {@link TaskStepController#validateToolCall(JSONObject)}.
     */
    public static JSONArray extractToolCalls(String text) {
        JSONArray out = new JSONArray();
        if (text == null || text.isEmpty()) return out;
        Matcher m = FENCED_BLOCK.matcher(text);
        int idx = 0;
        while (m.find() && out.length() < MAX_FENCED_CALLS) {
            String body = m.group(2);
            JSONArray parsed = parseBlock(body);
            for (int i = 0; i < parsed.length() && out.length() < MAX_FENCED_CALLS; i++) {
                JSONObject normalized = toOpenAiCall(parsed.optJSONObject(i), idx);
                if (normalized != null) {
                    out.put(normalized);
                    idx++;
                }
            }
        }
        return out;
    }

    /**
     * Removes {@code ```tool} fences unconditionally and {@code ```json} fences only when they
     * represent valid tool calls, leaving regular JSON code examples intact in user-visible prose.
     */
    public static String stripToolFences(String text) {
        if (text == null) return "";
        Matcher m = FENCED_BLOCK.matcher(text);
        StringBuffer sb = new StringBuffer(text.length());
        while (m.find()) {
            String lang = m.group(1) == null ? "" : m.group(1).trim().toLowerCase(Locale.US);
            String body = m.group(2);
            boolean shouldStrip = "tool".equals(lang) || parseBlock(body).length() > 0;
            if (shouldStrip) {
                m.appendReplacement(sb, "");
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    private static JSONArray parseBlock(String raw) {
        JSONArray collected = new JSONArray();
        if (raw == null) return collected;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return collected;

        if (trimmed.startsWith("{")) {
            JSONObject obj = tryObject(trimmed);
            if (obj != null) {
                if (extractNormalizedSpec(obj) != null) collected.put(obj);
                return collected;
            }
        } else if (trimmed.startsWith("[")) {
            JSONArray arr = tryArray(trimmed);
            if (arr != null) {
                for (int i = 0; i < arr.length() && collected.length() < MAX_FENCED_CALLS; i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null && extractNormalizedSpec(item) != null) collected.put(item);
                }
                return collected;
            }
        }

        // Line-by-line fallback when a small model emits multiple compact JSON lines in one ```tool block.
        String[] lines = trimmed.split("\\r?\\n");
        for (String line : lines) {
            if (collected.length() >= MAX_FENCED_CALLS) break;
            String item = line.trim();
            if (!item.startsWith("{") || !item.endsWith("}")) continue;
            JSONObject obj = tryObject(item);
            if (obj != null && extractNormalizedSpec(obj) != null) collected.put(obj);
        }
        return collected;
    }

    private static JSONObject toOpenAiCall(JSONObject rawSpec, int idx) {
        JSONObject spec = extractNormalizedSpec(rawSpec);
        if (spec == null) return null;
        try {
            JSONObject fn = new JSONObject();
            fn.put("name", spec.getString("name"));
            fn.put("arguments", spec.getJSONObject("arguments").toString());
            JSONObject call = new JSONObject();
            call.put("id", "fenced_" + idx);
            call.put("type", "function");
            call.put("function", fn);
            return call;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject extractNormalizedSpec(JSONObject obj) {
        if (obj == null) return null;
        try {
            String toolName = null;
            JSONObject args = new JSONObject();
            if (obj.has("tool") && obj.opt("tool") instanceof String) {
                toolName = obj.optString("tool", "").trim();
                if (!isKnownTool(toolName)) return null;
                JSONObject explicitArgs = obj.optJSONObject("arguments");
                if (explicitArgs != null) {
                    copyInto(explicitArgs, args);
                }
                Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("tool".equals(k) || "arguments".equals(k)) continue;
                    args.put(k, obj.get(k));
                }
            } else if (obj.has("name") && obj.opt("name") instanceof String) {
                toolName = obj.optString("name", "").trim();
                if (!isKnownTool(toolName)) return null;
                Object rawArgs = obj.opt("arguments");
                if (rawArgs instanceof JSONObject) {
                    copyInto((JSONObject) rawArgs, args);
                } else if (rawArgs instanceof String) {
                    String s = ((String) rawArgs).trim();
                    if (!s.isEmpty()) {
                        JSONObject parsedArgs = tryObject(s);
                        if (parsedArgs == null) return null;
                        copyInto(parsedArgs, args);
                    }
                }
            } else {
                return null;
            }

            JSONObject normalized = new JSONObject();
            normalized.put("name", toolName);
            normalized.put("arguments", args);
            return normalized;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void copyInto(JSONObject src, JSONObject dst) {
        if (src == null || dst == null) return;
        Iterator<String> keys = src.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            try { dst.put(k, src.get(k)); } catch (Throwable ignored) { }
        }
    }

    private static JSONObject tryObject(String raw) {
        try { return new JSONObject(raw); } catch (Throwable ignored) { return null; }
    }

    private static JSONArray tryArray(String raw) {
        try { return new JSONArray(raw); } catch (Throwable ignored) { return null; }
    }
}
