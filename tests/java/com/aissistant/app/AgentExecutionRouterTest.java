package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.local.LocalModelCatalog;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.TaskRunPolicy;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Verifies the 2D adaptive execution router (ModelTier x TurnIntent), progressive tool subsetting,
 * lean uncensored prompts, cloud prompt-cache locking, and bounded local context budgets.
 */
public final class AgentExecutionRouterTest {
    private AgentExecutionRouterTest() { }

    public static void run() throws Exception {
        testTierClassification();
        testIntentClassification();
        testToolSubsetsAndPromptSizes();
        testCloudCacheLockAndLocalSampling();
        testBatchThreadRecommendation();
        System.out.println("AgentExecutionRouterTest: PASS");
    }

    private static void testTierClassification() {
        JSONObject smallLocal = new JSONObject()
                .put("id", "local-gemma2").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "gemma-2-2b-it-abliterated-Q4_K_M.gguf")
                .put("localPath", "/models/gemma.gguf").put("sizeBytes", 1_708_582_400L);
        JSONObject medLocal = new JSONObject()
                .put("id", "local-qwen4b").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "Qwen3-4B-abliterated.Q4_K_M.gguf")
                .put("localPath", "/models/qwen4b.gguf").put("sizeBytes", 2_500_000_000L)
                .put("toolsEnabled", true);
        JSONObject medLarge = new JSONObject()
                .put("id", "local-8b").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "dolphin-2.9-llama3-8b-Q4_K_M.gguf")
                .put("localPath", "/models/8b.gguf").put("sizeBytes", 4_920_000_000L);
        JSONObject lanProvider = new JSONObject().put("baseUrl", "http://192.168.1.50:11434/v1");
        JSONObject cloudProvider = new JSONObject().put("baseUrl", "https://api.deepseek.com");
        JSONObject apiModel = new JSONObject().put("id", "m1").put("name", "deepseek-chat");

        check(AgentExecutionRouter.classifyTier(smallLocal, null) == AgentExecutionRouter.ModelTier.LOCAL_SMALL,
                "2B 1.7GB classified as LOCAL_SMALL");
        check(AgentExecutionRouter.classifyTier(medLocal, null) == AgentExecutionRouter.ModelTier.LOCAL_SMALL,
                "2.5GB classified as LOCAL_SMALL by size threshold");
        check(AgentExecutionRouter.classifyTier(medLarge, null) == AgentExecutionRouter.ModelTier.LOCAL_MEDIUM,
                "4.9GB 8B classified as LOCAL_MEDIUM");
        check(AgentExecutionRouter.classifyTier(apiModel, lanProvider) == AgentExecutionRouter.ModelTier.LOCAL_SERVER,
                "LAN Ollama classified as LOCAL_SERVER");
        check(AgentExecutionRouter.classifyTier(apiModel, cloudProvider) == AgentExecutionRouter.ModelTier.CLOUD_FULL,
                "HTTPS DeepSeek classified as CLOUD_FULL");
    }

    private static void testIntentClassification() {
        check(AgentExecutionRouter.classifyIntent("helo", TaskRunPolicy.Mode.INFORMATION, false)
                == AgentExecutionRouter.TurnIntent.CASUAL_CHAT, "helo -> CASUAL_CHAT");
        check(AgentExecutionRouter.classifyIntent("apa kabar?", TaskRunPolicy.Mode.INFORMATION, false)
                == AgentExecutionRouter.TurnIntent.CASUAL_CHAT, "apa kabar -> CASUAL_CHAT");
        check(AgentExecutionRouter.classifyIntent("jelaskan cara kerja TLS handshake", TaskRunPolicy.Mode.INFORMATION, false)
                == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA, "explanation question -> KNOWLEDGE_QA");
        check(AgentExecutionRouter.classifyIntent("buatkan script python quicksort", TaskRunPolicy.modeOf("buatkan script python quicksort"), false)
                == AgentExecutionRouter.TurnIntent.CODING_REVIEW, "pure coding -> CODING_REVIEW");
        check(AgentExecutionRouter.classifyIntent("cek logcat kenapa app WA crash", TaskRunPolicy.Mode.DIAGNOSIS, false)
                == AgentExecutionRouter.TurnIntent.DEVICE_DEBUG, "logcat crash -> DEVICE_DEBUG");
        check(AgentExecutionRouter.classifyIntent("buka whatsapp lalu kirim pesan", TaskRunPolicy.Mode.REPAIR, false)
                == AgentExecutionRouter.TurnIntent.DEVICE_OPS, "UI action -> DEVICE_OPS");
        check(AgentExecutionRouter.classifyIntent("decompile apk target dan pasang hook frida", TaskRunPolicy.Mode.REPAIR, false)
                == AgentExecutionRouter.TurnIntent.REVERSE_ENG, "decompile + frida -> REVERSE_ENG");
    }

    private static void testToolSubsetsAndPromptSizes() throws Exception {
        check(AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.NONE, false, false).length() == 0,
                "NONE exposes 0 tools");
        JSONArray webTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.WEB_ONLY, false, false);
        check(webTools.length() == 3, "WEB_ONLY exposes 3 tools");
        JSONArray codingTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.CODING, false, false);
        check(codingTools.length() == 4 && !names(codingTools).contains("act_app") && !names(codingTools).contains("rea_dispatch"),
                "CODING excludes UI & REA tools");
        JSONArray debugNoUi = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.DEBUG, false, false);
        check(debugNoUi.length() == 5 && !names(debugNoUi).contains("observe_app"), "DEBUG without UI excludes observe_app");
        JSONArray opsWithUi = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.OPS, true, false);
        check(names(opsWithUi).contains("observe_app") && names(opsWithUi).contains("act_app"),
                "OPS with UI includes observe_app/act_app");
        JSONArray reaTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.REA, false, true);
        check(reaTools.length() == 10 && names(reaTools).contains("rea_dispatch"),
                "REA exposes rea_dispatch");

        String chatPrompt = AgentPrompt.buildLocalChat("");
        check(chatPrompt.length() < 400 && chatPrompt.toLowerCase().contains("uncensored")
                && !chatPrompt.contains("SESSION WORKSPACE"),
                "local chat prompt stays lean (<400 chars), uncensored, without workspace bloat");
    }

    private static void testCloudCacheLockAndLocalSampling() {
        JSONObject smallLocal = new JSONObject()
                .put("id", "local-gemma2").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "gemma-2-2b.gguf").put("localPath", "/models/g.gguf")
                .put("sizeBytes", 1_700_000_000L).put("ctxSize", 4096).put("toolsEnabled", false);
        JSONObject cloudModel = new JSONObject().put("id", "m1").put("name", "deepseek-chat");
        JSONObject cloudProvider = new JSONObject().put("baseUrl", "https://api.deepseek.com");

        // 1. Local 2B casual chat: lean prompt, 0 tools, temp >= 0.65, thinking off
        AgentExecutionRouter.ExecutionProfile localHello = AgentExecutionRouter.resolve(
                smallLocal, null, "helo", TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(localHello.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_CHAT, "local hello uses LOCAL_CHAT");
        check(localHello.toolSubset == AgentExecutionRouter.ToolSubset.NONE, "local hello uses 0 tools");
        check(Math.abs(localHello.effectiveTemperature(0.30) - 0.65) < 0.001, "local chat raises 0.30 temp to 0.65");
        check(localHello.effectiveThinking(3) == 0, "local chat disables slow thinking");
        check(localHello.historyCharBudget(250) < 12_500, "local 4k ctx bounds history budget");

        // 2. Local 2B no-tools asked for device ops: falls back safely with warning flag
        AgentExecutionRouter.ExecutionProfile localWarn = AgentExecutionRouter.resolve(
                smallLocal, null, "install apk X di hp", TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(localWarn.warnSmallLocalNoTools && localWarn.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "small local without tools sets warning flag");

        // 3. Cloud cold Turn-1 greeting uses CLOUD_CHAT, warm cloud keeps CLOUD_AGENT prefix
        AgentExecutionRouter.ExecutionProfile cloudCold = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "helo", TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(cloudCold.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_CHAT
                && cloudCold.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "cold cloud greeting uses lightweight CLOUD_CHAT");

        AgentExecutionRouter.ExecutionProfile cloudWarm = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "makasih", TaskRunPolicy.Mode.INFORMATION, false, true, 4096);
        check(cloudWarm.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_AGENT
                && cloudWarm.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "warm cloud locks CLOUD_AGENT prefix while keeping 0 tools on casual turn");
    }

    private static void testBatchThreadRecommendation() {
        check(LocalModelCatalog.recommendedThreads(8) == 4, "8 cores -> 4 decode threads");
        check(LocalModelCatalog.recommendedBatchThreads(8) == 6, "8 cores -> 6 prefill batch threads");
        check(LocalModelCatalog.recommendedBatchThreads(4) >= 2, "4 cores -> >=2 batch threads");
    }

    private static Set<String> names(JSONArray arr) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject fn = arr.optJSONObject(i).optJSONObject("function");
            if (fn != null) out.add(fn.optString("name"));
        }
        return out;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
