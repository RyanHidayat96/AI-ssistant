package com.aissistant.app.local;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guardrail helpers exclusively for on-device GGUF model execution.
 * Isolates text-only vision stripping, non-destructive history sanitization,
 * {@code <think>} cleanup, and Jinja/context failure classification without affecting cloud runs.
 */
public final class LocalModelGuard {

    public static final String IMAGE_OMITTED_MARKER = "[Image omitted: active local model is text-only]";

    private static final int LOGICAL_IMAGE_CHARS = 1200;

    private static final Pattern THINK_CLOSED_RE = Pattern.compile(
            "(?is)<think\\b[^>]*>(.*?)</think\\s*>");
    private static final Pattern THINK_UNCLOSED_TAIL_RE = Pattern.compile(
            "(?is)<think\\b[^>]*>(.*)$");

    private LocalModelGuard() { }

    /** Counts logical character weight without letting raw base64 image payloads inflate budgets. */
    public static int logicalPayloadChars(List<JSONObject> msgs) {
        if (msgs == null || msgs.isEmpty()) return 0;
        int total = 0;
        for (int i = 0; i < msgs.size(); i++) {
            total += logicalMessageChars(msgs.get(i));
        }
        return total;
    }

    public static int logicalPayloadChars(JSONArray msgs) {
        if (msgs == null || msgs.length() == 0) return 0;
        int total = 0;
        for (int i = 0; i < msgs.length(); i++) {
            total += logicalMessageChars(msgs.optJSONObject(i));
        }
        return total;
    }

