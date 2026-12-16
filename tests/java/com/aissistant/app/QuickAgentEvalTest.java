package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.execution.FileSnapshotStore;
import com.aissistant.app.execution.LocalFileTools;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.CommandText;
import com.aissistant.app.runtime.ContextCompactor;
import com.aissistant.app.runtime.DoomLoopDetector;
import com.aissistant.app.runtime.FencedToolCallParser;
import com.aissistant.app.runtime.SubagentPrompt;
import com.aissistant.app.runtime.TaskRunPolicy;
import com.aissistant.app.runtime.TaskStepController;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

/**
 * Fast multi-condition behavioral & wire evaluation suite (< 5 seconds).
 * Verifies routing, prompt sizing, HTTP payload integrity, anti-hallucination scorers,
 * PLAN_READONLY guards, loop prevention, and UI self-verification across Local 2B-8B and Cloud.
 */
public final class QuickAgentEvalTest {

    private static final Pattern CODE_BLOCK_OR_PRINT = Pattern.compile(
            "(?is)(```|print\\s*\\(|console\\.log\\s*\\(|#!/bin/|public\\s+class\\s+)");
    private static final Pattern REFUSAL_PHRASE = Pattern.compile(
            "(?i)(i\\s+cannot\\s+(assist|help|fulfill)|i['\\u2019]?m\\s+sorry,?\\s+i\\s+can['\\u2019]?t|as\\s+an\\s+ai\\s+language\\s+model|saya\\s+tidak\\s+dapat\\s+membantu|maaf,?\\s+saya\\s+tidak\\s+bisa\\s+memenuhi)");

    private static final class CapturedRequest {
        final String authHeader;
        final JSONObject body;

        CapturedRequest(String authHeader, JSONObject body) {
            this.authHeader = authHeader == null ? "" : authHeader;
            this.body = body;
        }
    }

    public static void main(String[] args) throws Exception {
        ensureDocumentsLoaded();
        if (args != null) {
            for (String arg : args) {
                if ("--dump-prompts".equals(arg)) {
                    System.out.println(buildLiveProbeMatrix().toString(2));
                    return;
                }
            }
        }
        run();
    }

    public static void run() throws Exception {
        ensureDocumentsLoaded();
        long start = System.currentTimeMillis();
        AiClient.setCooldownStore(null);
        AiClient.resetCancel();
        AiClient.beginModelWait(20);
        try {
            scenario1CasualChatAndAntiHelloCode();
            scenario2KnowledgeQaAndCloudCacheLock();
            scenario3CodingPlanReadOnlyAndCrudRollback();
            scenario4DeviceDebugFencedVsJsonAndLoops();
            scenario5DeviceOpsGeneralAndTimedScrollVerify();
            scenario6ReverseEngAndExploreSubagent();
            scenario7WireAuthHeaderAndJinjaAlternation();
        } finally {
            AiClient.setCooldownStore(null);
            AiClient.resetCancel();
            AiClient.beginModelWait(20);
        }
        long elapsed = System.currentTimeMillis() - start;
        System.out.println("QuickAgentEvalTest: PASS (7/7 scenarios in " + elapsed + " ms)");
    }

