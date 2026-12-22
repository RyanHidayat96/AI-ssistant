package com.aissistant.app;

import com.aissistant.app.runtime.FencedToolCallParser;
import com.aissistant.app.runtime.TaskStepController;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Verifies fenced tool call extraction and stripping for local GGUF models without native
 * Jinja JSON tool schemas.
 */
public final class FencedToolCallParserTest {
    private FencedToolCallParserTest() { }

    public static void run() throws Exception {
        testCompactToolBlock();
        testOpenAiShapeJsonBlock();
        testArrayAndMultiLineBlocks();
        testIgnoresRegularAndUnknownJson();
        testToolJsonAndMalformedToolFence();
        testCoalesceConsecutiveUserMessages();
        System.out.println("FencedToolCallParserTest: PASS");
    }

    private static void testCompactToolBlock() throws Exception {
        String reply = "Saya buka aplikasi target dulu.\n```tool\n"
                + "{\"tool\":\"observe_app\",\"package\":\"com.example.demo\"}\n```";
        JSONArray calls = FencedToolCallParser.extractToolCalls(reply);
        check(calls.length() == 1, "expected 1 compact fenced tool call");
        JSONObject call = calls.getJSONObject(0);
        TaskStepController.ToolValidation val = TaskStepController.validateToolCall(call);
        check(val.valid && "observe_app".equals(val.name), "validateToolCall should accept observe_app");
        check("com.example.demo".equals(val.arguments.optString("package")), "package argument preserved");

        String stripped = FencedToolCallParser.stripToolFences(reply);
        check("Saya buka aplikasi target dulu.".equals(stripped), "stripToolFences removes ```tool fence cleanly");

        String scrollReply = "```tool\n{\"tool\":\"scroll_app\",\"package\":\"com.example.demo\",\"node\":\"n0\",\"direction\":\"forward\",\"duration_ms\":5000}\n```";
        JSONArray scrollCalls = FencedToolCallParser.extractToolCalls(scrollReply);
        check(scrollCalls.length() == 1, "expected 1 scroll_app call");
        TaskStepController.ToolValidation scrollVal = TaskStepController.validateToolCall(scrollCalls.getJSONObject(0));
        check(scrollVal.valid && "scroll_app".equals(scrollVal.name)
                && scrollVal.arguments.optInt("duration_ms") == 5000, "numeric duration_ms preserved");
    }

    private static void testOpenAiShapeJsonBlock() throws Exception {
        String reply = "Lanjut klik tombol:\n```json\n"
                + "{\"name\":\"act_app\",\"arguments\":{\"package\":\"com.example.demo\",\"node\":\"n1\",\"action\":\"click\"}}\n```";
        JSONArray calls = FencedToolCallParser.extractToolCalls(reply);
        check(calls.length() == 1, "expected 1 OpenAI-shaped json tool call");
        TaskStepController.ToolValidation val = TaskStepController.validateToolCall(calls.getJSONObject(0));
        check(val.valid && "act_app".equals(val.name), "act_app extracted from ```json block");
        check("click".equals(val.arguments.optString("action")), "nested arguments preserved");
        check("Lanjut klik tombol:".equals(FencedToolCallParser.stripToolFences(reply)),
                "valid tool ```json fence stripped from prose");
    }

    private static void testArrayAndMultiLineBlocks() {
        String reply = "```tool\n[\n"
                + "{\"tool\":\"observe_app\",\"package\":\"com.example.demo\"},\n"
                + "{\"tool\":\"scroll_app\",\"package\":\"com.example.demo\",\"node\":\"n0\",\"direction\":\"forward\",\"duration_ms\":5000}\n"
                + "]\n```";
        JSONArray calls = FencedToolCallParser.extractToolCalls(reply);
        check(calls.length() == 2, "expected 2 tool calls from JSON array");
    }

