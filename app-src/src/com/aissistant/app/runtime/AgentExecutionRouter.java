package com.aissistant.app.runtime;

import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade + enums/DTO over Rust {@code aissistant-runtime} adaptive execution router.
 */
public final class AgentExecutionRouter {

    public enum ModelTier {
        LOCAL_SMALL,
        LOCAL_MEDIUM,
        LOCAL_SERVER,
        CLOUD_FULL
    }

    public enum TurnIntent {
        CASUAL_CHAT,
        KNOWLEDGE_QA,
        CODING_REVIEW,
        DEVICE_DEBUG,
        DEVICE_OPS,
        REVERSE_ENG
    }

    public enum PromptProfile {
        LOCAL_CHAT,
        LOCAL_QA,
        LOCAL_CODING,
        LOCAL_FENCED_AGENT,
        LOCAL_AGENT,
        CLOUD_CHAT,
        CLOUD_QA,
        CLOUD_AGENT
    }

    public enum ToolDispatchMode {
        NONE,
        NATIVE_JSON,
        FENCED_TEXT
    }

    public enum ToolSubset {
        NONE,
        WEB_ONLY,
        CODING,
        LOCAL_MINIMAL,
        DEBUG,
        OPS,
        INSPECT
    }

    public enum AgentMode {
        BUILD,
        PLAN_READONLY
    }

    public enum ModelFamily {
        DEEPSEEK,
        QWEN,
        GEMMA,
        LLAMA,
        CLAUDE,
        GPT,
        GENERIC
    }