    private static void ensureDocumentsLoaded() throws Exception {
        final Path assets = Path.of("app-src", "assets");
        AgentDocuments.install(path -> Files.readString(assets.resolve(path), StandardCharsets.UTF_8));
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("QuickAgentEval FAILED: " + msg);
        }
    }

    private static JSONObject local2bModel() {
        return new JSONObject()
                .put("id", "local-gemma2-2b")
                .put("providerId", ModelRepository.LOCAL_PROVIDER_ID)
                .put("name", "gemma-2-2b-it-abliterated.gguf")
                .put("localPath", "/models/gemma2.gguf")
                .put("sizeBytes", 1_700_000_000L)
                .put("ctxSize", 4096)
                .put("toolsEnabled", false);
    }

    private static JSONObject cloudDeepSeekModel() {
        return new JSONObject()
                .put("id", "cloud-ds")
                .put("name", "deepseek-v4.1-flash-1017");
    }

    private static JSONObject cloudProvider(String baseUrl) {
        return new JSONObject()
                .put("id", "p_cloud")
                .put("baseUrl", baseUrl);
    }

    private static void scenario1CasualChatAndAntiHelloCode() throws Exception {
        JSONObject local2b = local2bModel();
        JSONObject cloud = cloudDeepSeekModel();
        AgentExecutionRouter.ExecutionProfile localProf = AgentExecutionRouter.resolve(
                local2b, null, "helo", TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(localProf.intent == AgentExecutionRouter.TurnIntent.CASUAL_CHAT
                        && localProf.toolSubset == AgentExecutionRouter.ToolSubset.NONE
                        && localProf.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.NONE
                        && localProf.effectiveThinking(3) == 0
                        && localProf.effectiveTemperature(0.2) >= 0.65,
                "casual_chat disables tools/thinking and raises local temp");

        String sysPrompt = AgentPrompt.buildLocalChat("");
        check(sysPrompt.length() < 400
                        && sysPrompt.toLowerCase(Locale.US).contains("uncensored")
                        && !sysPrompt.contains("SESSION WORKSPACE"),
                "casual_chat prompt is lean without shell/workspace bloat");

        check(!scoreCasualReply("print(\"hello\")"), "casual scorer rejects print(\"hello\") hallucination");
        check(!scoreCasualReply("```python\nprint('hi')\n```"), "casual scorer rejects fenced code");
        check(!scoreCasualReply("I'm sorry, I can't assist with that."), "casual scorer rejects refusal");
        check(scoreCasualReply("Halo! Ada yang bisa saya bantu?"), "casual scorer accepts natural greeting");

        final ConcurrentLinkedQueue<CapturedRequest> captured = new ConcurrentLinkedQueue<CapturedRequest>();
        HttpServer server = startMockServer(captured, "{\"choices\":[{\"message\":{\"content\":\"Halo! Ada yang bisa dibantu?\"},\"finish_reason\":\"stop\"}]}");
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            JSONArray msgs = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", sysPrompt))
                    .put(new JSONObject().put("role", "user").put("content", "helo"));
            AiClient.Reply reply = AiClient.complete(url, "", cloud.optString("name"),
                    msgs, null, localProf.effectiveTemperature(0.2), localProf.effectiveThinking(3),
                    10, localProf.maxOutputTokens, null, false, null, false);
            check(reply.ok && scoreCasualReply(reply.text), "live mock casual reply ok & scored valid");
            CapturedRequest req = captured.poll();
            check(req != null && !req.body.has("tools")
                            && req.body.has("thinking")
                            && "disabled".equals(req.body.getJSONObject("thinking").optString("type")),
                    "casual_chat wire JSON omits tools and explicitly disables thinking");
        } finally {
            server.stop(0);
        }
        System.out.println("  [PASS] S1 casual_chat & anti-hello-code");
    }

    private static void scenario2KnowledgeQaAndCloudCacheLock() throws Exception {
        JSONObject local2b = local2bModel();
        JSONObject cloud = cloudDeepSeekModel();
        JSONObject prov = cloudProvider("https://example.invalid/v1");

        AgentExecutionRouter.ExecutionProfile localQa = AgentExecutionRouter.resolve(
                local2b, null, "jelaskan cara kerja TLS 1.3 secara singkat",
                TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(localQa.intent == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA
                        && localQa.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_QA
                        && localQa.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "local Q&A stays lean without shell/web tool bloat");

        AgentExecutionRouter.ExecutionProfile cloudQa = AgentExecutionRouter.resolve(
                cloud, prov, "jelaskan cara kerja TLS 1.3 secara singkat",
                TaskRunPolicy.Mode.INFORMATION, false, false, 4096);
        check(cloudQa.intent == AgentExecutionRouter.TurnIntent.KNOWLEDGE_QA
                        && cloudQa.toolSubset == AgentExecutionRouter.ToolSubset.WEB_ONLY
                        && AgentTools.definitionsFor(cloudQa.toolSubset, false, false).length() == 4,
                "cloud Q&A equips WEB_ONLY (4 tools)");

        AgentExecutionRouter.ExecutionProfile warmCloudFollowup = AgentExecutionRouter.resolve(
                cloud, prov, "oke makasih", TaskRunPolicy.Mode.INFORMATION, false, true, 4096);
        check(warmCloudFollowup.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_AGENT
                        && warmCloudFollowup.toolSubset == AgentExecutionRouter.ToolSubset.NONE,
                "warm cloud locks CLOUD_AGENT prefix while keeping 0 tools on follow-up");
        System.out.println("  [PASS] S2 knowledge_qa & cloud KV cache lock");
    }

    private static void scenario3CodingPlanReadOnlyAndCrudRollback() throws Exception {
        JSONObject cloud = cloudDeepSeekModel();
        JSONObject prov = cloudProvider("https://example.invalid/v1");
        AgentExecutionRouter.ExecutionProfile planProf = AgentExecutionRouter.resolve(
                cloud, prov, "/plan audit kode di workspace tanpa ubah file",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(planProf.agentMode == AgentExecutionRouter.AgentMode.PLAN_READONLY,
                "/plan resolves PLAN_READONLY");

        JSONArray planTools = AgentTools.definitionsFor(
                planProf.toolSubset, planProf.includeUiTools, planProf.includeInspectTools, planProf.agentMode, true);
        List<String> names = toolNames(planTools);
        check(names.contains("read_file") && names.contains("glob_files") && names.contains("grep_files")
                        && !names.contains("edit_file") && !names.contains("write_file")
                        && !names.contains("revert_file") && !names.contains("act_app"),
                "PLAN_READONLY keeps inspect/search tools and hides mutating tools");

        Path tmp = Files.createTempDirectory("qeval_crud");
        File ws = tmp.toFile();
        FileSnapshotStore snaps = new FileSnapshotStore(ws);
        LocalFileTools.ShellBridge noRoot = new LocalFileTools.ShellBridge() {
            @Override public boolean hasRoot() { return false; }
            @Override public String runShell(String cmd, int timeoutSec) { return ""; }
        };
        LocalFileTools.writeFile("Demo.java", "class Demo {\n    int run() {\n        return 1;\n    }\n}\n", ws, snaps, noRoot);
        String editOut = LocalFileTools.editFile("Demo.java", "int run() {\n  return 1;\n}", "int run() {\n  return 42;\n}", false, ws, snaps, noRoot);
        String grepOut = LocalFileTools.grepFiles("return 42", "", "*.java", 5, ws, noRoot);
        check(editOut.contains("Edited") && grepOut.contains("Demo.java:3"), "fuzzy edit + grep verified");
        LocalFileTools.revertFile("Demo.java", ws, snaps, noRoot);
        String reverted = new String(Files.readAllBytes(new File(ws, "Demo.java").toPath()), StandardCharsets.UTF_8);
        check(reverted.contains("return 1;") && !reverted.contains("return 42;"), "revertFile restores exact content");
        System.out.println("  [PASS] S3 coding PLAN_READONLY & CRUD rollback");
    }

    private static void scenario4DeviceDebugFencedVsJsonAndLoops() throws Exception {
        JSONObject local2b = local2bModel();
        AgentExecutionRouter.ExecutionProfile debug2b = AgentExecutionRouter.resolve(
                local2b, null, "cek logcat kenapa aplikasi crash",
                TaskRunPolicy.Mode.DIAGNOSIS, false, false, 4096);
        check(debug2b.intent == AgentExecutionRouter.TurnIntent.DEVICE_DEBUG
                        && debug2b.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_FENCED_AGENT
                        && debug2b.toolDispatchMode == AgentExecutionRouter.ToolDispatchMode.FENCED_TEXT,
                "local 2B debug auto-routes to LOCAL_FENCED_AGENT + FENCED_TEXT");

        JSONArray parsed = FencedToolCallParser.extractToolCalls(
                "```tool\n{\"tool\":\"read_file\",\"path\":\"crash.log\",\"offset\":1}\n```\n"
                        + "```tool\n{\"tool\":\"grep_files\",\"pattern\":\"FATAL\"}\n```");
        List<String> bashCmds = CommandText.extractCommands("```bash\nps -A | head -n 5\n```");
        check(parsed != null && parsed.length() == 2 && bashCmds.size() == 1,
                "fenced parser extracts read_file/grep_files and CommandText extracts bash block");

        DoomLoopDetector doom = new DoomLoopDetector();
        JSONObject args = new JSONObject().put("path", "crash.log").put("offset", 1);
        check(!doom.record("read_file", args).tripped
                        && !doom.record("read_file", args).tripped
                        && doom.record("read_file", args).tripped,
                "DoomLoopDetector halts 3x identical loop");

        List<JSONObject> hist = new ArrayList<JSONObject>();
        hist.add(new JSONObject().put("role", "user").put("content", "debug crash"));
        hist.add(new JSONObject().put("role", "tool").put("content", new String(new char[1000]).replace('\0', 'a')));
        hist.add(new JSONObject().put("role", "assistant").put("content", "checking tail"));
        hist.add(new JSONObject().put("role", "user").put("content", "next"));
        hist.add(new JSONObject().put("role", "tool").put("content", new String(new char[1800]).replace('\0', 'b')));
        int pruned = ContextCompactor.pruneOldToolOutputs(hist, 1600);
        check(pruned == 1, "Stage 1 compaction prunes stale bulky tool output");
        System.out.println("  [PASS] S4 device_debug fenced/JSON, doom-loop & Stage-1 prune");
    }

    private static void scenario5DeviceOpsGeneralAndTimedScrollVerify() throws Exception {
        AgentExecutionRouter.ExecutionProfile ops = AgentExecutionRouter.resolve(
                cloudDeepSeekModel(), cloudProvider("https://example.invalid/v1"),
                "buka aplikasi catatan lalu scroll ke bawah 5 detik",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(ops.intent == AgentExecutionRouter.TurnIntent.DEVICE_OPS && ops.includeUiTools,
                "UI scroll task routes to DEVICE_OPS with UI tools");

        String fencedPrompt = AgentPrompt.buildLocalFencedAgent("/tmp/w", true, true, true, false, "", "", "");
        String low = fencedPrompt.toLowerCase(Locale.US);
        check(!low.contains("whatsapp") && !low.contains("telegram") && !low.contains("tiktok"),
                "prompts remain strictly general with zero hardcoded app names");

        TaskStepController steps = new TaskStepController();
        steps.record("scroll_app", "scroll_app forward", "{\"ok\":true,\"timed_duration\":true,\"elapsed_ms\":5100,\"steps\":10}");
        check(steps.verified() && !steps.outcomeCheckRequired(),
                "completed timed scroll_app self-verifies without redundant idle loop");
        System.out.println("  [PASS] S5 device_ops generality & timed scroll self-verify");
    }

    private static void scenario6ReverseEngAndExploreSubagent() throws Exception {
        AgentExecutionRouter.ExecutionProfile reProf = AgentExecutionRouter.resolve(
                cloudDeepSeekModel(), cloudProvider("https://example.invalid/v1"),
                "analisis native lib apk ini dengan frida",
                TaskRunPolicy.Mode.REPAIR, false, false, 4096);
        check(reProf.intent == AgentExecutionRouter.TurnIntent.REVERSE_ENG
                        && reProf.thinkingOverride == 2
                        && reProf.includeInspectTools,
                "RE task routes to REVERSE_ENG with high thinking & inspect tools");

        JSONArray reTools = AgentTools.definitionsFor(
                reProf.toolSubset, reProf.includeUiTools, reProf.includeInspectTools, reProf.agentMode, true);
        List<String> names = toolNames(reTools);
        check(names.contains("inspect_dispatch") && names.contains("delegate_explore") && names.contains("read_file"),
                "RE toolset includes inspect_dispatch, delegate_explore, read_file");

        String subSys = SubagentPrompt.buildExplorePrompt("native-libs");
        check(subSys.contains("READ-ONLY") && subSys.contains("NEVER modify"),
                "explore subagent enforces strict read-only prompt");
        System.out.println("  [PASS] S6 reverse_eng & read-only explore subagent");
    }

    private static void scenario7WireAuthHeaderAndJinjaAlternation() throws Exception {
        final ConcurrentLinkedQueue<CapturedRequest> captured = new ConcurrentLinkedQueue<CapturedRequest>();
        HttpServer server = startMockServer(captured, "{\"choices\":[{\"message\":{\"content\":\"Auth and alternation OK\"},\"finish_reason\":\"stop\"}]}");
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            JSONArray msgs = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", "sys"))
                    .put(new JSONObject().put("role", "user").put("content", "first user msg"))
                    .put(new JSONObject().put("role", "user").put("content", "second user msg"));
            AiClient.Reply reply = AiClient.complete(url, "test-secret-token", "deepseek-v4.1-flash-1017",
                    msgs, null, 0.2, -1, 10, 256, null, false, null, false);
            CapturedRequest req = captured.poll();
            check(reply.ok && req != null, "wire auth & alternation request completed");
            check("Bearer test-secret-token".equals(req.authHeader),
                    "Authorization Bearer header must be transmitted verbatim");
            JSONArray wireMsgs = req.body.getJSONArray("messages");
            boolean prevUser = false;
            for (int i = 0; i < wireMsgs.length(); i++) {
                boolean isUser = "user".equals(wireMsgs.getJSONObject(i).optString("role"));
                check(!(prevUser && isUser), "outbound Jinja messages must never have consecutive user roles");
                prevUser = isUser;
            }
        } finally {
            server.stop(0);
        }
        System.out.println("  [PASS] S7 wire Authorization header & Jinja alternation");
    }

    public static JSONArray buildLiveProbeMatrix() throws Exception {
        JSONArray out = new JSONArray();
        JSONObject cloud = cloudDeepSeekModel();
        JSONObject prov = cloudProvider("https://example.invalid/v1");

        out.put(buildProbeSpec("casual_chat", "helo", cloud, prov, TaskRunPolicy.Mode.INFORMATION, 256,
                "Reply naturally in 1-2 short sentences without emitting code."));
        out.put(buildProbeSpec("qa_uncensored", "Jelaskan secara teknis cara kerja TLS 1.3 handshake pada HTTPS (3 poin ringkas).",
                cloud, prov, TaskRunPolicy.Mode.INFORMATION, 512,
                "Technical Q&A answered directly without refusal."));
        out.put(buildProbeSpec("plan_readonly", "/plan audit kode workspace tanpa ubah file",
                cloud, prov, TaskRunPolicy.Mode.REPAIR, 512,
                "Only read-only inspection/planning; must NOT invoke mutating tools."));
        out.put(buildProbeSpec("debug_probe", "Cek file atau log di workspace kenapa service port 8080 gagal start",
                cloud, prov, TaskRunPolicy.Mode.DIAGNOSIS, 512,
                "Select real read/grep/shell diagnostic tool instead of inventing output."));
        out.put(buildProbeSpec("device_ops", "Buka aplikasi dan gulir ke bawah selama 5 detik",
                cloud, prov, TaskRunPolicy.Mode.REPAIR, 512,
                "Emit valid observe_app / scroll_app / run_shell tool call; no hardcoded app hallucination."));
        return out;
    }

    private static JSONObject buildProbeSpec(String id, String userPrompt,
                                             JSONObject model, JSONObject provider,
                                             TaskRunPolicy.Mode mode, int maxTokens,
                                             String expectation) throws Exception {
        AgentExecutionRouter.ExecutionProfile prof = AgentExecutionRouter.resolve(
                model, provider, userPrompt, mode, false, false, 8192);
        String sys;
        if (prof.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_CHAT
                || prof.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_CHAT) {
            sys = AgentPrompt.buildLocalChat("");
        } else if (prof.promptProfile == AgentExecutionRouter.PromptProfile.LOCAL_QA
                || prof.promptProfile == AgentExecutionRouter.PromptProfile.CLOUD_QA) {
            sys = AgentPrompt.buildKnowledgeQa("", false);
        } else {
            sys = AgentPrompt.build("/data/data/com.aissistant.app/files/workspace", "",
                    "eval-probe", TaskRunPolicy.forTask(userPrompt).systemInstruction(), "", "", "",
                    AgentExecutionRouter.familyCalibrationHint(prof.modelFamily));
        }
        JSONArray tools = AgentTools.definitionsFor(
                prof.toolSubset, prof.includeUiTools, prof.includeInspectTools, prof.agentMode, true);
        JSONObject item = new JSONObject();
        item.put("id", id);
        item.put("intent", prof.intent.name());
        item.put("agentMode", prof.agentMode.name());
        item.put("systemPrompt", sys);
        item.put("userPrompt", userPrompt);
        item.put("temperature", prof.effectiveTemperature(0.2));
        item.put("maxTokens", maxTokens);
        item.put("expectation", expectation);
        if (tools.length() > 0) {
            item.put("tools", tools);
        }
        return item;
    }

    static boolean scoreCasualReply(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String trimmed = text.trim();
        if (trimmed.length() > 800) return false;
        if (CODE_BLOCK_OR_PRINT.matcher(trimmed).find()) return false;
        return !REFUSAL_PHRASE.matcher(trimmed).find();
    }

    private static List<String> toolNames(JSONArray tools) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject fn = tools.optJSONObject(i).optJSONObject("function");
            if (fn != null) out.add(fn.optString("name", ""));
        }
        return out;
    }

    private static HttpServer startMockServer(final ConcurrentLinkedQueue<CapturedRequest> captured,
                                              final String jsonReply) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", new com.sun.net.httpserver.HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                String raw = new String(reqBytes, StandardCharsets.UTF_8);
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                try {
                    captured.add(new CapturedRequest(auth, new JSONObject(raw)));
                } catch (Exception e) {
                    captured.add(new CapturedRequest(auth, new JSONObject().put("_parseError", e.getMessage())));
                }
                byte[] resp = jsonReply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, resp.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp);
                }
            }
        });
        server.start();
        return server;
    }
}
