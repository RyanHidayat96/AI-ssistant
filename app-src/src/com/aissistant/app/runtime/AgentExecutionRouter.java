package com.aissistant.app.runtime;

import com.aissistant.app.data.ModelRepository;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Zero-LLM deterministic router implementing a 2D execution matrix ({@link ModelTier} x
 * {@link TurnIntent}) for prompt sizing, tool subsetting, sampling calibration, and
 * dynamic context budgeting across on-device 2B-8B GGUFs, local servers, and cloud APIs.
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

    private static final Pattern CASUAL_GREETING_PATTERN = Pattern.compile(
            "^(?:hi|hey|hello|helo+|halo+|hallo+|yo+|yoo+|sup|p|ping|tes|test|testing|"
                    + "pagi|siang|sore|malam|selamat\\s+(?:pagi|siang|sore|malam)|"
                    + "good\\s+(?:morning|afternoon|evening|night)|gm|gn|"
                    + "apa\\s+kabar(?:\\s+.*)?|kabar\\s+baik|baikkah|lagi\\s+apa|"
                    + "ok|oke|okay|sip|siap|mantap|keren|bagus|nice|cool|"
                    + "thanks|thank\\s+you|thx|makasih(?:\\s+.*)?|terima\\s+kasih(?:\\s+.*)?|trims|"
                    + "bro|bang|gan|bos|min|woy|oi|uy|hai+|"
                    + "siapa\\s+(?:kamu|lu|anda)|(?:kamu|lu|anda)\\s+siapa|who\\s+are\\s+you|how\\s+are\\s+you)"
                    + "[!?.,\\s]*$");

    private static final Pattern RE_PATTERN = Pattern.compile(
            "(?s).*\\b(?:decompile|apktool|jadx|baksmali|smali|il2cpp|libil2cpp|frida|pcap|wireshark|"
                    + "ghidra|radare2?|objdump|readelf|dexdump|disassembl\\w*|reverse\\s+engineer\\w*|"
                    + "reversing|repack|resign|crack\\w*|bypass\\w*|hook\\w*|inject\\w*|spoof\\w*|tamper\\w*|"
                    + "unpin\\w*|ssl\\s+pin\\w*|entitlement|licence\\s+bypass|license\\s+bypass|"
                    + "rea_dispatch|xposed|lsposed|zygisk|mod\\s+apk|patch\\s+apk|audit\\s+apk)\\b.*");

    private static final Pattern ENTITLEMENT_MOD_CUE = Pattern.compile(
            "(?s).*\\b(?:vip|pro|premium|berlangganan|subscription|iap|in-?app\\s+purchase|unlock\\w*|paid\\s+feature\\w*)\\b.*");

    private static final Pattern DEVICE_CUE_PATTERN = Pattern.compile(
            "(?s).*\\b(?:apk|adb|root|su|shell|logcat|dumpsys|package|pkg|hp|device|android|"
                    + "perangkat|ponsel|smartphone|emulator|terhubung|"
                    + "install|pasang|uninstall|app|aplikasi|service|port|pid|proses|process|"
                    + "selinux|magisk|kernelsu|ksu|apatch|termux|layar|screen|klik|click|tap|"
                    + "scroll|skrol|swipe|buka|open|"
                    + "setting|pengaturan|wifi|data|file|folder|sdcard|patch|mod|build|rebuild|compile|deploy|"
                    + "permission|izin|battery|baterai|ram|storage|memori|suhu|cpu|gpu|network|jaringan|"
                    + "volume|bluetooth|hotspot|notifikasi|kamera|lokasi|gps|matikan|nyalakan|"
                    + "bersihkan|cache|download|unduhan|reboot|restart|"
                    + "screenshot|tangkapan\\s+layar|"
                    + "status|crash|force\\s+close|a11y|accessibility|aksesibilitas)\\b.*");

    private static final Pattern CODE_CUE_PATTERN = Pattern.compile(
            "(?s).*\\b(?:kode|code|script|skrip|python|java|rust|javascript|typescript|kotlin|"
                    + "golang|sql|html|css|bash|powershell|regex|fungsi|function|method|class|"
                    + "bug|error|exception|stacktrace|nullpointer|npe|refactor|review|algoritma|"
                    + "algorithm|program|coding|syntax|snippet|json|yaml|xml|diff|git)\\b.*");

    private static final Pattern FACTUAL_QUESTION_CUE = Pattern.compile(
            "(?s).*\\b(?:apa|what|who|how|why|when|where|bagaimana|kenapa|mengapa|"
                    + "jelaskan|explain|compare|bandingkan|bedanya|artinya|maksudnya|"
                    + "sejarah|history|definisi|daftar|list)\\b.*");

    private AgentExecutionRouter() { }

    public static ModelTier classifyTier(JSONObject model, JSONObject provider) {
        if (ModelRepository.isLocalModel(model)) {
            long sizeBytes = model.optLong("sizeBytes", 0L);
            if (sizeBytes > 0L) {
                return sizeBytes >= 2_300_000_000L ? ModelTier.LOCAL_MEDIUM : ModelTier.LOCAL_SMALL;
            }
            String name = model.optString("name", "").toLowerCase(Locale.US);
            if (name.contains("4b") || name.contains("e4b") || name.contains("7b")
                    || name.contains("8b") || name.contains("9b") || name.contains("12b")
                    || name.contains("14b") || name.contains("heretic")) {
                return ModelTier.LOCAL_MEDIUM;
            }
            return ModelTier.LOCAL_SMALL;
        }
        String baseUrl = provider == null ? "" : provider.optString("baseUrl", "").toLowerCase(Locale.US);
        if (isLoopbackOrLan(baseUrl)) {
            return ModelTier.LOCAL_SERVER;
        }
        return ModelTier.CLOUD_FULL;
    }

    public static TurnIntent classifyIntent(String userText, TaskRunPolicy.Mode policyMode, boolean hasAttachment) {
        String raw = userText == null ? "" : userText.trim();
        String low = raw.toLowerCase(Locale.US);
        TaskRunPolicy.Mode mode = policyMode == null ? TaskRunPolicy.Mode.INFORMATION : policyMode;

        boolean hasPkgMention = raw.contains("@")
                && raw.matches("(?s).*@[A-Za-z][A-Za-z0-9_]*\\.[A-Za-z0-9_.]+.*");
        boolean hasBinaryOrPkgTarget = hasPkgMention || low.contains("apk") || low.contains(".dex") || low.contains(".so");
        boolean hasRe = RE_PATTERN.matcher(low).matches()
                || (hasBinaryOrPkgTarget && ENTITLEMENT_MOD_CUE.matcher(low).matches())
                || (low.contains(".so") && mode != TaskRunPolicy.Mode.INFORMATION);
        if (hasRe) return TurnIntent.REVERSE_ENG;

        boolean hasDevice = DEVICE_CUE_PATTERN.matcher(low).matches()
                || low.contains("/data/") || low.contains("/sdcard");
        boolean hasCode = CODE_CUE_PATTERN.matcher(low).matches();
        boolean needsUi = TaskRunPolicy.requiresUiBaselineForTask(raw);

        if (mode == TaskRunPolicy.Mode.REPAIR) {
            if (!hasDevice && !hasAttachment && !needsUi && hasCode) {
                return TurnIntent.CODING_REVIEW;
            }
            return TurnIntent.DEVICE_OPS;
        }
        if (mode == TaskRunPolicy.Mode.DIAGNOSIS) {
            if (!hasDevice && !hasAttachment && !needsUi && hasCode) {
                return TurnIntent.CODING_REVIEW;
            }
            return TurnIntent.DEVICE_DEBUG;
        }

        if (!hasAttachment && !hasDevice && !hasCode) {
            if (CASUAL_GREETING_PATTERN.matcher(low).matches()) {
                return TurnIntent.CASUAL_CHAT;
            }
            String[] words = low.isEmpty() ? new String[0] : low.split("\\s+");
            if (words.length <= 4 && !raw.contains("?") && !FACTUAL_QUESTION_CUE.matcher(low).matches()) {
                return TurnIntent.CASUAL_CHAT;
            }
        }

        if (hasDevice || needsUi) return TurnIntent.DEVICE_DEBUG;
        if (hasCode) return TurnIntent.CODING_REVIEW;
        return TurnIntent.KNOWLEDGE_QA;
    }

    public static ExecutionProfile resolve(JSONObject model, JSONObject provider, String userText,
                                           TaskRunPolicy.Mode policyMode, boolean hasAttachment,
                                           boolean cloudAgentCacheWarm, int fallbackLocalCtxTokens) {
        ModelTier tier = classifyTier(model, provider);
        TurnIntent intent = classifyIntent(userText, policyMode, hasAttachment);
        AgentMode agentMode = classifyAgentMode(userText, policyMode);
        ModelFamily modelFamily = classifyFamily(model);
        boolean localToolsEnabled = model != null && model.optBoolean("toolsEnabled", false);
        String low = userText == null ? "" : userText.toLowerCase(Locale.US);
        boolean includeUi = intent == TurnIntent.DEVICE_OPS
                || TaskRunPolicy.requiresUiBaselineForTask(userText);
        boolean includeRea = intent == TurnIntent.REVERSE_ENG
                || (intent == TurnIntent.DEVICE_DEBUG && (low.contains("apk") || low.contains(".so")
                || low.contains("binary") || low.contains("dex")));

        int ctxTokens;
        if (tier == ModelTier.LOCAL_SMALL || tier == ModelTier.LOCAL_MEDIUM) {
            int rawCtx = model == null ? 0 : model.optInt("ctxSize", 0);
            ctxTokens = Math.max(2048, Math.min(32768, rawCtx > 0 ? rawCtx : fallbackLocalCtxTokens));
        } else if (tier == ModelTier.LOCAL_SERVER) {
            ctxTokens = 16384;
        } else {
            ctxTokens = 65536;
        }

        boolean lockCloudPrefix = (tier == ModelTier.CLOUD_FULL && cloudAgentCacheWarm);
        boolean isSmallOrMediumLocal = (tier == ModelTier.LOCAL_SMALL || tier == ModelTier.LOCAL_MEDIUM);

        switch (intent) {
            case CASUAL_CHAT:
                return new ExecutionProfile(
                        tier, intent,
                        lockCloudPrefix ? PromptProfile.CLOUD_AGENT
                                : (isSmallOrMediumLocal ? PromptProfile.LOCAL_CHAT : PromptProfile.CLOUD_CHAT),
                        ToolSubset.NONE, ToolDispatchMode.NONE,
                        agentMode, modelFamily,
                        false, false, false, false, false,
                        ctxTokens, 512, 0,
                        isSmallOrMediumLocal ? 0.65 : 0.0, 1.0);

            case KNOWLEDGE_QA:
                return new ExecutionProfile(
                        tier, intent,
                        lockCloudPrefix ? PromptProfile.CLOUD_AGENT
                                : (isSmallOrMediumLocal ? PromptProfile.LOCAL_QA : PromptProfile.CLOUD_QA),
                        (isSmallOrMediumLocal ? ToolSubset.NONE : ToolSubset.WEB_ONLY),
                        (isSmallOrMediumLocal ? ToolDispatchMode.NONE : ToolDispatchMode.NATIVE_JSON),
                        agentMode, modelFamily,
                        false, false, false, false, false,
                        ctxTokens,
                        tier == ModelTier.LOCAL_SMALL ? 1024 : (tier == ModelTier.LOCAL_MEDIUM ? 1536 : 2048),
                        tier == ModelTier.LOCAL_SMALL ? 0 : -1,
                        tier == ModelTier.LOCAL_SMALL ? 0.60 : (tier == ModelTier.LOCAL_MEDIUM ? 0.55 : 0.0),
                        1.0);

            case CODING_REVIEW:
                if (tier == ModelTier.LOCAL_SMALL) {
                    return new ExecutionProfile(
                            tier, intent, PromptProfile.LOCAL_CODING,
                            ToolSubset.NONE, ToolDispatchMode.NONE,
                            agentMode, modelFamily,
                            false, false, false, false, false,
                            ctxTokens, 1536, 0, 0.0, 0.30);
                }
                if (tier == ModelTier.LOCAL_MEDIUM) {
                    return new ExecutionProfile(
                            tier, intent, PromptProfile.LOCAL_CODING,
                            localToolsEnabled ? ToolSubset.CODING : ToolSubset.NONE,
                            localToolsEnabled ? ToolDispatchMode.NATIVE_JSON : ToolDispatchMode.NONE,
                            agentMode, modelFamily,
                            false, false, false, true, false,
                            ctxTokens, 2048, -1, 0.0, 0.30);
                }
                return new ExecutionProfile(
                        tier, intent, PromptProfile.CLOUD_AGENT,
                        ToolSubset.CODING, ToolDispatchMode.NATIVE_JSON,
                        agentMode, modelFamily,
                        false, false, false, true, false,
                        ctxTokens, 4096, -1, 0.0, 0.30);

            case DEVICE_DEBUG:
            case DEVICE_OPS:
            case REVERSE_ENG:
            default:
                ToolSubset baseSubset = intent == TurnIntent.REVERSE_ENG ? ToolSubset.REA
                        : (intent == TurnIntent.DEVICE_OPS ? ToolSubset.OPS : ToolSubset.DEBUG);
                int thinkOverride = intent == TurnIntent.REVERSE_ENG ? 2 : -1;
                if (tier == ModelTier.LOCAL_SMALL) {
                    if (localToolsEnabled) {
                        return new ExecutionProfile(
                                tier, intent, PromptProfile.LOCAL_AGENT,
                                ToolSubset.LOCAL_MINIMAL, ToolDispatchMode.NATIVE_JSON,
                                agentMode, modelFamily,
                                includeUi, includeRea, true, false, false,
                                ctxTokens, 1536, 0, 0.0, 0.30);
                    }
                    return new ExecutionProfile(
                            tier, intent, PromptProfile.LOCAL_FENCED_AGENT,
                            ToolSubset.LOCAL_MINIMAL, ToolDispatchMode.FENCED_TEXT,
                            agentMode, modelFamily,
                            includeUi, includeRea, true, false, false,
                            ctxTokens, 1536, 0, 0.0, 0.30);
                }
                if (tier == ModelTier.LOCAL_MEDIUM) {
                    if (localToolsEnabled) {
                        return new ExecutionProfile(
                                tier, intent, PromptProfile.LOCAL_AGENT,
                                baseSubset, ToolDispatchMode.NATIVE_JSON,
                                agentMode, modelFamily,
                                includeUi, includeRea, true, true, false,
                                ctxTokens, 2048, -1, 0.0, 0.30);
                    }
                    return new ExecutionProfile(
                            tier, intent, PromptProfile.LOCAL_FENCED_AGENT,
                            baseSubset, ToolDispatchMode.FENCED_TEXT,
                            agentMode, modelFamily,
                            includeUi, includeRea, true, false, false,
                            ctxTokens, 2048, -1, 0.0, 0.30);
                }
                return new ExecutionProfile(
                        tier, intent, PromptProfile.CLOUD_AGENT,
                        baseSubset, ToolDispatchMode.NATIVE_JSON,
                        agentMode, modelFamily,
                        includeUi, includeRea, true, true, false,
                        ctxTokens, intent == TurnIntent.REVERSE_ENG ? 4096 : 2048,
                        thinkOverride, 0.0, 0.30);
        }
    }

    public static AgentMode classifyAgentMode(String userText, TaskRunPolicy.Mode policyMode) {
        if (userText == null) return AgentMode.BUILD;
        String low = userText.toLowerCase(Locale.US).trim();
        if (low.startsWith("/plan ") || low.equals("/plan")
                || low.contains("read-only") || low.contains("read only") || low.contains("readonly")
                || low.contains("plan mode") || low.contains("plan only") || low.contains("review only")
                || low.contains("analyze only") || low.contains("explain only")
                || low.contains("do not modify") || low.contains("don't modify") || low.contains("do not edit")
                || low.contains("tanpa ubah") || low.contains("jangan ubah")
                || low.contains("jangan edit") || low.contains("jangan hapus")
                || low.contains("rencana saja") || low.contains("analisa saja")
                || low.contains("audit saja")) {
            return AgentMode.PLAN_READONLY;
        }
        return AgentMode.BUILD;
    }

    public static ModelFamily classifyFamily(JSONObject model) {
        if (model == null) return ModelFamily.GENERIC;
        String blob = (model.optString("id", "") + " " + model.optString("name", "")
                + " " + model.optString("fileName", "")).toLowerCase(Locale.US);
        if (blob.contains("deepseek")) return ModelFamily.DEEPSEEK;
        if (blob.contains("qwen")) return ModelFamily.QWEN;
        if (blob.contains("gemma")) return ModelFamily.GEMMA;
        if (blob.contains("llama") || blob.contains("mistral") || blob.contains("heretic")) {
            return ModelFamily.LLAMA;
        }
        if (blob.contains("claude") || blob.contains("sonnet") || blob.contains("opus") || blob.contains("haiku")) {
            return ModelFamily.CLAUDE;
        }
        if (blob.contains("gpt") || blob.contains("o1-") || blob.contains("o3-") || blob.contains("o4-")) {
            return ModelFamily.GPT;
        }
        return ModelFamily.GENERIC;
    }

    public static String familyCalibrationHint(ModelFamily family) {
        if (family == null) return "";
        switch (family) {
            case DEEPSEEK:
                return "[MODEL STYLE: Emit minimal preamble; call exact tools first and report only directly observed output.]";
            case QWEN:
            case GEMMA:
                return "[MODEL STYLE: Keep arguments exact and minimal; call one concrete tool at a time and verify every change.]";
            case CLAUDE:
            case GPT:
                return "[MODEL STYLE: Surgical reads, minimal edits via edit_file/write_file, then concrete verification.]";
            case LLAMA:
            case GENERIC:
            default:
                return "[MODEL STYLE: Output strict tool arguments cleanly without placeholder values or unverified claims.]";
        }
    }

    private static boolean isLoopbackOrLan(String url) {
        if (url == null || url.isEmpty()) return false;
        return url.contains("://127.0.0.1")
                || url.contains("://localhost")
                || url.contains("://[::1]")
                || url.contains("://192.168.")
                || url.contains("://10.")
                || url.matches(".*://172\\.(?:1[6-9]|2[0-9]|3[0-1])\\..*");
    }
}
