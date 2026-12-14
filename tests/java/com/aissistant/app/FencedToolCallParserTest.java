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

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