    private static int logicalMessageChars(JSONObject msg) {
        if (msg == null) return 0;
        int total = 24;
        Object content = msg.opt("content");
        if (content instanceof String) {
            total += ((String) content).length();
        } else if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) continue;
                String kind = part.optString("type", "");
                if ("image_url".equals(kind)) {
                    total += LOGICAL_IMAGE_CHARS;
                } else if ("text".equals(kind)) {
                    total += part.optString("text", "").length();
                } else {
                    total += part.toString().length();
                }
            }
        } else if (content != null && content != JSONObject.NULL) {
            total += content.toString().length();
        }
        JSONArray calls = msg.optJSONArray("tool_calls");
        if (calls != null) total += calls.toString().length();
        String tcId = msg.optString("tool_call_id", "");
        if (!tcId.isEmpty()) total += tcId.length() + 12;
        return total;
    }

    /**
     * Produces a deep-copied working list safe for a local GGUF engine.
     * Never mutates {@code source} so switching back to a cloud model preserves full session history.
     */
    public static List<JSONObject> sanitizeMessagesForLocal(
            List<JSONObject> source, boolean allowTools, boolean visionSupported) {
        List<JSONObject> working = new ArrayList<>();
        if (source == null || source.isEmpty()) return working;

        for (int i = 0; i < source.size(); i++) {
            JSONObject orig = source.get(i);
            if (orig == null) continue;
            JSONObject copy;
            try {
                copy = new JSONObject(orig.toString());
            } catch (Throwable t) {
                continue;
            }
            copy.remove("reasoning_content");
            copy.remove("reasoning");

            String role = copy.optString("role", "");
            if ("tool".equals(role) && !allowTools) {
                String txt = extractSanitizedText(copy.opt("content"), true);
                if (!txt.isEmpty()) {
                    try {
                        JSONObject merged = new JSONObject();
                        merged.put("role", "user");
                        merged.put("content", "[Tool output]\n" + txt);
                        working.add(merged);
                    } catch (Throwable ignored) { }
                }
                continue;
            }

            if (!visionSupported && copy.opt("content") instanceof JSONArray) {
                try {
                    String plain = extractSanitizedText(copy.opt("content"), true);
                    copy.put("content", plain);
                } catch (Throwable ignored) { }
            }

            JSONArray toolCalls = copy.optJSONArray("tool_calls");
            if (toolCalls != null) {
                if (!allowTools) {
                    copy.remove("tool_calls");
                    String txt = copy.optString("content", "").trim();
                    if (txt.isEmpty()) continue;
                } else {
                    JSONArray repaired = sanitizeToolCalls(toolCalls);
                    if (repaired.length() == 0) {
                        copy.remove("tool_calls");
                    } else {
                        try { copy.put("tool_calls", repaired); } catch (Throwable ignored) { }
                    }
                }
            }

            if ("assistant".equals(role)
                    && copy.optJSONArray("tool_calls") == null
                    && copy.optString("content", "").trim().isEmpty()) {
                continue;
            }

            if (!allowTools && ("user".equals(role) || "assistant".equals(role))
                    && !working.isEmpty()) {
                JSONObject prev = working.get(working.size() - 1);
                if (prev != null && role.equals(prev.optString("role", ""))
                        && prev.optJSONArray("tool_calls") == null
                        && prev.opt("content") instanceof String
                        && copy.opt("content") instanceof String) {
                    String a = prev.optString("content", "").trim();
                    String b = copy.optString("content", "").trim();
                    if (!a.isEmpty() && !b.isEmpty()) {
                        try { prev.put("content", a + "\n\n" + b); } catch (Throwable ignored) { }
                    } else if (a.isEmpty()) {
                        try { prev.put("content", b); } catch (Throwable ignored) { }
                    }
                    continue;
                }
            }
            working.add(copy);
        }

        while (!working.isEmpty() && "tool".equals(working.get(0).optString("role", ""))) {
            working.remove(0);
        }
        return working;
    }

    private static JSONArray sanitizeToolCalls(JSONArray raw) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject tc = raw.optJSONObject(i);
            if (tc == null) continue;
            JSONObject fn = tc.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String args = fn.optString("arguments", "").trim();
            String fixedArgs = isValidJsonObjectOrArray(args) ? (args.isEmpty() ? "{}" : args) : "{}";
            try {
                JSONObject copy = new JSONObject(tc.toString());
                JSONObject fnCopy = copy.optJSONObject("function");
                if (fnCopy != null) fnCopy.put("arguments", fixedArgs);
                out.put(copy);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static boolean isValidJsonObjectOrArray(String raw) {
        if (raw == null || raw.isEmpty()) return true;
        try {
            if (raw.startsWith("{")) {
                new JSONObject(raw);
                return true;
            }
            if (raw.startsWith("[")) {
                new JSONArray(raw);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private static String extractSanitizedText(Object content, boolean markOmittedImage) {
        if (content == null || content == JSONObject.NULL) return "";
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) continue;
                String kind = part.optString("type", "");
                if ("text".equals(kind)) {
                    String t = part.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                } else if ("image_url".equals(kind) && markOmittedImage) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(IMAGE_OMITTED_MARKER);
                }
            }
            return sb.toString();
        }
        return content.toString();
    }

    /** Strips all closed and trailing unclosed {@code <think>...</think>} blocks from model prose. */
    public static String stripThinkBlocks(String text) {
        if (text == null || text.isEmpty()) return "";
        String noClosed = THINK_CLOSED_RE.matcher(text).replaceAll("");
        String noOpen = THINK_UNCLOSED_TAIL_RE.matcher(noClosed).replaceAll("");
        return noOpen.trim();
    }

    /** Collects the text of all closed or unclosed {@code <think>} blocks in order. */
    public static String extractAllThinkBlocks(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        Matcher closed = THINK_CLOSED_RE.matcher(text);
        StringBuffer remainder = new StringBuffer();
        while (closed.find()) {
            String body = closed.group(1) == null ? "" : closed.group(1).trim();
            if (!body.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(body);
            }
            closed.appendReplacement(remainder, "");
        }
        closed.appendTail(remainder);
        Matcher tail = THINK_UNCLOSED_TAIL_RE.matcher(remainder.toString());
        if (tail.find()) {
            String body = tail.group(1) == null ? "" : tail.group(1).trim();
            if (!body.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(body);
            }
        }
        return sb.toString().trim();
    }

    public static boolean isJinjaTemplateFailure(int statusCode, String error) {
        if ((statusCode != 400 && statusCode != 500 && statusCode != 0) || error == null) return false;
        String low = error.toLowerCase(Locale.US);
        return low.contains("jinja")
                || low.contains("chat template")
                || low.contains("template error")
                || low.contains("roles must alternate")
                || (low.contains("failed to parse") && (low.contains("tool") || low.contains("json")))
                || (low.contains("template") && low.contains("exception"));
    }

    public static int safeMaxCtxForModel(String modelPathOrName, long totalRamBytes) {
        int base = LocalModelCatalog.recommendedCtxSize(totalRamBytes);
        String low = modelPathOrName == null ? "" : modelPathOrName.toLowerCase(Locale.US);
        boolean legacy8k = low.contains("gemma-2") || low.contains("gemma2")
                || ((low.contains("llama-3-") || low.contains("llama3-") || low.contains("llama-3.0"))
                && !low.contains("llama-3.1") && !low.contains("llama-3.2") && !low.contains("llama32"));
        if (legacy8k) return Math.min(base, 8192);
        boolean is8bOr9b = low.contains("-8b") || low.contains("-9b")
                || low.contains("_8b") || low.contains("_9b");
        double totalGb = totalRamBytes > 0 ? totalRamBytes / (1024.0 * 1024.0 * 1024.0) : 0.0;
        if (is8bOr9b && totalGb <= 12.5) return Math.min(base, 8192);
        return base;
    }

    /** Optional runtime process probe registered by Android LocalLlmManager to keep AiClient JVM-testable. */
    public interface LocalProcessProbe {
        boolean isProcessAlive();
        boolean wasLikelyOom();
    }

    private static volatile LocalProcessProbe localProcessProbe;

    public static void setLocalProcessProbe(LocalProcessProbe probe) {
        localProcessProbe = probe;
    }

    public static boolean isLocalProcessAlive() {
        LocalProcessProbe p = localProcessProbe;
        return p == null || p.isProcessAlive();
    }

    public static boolean wasLocalProcessLikelyOom() {
        LocalProcessProbe p = localProcessProbe;
        return p != null && p.wasLikelyOom();
    }
}
