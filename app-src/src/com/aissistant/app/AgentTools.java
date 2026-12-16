package com.aissistant.app;

import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.runtime.AgentExecutionRouter;
import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade over Rust {@code aissistant-agent} tool schemas (including {@code run_shell},
 * {@code observe_app}, {@code search_reference}, {@code inspect_dispatch}, file and team tools),
 * argument validation, and execution contracts.
 */
public final class AgentTools {
    private AgentTools() { }

    static JSONArray definitions() throws Exception {
        return new JSONArray(NativeCore.callString(
                "agent.domain", "toolsDefinitions", ReferenceReader.HOSTS));
    }

    public static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeInspect) throws Exception {
        return definitionsFor(subset, includeUi, includeInspect,
                AgentExecutionRouter.AgentMode.BUILD, true, false, false);
    }

    public static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeInspect,
                                    AgentExecutionRouter.AgentMode agentMode,
                                    boolean allowSubagent) throws Exception {
        return definitionsFor(subset, includeUi, includeInspect, agentMode, allowSubagent, false, false);
    }

    public static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeInspect,
                                    AgentExecutionRouter.AgentMode agentMode,
                                    boolean allowSubagent, boolean enableTeamwork) throws Exception {
        return definitionsFor(subset, includeUi, includeInspect, agentMode, allowSubagent, enableTeamwork, false);
    }

    public static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeInspect,
                                    AgentExecutionRouter.AgentMode agentMode,
                                    boolean allowSubagent, boolean enableTeamwork,
                                    boolean enableFastUi) throws Exception {
        String sub = subset == null ? "" : subset.name();
        String mode = agentMode == null ? "BUILD" : agentMode.name();
        return new JSONArray(NativeCore.callString(
                "agent.domain", "toolsDefinitionsFor",
                ReferenceReader.HOSTS, sub, includeUi, includeInspect, mode, allowSubagent, enableTeamwork, enableFastUi));
    }

    public static JSONArray definitionsForTeammate(String role,
                                                   AgentExecutionRouter.AgentMode mode,
                                                   boolean includeInspect) throws Exception {
        return new JSONArray(NativeCore.callString(
                "agent.domain", "toolsDefinitionsForTeammate",
                ReferenceReader.HOSTS,
                role == null ? "worker" : role,
                mode == null ? "BUILD" : mode.name(),
                includeInspect));
    }

    static JSONObject arguments(JSONObject call) throws Exception {
        if (call == null) throw new IllegalArgumentException("Expected a function tool call");
        JSONObject res = new JSONObject(NativeCore.callString(
                "agent.domain", "toolsValidateArguments", ReferenceReader.HOSTS, call.toString()));
        if (!res.optBoolean("ok", false)) {
            throw new IllegalArgumentException(res.optString("error", "Invalid arguments"));
        }
        return res.getJSONObject("args");
    }

    public static String effectClass(String toolName, String action) {
        return NativeCore.callString(
                "agent.domain", "toolsEffectClass", toolName, action);
    }

    static ToolContract contractFor(String toolName, String action) {
        try {
            JSONObject c = new JSONObject(NativeCore.callString(
                    "agent.domain", "toolsContractFor", toolName, action));
            return new ToolContract(
                    ToolContract.VERSION,
                    c.optString("input_schema", "AgentTools.tool.input/v1"),
                    c.optString("output_schema", "redacted-bounded-evidence/v1"),
                    c.optString("effect_class", com.aissistant.app.data.run.ToolInvocation.EFFECT_READ_ONLY),
                    c.optString("idempotency_behavior", ToolContract.IDEMPOTENCY_NONE),
                    c.optString("source", "builtin-runtime"),
                    ToolContract.AVAILABILITY_DECLARED,
                    c.optLong("timeout_ms", 30_000L),
                    c.optInt("output_cap_chars", 32_000),
                    c.optBoolean("evidence_required", true),
                    c.optString("remediation", ""));
        } catch (Throwable ignored) {
            return new ToolContract(ToolContract.VERSION, "AgentTools.tool.input/v1",
                    "redacted-bounded-evidence/v1",
                    com.aissistant.app.data.run.ToolInvocation.EFFECT_READ_ONLY,
                    ToolContract.IDEMPOTENCY_NONE, "builtin-runtime",
                    ToolContract.AVAILABILITY_DECLARED, 30_000L, 32_000, true, "");
        }
    }

    public static String idempotencyKey(String toolName, String action) {
        return NativeCore.callString(
                "agent.domain", "toolsIdempotencyKey", toolName, action);
    }

    /** True only for pure, thread-safe read-only tools safe to run concurrently in a batch. */
    public static boolean isParallelSafeReadOnly(String toolName) {
        if (toolName == null) return false;
        switch (toolName) {
            case "read_file":
            case "glob_files":
            case "grep_files":
            case "web_search":
            case "web_fetch":
            case "read_url":
            case "read_reference":
            case "search_reference":
            case "read_skill":
            case "list_skills":
            case "list_capabilities":
            case "read_evidence":
            case "list_evidence":
            case "search_memory":
            case "read_learnings":
            case "team_board_read":
                return true;
            default:
                return false;
        }
    }
}