    private static void testIgnoresRegularAndUnknownJson() {
        String reply = "Ini contoh JSON biasa:\n```json\n"
                + "{\"hello\":\"world\",\"count\":42}\n```\n"
                + "Dan tool palsu:\n```json\n"
                + "{\"tool\":\"delete_universe\",\"force\":true}\n```";
        JSONArray calls = FencedToolCallParser.extractToolCalls(reply);
        check(calls.length() == 0, "ordinary and unknown JSON blocks must NOT become tool calls");
        String stripped = FencedToolCallParser.stripToolFences(reply);
        check(stripped.contains("\"hello\":\"world\""), "ordinary JSON block stays visible to user");
    }

    private static void testToolJsonAndMalformedToolFence() throws Exception {
        String validToolJson = "```tool_json\n{\"tool\":\"run_shell\",\"command\":\"id\"}\n```";
        JSONArray calls = FencedToolCallParser.extractToolCalls(validToolJson);
        check(calls.length() == 1, "valid tool_json with known tool should parse");
        check(!FencedToolCallParser.hasMalformedToolFence(validToolJson),
                "valid tool_json should not trigger malformed fence retry");

        String brokenToolJson = "```tool_json\n{\n"
                + "  \"command\": \"cat /data/user/0/com.example.app/files/error.log\",\n"
                + "  \"read_file\": \"/data/user/0/com.example.app/files/error.log\"\n"
                + "}\n```";
        check(FencedToolCallParser.extractToolCalls(brokenToolJson).length() == 0,
                "ambiguous tool_json keys must not be guessed into tool execution");
        check(FencedToolCallParser.hasMalformedToolFence(brokenToolJson),
                "malformed tool_json must be flagged for FENCED_TEXT format retry");

        String ordinaryJson = "```json\n{\"status\":\"ok\"}\n```";
        check(!FencedToolCallParser.hasMalformedToolFence(ordinaryJson),
                "ordinary json code block must not trigger malformed tool fence retry");
    }

    private static void testCoalesceConsecutiveUserMessages() throws Exception {
        JSONArray in = new JSONArray();
        in.put(new JSONObject().put("role", "system").put("content", "sys"));
        in.put(new JSONObject().put("role", "user").put("content", "[SAVED TASK STATE]"));
        in.put(new JSONObject().put("role", "user").put("content", "buka aplikasi dan skrol"));
        in.put(new JSONObject().put("role", "assistant").put("content", "ok"));
        in.put(new JSONObject().put("role", "user").put("content", "TOOL OUTPUT (observe_app):\nok"));
        in.put(new JSONObject().put("role", "user").put("content", "TOOL OUTPUT (scroll_app):\nok"));
        JSONArray multiParts = new JSONArray().put(new JSONObject().put("type", "text").put("text", "img"));
        in.put(new JSONObject().put("role", "user").put("content", multiParts));
        in.put(new JSONObject().put("role", "tool").put("tool_call_id", "c1").put("content", "done"));

        JSONArray out = AiClient.coalesceConsecutiveUserMessages(in);
        check(out.length() == 6, "expected 6 messages after coalescing adjacent string user turns, got " + out.length());
        check("system".equals(out.getJSONObject(0).getString("role")), "idx 0 is system");
        String firstUser = out.getJSONObject(1).getString("content");
        check(firstUser.contains("[SAVED TASK STATE]") && firstUser.contains("buka aplikasi"),
                "checkpoint + user turn coalesced");
        check("assistant".equals(out.getJSONObject(2).getString("role")), "idx 2 is assistant");
        String toolOutUser = out.getJSONObject(3).getString("content");
        check(toolOutUser.contains("observe_app") && toolOutUser.contains("scroll_app"),
                "consecutive fenced tool outputs coalesced");
        check(out.getJSONObject(4).get("content") instanceof JSONArray, "multimodal array user message preserved separately");
        check("tool".equals(out.getJSONObject(5).getString("role")), "native tool message preserved");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
