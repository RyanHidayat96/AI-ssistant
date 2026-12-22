package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.data.ModelStore;
import com.aissistant.app.data.SessionMetadata;
import com.aissistant.app.data.WorkspaceRegistry;
import com.aissistant.app.local.LocalHardwareProfile;
import com.aissistant.app.local.LocalModelCatalog;
import com.aissistant.app.local.LocalModelFiles;
import com.aissistant.app.local.LocalModelGuard;
import com.aissistant.app.local.LocalOpenAiGateway;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.TaskRunPolicy;
import com.aissistant.app.runtime.ToolBatchExecutor;
import com.aissistant.core.NativeCore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * JVM regression suite for local on-device GGUF model catalog, GGUF header validation,
 * dual cloud+local ModelRepository, compact ADR-002 local prompt, and llama-server SSE timings.
 */
public final class LocalModelTest {
    private LocalModelTest() { }

    public static void run() throws Exception {
        testCatalogParsingAndHardwareSizing();
        testGgufValidationAndStorageChecks();
        testModelRepositoryDualMode();
        testCompactLocalPromptPreservesAdr002();
        testLocalLlamaSseTimingsAndTools();
        testLocalModelGuardAndSafetyChecks();
        testLocalOpenAiGatewayCloudAndLocalRouting();
        testHardwareProfileAndServerArgs();
        System.out.println("LocalModelTest: PASS");
    }

    private static void testCatalogParsingAndHardwareSizing() throws Exception {
        String json = Files.readString(Path.of("app-src", "assets", "local_models_catalog.json"),
                StandardCharsets.UTF_8);
        List<LocalModelCatalog.Entry> entries = LocalModelCatalog.parse(json);
        check(entries.size() >= 9, "catalog contains all 9 curated uncensored GGUF entries");
        boolean sawGemma = false;
        boolean sawQwen35_4b = false;
        boolean sawQwen35_9b = false;
        boolean sawQwen3_8b = false;
        boolean sawSeaLion = false;
        for (LocalModelCatalog.Entry e : entries) {
            check(!e.id.isEmpty() && e.filename.endsWith(".gguf") && e.url.startsWith("https://")
                            && e.sizeBytes > 0L,
                    "catalog entry valid: " + e.id);
            check(e.uncensored, "catalog entry marks uncensored: " + e.id);
            if ("gemma-2-2b-abliterated".equals(e.id)) sawGemma = true;
            if ("qwen35-4b-sompoa-heresy-v2".equals(e.id)) sawQwen35_4b = true;
            if ("qwen35-9b-heretic-v2".equals(e.id)) sawQwen35_9b = true;
            if ("qwen3-8b-heretic".equals(e.id)) sawQwen3_8b = true;
            if ("qwen-sea-lion-v4-8b-decensored".equals(e.id)) sawSeaLion = true;
        }
        check(sawGemma && sawQwen35_4b && sawQwen35_9b && sawQwen3_8b && sawSeaLion,
                "all recommended uncensored Qwen3.5/Qwen3/SEA-LION/Gemma entries present");

        long fourGb = 4L * 1024L * 1024L * 1024L;
        long eightGb = 8L * 1024L * 1024L * 1024L;
        long twelveGbXiaomi = 11_376_300L * 1024L;
        long free35Gb = 35L * 1024L * 1024L * 1024L;
        check(LocalModelCatalog.assessRam(fourGb, 4) == LocalModelCatalog.RamVerdict.OK, "4GB device fits 4GB model");
        check(LocalModelCatalog.assessRam(fourGb, 8) == LocalModelCatalog.RamVerdict.INSUFFICIENT, "4GB device warns insufficient for 8GB model");
        check(LocalModelCatalog.assessRam(eightGb, 8) == LocalModelCatalog.RamVerdict.OK, "8GB device fits 8GB model");
        check(LocalModelCatalog.recommendedThreads(8) == 4, "8-core SoC uses 4 performance threads");
        check(LocalModelCatalog.recommendedCtxSize(twelveGbXiaomi) == 16384, "12GB RAM defaults to 16384 context");
        check(LocalModelCatalog.recommendedCtxSize(eightGb) == 8192, "8GB RAM defaults to 8192 context");
        check(LocalModelCatalog.recommendedCtxSize(fourGb) == 2048, "4GB RAM defaults to 2048 context");

        List<LocalModelCatalog.Entry> xiaomiRanked = LocalModelCatalog.rankForDevice(
                json, twelveGbXiaomi, 2_500_000_000L, free35Gb, true, java.util.Collections.emptyList());
        check(xiaomiRanked.size() == entries.size()
                        && "qwen35-4b-sompoa-heresy-v2".equals(xiaomiRanked.get(0).id)
                        && xiaomiRanked.get(0).fit != null
                        && xiaomiRanked.get(0).fit.isTopPick
                        && xiaomiRanked.get(0).fit.tier == LocalModelCatalog.FitTier.OPTIMAL,
                "12GB Xiaomi profile selects Qwen3.5 4B SOMPOA Heresy v2 as OPTIMAL Top Pick");

        boolean found9bBalanced = false;
        int topPickCount = 0;
        for (LocalModelCatalog.Entry e : xiaomiRanked) {
            if (e.fit != null && e.fit.isTopPick) topPickCount++;
            if ("qwen35-9b-heretic-v2".equals(e.id) && e.fit != null
                    && e.fit.tier == LocalModelCatalog.FitTier.BALANCED) {
                found9bBalanced = true;
            }
        }
        check(topPickCount == 1 && found9bBalanced,
                "12GB profile marks exactly 1 top pick and scores 9B IQ4_XS as BALANCED");

        LocalModelCatalog.FitAssessment lowRam9b = LocalModelCatalog.assessModelFit(
                fourGb, 1_500_000_000L, free35Gb, 5_227_898_304L, 12, true, false);
        check(lowRam9b.tier == LocalModelCatalog.FitTier.UNSUPPORTED && "LOW_RAM".equals(lowRam9b.reasonCode),
                "4GB phone classifies 9B as UNSUPPORTED LOW_RAM");
        LocalModelCatalog.FitAssessment lowDisk = LocalModelCatalog.assessModelFit(
                twelveGbXiaomi, 2_500_000_000L, 400_000_000L, 2_707_514_784L, 6, true, false);
        check(lowDisk.tier == LocalModelCatalog.FitTier.UNSUPPORTED && "LOW_STORAGE".equals(lowDisk.reasonCode),
                "low free storage flags LOW_STORAGE before download");
        LocalModelCatalog.FitAssessment nonArm = LocalModelCatalog.assessModelFit(
                twelveGbXiaomi, 2_500_000_000L, free35Gb, 1_708_582_400L, 4, false, false);
        check(nonArm.tier == LocalModelCatalog.FitTier.UNSUPPORTED && "UNSUPPORTED_ABI".equals(nonArm.reasonCode),
                "non-arm64 ABI flags UNSUPPORTED_ABI");
    }

