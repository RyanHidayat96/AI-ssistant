package com.aissistant.app.runtime;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade + enums/DTO over Rust {@code runtime-router-rs} adaptive execution router.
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
        REA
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
        public final boolean includeReaTools;
        public final boolean needsDeviceProbe;
        public final boolean needsSkills;
        public final boolean warnSmallLocalNoTools;
        public final int effectiveCtxTokens;
        public final int maxOutputTokens;
        public final int thinkingOverride;
        public final double temperatureFloor;
        public final double temperatureCap;

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, boolean includeUiTools, boolean includeReaTools,
                                boolean needsDeviceProbe, boolean needsSkills,
                                boolean warnSmallLocalNoTools, int effectiveCtxTokens,
                                int maxOutputTokens, int thinkingOverride,
                                double temperatureFloor, double temperatureCap) {
            this(tier, intent, promptProfile, toolSubset,
                    toolSubset == ToolSubset.NONE ? ToolDispatchMode.NONE : ToolDispatchMode.NATIVE_JSON,
                    includeUiTools, includeReaTools, needsDeviceProbe, needsSkills,
                    warnSmallLocalNoTools, effectiveCtxTokens, maxOutputTokens,
                    thinkingOverride, temperatureFloor, temperatureCap);
        }

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, ToolDispatchMode toolDispatchMode,
                                boolean includeUiTools, boolean includeReaTools,
                                boolean needsDeviceProbe, boolean needsSkills,
                                boolean warnSmallLocalNoTools, int effectiveCtxTokens,
                                int maxOutputTokens, int thinkingOverride,
                                double temperatureFloor, double temperatureCap) {
            this(tier, intent, promptProfile, toolSubset, toolDispatchMode,
                    AgentMode.BUILD, ModelFamily.GENERIC,
                    includeUiTools, includeReaTools, needsDeviceProbe, needsSkills,
                    warnSmallLocalNoTools, effectiveCtxTokens, maxOutputTokens,
                    thinkingOverride, temperatureFloor, temperatureCap);
        }

        public ExecutionProfile(ModelTier tier, TurnIntent intent, PromptProfile promptProfile,
                                ToolSubset toolSubset, ToolDispatchMode toolDispatchMode,
                                AgentMode agentMode, ModelFamily modelFamily,
                                boolean includeUiTools, boolean includeReaTools,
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
            this.includeReaTools = includeReaTools;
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
            int totalCharsBudget = Math.max(3_200, Math.min(24_000, effectiveCtxTokens * 3));
            return Math.max(2_400, totalCharsBudget - Math.max(0, systemPromptChars));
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
    }

    private AgentExecutionRouter() { }

    public static ModelTier classifyTier(JSONObject model, JSONObject provider) {
        String name = AissistantCoreNative.callString(
                "runtime-router-rs", "classifyTier",
                model == null ? null : model.toString(),
                provider == null ? null : provider.toString());
        return ModelTier.valueOf(name);
    }

    public static TurnIntent classifyIntent(String userText, TaskRunPolicy.Mode policyMode, boolean hasAttachment) {
        String mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION.name() : policyMode.name();
        String name = AissistantCoreNative.callString(
                "runtime-router-rs", "classifyIntent", userText, mode, hasAttachment);
        return TurnIntent.valueOf(name);
    }

    public static ExecutionProfile resolve(JSONObject model, JSONObject provider, String userText,
                                           TaskRunPolicy.Mode policyMode, boolean hasAttachment,
                                           boolean cloudAgentCacheWarm, int fallbackLocalCtxTokens) {
        String mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION.name() : policyMode.name();
        String raw = AissistantCoreNative.callString(
                "runtime-router-rs", "resolve",
                model == null ? null : model.toString(),
                provider == null ? null : provider.toString(),
                userText, mode, hasAttachment, cloudAgentCacheWarm, fallbackLocalCtxTokens);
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
                    o.optBoolean("includeReaTools", false),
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
        String name = AissistantCoreNative.callString(
                "runtime-router-rs", "classifyAgentMode", userText, mode);
        return AgentMode.valueOf(name);
    }

    public static ModelFamily classifyFamily(JSONObject model) {
        String name = AissistantCoreNative.callString(
                "runtime-router-rs", "classifyFamily",
                model == null ? null : model.toString());
        return ModelFamily.valueOf(name);
    }

    public static String familyCalibrationHint(ModelFamily family) {
        return AissistantCoreNative.callString(
                "runtime-router-rs", "familyCalibrationHint",
                family == null ? "" : family.name());
    }
}
