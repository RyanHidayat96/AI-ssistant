package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.data.ModelStore;
import com.aissistant.app.local.LocalModelCatalog;
import com.aissistant.app.local.LocalModelFiles;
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
        System.out.println("LocalModelTest: PASS");
    }

    private static void testCatalogParsingAndHardwareSizing() throws Exception {
        String json = Files.readString(Path.of("app-src", "assets", "local_models_catalog.json"),
                StandardCharsets.UTF_8);
        List<LocalModelCatalog.Entry> entries = LocalModelCatalog.parse(json);
        check(entries.size() >= 4, "catalog contains curated uncensored GGUF entries");
        boolean sawGemma = false;
        for (LocalModelCatalog.Entry e : entries) {
            check(!e.id.isEmpty() && e.filename.endsWith(".gguf") && e.url.startsWith("https://"),
                    "catalog entry valid: " + e.id);
            check(e.uncensored, "catalog entry marks uncensored: " + e.id);
            if ("gemma-2-2b-abliterated".equals(e.id)) sawGemma = true;
        }
        check(sawGemma, "recommended Gemma 2 2B abliterated present");

        long fourGb = 4L * 1024L * 1024L * 1024L;
        long eightGb = 8L * 1024L * 1024L * 1024L;
        check(LocalModelCatalog.assessRam(fourGb, 4) == LocalModelCatalog.RamVerdict.OK, "4GB device fits 4GB model");
        check(LocalModelCatalog.assessRam(fourGb, 8) == LocalModelCatalog.RamVerdict.INSUFFICIENT, "4GB device warns insufficient for 8GB model");
        check(LocalModelCatalog.assessRam(eightGb, 8) == LocalModelCatalog.RamVerdict.OK, "8GB device fits 8GB model");
        check(LocalModelCatalog.recommendedThreads(8) == 4, "8-core SoC uses 4 performance threads");
        check(LocalModelCatalog.recommendedCtxSize(eightGb) == 8192, "8GB RAM defaults to 8192 context");
        check(LocalModelCatalog.recommendedCtxSize(fourGb) == 2048, "4GB RAM defaults to 2048 context");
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

        check(repo.removeLocalModel("local-gemma2"), "local model removes cleanly");
        check("m-cloud".equals(mem.activeModelId()), "active selection falls back to remaining cloud model");
    }

    private static void testCompactLocalPromptPreservesAdr002() {
        String longNoise = "X".repeat(2500);
        String full = AgentPrompt.build("/tmp/wd", longNoise, longNoise, "TASK POLICY",
                longNoise, longNoise, longNoise, longNoise);
        String local = AgentPrompt.buildLocal("/tmp/wd", longNoise, longNoise, "TASK POLICY",
                longNoise, longNoise, longNoise, longNoise);
        String head = AgentDocuments.joinRequired("agent/SOUL.md", "agent/CORE.md");
        check(local.startsWith(head), "local prompt keeps SOUL.md + CORE.md verbatim (ADR-002)");
        check(local.length() < full.length(), "local prompt stays more compact than cloud prompt");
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
        check(mgr.contains("beginRequest()") && mgr.contains("endRequest(")
                        && main.contains("LocalLlmManager.get().beginRequest()")
                        && main.contains("LocalLlmManager.get().endRequest(")
                        && main.contains("!isLocal && LocalLlmManager.get().currentEndpoint() != null")
                        && main.contains("TEAMWORK REQUIRED:"),
                "active local requests guard llama-server, cloud turns unload idle local server, and teamwork reminder is enforced");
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