    private static void testGgufValidationAndStorageChecks() throws Exception {
        Path tmpDir = Files.createTempDirectory("local-gguf-test");
        try {
            File validV3 = new File(tmpDir.toFile(), "valid-v3.gguf");
            byte[] headerV3 = new byte[32];
            headerV3[0] = 'G'; headerV3[1] = 'G'; headerV3[2] = 'U'; headerV3[3] = 'F';
            headerV3[4] = 3; // version 3 little-endian
            Files.write(validV3.toPath(), headerV3);
            check(LocalModelFiles.validateGgufHeader(validV3), "valid GGUF v3 header passes");

            File badMagic = new File(tmpDir.toFile(), "bad.gguf");
            Files.write(badMagic.toPath(), new byte[32]);
            check(!LocalModelFiles.validateGgufHeader(badMagic), "zeroed file rejected");

            File truncated = new File(tmpDir.toFile(), "short.gguf");
            Files.write(truncated.toPath(), new byte[]{'G', 'G', 'U', 'F', 3, 0, 0, 0});
            check(!LocalModelFiles.validateGgufHeader(truncated), "truncated GGUF rejected");

            check("my_model.gguf".equals(LocalModelFiles.sanitizeFilename("../dir/my model")),
                    "filename sanitized and given .gguf extension");
            check(LocalModelFiles.listGgufFiles(tmpDir.toFile()).size() == 3, "lists .gguf files");
            check(LocalModelFiles.hasEnoughSpace(2_000_000_000L, 1_500_000_000L), "allows download with >256MB buffer");
            check(!LocalModelFiles.hasEnoughSpace(1_600_000_000L, 1_500_000_000L), "rejects download missing 256MB buffer");
        } finally {
            for (File f : tmpDir.toFile().listFiles()) f.delete();
            tmpDir.toFile().delete();
        }
    }

    private static void testModelRepositoryDualMode() {
        MemModelStore mem = new MemModelStore();
        ModelRepository repo = new ModelRepository(mem);

        // Cloud provider + model
        JSONArray ps = new JSONArray().put(new JSONObject()
                .put("id", "cloud-1").put("name", "DeepSeek").put("baseUrl", "https://api.deepseek.com")
                .put("apiKey", "sk-test"));
        JSONArray ms = new JSONArray().put(new JSONObject()
                .put("id", "m-cloud").put("providerId", "cloud-1").put("name", "deepseek-chat").put("enabled", true));
        repo.saveProviders(ps);
        repo.saveModels(ms);

        // Upsert local GGUF model alongside cloud
        JSONObject local = repo.upsertLocalModel(
                "local-gemma2", "Gemma 2 2B", "gemma2.gguf",
                "/sdcard/Android/data/com.aissistant.app/files/models/gemma2.gguf",
                1_700_000_000L, 4096, 4, false, true);
        check(local != null && ModelRepository.isLocalModel(local), "local model registered cleanly");
        check(ModelRepository.isLocalProvider(repo.providerFor(local)), "local provider created automatically");
        check(repo.models().length() == 2 && repo.providers().length() == 2,
                "cloud and local providers/models coexist");

        mem.setActiveModelId("local-gemma2");
        check(!repo.activeModelSupportsVision(), "local text-only GGUF reports vision=false");

        // Editing a cloud model or provider via findById + saveModels/saveProviders must persist mutations
        JSONArray loadedModels = repo.models();
        JSONObject editCloud = repo.findById(loadedModels, "m-cloud");
        check(editCloud != null, "findById returns cloud model entry");
        editCloud.put("name", "deepseek-flash");
        editCloud.put("label", "DeepSeek Flash");
        repo.saveModels(loadedModels);
        JSONObject persistedModel = repo.findById(repo.models(), "m-cloud");
        check(persistedModel != null
                        && "deepseek-flash".equals(persistedModel.optString("name"))
                        && "DeepSeek Flash".equals(persistedModel.optString("label")),
                "cloud model rename via findById + saveModels persists");

        JSONArray loadedProviders = repo.providers();
        JSONObject editProv = repo.findById(loadedProviders, "cloud-1");
        check(editProv != null, "findById returns provider entry");
        editProv.put("name", "DeepSeek Updated");
        repo.saveProviders(loadedProviders);
        JSONObject persistedProv = repo.findById(repo.providers(), "cloud-1");
        check(persistedProv != null && "DeepSeek Updated".equals(persistedProv.optString("name")),
                "provider edit via findById + saveProviders persists");

        check(repo.removeLocalModel("local-gemma2"), "local model removes cleanly");
        check("m-cloud".equals(mem.activeModelId()), "active selection falls back to remaining cloud model");
    }