    public static final class ExecutionProfile {
        public final ModelTier tier;
        public final TurnIntent intent;
        public final PromptProfile promptProfile;
        public final ToolSubset toolSubset;
        public final ToolDispatchMode toolDispatchMode;
        public final AgentMode agentMode;
        public final ModelFamily modelFamily;
        public final boolean includeUiTools;
        public final boolean includeInspectTools;
        public final boolean needsDeviceProbe;
        public final boolean needsSkills;
        public final boolean warnSmallLocalNoTools;
        public final int effectiveCtxTokens;
        public final int maxOutputTokens;
        public final int thinkingOverride;
        public final double temperatureFloor;
        public final double temperatureCap;

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, boolean includeUiTools, boolean includeInspectTools,
                                boolean needsDeviceProbe, boolean needsSkills,
                                boolean warnSmallLocalNoTools, int effectiveCtxTokens,
                                int maxOutputTokens, int thinkingOverride,
                                double temperatureFloor, double temperatureCap) {
            this(tier, intent, promptProfile, toolSubset,
                    toolSubset == ToolSubset.NONE ? ToolDispatchMode.NONE : ToolDispatchMode.NATIVE_JSON,
                    includeUiTools, includeInspectTools, needsDeviceProbe, needsSkills,
                    warnSmallLocalNoTools, effectiveCtxTokens, maxOutputTokens,
                    thinkingOverride, temperatureFloor, temperatureCap);
        }

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, ToolDispatchMode toolDispatchMode,
                                boolean includeUiTools, boolean includeInspectTools,
                                boolean needsDeviceProbe, boolean needsSkills,
                                boolean warnSmallLocalNoTools, int effectiveCtxTokens,
                                int maxOutputTokens, int thinkingOverride,
                                double temperatureFloor, double temperatureCap) {
            this(tier, intent, promptProfile, toolSubset, toolDispatchMode,
                    AgentMode.BUILD, ModelFamily.GENERIC,
                    includeUiTools, includeInspectTools, needsDeviceProbe, needsSkills,
                    warnSmallLocalNoTools, effectiveCtxTokens, maxOutputTokens,
                    thinkingOverride, temperatureFloor, temperatureCap);
        }

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, ToolDispatchMode toolDispatchMode,
                                AgentMode agentMode, ModelFamily modelFamily,
                                boolean includeUiTools, boolean includeInspectTools,
                                boolean needsDeviceProbe, boolean needsSkills,
                                boolean warnSmallLocalNoTools, int effectiveCtxTokens,
                                int maxOutputTokens, int thinkingOverride,
                                double temperatureFloor, double temperatureCap) {
            this.tier = tier;
            this.intent = intent;
            this.promptProfile = promptProfile;
            this.toolSubset = toolSubset;
            this.toolDispatchMode = toolDispatchMode == null ? ToolDispatchMode.NONE : toolDispatchMode;
            this.agentMode = agentMode == null ? AgentMode.BUILD : agentMode;
            this.modelFamily = modelFamily == null ? ModelFamily.GENERIC : modelFamily;
            this.includeUiTools = includeUiTools;
            this.includeInspectTools = includeInspectTools;
            this.needsDeviceProbe = needsDeviceProbe;
            this.needsSkills = needsSkills;
            this.warnSmallLocalNoTools = warnSmallLocalNoTools;
            this.effectiveCtxTokens = Math.max(1024, effectiveCtxTokens);
            this.maxOutputTokens = Math.max(128, maxOutputTokens);
            this.thinkingOverride = thinkingOverride;
            this.temperatureFloor = Math.max(0.0, Math.min(1.0, temperatureFloor));
            this.temperatureCap = Math.max(this.temperatureFloor, Math.min(1.0, temperatureCap));
        }

        public boolean usesBoundedLocalBudget() {
            return tier == ModelTier.LOCAL_SMALL || tier == ModelTier.LOCAL_MEDIUM;
        }

        public int historyCharBudget(int systemPromptChars) {
            return historyCharBudget(systemPromptChars, 0);
        }

        public int historyCharBudget(int systemPromptChars, int extraOverheadChars) {
            int totalCharsBudget = localTotalCharBudget(effectiveCtxTokens);
            return Math.max(1_200,
                    totalCharsBudget - Math.max(0, systemPromptChars) - Math.max(0, extraOverheadChars));
        }

        public int localTotalCharBudget(int ctxTokens) {
            int effective = Math.max(1024, ctxTokens);
            int outReserve = Math.min(maxOutputTokens, effective / 4);
            int usableInputTokens = Math.max(512, effective - outReserve - 256);
            return Math.max(2_400, (int) Math.min(36_000L, Math.round(usableInputTokens * 2.2)));
        }

        public int cloudHistoryCharBudget(int systemPromptChars) {
            int cap = tier == ModelTier.LOCAL_SERVER ? 48_000 : 200_000;
            int floor = tier == ModelTier.LOCAL_SERVER ? 24_000 : 64_000;
            long scaled = Math.min((long) cap, Math.max((long) floor, (long) effectiveCtxTokens * 3L));
            return Math.max(floor, (int) scaled - Math.max(0, systemPromptChars));
        }

        public double effectiveTemperature(double userTemperature) {
            double clamped = Math.max(0.0, Math.min(1.0, userTemperature));
            if (clamped < temperatureFloor) clamped = temperatureFloor;
            if (clamped > temperatureCap) clamped = temperatureCap;
            return clamped;
        }

        public int effectiveThinking(int computedThinking) {
            return thinkingOverride >= 0 ? thinkingOverride : computedThinking;
        }

        public ExecutionProfile withAgentMode(AgentMode nextMode) {
            if (nextMode == null || nextMode == this.agentMode) return this;
            return new ExecutionProfile(tier, intent, promptProfile, toolSubset, toolDispatchMode,
                    nextMode, modelFamily, includeUiTools, includeInspectTools, needsDeviceProbe,
                    needsSkills, warnSmallLocalNoTools, effectiveCtxTokens, maxOutputTokens,
                    thinkingOverride, temperatureFloor, temperatureCap);
        }
    }

    private AgentExecutionRouter() { }

    public static ModelTier classifyTier(JSONObject model, JSONObject provider) {
        String name = NativeCore.callString(
                "runtime.router", "classifyTier",
                model == null ? null : model.toString(),
                provider == null ? null : provider.toString());
        return ModelTier.valueOf(name);
    }

    public static TurnIntent classifyIntent(String userText, TaskRunPolicy.Mode policyMode, boolean hasAttachment) {
        return classifyIntent(userText, policyMode, hasAttachment, false);
    }

    public static TurnIntent classifyIntent(String userText, TaskRunPolicy.Mode policyMode,
                                            boolean hasAttachment, boolean hasCustomWorkspace) {
        String mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION.name() : policyMode.name();
        String name = NativeCore.callString(
                "runtime.router", "classifyIntent", userText, mode, hasAttachment, hasCustomWorkspace);
        return TurnIntent.valueOf(name);
    }

    public static ExecutionProfile resolve(JSONObject model, JSONObject provider, String userText,
                                           TaskRunPolicy.Mode policyMode, boolean hasAttachment,
                                           boolean cloudAgentCacheWarm, int fallbackLocalCtxTokens) {
        return resolve(model, provider, userText, policyMode, hasAttachment,
                cloudAgentCacheWarm, fallbackLocalCtxTokens, false);
    }

    public static ExecutionProfile resolve(JSONObject model, JSONObject provider, String userText,
                                           TaskRunPolicy.Mode policyMode, boolean hasAttachment,
                                           boolean cloudAgentCacheWarm, int fallbackLocalCtxTokens,
                                           boolean hasCustomWorkspace) {
        String mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION.name() : policyMode.name();
        String raw = NativeCore.callString(
                "runtime.router", "resolve",
                model == null ? null : model.toString(),
                provider == null ? null : provider.toString(),
                userText, mode, hasAttachment, cloudAgentCacheWarm, fallbackLocalCtxTokens,
                hasCustomWorkspace);
        try {
            JSONObject o = new JSONObject(raw);
            return new ExecutionProfile(
                    ModelTier.valueOf(o.getString("tier")),
                    TurnIntent.valueOf(o.getString("intent")),
                    PromptProfile.valueOf(o.getString("promptProfile")),
                    ToolSubset.valueOf(o.getString("toolSubset")),
                    ToolDispatchMode.valueOf(o.getString("toolDispatchMode")),
                    AgentMode.valueOf(o.getString("agentMode")),
                    ModelFamily.valueOf(o.getString("modelFamily")),
                    o.optBoolean("includeUiTools", false),
                    o.optBoolean("includeInspectTools", false),
                    o.optBoolean("needsDeviceProbe", false),
                    o.optBoolean("needsSkills", false),
                    o.optBoolean("warnSmallLocalNoTools", false),
                    o.optInt("effectiveCtxTokens", 4096),
                    o.optInt("maxOutputTokens", 1536),
                    o.optInt("thinkingOverride", -1),
                    o.optDouble("temperatureFloor", 0.0),
                    o.optDouble("temperatureCap", 1.0)
            );
        } catch (Throwable e) {
            throw new IllegalStateException("Router resolution failed: " + e.getMessage(), e);
        }
    }

    public static AgentMode classifyAgentMode(String userText, TaskRunPolicy.Mode policyMode) {
        String mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION.name() : policyMode.name();
        String name = NativeCore.callString(
                "runtime.router", "classifyAgentMode", userText, mode);
        return AgentMode.valueOf(name);
    }

    public static ModelFamily classifyFamily(JSONObject model) {
        String name = NativeCore.callString(
                "runtime.router", "classifyFamily",
                model == null ? null : model.toString());
        return ModelFamily.valueOf(name);
    }

    public static String familyCalibrationHint(ModelFamily family) {
        return NativeCore.callString(
                "runtime.router", "familyCalibrationHint",
                family == null ? "" : family.name());
    }
}
