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
        check(AgentExecutionRouter.classifyTier(medLocal, null) == AgentExecutionRouter.ModelTier.LOCAL_MEDIUM,
                "4B 2.5GB classified as LOCAL_MEDIUM");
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
        check(AgentExecutionRouter.classifyIntent("jelaskan perbedaan rust dan java", TaskRunPolicy.Mode.INFORMATION, false)
                == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA, "conceptual language comparison -> KNOWLEDGE_QA");
        check(AgentExecutionRouter.classifyIntent("buatkan script python quicksort", TaskRunPolicy.modeOf("buatkan script python quicksort"), false)
                == AgentExecutionRouter.TurnIntent.CODING_REVIEW, "pure coding -> CODING_REVIEW");
        check(AgentExecutionRouter.classifyIntent("cek logcat kenapa app WA crash", TaskRunPolicy.Mode.DIAGNOSIS, false)
                == AgentExecutionRouter.TurnIntent.DEVICE_DEBUG, "logcat crash -> DEVICE_DEBUG");
        check(AgentExecutionRouter.classifyIntent("buka whatsapp lalu kirim pesan", TaskRunPolicy.Mode.REPAIR, false)
                == AgentExecutionRouter.TurnIntent.DEVICE_OPS, "UI action -> DEVICE_OPS");
        check(AgentExecutionRouter.classifyIntent("decompile apk target dan pasang hook frida", TaskRunPolicy.Mode.REPAIR, false)
                == AgentExecutionRouter.TurnIntent.REVERSE_ENG, "decompile + frida -> REVERSE_ENG");
        check(AgentExecutionRouter.classifyIntent("pada app ini @com.example.demo coba buka fitur vip tanpa berlangganan", TaskRunPolicy.Mode.REPAIR, false)
                == AgentExecutionRouter.TurnIntent.REVERSE_ENG, "pkg entitlement modification -> REVERSE_ENG");
        check(AgentExecutionRouter.classifyIntent("jelaskan model bisnis subscription", TaskRunPolicy.Mode.INFORMATION, false)
                == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA, "subscription knowledge question stays KNOWLEDGE_QA");
    }

    private static void testToolSubsetsAndPromptSizes() throws Exception {
        check(AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.NONE, false, false).length() == 0,
                "NONE exposes 0 tools");
        JSONArray webTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.WEB_ONLY, false, false);
        check(webTools.length() == 4
                        && names(webTools).contains("search_reference")
                        && names(webTools).contains("read_reference")
                        && names(webTools).contains("read_evidence")
                        && names(webTools).contains("list_capabilities"),
                "WEB_ONLY exposes 4 tools");
        JSONArray codingTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.CODING, false, false);
        check(codingTools.length() == 11
                        && names(codingTools).contains("read_file")
                        && names(codingTools).contains("edit_file")
                        && names(codingTools).contains("grep_files")
                        && !names(codingTools).contains("act_app")
                        && !names(codingTools).contains("inspect_dispatch"),
                "CODING includes file tools and excludes UI & inspect tools");
        JSONArray debugNoUi = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.DEBUG, false, false);
        check(debugNoUi.length() == 12 && !names(debugNoUi).contains("observe_app"), "DEBUG without UI excludes observe_app");
        JSONArray opsWithUi = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.OPS, true, false);
        check(names(opsWithUi).contains("observe_app") && names(opsWithUi).contains("act_app")
                        && names(opsWithUi).contains("read_file"),
                "OPS with UI includes observe_app/act_app and file tools");
        JSONArray inspectTools = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.INSPECT, false, true);
        check(inspectTools.length() == 17 && names(inspectTools).contains("inspect_dispatch")
                        && names(inspectTools).contains("read_file"),
                "INSPECT exposes inspect_dispatch and file tools");

        JSONArray minimalWithUi = AgentTools.definitionsFor(AgentExecutionRouter.ToolSubset.LOCAL_MINIMAL, true, false);
        check(names(minimalWithUi).contains("observe_app") && names(minimalWithUi).contains("scroll_app")
                        && names(minimalWithUi).contains("act_app") && names(minimalWithUi).contains("run_shell"),
                "LOCAL_MINIMAL with UI exposes observe_app/act_app/scroll_app/run_shell");

        String chatPrompt = AgentPrompt.buildLocalChat("");
        check(chatPrompt.length() < 400 && chatPrompt.toLowerCase().contains("uncensored")
                && !chatPrompt.contains("SESSION WORKSPACE"),
                "local chat prompt stays lean (<400 chars), uncensored, without workspace bloat");

        String fencedRootPrompt = AgentPrompt.buildLocalFencedAgent("/data/local/tmp/ai-ssistant/test",
                true, true, true, false, "", "", "");
        String lowRootPrompt = fencedRootPrompt.toLowerCase(java.util.Locale.US);
        check(fencedRootPrompt.contains("ROOT: GRANTED") && fencedRootPrompt.contains("observe_app")
                        && fencedRootPrompt.contains("scroll_app") && fencedRootPrompt.contains("<package_name>")
                        && fencedRootPrompt.contains("never prefix `adb shell`")
                        && !lowRootPrompt.contains("whatsapp") && !lowRootPrompt.contains("telegram")
                        && !lowRootPrompt.contains("youtube") && !lowRootPrompt.contains("instagram")
                        && !lowRootPrompt.contains("tiktok") && !lowRootPrompt.contains("chrome")
                        && fencedRootPrompt.length() < 1400,
                "fenced agent prompt injects ROOT: GRANTED, generic <package_name> UI examples, direct shell guidance, no hardcoded apps, and stays compact");

        String fencedSandboxPrompt = AgentPrompt.buildLocalFencedAgent("/data/data/com.aissistant.app/files/agent-work/test",
                false, true, true, false, "", "", "");
        check(fencedSandboxPrompt.contains("ROOT: UNAVAILABLE"),
                "fenced agent prompt reflects non-root sandbox state automatically");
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
        check(localHello.toolSubset == AgentExecutionRouter.ToolSubset.NONE
                        && localHello.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.NONE,
                "local hello uses 0 tools");
        check(Math.abs(localHello.effectiveTemperature(0.30) - 0.65) < 0.001, "local chat raises 0.30 temp to 0.65");
        check(localHello.effectiveThinking(3) == 0, "local chat disables slow thinking");
        check(localHello.historyCharBudget(250) < 12_500, "local 4k ctx bounds history budget");

        // 2. Local 2B no-native-tools asked for UI/device ops: auto FENCED_TEXT mode + UI + device probe
        AgentExecutionRouter.ExecutionProfile localGenericUiTask = AgentExecutionRouter.resolve(
                smallLocal, null, "coba buka aplikasi catatan lalu skrol selama 5 detik",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(!localGenericUiTask.warnSmallLocalNoTools
                        && localGenericUiTask.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.FENCED_TEXT
                        && localGenericUiTask.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_FENCED_AGENT
                        && localGenericUiTask.includeUiTools
                        && localGenericUiTask.needsDeviceProbe,
                "2B local generic app UI task auto-routes to LOCAL_FENCED_AGENT + FENCED_TEXT with UI & probe");

        AgentExecutionRouter.ExecutionProfile localPkgTask = AgentExecutionRouter.resolve(
                smallLocal, null, "buka com.example.shop lalu klik tombol beli",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(localPkgTask.intent == AgentExecutionRouter.TurnIntent.DEVICE_OPS
                        && localPkgTask.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.FENCED_TEXT
                        && localPkgTask.includeUiTools,
                "arbitrary package UI task routes to DEVICE_OPS + FENCED_TEXT");

        // 2b. Local 3B with native tools asked for UI ops: NATIVE_JSON + LOCAL_MINIMAL + UI
        JSONObject dolphin3b = new JSONObject()
                .put("id", "local-dolphin3b").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "Dolphin3.0-Llama3.2-3B-Q4_K_M.gguf").put("localPath", "/models/dolphin3b.gguf")
                .put("sizeBytes", 2_019_344_000L).put("ctxSize", 4096).put("toolsEnabled", true);
        AgentExecutionRouter.ExecutionProfile local3bUi = AgentExecutionRouter.resolve(
                dolphin3b, null, "buka com.example.shop lalu skrol 5 detik",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(local3bUi.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.NATIVE_JSON
                        && local3bUi.toolSubset == AgentExecutionRouter.ToolSubset.LOCAL_MINIMAL
                        && local3bUi.includeUiTools,
                "3B native-tool model keeps NATIVE_JSON + UI tools");

        // 3. Cloud cold Turn-1 greeting uses CLOUD_CHAT, warm cloud keeps CLOUD_AGENT prefix
        AgentExecutionRouter.ExecutionProfile cloudCold = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "helo", TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(cloudCold.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_CHAT
                        && cloudCold.toolSubset == AgentExecutionRouter.ToolSubset.NONE
                        && cloudCold.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.NONE,
                "cold cloud greeting uses lightweight CLOUD_CHAT");

        AgentExecutionRouter.ExecutionProfile cloudWarm = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "makasih", TaskRunPolicy.Mode.INFORMATION, false, true, 4096);
        check(cloudWarm.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_AGENT
                && cloudWarm.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "warm cloud locks CLOUD_AGENT prefix while keeping 0 tools on casual turn");

        // 4. Custom workspace promotes project questions from KNOWLEDGE_QA/WEB_ONLY to CODING_REVIEW/CLOUD_AGENT/CODING
        AgentExecutionRouter.ExecutionProfile noWsProj = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "ini project apa", TaskRunPolicy.Mode.INFORMATION, false, false, 4096, false);
        check(noWsProj.intent == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA
                        && noWsProj.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_QA
                        && noWsProj.toolSubset == AgentExecutionRouter.ToolSubset.WEB_ONLY,
                "without workspace, project question stays KNOWLEDGE_QA");

        AgentExecutionRouter.ExecutionProfile withWsProj = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "ini project apa", TaskRunPolicy.Mode.INFORMATION, false, false, 4096, true);
        check(withWsProj.intent == AgentExecutionRouter.TurnIntent.CODING_REVIEW
                        && withWsProj.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_AGENT
                        && withWsProj.toolSubset == AgentExecutionRouter.ToolSubset.CODING
                        && withWsProj.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.NATIVE_JSON,
                "with custom workspace, project question gets CLOUD_AGENT + CODING tools");

        AgentExecutionRouter.ExecutionProfile withWsGreeting = AgentExecutionRouter.resolve(
                cloudModel, cloudProvider, "helo", TaskRunPolicy.Mode.INFORMATION, false, false, 4096, true);
        check(withWsGreeting.intent == AgentExecutionRouter.TurnIntent.CASUAL_CHAT
                        && withWsGreeting.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "with custom workspace, plain greetings remain CASUAL_CHAT with 0 tools");

        AgentExecutionRouter.ExecutionProfile localWsProj = AgentExecutionRouter.resolve(
                smallLocal, null, "ini project apa", TaskRunPolicy.Mode.INFORMATION, false, false, 4096, true);
        check(localWsProj.intent == AgentExecutionRouter.TurnIntent.CODING_REVIEW
                        && localWsProj.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_FENCED_AGENT
                        && localWsProj.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.FENCED_TEXT,
                "with custom workspace, local small model gets LOCAL_FENCED_AGENT file access");

        String customWsPrompt = AgentPrompt.build("/storage/emulated/0/Download/Google_AI_Ultra_ID", "", "");
        check(customWsPrompt.contains("ACTIVE PROJECT WORKSPACE:"),
                "custom workspace prompt adds ACTIVE PROJECT WORKSPACE guidance");
        String scratchWsPrompt = AgentPrompt.build("/data/data/com.aissistant.app/files/agent-work/s1", "", "");
        check(!scratchWsPrompt.contains("ACTIVE PROJECT WORKSPACE:"),
                "managed scratch dir omits ACTIVE PROJECT WORKSPACE guidance");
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
