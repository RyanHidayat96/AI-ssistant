package com.aissistant.app;

import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.runtime.AgentExecutionRouter;
import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code agent-domain-rs} tool schemas (including {@code run_shell},
 * {@code observe_app}, {@code search_reference}, {@code rea_dispatch}, file and team tools),
 * argument validation, and execution contracts.
 */
public final class AgentTools {
    private AgentTools() { }

    static JSONArray definitions() throws Exception {
        return new JSONArray(AissistantCoreNative.callString(
                "agent-domain-rs", "toolsDefinitions", ReferenceReader.HOSTS));
    }

    static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeRea) throws Exception {
        return definitionsFor(subset, includeUi, includeRea,
                AgentExecutionRouter.AgentMode.BUILD, true, false);
    }

    static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeRea,
                                    AgentExecutionRouter.AgentMode agentMode,
                                    boolean allowSubagent) throws Exception {
        return definitionsFor(subset, includeUi, includeRea, agentMode, allowSubagent, false);
    }

    static JSONArray definitionsFor(AgentExecutionRouter.ToolSubset subset,
                                    boolean includeUi, boolean includeRea,
                                    AgentExecutionRouter.AgentMode agentMode,
                                    boolean allowSubagent, boolean enableTeamwork) throws Exception {
        String sub = subset == null ? "" : subset.name();
        String mode = agentMode == null ? "BUILD" : agentMode.name();
        return new JSONArray(AissistantCoreNative.callString(
                "agent-domain-rs", "toolsDefinitionsFor",
                ReferenceReader.HOSTS, sub, includeUi, includeRea, mode, allowSubagent, enableTeamwork));
    }

    public static JSONArray definitionsForTeammate(String role,
                                                   AgentExecutionRouter.AgentMode mode,
                                                   boolean includeRea) throws Exception {
        return new JSONArray(AissistantCoreNative.callString(
                "agent-domain-rs", "toolsDefinitionsForTeammate",
                ReferenceReader.HOSTS,
                role == null ? "worker" : role,
                mode == null ? "BUILD" : mode.name(),
                includeRea));
    }

    static JSONObject arguments(JSONObject call) throws Exception {
        if (call == null) throw new IllegalArgumentException("Expected a function tool call");
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "toolsValidateArguments", ReferenceReader.HOSTS, call.toString()));
        if (!res.optBoolean("ok", false)) {
            throw new IllegalArgumentException(res.optString("error", "Invalid arguments"));
        }
        return res.getJSONObject("args");
    }

    public static String effectClass(String toolName, String action) {
        return AissistantCoreNative.callString(
                "agent-domain-rs", "toolsEffectClass", toolName, action);
    }

    static ToolContract contractFor(String toolName, String action) {
        try {
            JSONObject c = new JSONObject(AissistantCoreNative.callString(
                    "agent-domain-rs", "toolsContractFor", toolName, action));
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
        return AissistantCoreNative.callString(
                "agent-domain-rs", "toolsIdempotencyKey", toolName, action);
    }
}