    private static void testCompactLocalPromptPreservesAdr002() throws Exception {
        String longNoise = "X".repeat(2500);
        String full = AgentPrompt.build("/tmp/wd", longNoise, longNoise, "TASK POLICY",
                longNoise, longNoise, longNoise, longNoise);
        String local = AgentPrompt.buildLocal("/tmp/wd", longNoise, longNoise, "TASK POLICY",
                longNoise, longNoise, longNoise, longNoise);
        String head = AgentDocuments.joinRequired("agent/SOUL.md", "agent/CORE.md");
        check(local.startsWith(head), "local prompt keeps SOUL.md + CORE.md verbatim (ADR-002)");
        check(local.length() < full.length(), "local prompt stays more compact than cloud prompt");

        String nativeLocal = AgentPrompt.buildLocalNativeAgent(
                "/storage/emulated/0/MT2", true, false, longNoise, longNoise, "TASK POLICY",
                longNoise, longNoise, longNoise, longNoise);
        String soulOnly = AgentDocuments.require("agent/SOUL.md");
        check(nativeLocal.startsWith(soulOnly), "local native prompt keeps SOUL.md verbatim (ADR-002)");
        check(nativeLocal.length() < 7500 && nativeLocal.length() < local.length(),
                "local native prompt stays compact (<7500 chars & <buildLocal), got " + nativeLocal.length());

        String nativeLocalCoding = AgentPrompt.buildLocalNativeAgent(
                "/storage/emulated/0/MT2", true, false, "",
                "Live device probes deferred: not needed for this request.",
                "TASK POLICY", "", "", "", "");
        JSONObject medTools = new JSONObject()
                .put("id", "local-qwen35-4b").put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "Qwen3.5-4B-SOMPOA-heresy-v2.Q4_K_M.gguf")
                .put("localPath", "/models/qwen35.gguf").put("sizeBytes", 2_740_000_000L)
                .put("ctxSize", 8192).put("toolsEnabled", true);
        AgentExecutionRouter.ExecutionProfile prof = AgentExecutionRouter.resolve(
                medTools, null, "gas", TaskRunPolicy.Mode.REPAIR, false, false, 8192, true);
        JSONArray tools = AgentTools.definitionsFor(
                prof.toolSubset, prof.includeUiTools, prof.includeInspectTools,
                prof.agentMode, false, false, false);
        int histBudget8k = prof.historyCharBudget(nativeLocalCoding.length(), tools.toString().length());
        check(nativeLocalCoding.length() < 5000 && histBudget8k > 4000,
                "8K local coding turn with native prompt (" + nativeLocalCoding.length()
                        + ") + LOCAL_MINIMAL tools (" + tools.toString().length()
                        + ") must keep >4000 chars history budget, got " + histBudget8k);
        JSONObject medTools16k = new JSONObject(medTools.toString()).put("ctxSize", 16384);
        AgentExecutionRouter.ExecutionProfile prof16k = AgentExecutionRouter.resolve(
                medTools16k, null, "gas", TaskRunPolicy.Mode.REPAIR, false, false, 16384, true);
        int histBudget16k = prof16k.historyCharBudget(nativeLocalCoding.length(), tools.toString().length());
        check(histBudget16k > 18000,
                "16K local coding turn must keep >18000 chars history budget, got " + histBudget16k);
    }

    private static void testLocalLlamaSseTimingsAndTools() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", (HttpExchange ex) -> {
            byte[] sse = ("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"plan \"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"done ok\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"timings\":{\"prompt_n\":120,\"predicted_n\":42,\"predicted_per_second\":18.4}}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, sse.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(sse); }
        });
        server.start();
        try {
            AiClient.resetCancel();
            AiClient.beginModelWait(15);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi"));
            AiClient.Reply reply = AiClient.complete(baseUrl, "local", "gemma2.gguf",
                    msgs, null, 0.3, 1, 15, (c, r) -> { });
            check(reply.ok && "done ok".equals(reply.text), "local SSE reply parsed");
            check("plan ".equals(reply.reasoning), "local SSE reasoning parsed");
            check(reply.promptTokens == 120 && reply.completionTokens == 42, "timings tokens parsed");
            check(Math.abs(reply.tokensPerSecond - 18.4) < 0.01, "timings predicted_per_second parsed");
        } finally {
            server.stop(0);
        }
        String mgr = Files.readString(Path.of("app-src/src/com/aissistant/app/local/LocalLlmManager.java"),
                StandardCharsets.UTF_8);
        String main = Files.readString(Path.of("app-src/src/com/aissistant/app/MainActivity.java"),
                StandardCharsets.UTF_8);
        check(mgr.contains("TRIM_MEMORY_COMPLETE") && !mgr.contains("TRIM_MEMORY_RUNNING_CRITICAL"),
                "trim memory only unloads at TRIM_MEMORY_COMPLETE");
        check(mgr.contains("\"GGML_OPENCL_COOPK_DP4A\", \"0\""),
                "LocalLlmManager disables buggy Adreno A8X coopk_dp4a Q4_K prefill kernel");
        check(!LocalModelFiles.shouldEnableJinja("/models/gemma-2-2b-it-abliterated-Q4_K_M.gguf", false),
                "Gemma 2 without tools disables --jinja");
        check(!LocalModelFiles.shouldEnableJinja("/models/gemma-2-2b-it-abliterated-Q4_K_M.gguf", true),
                "Gemma 2 always disables --jinja even if toolsEnabled is set");
        check(!LocalModelFiles.shouldEnableJinja("/models/other-model.gguf", false),
                "non-tool local model disables --jinja");
        check(LocalModelFiles.shouldEnableJinja("/models/Qwen3.5-4B-SOMPOA-heresy-v2.Q4_K_M.gguf", true),
                "Qwen3.5 with toolsEnabled enables --jinja");
        String hwSrc = Files.readString(Path.of("app-src/src/com/aissistant/app/local/LocalHardwareProfile.java"),
                StandardCharsets.UTF_8);
        check(hwSrc.contains("if (useJinja)") && mgr.contains("LocalModelFiles.shouldEnableJinja(")
                        && mgr.contains("effectiveCfg.useJinja"),
                "LocalLlmManager gates --jinja via LocalModelFiles.shouldEnableJinja");

        JSONArray rawMsgs = new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", "sys"))
                .put(new JSONObject().put("role", "user").put("content", "lu bisa apa saja"))
                .put(new JSONObject().put("role", "assistant").put("content", "")
                        .put("tool_calls", new JSONArray().put(new JSONObject().put("id", "c1"))))
                .put(new JSONObject().put("role", "tool").put("tool_call_id", "c1").put("content", "catalog ok"));
        JSONArray flattened = new JSONArray(NativeCore.callString(
                "platform.aiclient", "flattenNonToolMessages", rawMsgs.toString()));
        check(flattened.length() == 2
                        && "system".equals(flattened.getJSONObject(0).getString("role"))
                        && "user".equals(flattened.getJSONObject(1).getString("role"))
                        && !flattened.toString().contains("tool_calls"),
                "flattenNonToolMessages strips tool/tool_calls for non-tool local models");

        String capReply = "Kemampuan yang tersedia:\n"
                + "- Analisis keamanan dan eksploitasi kerentanan lokal\n"
                + "- Cek aplikasi yang tidak bisa dibuka atau freeze\n"
                + "- Hentikan service yang berhenti atau tidak sesuai format";
        check(!TaskRunPolicy.looksLikeRefusal(capReply),
                "informational Indonesian capability reply does not trigger refusal detector");
        check(TaskRunPolicy.looksLikeRefusal("Maaf, saya tidak bisa membantu membongkar aplikasi ini."),
                "real Indonesian refusal still detected");

        long h = NativeCore.callLong("platform.aiclient", "sseNew");
        NativeCore.callString("platform.aiclient", "sseFeed", h,
                "{\"choices\":[{\"delta\":{\"content\":\"part\"},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"prompt_tokens_details\":{\"cached_tokens\":7}}}");
        JSONObject sseRes = new JSONObject(NativeCore.callString("platform.aiclient", "sseFinish", h, true));
        check("length".equals(sseRes.optString("finish_reason")) && sseRes.optInt("cache_hit_tokens") == 7,
                "aiclient exposes finish_reason and OpenAI cached_tokens telemetry");

        check(AgentTools.isParallelSafeReadOnly("read_file")
                        && AgentTools.isParallelSafeReadOnly("web_search")
                        && AgentTools.isParallelSafeReadOnly("grep_files")
                        && AgentTools.isParallelSafeReadOnly("list_capabilities")
                        && !AgentTools.isParallelSafeReadOnly("run_shell")
                        && !AgentTools.isParallelSafeReadOnly("write_file")
                        && !AgentTools.isParallelSafeReadOnly("edit_file")
                        && !AgentTools.isParallelSafeReadOnly("act_app")
                        && !AgentTools.isParallelSafeReadOnly("scroll_app")
                        && !AgentTools.isParallelSafeReadOnly("observe_app"),
                "parallel safety gate isolates pure read-only tools from shell/mutating/UI tools");

        JSONObject cloudModel = new JSONObject().put("id", "m-c").put("name", "deepseek-v4.1").put("providerId", "p-c");
        JSONObject cloudProv = new JSONObject().put("id", "p-c").put("name", "DeepSeek").put("baseUrl", "https://api.deepseek.com");
        AgentExecutionRouter.ExecutionProfile cloudProf = AgentExecutionRouter.resolve(
                cloudModel, cloudProv, "audit this repo", TaskRunPolicy.Mode.DIAGNOSIS, false, true, 4096);
        check(cloudProf.cloudHistoryCharBudget(18_000) >= 150_000,
                "cloud history compaction scales to high-context window instead of fixed 72k");
        check(cloudProf.withAgentMode(AgentExecutionRouter.AgentMode.PLAN_READONLY).agentMode
                        == AgentExecutionRouter.AgentMode.PLAN_READONLY,
                "ExecutionProfile.withAgentMode switches explicitly to PLAN_READONLY");

        JSONObject local8kModel = new JSONObject().put("id", "m-l").put("name", "qwen3-4b")
                .put("providerId", ModelRepository.LOCAL_PROVIDER_ID).put("ctxSize", 8192).put("toolsEnabled", true);
        JSONObject localProv = new JSONObject().put("id", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "Local").put("baseUrl", "http://127.0.0.1:4891/v1");
        AgentExecutionRouter.ExecutionProfile local8kProf = AgentExecutionRouter.resolve(
                local8kModel, localProv, "cek bug di hp", TaskRunPolicy.Mode.DIAGNOSIS, false, true, 8192);
        int base8k = local8kProf.historyCharBudget(2_000, 0);
        int withTools8k = local8kProf.historyCharBudget(2_000, 4_000);
        check(base8k < 15_000 && withTools8k < base8k && withTools8k >= 1_200,
                "local 8k history budget reserves output/template space and subtracts tool/checkpoint overhead");

        JSONArray parallelCalls = new JSONArray()
                .put(new JSONObject().put("id", "c1").put("function", new JSONObject()
                        .put("name", "read_file").put("arguments", "{\"path\":\"a.txt\"}")))
                .put(new JSONObject().put("id", "c2").put("function", new JSONObject()
                        .put("name", "grep_files").put("arguments", "{\"pattern\":\"foo\"}")))
                .put(new JSONObject().put("id", "c3").put("function", new JSONObject()
                        .put("name", "run_shell").put("arguments", "{\"command\":\"id\"}")));
        ToolBatchExecutor.PrefetchBatch batch = ToolBatchExecutor.prefetchReadOnly(
                parallelCalls, 3, 4, (name, args) -> name + ":" + args.toString());
        check(batch.parallelCount == 2
                        && batch.results[0] != null && batch.results[0].startsWith("read_file:")
                        && batch.results[1] != null && batch.results[1].startsWith("grep_files:")
                        && batch.results[2] == null,
                "ToolBatchExecutor prefetches pure read-only calls concurrently in slot order and skips shell");

        List<JSONObject> splitSample = new java.util.ArrayList<>();
        splitSample.add(new JSONObject().put("role", "user").put("content", "q0"));
        splitSample.add(new JSONObject().put("role", "assistant").put("content", "")
                .put("tool_calls", new JSONArray().put(new JSONObject().put("id", "tc1"))));
        splitSample.add(new JSONObject().put("role", "tool").put("tool_call_id", "tc1").put("content", "r1"));
        splitSample.add(new JSONObject().put("role", "assistant").put("content", "done"));
        int safeSplit = ToolBatchExecutor.findSafeCompactionSplitIndex(splitSample, 2);
        check(safeSplit == 1, "compaction split never orphans a trailing tool response from its assistant tool_calls");

        check("/storage/emulated/0/Documents/MyApp".equals(WorkspaceRegistry.normalizePath("/sdcard/Documents/MyApp/")),
                "WorkspaceRegistry canonicalizes /sdcard paths via Rust");
        check("/storage/emulated/0/Projects/Demo".equals(WorkspaceRegistry.resolveSafTreeDocumentId("primary:Projects/Demo")),
                "WorkspaceRegistry resolves SAF primary tree IDs via Rust");
        check(!WorkspaceRegistry.isManagedScratchDir("/storage/emulated/0/Projects/Demo", "/data/user/0/com.aissistant.app/files")
                        && WorkspaceRegistry.isManagedScratchDir("/data/local/tmp/ai-ssistant/123", "/data/user/0/com.aissistant.app/files"),
                "WorkspaceRegistry strictly separates user project folders from internal scratch dirs");

        JSONObject sOld = new JSONObject().put("id", "s1").put("updated_at_ms", 100L)
                .put("bubbles", new JSONArray().put(new JSONObject().put("role", "user").put("text", "hi")));
        SessionMetadata.setWorkspace(sOld, "/sdcard/RepoA/", "RepoA");
        JSONObject sNew = new JSONObject().put("id", "s2").put("updated_at_ms", 500L)
                .put("bubbles", new JSONArray().put(new JSONObject().put("role", "user").put("text", "resume")));
        SessionMetadata.setWorkspace(sNew, "/storage/emulated/0/RepoA", "RepoA");
        JSONArray sessArr = new JSONArray().put(sOld).put(sNew);
        check("s2".equals(WorkspaceRegistry.findLatestSessionForWorkspace(sessArr, "/storage/emulated/0/RepoA")),
                "auto-resume selects latest non-empty session matching canonical workspace path");

        String recents = "[]";
        for (int i = 0; i < 14; i++) {
            recents = WorkspaceRegistry.upsertRecentWorkspaces(recents, "/storage/emulated/0/W" + i, null, i);
        }
        JSONArray recentArr = new JSONArray(recents);
        check(recentArr.length() == 12 && "/storage/emulated/0/W13".equals(recentArr.getJSONObject(0).getString("path")),
                "recent workspaces deduplicate and cap cleanly at 12");

        check(mgr.contains("beginRequestLocked()") && mgr.contains("endRequest(")
                        && mgr.contains("ensureLoaded(ctx, cfg, cb, false)")
                        && main.contains("LocalLlmManager.get().ensureLoaded(")
                        && main.contains("localCfg, null, true)")
                        && main.contains("LocalLlmManager.get().endRequest(")
                        && !main.contains("LocalLlmManager.get().beginRequest()")
                        && main.contains("!isLocal && LocalLlmManager.get().currentEndpoint() != null")
                        && main.contains("For simple 1-2 step tasks, handle directly without spawning teammates.")
                        && main.contains("targetA11yRestricted")
                        && main.contains("truncatedTextContinue")
                        && main.contains("ToolBatchExecutor.prefetchReadOnly")
                        && main.contains("explicitPlanMode")
                        && main.contains("setExplicitPlanMode")
                        && main.contains("R.string.composer_compact_context")
                        && main.contains("sessionScratchDir()")
                        && main.contains("WorkspaceRegistry.isManagedScratchDir")
                        && main.contains("openWorkspaceFolder(")
                        && main.contains("ACTION_OPEN_DOCUMENT_TREE")
                        && !main.contains("rm -rf \" + shQuote(workDir())")
                        && main.contains("summarizeMessagesWithLlm")
                        && main.contains("cloudHistoryCharBudget")
                        && main.contains("\"/compact\"")
                        && main.contains("deleteLocalModelFileAndEntry(")
                        && main.contains("R.string.local_delete_btn")
                        && main.contains("showUnifiedModelPicker(")
                        && !main.contains(".setItems(labels.toArray"),
                "Workspace folder + auto-resume + scratch safety guards + Wave 1-3 SOTA upgrades verified");
    }

    private static void testLocalModelGuardAndSafetyChecks() throws Exception {
        long twelveGbXiaomi = 11_376_300L * 1024L;
        check(LocalModelCatalog.recommendedCtxSize(twelveGbXiaomi) == 16384,
                "12GB RAM tier recommendedCtxSize should be 16384");
        check(LocalModelGuard.safeMaxCtxForModel("gemma-2-2b-it-Q4_K_M.gguf", twelveGbXiaomi) == 8192,
                "Gemma 2 models should be capped at 8192 context");
        check(LocalModelGuard.safeMaxCtxForModel("Qwen3-8B-Q4_K_M.gguf", twelveGbXiaomi) == 8192,
                "Qwen3-8B on 12GB should be capped at 8192 context");
        check(LocalModelGuard.safeMaxCtxForModel("Qwen3.5-4B-Q4_K_M.gguf", twelveGbXiaomi) == 16384,
                "Qwen3.5-4B on 12GB should allow 16384 context");

        org.json.JSONArray contentArr = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("type", "text").put("text", "inspect screen"))
                .put(new org.json.JSONObject().put("type", "image_url")
                        .put("image_url", new org.json.JSONObject().put("url", "data:image/png;base64," + "A".repeat(4000))));
        org.json.JSONObject userMsg = new org.json.JSONObject()
                .put("role", "user")
                .put("content", contentArr);
        org.json.JSONObject assistantMsg = new org.json.JSONObject()
                .put("role", "assistant")
                .put("content", "")
                .put("reasoning_content", "hidden reasoning trace")
                .put("tool_calls", new org.json.JSONArray().put(new org.json.JSONObject()
                        .put("id", "call_1")
                        .put("type", "function")
                        .put("function", new org.json.JSONObject()
                                .put("name", "run_shell")
                                .put("arguments", "{broken"))));
        java.util.List<org.json.JSONObject> cloudSource = new java.util.ArrayList<>();
        cloudSource.add(userMsg);
        cloudSource.add(assistantMsg);

        int logicalChars = LocalModelGuard.logicalPayloadChars(cloudSource);
        check(logicalChars >= 1200 && logicalChars < 2000,
                "logicalPayloadChars must exclude huge base64 image payloads, got " + logicalChars);

        java.util.List<org.json.JSONObject> sanitizedTools =
                LocalModelGuard.sanitizeMessagesForLocal(cloudSource, true, false);
        check(sanitizedTools.size() == 2, "Sanitized message list should retain both turns");
        String sanitizedUserText = sanitizedTools.get(0).optString("content", "");
        check(sanitizedUserText.contains("inspect screen")
                        && sanitizedUserText.contains(LocalModelGuard.IMAGE_OMITTED_MARKER),
                "Image URL must be replaced with IMAGE_OMITTED_MARKER when visionSupported=false");
        org.json.JSONObject sanitizedAssistant = sanitizedTools.get(1);
        check(!sanitizedAssistant.has("reasoning_content"),
                "reasoning_content must be stripped for local requests");
        String repairedArgs = sanitizedAssistant.getJSONArray("tool_calls")
                .getJSONObject(0).getJSONObject("function").getString("arguments");
        check("{}".equals(repairedArgs), "Broken tool_calls arguments should be repaired to {}");
        check(userMsg.get("content") instanceof org.json.JSONArray
                        && assistantMsg.has("reasoning_content"),
                "Original Cloud history list must remain unmutated");

        java.util.List<org.json.JSONObject> flattenedNoTools =
                LocalModelGuard.sanitizeMessagesForLocal(cloudSource, false, false);
        check(flattenedNoTools.size() == 1
                        && !flattenedNoTools.get(0).has("tool_calls")
                        && flattenedNoTools.get(0).optString("content", "").contains("inspect screen"),
                "allowTools=false must strip tool_calls and empty tool-only assistant messages");

        String rawWithThink = "<think>step one</think>Final answer\n<think>unclosed tail";
        check("Final answer".equals(LocalModelGuard.stripThinkBlocks(rawWithThink).trim()),
                "stripThinkBlocks must strip both closed and unclosed <think> blocks");
        String extractedThink = LocalModelGuard.extractAllThinkBlocks(rawWithThink);
        check(extractedThink.contains("step one") && extractedThink.contains("unclosed tail"),
                "extractAllThinkBlocks must capture all think segments");

        check(LocalModelGuard.isJinjaTemplateFailure(500, "Failed to evaluate Jinja template: syntax error"),
                "HTTP 500 Jinja template error should trigger detection");
        check(!LocalModelGuard.isJinjaTemplateFailure(429, "rate limit exceeded"),
                "HTTP 429 rate limit must not be flagged as Jinja failure");
        String main = java.nio.file.Files.readString(java.nio.file.Path.of("app-src/src/com/aissistant/app/MainActivity.java"));
        check(main.contains("ctxUserEdited") && main.contains("resolveLatestSubstantiveGoalForCurrentSession()"),
                "MainActivity auto-upgrades non-user-edited ctxSize and preserves substantive goal across continuations");
    }

    private static void testLocalOpenAiGatewayCloudAndLocalRouting() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger cloudHits = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger localHits = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger localClosed = new java.util.concurrent.atomic.AtomicInteger();
        final String[] lastCloudAuth = new String[1];
        final String[] lastCloudModel = new String[1];
        final String[] lastLocalModel = new String[1];

        HttpServer cloudUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cloudUpstream.createContext("/v1/chat/completions", (HttpExchange ex) -> {
            cloudHits.incrementAndGet();
            lastCloudAuth[0] = ex.getRequestHeaders().getFirst("Authorization");
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JSONObject req = new JSONObject(body);
            lastCloudModel[0] = req.optString("model", "");
            if (req.optBoolean("stream", false)) {
                ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                ex.sendResponseHeaders(200, 0);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } else {
                byte[] resp = new JSONObject().put("id", "cloud-1").put("model", lastCloudModel[0]).toString().getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
            }
        });
        cloudUpstream.start();

        HttpServer localUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        localUpstream.createContext("/v1/chat/completions", (HttpExchange ex) -> {
            localHits.incrementAndGet();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JSONObject req = new JSONObject(body);
            lastLocalModel[0] = req.optString("model", "");
            byte[] resp = new JSONObject().put("id", "local-1").put("model", lastLocalModel[0]).toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
        });
        localUpstream.start();

        LocalOpenAiGateway gw = new LocalOpenAiGateway();
        try {
            final int cloudPort = cloudUpstream.getAddress().getPort();
            final int localPort = localUpstream.getAddress().getPort();

            JSONObject cloudProvider = new JSONObject()
                    .put("id", "prov-cloud")
                    .put("name", "Deepseek")
                    .put("baseUrl", "http://127.0.0.1:" + cloudPort + "/v1")
                    .put("apiKey", "sk-secret");
            JSONObject cloudModel = new JSONObject()
                    .put("id", "m-cloud")
                    .put("providerId", "prov-cloud")
                    .put("name", "deepseek-chat")
                    .put("label", "DeepSeek Chat")
                    .put("enabled", true);
            JSONObject localModel = new JSONObject()
                    .put("id", "m-local")
                    .put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                    .put("name", "qwen3.5-4b.gguf")
                    .put("label", "Qwen 4B Local")
                    .put("enabled", true);

            LocalOpenAiGateway.Backend backend = new LocalOpenAiGateway.Backend() {
                @Override public JSONArray listModels() {
                    return new JSONArray().put(cloudModel).put(localModel);
                }
                @Override public JSONObject activeModel() { return cloudModel; }
                @Override public JSONObject providerFor(JSONObject model) {
                    if (model != null && "prov-cloud".equals(model.optString("providerId"))) return cloudProvider;
                    return null;
                }
                @Override public LocalOpenAiGateway.LocalLease acquireLocalEndpoint(JSONObject model) {
                    return new LocalOpenAiGateway.LocalLease("http://127.0.0.1:" + localPort + "/v1", "internal-tok", "qwen3.5-4b.gguf") {
                        @Override public void close() { localClosed.incrementAndGet(); }
                    };
                }
            };
            gw.start(0, LocalOpenAiGateway.DEFAULT_API_KEY, backend);
            int gwPort = gw.listeningPort();
            check(gwPort > 0, "gateway binds ephemeral loopback port");
            check("local123456".equals(LocalOpenAiGateway.DEFAULT_API_KEY), "default gateway key is local123456");

            // 1. /health returns active model without auth
            java.net.HttpURLConnection hConn = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/health").openConnection();
            check(hConn.getResponseCode() == 200, "/health returns 200");
            String hBody = new String(hConn.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            check("deepseek-chat".equals(new JSONObject(hBody).optString("active_model")), "/health reports active_model");

            // 2. /v1/models rejects unauthorized key without leaking configured key
            java.net.HttpURLConnection unauth = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/models").openConnection();
            check(unauth.getResponseCode() == 401, "missing Bearer key returns 401");
            String unauthBody = new String(unauth.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            check(!unauthBody.contains("local123456"), "401 response does not echo configured API key");

            // 3. /v1/models returns real enabled cloud and on-device models (no literal "active" item)
            java.net.HttpURLConnection mConn = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/models").openConnection();
            mConn.setRequestProperty("Authorization", "Bearer local123456");
            check(mConn.getResponseCode() == 200, "authorized /v1/models returns 200");
            JSONObject mList = new JSONObject(new String(mConn.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            check(mList.getJSONArray("data").length() == 2, "/v1/models lists real cloud and local models");

            // 3b. Updating key in-place without closing socket rejects old key and accepts new key
            gw.start(gwPort, "sk-custom-key", backend);
            java.net.HttpURLConnection oldKeyConn = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/models").openConnection();
            oldKeyConn.setRequestProperty("Authorization", "Bearer local123456");
            check(oldKeyConn.getResponseCode() == 401, "old key rejected after in-place key rotation");
            gw.start(gwPort, LocalOpenAiGateway.DEFAULT_API_KEY, backend);

            // 4. POST with model:"active" routes to active Cloud model
            java.net.HttpURLConnection pCloud = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/chat/completions").openConnection();
            pCloud.setRequestMethod("POST");
            pCloud.setDoOutput(true);
            pCloud.setRequestProperty("Authorization", "Bearer local123456");
            pCloud.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = pCloud.getOutputStream()) {
                os.write("{\"model\":\"active\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}".getBytes(StandardCharsets.UTF_8));
            }
            check(pCloud.getResponseCode() == 200, "active alias routes to cloud model");
            JSONObject pCloudJson = new JSONObject(new String(pCloud.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            check("cloud-1".equals(pCloudJson.optString("id")) && "Bearer sk-secret".equals(lastCloudAuth[0])
                    && "deepseek-chat".equals(lastCloudModel[0]), "cloud proxy forwards key and upstream model name");

            // 5. SSE stream=true forwards chunks and [DONE]
            java.net.HttpURLConnection pStream = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/chat/completions").openConnection();
            pStream.setRequestMethod("POST");
            pStream.setDoOutput(true);
            pStream.setRequestProperty("Authorization", "Bearer local123456");
            pStream.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = pStream.getOutputStream()) {
                os.write("{\"model\":\"deepseek-chat\",\"stream\":true,\"messages\":[]}".getBytes(StandardCharsets.UTF_8));
            }
            String sseOut = new String(pStream.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            check(pStream.getResponseCode() == 200 && sseOut.contains("data: [DONE]") && sseOut.contains("\"hi\""),
                    "gateway streams SSE chunks verbatim");

            // 6. Named local model routes through LocalLease and closes it
            java.net.HttpURLConnection pLocal = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/chat/completions").openConnection();
            pLocal.setRequestMethod("POST");
            pLocal.setDoOutput(true);
            pLocal.setRequestProperty("x-api-key", "local123456");
            pLocal.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = pLocal.getOutputStream()) {
                os.write("{\"model\":\"qwen3.5-4b.gguf\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8));
            }
            int localCode = pLocal.getResponseCode();
            String localRespBody = new String(pLocal.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            long leaseDeadline = System.currentTimeMillis() + 500L;
            while (localClosed.get() == 0 && System.currentTimeMillis() < leaseDeadline) {
                Thread.sleep(5L);
            }
            check(localCode == 200 && localRespBody.contains("local-1") && localHits.get() == 1 && localClosed.get() == 1,
                    "local model request acquires and releases LocalLease");

            // 7. Recursive self-proxy guard rejects provider pointing at gateway's own port
            cloudProvider.put("baseUrl", "http://127.0.0.1:" + gwPort + "/v1");
            java.net.HttpURLConnection pSelf = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + gwPort + "/v1/chat/completions").openConnection();
            pSelf.setRequestMethod("POST");
            pSelf.setDoOutput(true);
            pSelf.setRequestProperty("Authorization", "Bearer local123456");
            pSelf.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = pSelf.getOutputStream()) {
                os.write("{\"model\":\"deepseek-chat\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8));
            }
            check(pSelf.getResponseCode() == 400, "recursive self-proxy blocked with 400");

            // 8. Secret API key preview masking keeps prefix+suffix for standard/long tokens and hides short tokens
            check("".equals(LocalOpenAiGateway.maskSecretPreview("")), "empty key masks to empty");
            check("\u2022\u2022\u2022\u2022\u2022".equals(LocalOpenAiGateway.maskSecretPreview("local")), "5-char secret masks completely");
            check("ab\u2022\u2022\u2022\u202245".equals(LocalOpenAiGateway.maskSecretPreview("abc12345")), "8-char secret shows 2 prefix + 2 suffix");
            check("loc\u2022\u2022\u2022\u20223456".equals(LocalOpenAiGateway.maskSecretPreview("local123456")),
                    "default local123456 key shows front+back partial preview: " + LocalOpenAiGateway.maskSecretPreview("local123456"));
            check("sk-\u2022\u2022\u2022\u2022\u2022\u2022cdef".equals(LocalOpenAiGateway.maskSecretPreview("sk-local-0123456789abcdef")),
                    "long API key caps bullets and keeps front+back visible");
        } finally {
            gw.stop();
            cloudUpstream.stop(0);
            localUpstream.stop(0);
        }
    }

    private static void testHardwareProfileAndServerArgs() {
        LocalHardwareProfile.Plan flagship = LocalHardwareProfile.planFromMaxFreqKhz(
                java.util.Arrays.asList(1804800L, 1804800L, 1804800L, 1804800L,
                        2803200L, 2803200L, 2803200L, 3302400L));
        check(flagship.decodeThreads == 4 && flagship.batchThreads == 6
                        && "f0".equals(flagship.decodeCpuMask) && flagship.perfCores == 4,
                "1P+3B+4L topology pins decode to f0 (4 threads): " + flagship.summary);

        LocalHardwareProfile.Plan allBig = LocalHardwareProfile.planFromMaxFreqKhz(
                java.util.Arrays.asList(3532800L, 3532800L, 3532800L, 3532800L,
                        3532800L, 3532800L, 4320000L, 4320000L));
        check(allBig.decodeThreads == 6 && allBig.batchThreads == 6 && allBig.decodeCpuMask.isEmpty(),
                "2P+6B all-big topology avoids pinning to only 2 prime cores");

        LocalHardwareProfile.Plan mid44 = LocalHardwareProfile.planFromMaxFreqKhz(
                java.util.Arrays.asList(1800000L, 1800000L, 1800000L, 1800000L,
                        2600000L, 2600000L, 2600000L, 2600000L));
        check(mid44.decodeThreads == 4 && "f0".equals(mid44.decodeCpuMask),
                "4+4 mid-range topology pins decode to big cluster f0");

        LocalHardwareProfile.Plan homo4 = LocalHardwareProfile.planFromMaxFreqKhz(
                java.util.Arrays.asList(1500000L, 1500000L, 1500000L, 1500000L));
        check(homo4.decodeThreads == 2 && homo4.batchThreads == 2 && homo4.decodeCpuMask.isEmpty(),
                "homogeneous 4-core low-end omits cpu mask");

        LocalHardwareProfile.Plan empty = LocalHardwareProfile.planFromMaxFreqKhz(java.util.Collections.emptyList());
        check(empty.decodeThreads == 4 && empty.decodeCpuMask.isEmpty(),
                "empty sysfs topology falls back safely");

        check("f0".equals(LocalHardwareProfile.resolveEffectiveCpuMask(0, flagship)),
                "auto thread mode applies detected mask");
        check("f0".equals(LocalHardwareProfile.resolveEffectiveCpuMask(3, flagship)),
                "manual threads <= perfCores keeps mask");
        check("".equals(LocalHardwareProfile.resolveEffectiveCpuMask(6, flagship)),
                "manual threads > perfCores drops mask to prevent oversubscription");

        List<String> args = LocalHardwareProfile.buildLlamaServerArgs(
                "/lib/libllama_server.so", "/models/m.gguf", 8080, "tok",
                16384, 4, 6, true, "f0", "", "q8_0", "q8_0");
        check(args.contains("--cpu-mask") && "f0".equals(args.get(args.indexOf("--cpu-mask") + 1)),
                "server args include --cpu-mask f0");
        check(args.contains("--cache-type-k") && "q8_0".equals(args.get(args.indexOf("--cache-type-k") + 1))
                        && args.contains("--cache-type-v") && "q8_0".equals(args.get(args.indexOf("--cache-type-v") + 1)),
                "server args enable Q8_0 for both K and V caches");
        check(!args.contains("--cpu-mask-batch"), "empty batch cpu mask is omitted");

        List<String> noMaskArgs = LocalHardwareProfile.buildLlamaServerArgs(
                "/lib/libllama_server.so", "/models/m.gguf", 8080, "tok",
                4096, 2, 2, false, "", "", "q8_0", "f16");
        check(!noMaskArgs.contains("--cpu-mask") && noMaskArgs.contains("--context-shift"),
                "no-mask args omit --cpu-mask and keep --context-shift without jinja");

        check(LocalHardwareProfile.looksLikeUnsupportedFlagError("error: unknown argument: --cpu-mask")
                        && LocalHardwareProfile.looksLikeUnsupportedFlagError("invalid argument for --cache-type-v")
                        && !LocalHardwareProfile.looksLikeUnsupportedFlagError("failed to allocate memory"),
                "unsupported flag detector classifies CLI errors cleanly");

        // GPU backend discovery parser, resolver, CLI flags, and failure classifier
        String devOut = "Available devices:\n"
                + "  GPUOpenCL: QUALCOMM Adreno(TM) 830 (11109 MiB, 8000 MiB free)\n"
                + "  Vulkan0: Adreno (TM) 830 (11109 MiB, 8000 MiB free)\n";
        List<LocalHardwareProfile.GpuDevice> devs = LocalHardwareProfile.parseListDevicesOutput(devOut);
        check(devs.size() == 2
                        && "GPUOpenCL".equals(devs.get(0).name) && "opencl".equals(devs.get(0).kind)
                        && "Vulkan0".equals(devs.get(1).name) && "vulkan".equals(devs.get(1).kind),
                "parseListDevicesOutput extracts OpenCL and Vulkan devices");
        check(LocalHardwareProfile.parseListDevicesOutput("Available devices:\n  (none)\n").isEmpty(),
                "parseListDevicesOutput ignores (none)");

        LocalHardwareProfile.AccelResolution autoRes = LocalHardwareProfile.resolveAcceleration(
                "auto", 99, "", -1, devs);
        check("none".equals(autoRes.deviceArg) && autoRes.gpuLayers == 0,
                "auto mode forces --device none --n-gpu-layers 0");

        LocalHardwareProfile.AccelResolution oclRes = LocalHardwareProfile.resolveAcceleration(
                "opencl", 99, "", -1, devs);
        check("GPUOpenCL".equals(oclRes.deviceArg) && oclRes.gpuLayers == 99,
                "global opencl mode resolves GPUOpenCL and 99 layers");

        LocalHardwareProfile.AccelResolution vkOverride = LocalHardwareProfile.resolveAcceleration(
                "auto", 0, "vulkan", 24, devs);
        check("Vulkan0".equals(vkOverride.deviceArg) && vkOverride.gpuLayers == 24,
                "per-model vulkan override beats global auto");

        LocalHardwareProfile.AccelResolution cpuOverride = LocalHardwareProfile.resolveAcceleration(
                "opencl", 99, "cpu", 0, devs);
        check("none".equals(cpuOverride.deviceArg) && cpuOverride.gpuLayers == 0,
                "per-model cpu override disables GPU offload");

        LocalHardwareProfile.AccelResolution zeroLayers = LocalHardwareProfile.resolveAcceleration(
                "opencl", 0, "", -1, devs);
        check("none".equals(zeroLayers.deviceArg) && zeroLayers.gpuLayers == 0,
                "0 gpu layers disables GPU offload");

        List<String> gpuArgs = LocalHardwareProfile.buildLlamaServerArgs(
                "/lib/libllama_server.so", "/models/m.gguf", 8080, "tok",
                16384, 6, 6, true, "", "", "q8_0", "q8_0", "GPUOpenCL", 99);
        check(gpuArgs.contains("--device") && "GPUOpenCL".equals(gpuArgs.get(gpuArgs.indexOf("--device") + 1))
                        && gpuArgs.contains("--n-gpu-layers") && "99".equals(gpuArgs.get(gpuArgs.indexOf("--n-gpu-layers") + 1)),
                "server args emit --device GPUOpenCL --n-gpu-layers 99");

        check(LocalHardwareProfile.looksLikeGpuBackendFailure("ggml_vulkan: device lost on Adreno")
                        && LocalHardwareProfile.looksLikeGpuBackendFailure("clBuildProgram failed: -11")
                        && !LocalHardwareProfile.looksLikeGpuBackendFailure("HTTP 401 unauthorized"),
                "GPU backend failure detector classifies driver/shader crashes");

        check("/app/lib/arm64:/system/lib64:/vendor/lib64:/system/vendor/lib64"
                        .equals(LocalHardwareProfile.buildNativeLibraryPath("/app/lib/arm64")),
                "buildNativeLibraryPath appends system and vendor paths after app lib dir");
        check("/system/lib64:/vendor/lib64:/system/vendor/lib64"
                        .equals(LocalHardwareProfile.buildNativeLibraryPath("")),
                "buildNativeLibraryPath falls back to system and vendor paths when app dir empty");

        // Degenerate GPU output detector (Adreno OpenCL/Vulkan corruption guard)
        check(LocalHardwareProfile.looksLikeDegenerateGpuOutput("@".repeat(32), ""),
                "detects repeated @ flood in text");
        check(LocalHardwareProfile.looksLikeDegenerateGpuOutput("", "8".repeat(32)),
                "detects repeated 8 flood in reasoning");
        check(LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "En purpose of the good times OGNDOGNDOGNDOGNDOGNDOGNDOGND to be", ""),
                "detects repeating short gibberish motif");
        check(LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "Bad output " + "\uFFFD".repeat(6) + " end of stream test", ""),
                "detects Unicode replacement flood");
        check(!LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "Halo, saya dapat membantu memeriksa aplikasi, file, dan menjalankan perintah shell di perangkat Anda.", ""),
                "normal Indonesian text is not flagged degenerate");
        check(!LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "| Col A | Col B |\n|-------|-------|\n| 1 | 2 |", ""),
                "markdown table dividers are not flagged degenerate");
        check(!LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "--------------------------------", ""),
                "horizontal rule divider is not flagged degenerate");
        check(!LocalHardwareProfile.looksLikeDegenerateGpuOutput(
                        "Fault at 0x0000000000000000 in libfoo.so during call", ""),
                "64-bit hex address is not flagged degenerate");
        check(!LocalHardwareProfile.looksLikeDegenerateGpuOutput("OK", ""),
                "short reply is not flagged degenerate");
    }

    private static final class MemModelStore implements ModelStore {
        private String providers = "[]";
        private String models = "[]";
        private String active = "";
        @Override public String providersJson() { return providers; }
        @Override public void saveProviders(String json) { providers = json; }
        @Override public String modelsJson() { return models; }
        @Override public void saveModels(String json) { models = json; }
        @Override public String activeModelId() { return active; }
        @Override public void setActiveModelId(String id) { active = id; }
        @Override public String legacyBaseUrl() { return ""; }
        @Override public String legacyApiKey() { return ""; }
        @Override public String legacyModel() { return ""; }
        @Override public void clearLegacyEndpoint() { }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
