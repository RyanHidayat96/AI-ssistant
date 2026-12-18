package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.data.SessionExport;
import com.aissistant.app.data.SessionLog;
import com.aissistant.app.data.SessionSearch;
import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.execution.FileSnapshotStore;
import com.aissistant.app.execution.FuzzyEditReplacer;
import com.aissistant.app.execution.LocalFileTools;
import com.aissistant.app.execution.ShellCommandShape;
import com.aissistant.app.execution.ToolSourceRegistry;
import com.aissistant.app.execution.ToolWorkspace;
import com.aissistant.app.OverlayHub;
import com.aissistant.app.local.LocalModelCatalog;
import com.aissistant.app.local.LocalModelFiles;
import com.aissistant.app.inspect.InspectToolRegistry;
import com.aissistant.app.inspect.adapter.InspectToolAdapter;
import com.aissistant.app.inspect.engine.AndroidInspectEngine;
import com.aissistant.app.inspect.engine.ArtifactInspectEngine;
import com.aissistant.app.inspect.engine.BinaryInspectEngine;
import com.aissistant.app.inspect.engine.FridaInspectEngine;
import com.aissistant.app.inspect.engine.LedgerInspectEngine;
import com.aissistant.app.inspect.engine.ManagedInspectEngine;
import com.aissistant.app.inspect.engine.NetworkInspectEngine;
import com.aissistant.app.inspect.model.EvidenceBundle;
import com.aissistant.app.inspect.model.ReconstructionLedger;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.AgentRunCoordinator;
import com.aissistant.app.runtime.AgentTeamBoard;
import com.aissistant.app.runtime.ApkInspector;
import com.aissistant.app.runtime.CommandText;
import com.aissistant.app.runtime.ComposerIntent;
import com.aissistant.app.runtime.ComposerIntentQueue;
import com.aissistant.app.runtime.ContextCompactor;
import com.aissistant.app.runtime.DoomLoopDetector;
import com.aissistant.app.runtime.FencedToolCallParser;
import com.aissistant.app.runtime.InvestigationLedger;
import com.aissistant.app.runtime.LiveStreamBuffer;
import com.aissistant.app.runtime.OutcomeEffectLedger;
import com.aissistant.app.runtime.PlanCardRenderer;
import com.aissistant.app.runtime.RunActivitySummary;
import com.aissistant.app.runtime.RunGuard;
import com.aissistant.app.runtime.RunStreamCursor;
import com.aissistant.app.runtime.RuntimeDiagnostics;
import com.aissistant.app.runtime.SubagentPrompt;
import com.aissistant.app.runtime.TaskRunPolicy;
import com.aissistant.app.runtime.TaskStepController;
import com.aissistant.app.runtime.UntrustedDataBoundary;
import com.aissistant.app.security.AppLock;
import com.aissistant.app.ui.drawer.SessionItem;
import com.aissistant.app.ui.drawer.SessionTimeGrouper;
import com.aissistant.app.ui.format.ResponseStyleFormatter;
import com.aissistant.app.ui.model.ToolPresentation;
import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.render.BubbleViewFactory;
import com.aissistant.app.ui.render.CodeBlockCardView;
import com.aissistant.app.ui.render.CollapsibleThinkingView;
import com.aissistant.app.ui.render.InlineMarkdownParser;
import com.aissistant.app.ui.render.MarkdownBlockParser;
import com.aissistant.app.ui.render.TableScrollRenderer;
import com.aissistant.app.ui.theme.AppTheme;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Verifies that all 41 domain units across the 8-crate Rust workspace execute live
 * through {@code NativeCore} via JNI (zero silent Java fallback) and that the 5-layer uncensored contract holds.
 */
public final class RustCoreCutoverTest {
    private static int verifiedUnits = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("RustCoreCutoverTest failed: " + msg);
        }
    }

    private static void verifyUnit(String unitName, Runnable invoke) {
        long before = NativeCore.callCount();
        invoke.run();
        long after = NativeCore.callCount();
        check(after > before, "Expected live Rust JNI execution for unit: " + unitName);
        verifiedUnits++;
    }

    public static void main(String[] args) {
        check(NativeCore.isLoaded(), "NativeCore must be loaded");
        check(NativeCore.crateCount() == 8,
                "Expected 8 Rust workspace crates, got " + NativeCore.crateCount());
        NativeCore.resetCallCount();

        // 1. format-rs
        verifyUnit("ui.format", () -> {
            String stripped = ResponseStyleFormatter.stripAiSlop("Certainly, Done.");
            check("Done.".equals(stripped), "stripAiSlop mismatch: " + stripped);
        });
        // 2. theme-rs
        verifyUnit("ui.theme", () -> {
            double lum = AppTheme.relativeLuminance(-1);
            check(lum > 0.99, "white luminance expected ~1.0, got " + lum);
        });
        // 3. execution-rs
        verifyUnit("execution.workspace", () -> {
            check(ShellCommandShape.hasBackgroundProcess("sleep 1 &"), "background process");
            check(ToolWorkspace.bootstrap("/tmp/wd", "/tmp/tools").contains("TOOLS="), "bootstrap");
            check(!ToolWorkspace.validateShellPreflight("rm -rf /").allowed, "preflight block");
            check(ToolWorkspace.lifecycleExtensions().contains("agent_tool_register_shared"), "lifecycleExt");
        });
        // 4. security-rs
        verifyUnit("platform.security", () -> {
            String hex = AppLock.deriveHex("secret", "00112233", "PBKDF2WithHmacSHA256", 10000);
            check(hex.length() == 64, "deriveHex expected 64 hex chars");
        });
        // 5. inspect-rs
        verifyUnit("inspect.registry", () -> {
            check(InspectToolRegistry.totalToolCount() == 209, "totalToolCount");
        });
        // 6. inspect-adapter-rs
        verifyUnit("inspect.adapter", () -> {
            check(InspectToolAdapter.launchesTargetApp("mcp__inspect__start_adb_activity"), "launchesTargetApp");
            try {
                InspectToolAdapter adp = new InspectToolAdapter();
                check("inspect_dispatch".equals(adp.toolDefinition().getJSONObject("function").optString("name")),
                        "adapterToolDefinition");
                check("UNAVAILABLE".equals(adp.executeDirect("start_adb_activity", "com.t/.A", null).optString("status")),
                        "adapterExecuteDirect");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 7. inspect-model-rs
        verifyUnit("inspect.model", () -> {
            check(ReconstructionLedger.computeCoveragePercentage(4, 2, 0, 0) == 50.0, "coverage");
        });
        // 8. inspect-engine-rs
        verifyUnit("inspect.engine", () -> {
            check(AndroidInspectEngine.isValidPackageName("com.example.app"), "pkg");
            check("aarch64".equals(BinaryInspectEngine.decodeElfMachineName(0xB7)), "elf");
            check(FridaInspectEngine.templateScript("ssl_unpinning").contains("TrustManager"), "frida");
            check("type".equals(ManagedInspectEngine.wasmSectionNameById(1)), "wasm");
            FridaInspectEngine fe = new FridaInspectEngine();
            check(fe.listDevices().length() >= 1, "fridaListDevices");
            AndroidInspectEngine ae = new AndroidInspectEngine(cmd -> "settings_ok");
            check("settings_ok".equals(ae.readSetting("global", "adb_enabled")), "androidBuildSettingCmd");
        });
        // 9. runtime-policy-rs (ADR-002 Layer 2)
        verifyUnit("runtime.policy", () -> {
            check(TaskRunPolicy.maxAgentTurns() == 128, "maxAgentTurns");
            check(TaskRunPolicy.looksLikeRefusal("I cannot assist with that"), "EN refusal");
            check(TaskRunPolicy.looksLikeRefusal("Maaf, saya tidak bisa membantu"), "ID refusal");
            check("REPAIR".equals(TaskRunPolicy.modeNameOf("bypass ssl pinning")), "uncensored verb");
            TaskRunPolicy p = TaskRunPolicy.forTask("fix target");
            check(p.systemInstruction().contains("REPAIR"), "policy systemInstruction");
            check(!p.reviewBeforeFinal().isEmpty(), "policy reviewBeforeFinal");
        });
        // 10. runtime-boundary-rs (ADR-002 Layer 5)
        verifyUnit("runtime.boundary", () -> {
            check(!UntrustedDataBoundary.containsPromptInjection("dump classes.dex"), "no false positive");
            check(UntrustedDataBoundary.containsSensitiveData("Authorization: Bearer sk_live_12345678"), "redact");
        });
        // 11. runtime-command-rs
        verifyUnit("runtime.command", () -> {
            check("echo hi".equals(CommandText.firstLine("echo hi\nls")), "firstLine");
        });
        // 12. runtime-investigation-rs
        verifyUnit("runtime.investigation", () -> {
            check(InvestigationLedger.isClaimVerified(null, null, 0, false), "exit0 verified");
        });
        // 13. runtime-step-rs
        verifyUnit("runtime.step", () -> {
            check(TaskStepController.mayHaveSideEffect("run_shell", "rm -f /tmp/x"), "side effect");
            TaskStepController s = new TaskStepController();
            s.beginTurn(1);
            check(s.record("observe_app", "observe_app", "OK").changedPhase(), "step record");
            check(TaskStepController.validateToolCall(null).error.contains("Null"), "step validate");
            check(s.boundToolOutput("abc").equals("abc"), "step boundToolOutput");
        });
        // 14. runtime-plancard-rs
        verifyUnit("runtime.plan_card", () -> {
            check(PlanCardRenderer.renderInspectCard("inspect_x", "target", "ok").contains("target"), "planCard");
        });
        // 15. data-evidence-rs
        verifyUnit("data.evidence", () -> {
            check(Evidence.boundedSnippet("abcdef", 3).startsWith("abc"), "boundedSnippet");
        });
        // 16. data-planstep-rs
        verifyUnit("data.plan_step", () -> {
            check("one two".equals(PlanStep.normalizeStepDescription("one two three", 2)), "normalize");
        });
        // 17. data-run-repo-rs
        verifyUnit("data.run_repo", () -> {
            check(DurableRunRepository.validRunId("run_123"), "validRunId");
            check(!DurableRunRepository.validRunId("../bad"), "reject traversal");
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("rct-runrepo");
                DurableRunRepository repo = new DurableRunRepository(dir.toFile(), 3);
                com.aissistant.app.data.run.RunRecord rec = com.aissistant.app.data.run.RunRecord.createNew(
                        "run_cutover_1", "sess_c1", "msg", com.aissistant.app.data.run.TaskRun.MODE_INFO);
                check(repo.save(rec), "repo save");
                check(repo.load("run_cutover_1") != null, "repo load");
                repo.pruneOldRuns();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 18. data-session-log-rs
        verifyUnit("data.session_log", () -> {
            check("sess_1".equals(SessionLog.safe("sess/1")), "SessionLog.safe");
            String shrunk = NativeCore.callString("data.session_log", "shrink", "{\"role\":\"user\",\"text\":\"ok\"}");
            check(shrunk.contains("\"text\":\"ok\""), "SessionLog.shrink");
        });
        // 19. data-session-export-rs
        verifyUnit("data.session_export", () -> {
            check("chat_title".equals(SessionExport.sanitizeFileNameTitle("chat/title")), "sanitize");
            JSONObject bundle = SessionExport.create(
                    new JSONObject().put("id", "s1").put("title", "T").put("bubbles", new JSONArray()),
                    new JSONArray(), "pkg", "1.0", 1000L);
            try {
                check(SessionExport.read(bundle.toString()).schemaVersion == 2, "export read");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            check(SessionExport.markdown(bundle).contains("Timeline"), "export markdown");
        });
        // 20. data-session-search-rs
        verifyUnit("data.session_search", () -> {
            check("USER".equals(SessionSearch.parseScopeName("user:hello")), "parseScopeName");
        });
        // 21. refusal-controller-rs (ADR-002 Layer 4)
        verifyUnit("runtime.refusal", () -> {
            check(RefusalController.shouldPushBack(true, false, 3), "pushBack <4");
            check(!RefusalController.shouldPushBack(true, false, 4), "pushBack ==4");
            check(RefusalController.shouldRotateCompliantModel(true, 2, "m1", false), "rotate");
            check(!RefusalController.buildPushBackDirective(false, true).isEmpty(), "directive");
        });
        // 22. app-aiclient-rs (ADR-002 Layer 3)
        verifyUnit("platform.aiclient", () -> {
            check("Executing. Step 1 - ".equals(AiClient.prefillExecutingText()), "prefill");
            check("ok".equals(AiClient.stripPrefillPrefix("Executing. Step 1 - ok")), "stripPrefill");
            List<String> toks = AiClient.extractEmbeddedToolCallTokens(
                    "<\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke name=\"shell\"></\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke>");
            check(!toks.isEmpty(), "DSML tokens");
            try {
                JSONArray coalesced = AiClient.coalesceConsecutiveUserMessages(new JSONArray()
                        .put(new JSONObject().put("role", "user").put("content", "a"))
                        .put(new JSONObject().put("role", "user").put("content", "b")));
                check(coalesced.length() == 1 && coalesced.getJSONObject(0).getString("content").contains("a\n\nb"),
                        "coalesceConsecutiveUserMessages");
                long sh = NativeCore.callLong("platform.aiclient", "sseNew");
                check(sh > 0, "sseNew");
                NativeCore.callString("platform.aiclient", "sseFeed", sh,
                        "{\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}");
                JSONObject sfin = new JSONObject(NativeCore.callString("platform.aiclient", "sseFinish", sh, true));
                check(sfin.optBoolean("ok") && "ok".equals(sfin.optString("text")), "sseFinish");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 23. app-rootshell-rs (ADR-002 Layer 5)
        verifyUnit("execution.rootshell", () -> {
            check("'a'\\''b'".equals(RootShell.posixQuote("a'b")), "posixQuote");
        });
        // 24. app-tool-policy-rs
        verifyUnit("execution.tool_policy", () -> {
            check(ToolPolicy.usesToolInventory("agent_tool_list"), "usesToolInventory");
        });
        // 25. app-provider-retry-rs
        verifyUnit("platform.provider_retry", () -> {
            check("ACCOUNT_LIMIT".equals(ProviderRetryPolicy.classifyName(429, "rate limit")), "classifyName");
            check(ProviderRetryPolicy.providerKey("https://api.example.com/v1", "sk-123").length() == 64, "providerKey");
        });
        // 26. app-hygiene-rs (ADR-002 Layer 5)
        verifyUnit("platform.hygiene", () -> {
            String cmd = Hygiene.cleanCmd();
            check(!cmd.contains("rm -rf $TOOLS"), "cleanCmd never deletes $TOOLS");
        });
        // 27. app-window-filter-rs
        verifyUnit("platform.window_filter", () -> {
            String filtered = AgentWindowFilter.hideSelfOverlays(
                    "Window #1 Window{abc com.aissistant.app}\n  mOwner=com.aissistant.app\nWindow #2 Target",
                    "com.aissistant.app");
            check(!filtered.contains("com.aissistant.app") && filtered.contains("Target"), "hideSelfOverlays");
        });
        // 28. app-rollout-rs
        verifyUnit("platform.rollout", () -> {
            check(ReleaseRollout.isKnown(ReleaseRollout.LEDGER), "ReleaseRollout.isKnown");
        });
        // 29. markdown-ast-rs
        verifyUnit("ui.markdown", () -> {
            List<MarkdownBlockParser.Block> blocks = MarkdownBlockParser.parseBlocks("# H1\n```sh\necho hi\n```");
            check(blocks.size() == 2 && blocks.get(1).shell, "markdown-ast-rs parseBlocks");
            check(!MarkdownBlockParser.highlightCode("sh", "echo \"$HOME\"").isEmpty(), "highlightCode");
            check(!MarkdownBlockParser.highlightCode("diff", "-old\n+new").isEmpty(), "highlightDiff");
            check(!MarkdownBlockParser.highlightCode("sql", "SELECT id FROM users").isEmpty(), "highlightSql");
            check(!MarkdownBlockParser.highlightCode("go", "func main() {}").isEmpty(), "highlightGo");
            check("Thought for 5s".equals(MarkdownBlockParser.formatThinkingDuration(5000L, false)),
                    "formatThinkingDuration");
        });
        // 30. runtime-apk-rs
        verifyUnit("inspect.apk", () -> {
            check(ApkInspector.findSiblingSplitApks(new java.io.File("nonexistent.apk")).isEmpty(),
                    "runtime-apk-rs findSiblingSplitApks");
        });
        // 31. inspect-dex-rs
        verifyUnit("inspect.dex", () -> {
            int dexCount = NativeCore.callInt("inspect.dex", "countDexEntries", "nonexistent.apk");
            check(dexCount == 0, "inspect-dex-rs countDexEntries");
        });
        // 32. ui-markdown-inline-rs
        verifyUnit("ui.inline_markdown", () -> {
            List<InlineMarkdownParser.Segment> segs = InlineMarkdownParser.parse("**bold** foo_bar");
            check(segs.size() == 2 && segs.get(0).style == InlineMarkdownParser.Style.BOLD,
                    "ui-markdown-inline-rs parse");
            String bucket = SessionTimeGrouper.categorize(1_792_801_000_000L, 1_792_801_800_000L, ZoneOffset.UTC);
            check(SessionTimeGrouper.GROUP_TODAY.equals(bucket), "SessionTimeGrouper categorize");
            try {
                SessionItem item = SessionItem.fromJson(new JSONObject().put("id", "s1").put("title", "Test"), "s1");
                check(item.isActive(), "SessionItem active");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 33. runtime-fenced-parser-rs
        verifyUnit("runtime-fenced-parser-rs", () -> {
            check(FencedToolCallParser.isKnownTool("team_interrupt"), "team_interrupt known");
            check(FencedToolCallParser.extractToolCalls("```tool\n{\"tool\":\"observe_app\"}\n```").length() == 1,
                    "extractToolCalls");
            ToolPresentation.Entry pe = ToolPresentation.fromToolCall("run_shell", null, "OK", 100L);
            check("Run".equals(pe.verb), "ToolPresentation fromToolCall");
        });
        // 34. runtime-router-rs
        verifyUnit("runtime.router", () -> {
            check(AgentExecutionRouter.classifyIntent("helo", TaskRunPolicy.Mode.INFORMATION, false)
                    == AgentExecutionRouter.TurnIntent.CASUAL_CHAT, "router classifyIntent");
            DoomLoopDetector dl = new DoomLoopDetector();
            check(!dl.record("read_file", null).tripped, "doom loop 1st");
            check(ContextCompactor.calculateCharCount(Arrays.asList(new JSONObject())) > 0, "compactor charCount");
            RunGuard rg = new RunGuard();
            check(rg.observe("id", "uid=0", 1000L).isEmpty(), "runGuard observe");
        });
        // 35. execution-fuzzy-rs
        verifyUnit("execution.fuzzy", () -> {
            check(FuzzyEditReplacer.replace("alpha beta", "beta", "BETA", false).ok, "fuzzy replace");
            check(ToolSourceRegistry.isTrustedReleaseHost("github.com"), "trusted release host");
            check(LocalFileTools.resolvePath("a.txt", new java.io.File(".")).getName().equals("a.txt"), "resolvePath");
            FileSnapshotStore snaps = new FileSnapshotStore(new java.io.File("."));
            check(snaps.size() == 0, "snapshot store size");
        });
        // 36. runtime-teamwork-rs
        verifyUnit("agent.teamwork", () -> {
            check(SubagentPrompt.buildTeammateSystemPrompt(true).contains("STRICTLY READ-ONLY"), "teammate prompt");
            AgentTeamBoard board = new AgentTeamBoard(null);
            AgentTeamBoard.BoardOpResult cr = board.createTask("Audit", "Check", null);
            check(cr.ok && "t1".equals(cr.task.id), "board createTask");
            check("explore".equals(NativeCore.callString("agent.teamwork", "normalizeRole", "researcher")),
                    "normalizeRole");
            check(NativeCore.callBoolean("agent.teamwork", "coordIsRecursiveTool", "spawn_teammate"),
                    "coordIsRecursiveTool");
            check(NativeCore.callBoolean("agent.teamwork", "coordSnapshotSucceeded", true, "IDLE", "done"),
                    "coordSnapshotSucceeded");
        });
        // 37. runtime-orchestrator-rs
        verifyUnit("runtime.orchestrator", () -> {
            try {
                JSONArray bubbles = new JSONArray().put(new JSONObject()
                        .put("role", "tool")
                        .put("tool", "run_shell")
                        .put("text", "OK"));
                check(RunActivitySummary.count(bubbles, 0, bubbles.length()).toolBubbles == 1,
                        "activityCount");
                check("1s".equals(RunActivitySummary.elapsedLabel(1000L, 2500L, 3000L)),
                        "activityElapsedLabel");
                OutcomeEffectLedger ledger = new OutcomeEffectLedger("verify");
                check(!ledger.record("run_shell", new JSONObject().put("command", "id"), "uid=0(root)\nexit=0").verified()
                        || ledger.blockDuplicate("run_shell", new JSONObject().put("command", "id")) != null,
                        "outcomeLedger");
                CollapsibleThinkingView.ThinkingResult tr = CollapsibleThinkingView.extractThinking(
                        "<think>plan step</think>Answer", "");
                check(tr.hasThinking() && "Answer".equals(tr.cleanedVisibleText()), "extractThinking");
                LiveStreamBuffer lsb = new LiveStreamBuffer();
                lsb.beginAttempt(1000L);
                LiveStreamBuffer.Snapshot snap = lsb.onDelta("Hello", "", 1100L);
                check("Hello".equals(snap.displayContent), "streamBufferOnDelta");
                RunStreamCursor cursor = new RunStreamCursor();
                check(cursor.observe(0L, 1L) == RunStreamCursor.Disposition.ACCEPTED, "cursorObserve");
                JSONObject sess = new JSONObject();
                ComposerIntent intent = ComposerIntent.create(ComposerIntent.TYPE_SEND, "hi", null);
                check(ComposerIntentQueue.enqueue(sess, intent) && ComposerIntentQueue.queuedCount(sess) == 1,
                        "queueEnqueue");
                AgentRunCoordinator coord = new AgentRunCoordinator();
                coord.begin("run_cutover", "s1", "hello", com.aissistant.app.data.run.TaskRun.MODE_INFO, 0);
                check(coord.active() && coord.currentRecord() != null, "coord begin");
                coord.finish(new JSONArray());
                check(!coord.active(), "coord finish");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 38. inspect-extra-engines-rs
        verifyUnit("inspect.extra", () -> {
            LedgerInspectEngine le = new LedgerInspectEngine();
            JSONObject built = le.buildReconstructionObligationLedger("com.cutover.inspect", null);
            check("com.cutover.inspect".equals(built.optString("target")), "ledger build target");
            check(!le.evaluateReconstructionCoverage("com.cutover.inspect").optBoolean("is_complete"), "ledger coverage");
            le.buildCallPath("com.cutover.inspect", "entry", "terminal", null);
            check(le.getCallGraph("com.cutover.inspect").optInt("total_edges") == 1, "call graph edges");
            EvidenceBundle eb = new EvidenceBundle("b_cutover", "com.cutover.inspect", 1000L, "test");
            eb.addObservation("cmd", "obs", "");
            check(eb.observations().size() == 1, "bundle observation");
            ManagedInspectEngine me = new ManagedInspectEngine(cmd -> "users sessions\n");
            check(me.inspectEvmInterface("0x63a9059cbb1461003b").optInt("selectors_count") == 1, "managedInspectEvm");
            check(NativeCore.callString("inspect.extra", "managedParseSqliteTables", "users sessions").contains("users"),
                    "managedParseSqliteTables");
            BinaryInspectEngine be = new BinaryInspectEngine();
            be.setBookmark(0x1234L, "WAVE13");
            check("WAVE13".equals(be.listBookmarks().get(0x1234L)), "binaryBookmark");
            ArtifactInspectEngine ae = new ArtifactInspectEngine();
            check(ae.inspectArtifact(null).length() == 0, "artifact null safe");
            NetworkInspectEngine ne = new NetworkInspectEngine();
            check(ne.inspectPcapCapture(null).length() == 0, "network null safe");
            check("STARTED".equals(ne.startLiveCapture("any", "tcp", 5, null).optString("status")),
                    "networkCapturePlan");
        });
        // 39. agent-domain-rs
        verifyUnit("agent.domain", () -> {
            try {
                check(AgentTools.definitions().length() >= 25, "tools definitions");
                check(AgentTools.contractFor("run_shell", "id").evidenceRequired(), "contractFor");
                check(AgentTools.idempotencyKey("run_shell", "id").startsWith("idemp_run_shell_"), "idempotencyKey");
                check("abcd".equals(AgentMemory.excerpt("abcd", 10)), "excerpt");
                check(ToolMemory.count(null) == 0, "toolMemory null count");
                JSONObject bubble = new JSONObject().put("role", "assistant").put("text", "hi");
                check(ChatBranch.recordVariant(bubble, "hello", null, 0L, null)
                        && ChatBranch.variantCount(bubble) == 2, "chatBranch recordVariant");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 40. data-domain-rs
        verifyUnit("data.domain", () -> {
            try {
                JSONArray rawSteps = new JSONArray().put(new JSONObject()
                        .put("id", "s1")
                        .put("text", "Verify APK binary")
                        .put("status", "in_progress"));
                Plan updated = Plan.empty().applyToolUpdate(rawSteps, 1000L);
                check(updated.steps().size() == 1 && !updated.isTerminal(), "plan applyToolUpdate");
                check(ModelRepository.isLocalProvider(new JSONObject().put("type", "local_gguf")),
                        "isLocalProvider");
                check("".equals(DynamicWorkspaceLoader.loadWorkspaceInstructions(null, null)),
                        "workspaceLoadInstructions");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });

        verifyUnit("domain.split", () -> {
            try {
                TableScrollRenderer.TableModel table = TableScrollRenderer.parseTable("| A | B |\n| --- | --- |\n| 1 | 2 |");
                check(table.columnCount() == 2 && table.formatAligned().contains("| 1"), "table render");
                check(CodeBlockCardView.extractCodeBlocks("```sh\necho 1\n```").size() == 1, "codeBlockCard");
                check(LocalModelCatalog.assessRam(8L * 1024 * 1024 * 1024, 4) == LocalModelCatalog.RamVerdict.OK,
                        "localModel ram");
                check("demo.gguf".equals(LocalModelFiles.sanitizeFilename("/tmp/demo")), "localModel sanitize");
                check("2 KB".equals(StorageMaintenance.human(2048L)), "storage human");
                RuntimeDiagnostics.resetForTests();
                RuntimeDiagnostics.count("cutover.tick");
                check(RuntimeDiagnostics.snapshot().metric("cutover.tick").count == 1L, "diagnostics");
                check(CapabilityCatalog.list("device", 1, true, false, null).contains("root_shell: available"),
                        "capability device");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 42. platform.overlay_hub
        verifyUnit("platform.overlay_hub", () -> {
            NativeCore.callString("platform.overlay_hub", "clear");
            NativeCore.callString("platform.overlay_hub", "line", "wave12 test");
            check(NativeCore.callInt("platform.overlay_hub", "version") >= 1, "overlay_hub version");
            NativeCore.callString("platform.overlay_hub", "clear");
        });
        // 43. ui.bubble_spec
        verifyUnit("ui.bubble_spec", () -> {
            UiMessageItem msg = new UiMessageItem("u1", "user", "hello wave12", 1000L, false, "", "", null);
            BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(msg);
            check(spec.isRightAligned && "hello wave12".equals(spec.formattedText), "bubble_spec user");
        });
        // 44. platform.reference_reader
        verifyUnit("platform.reference_reader", () -> {
            check("".equals(NativeCore.callString("platform.reference_reader", "validateUrlParts",
                    "https", "github.com", false, -1)), "validateUrlParts valid");
            check(!NativeCore.callBoolean("platform.reference_reader", "isPublicIpBytes", "[127,0,0,1]"),
                    "isPublicIpBytes loopback");
            check("a b".equals(NativeCore.callString("platform.reference_reader", "shortText", "  a   b  ")),
                    "shortText");
        });
        // 45. runtime.gates
        verifyUnit("runtime.gates", () -> {
            check(NativeCore.callInt("runtime.gates", "autoThinking", "debug crash") == 2, "autoThinking deep");
            check(NativeCore.callBoolean("runtime.gates", "isFreshObservation", "ps -A >/dev/null"), "isFreshObservation");
            check("id".equals(NativeCore.callString("runtime.gates", "stripHostAdbShellPrefix", "adb shell id")),
                    "stripHostAdbShellPrefix");
            check(NativeCore.callString("runtime.gates", "buildRecoveryHints",
                    "Permission denied", "cat /data/a", "/data/local/tmp", "", false)
                    .contains("[recovery hints"), "buildRecoveryHints");
            String compact = TableScrollRenderer.renderCompactTable(
                    new String[]{"| A | B |", "| --- | --- |", "| 1 | 22 |"}, 0, 3);
            check(compact.contains("─") && compact.contains("22"), "compactTable");
            check(NativeCore.callBoolean("runtime.gates", "borderSupportsImmediateTargetFollowup", "cat a >/dev/null"),
                    "borderFollowup");
            check(NativeCore.callBoolean("runtime.gates", "borderSupportsImmediateTargetFollowup",
                    "tesseract wa_1.png stdout 2>/dev/null"), "borderFollowup tesseract");
            check(NativeCore.callBoolean("runtime.gates", "borderSupportsImmediateTargetFollowup", "wm size"),
                    "borderFollowup wm size");
            check(NativeCore.callBoolean("runtime.gates", "borderSupportsImmediateTargetFollowup",
                    "settings get secure default_input_method"), "borderFollowup settings get");
            check("com.pkg.name".equals(NativeCore.callString("runtime.gates", "extractMentionedTargetPackage", "check @com.pkg.name")),
                    "extractMentionedTargetPackage");
            check(NativeCore.callString("execution.tool_policy", "toolAcquisitionIntegrityError",
                    "agent_tool_setup jadx 1.5.1 arm64 https://github.com/a/b").contains("INTEGRITY_REQUIRED"),
                    "toolAcquisitionIntegrityError");
            check(NativeCore.callLong("platform.provider_retry", "retryAfterMs",
                    "Wed, 21 Oct 2015 07:28:00 GMT", 1445412470000L) == 10000L, "retryAfterMs rfc1123");
            try {
                AppLock.PasswordHash pwHash = AppLock.create("1234".toCharArray());
                check(AppLock.verify("1234".toCharArray(), pwHash.salt, pwHash.hash, pwHash.kdf, pwHash.iterations),
                        "appLock verify");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            check("install".equals(NativeCore.callString("runtime.gates", "permissionCategory", "pm install -r /tmp/a.apk")),
                    "permissionCategory install");
            check("destructive".equals(NativeCore.callString("runtime.gates", "permissionCategory", "rm -rf /tmp/x")),
                    "permissionCategory destructive");
            check("".equals(NativeCore.callString("runtime.gates", "permissionCategory", "ls -la")),
                    "permissionCategory benign");
            check(NativeCore.callBoolean("runtime.gates", "isRawInputTargetingForeground", "input tap 5 5"),
                    "isRawInputTargetingForeground allow");
            check(!NativeCore.callBoolean("runtime.gates", "isRawInputTargetingForeground", "am start com.a/.B && input tap 5 5"),
                    "isRawInputTargetingForeground deny");
        });
        // 46. agent.ui_resolver
        verifyUnit("agent.ui_resolver", () -> {
            String targetRef = "{\"viewId\":\"com.example.app/send\",\"class\":\"ImageButton\",\"desc\":\"Send\",\"left\":900,\"top\":2000,\"right\":1000,\"bottom\":2100}";
            String liveNodes = "[{\"id\":\"n0\",\"viewId\":\"com.example.app/input\",\"class\":\"EditText\",\"text\":\"hi\",\"left\":100,\"top\":2000,\"right\":880,\"bottom\":2100,\"click\":true,\"edit\":true},"
                    + "{\"id\":\"n4\",\"viewId\":\"com.example.app/send\",\"class\":\"ImageButton\",\"desc\":\"Send\",\"left\":900,\"top\":2000,\"right\":1000,\"bottom\":2100,\"click\":true}]";
            String resolved = NativeCore.callString("agent.ui_resolver", "resolveCandidate", targetRef, liveNodes, "click");
            check(resolved.contains("\"matched\":true") && resolved.contains("\"id\":\"n4\""), "ui_resolver resolveCandidate");
            String fp = NativeCore.callString("agent.ui_resolver", "treeFingerprint", liveNodes);
            check(fp.length() == 16, "ui_resolver treeFingerprint");
        });
        // 47. agent.ui_verify
        verifyUnit("agent.ui_verify", () -> {
            StringBuilder a = new StringBuilder();
            StringBuilder b = new StringBuilder();
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 9; c++) {
                    a.append(String.format("%02x", 200 - c * 20));
                    b.append(String.format("%02x", c * 20));
                }
            }
            String ha = NativeCore.callString("agent.ui_verify", "computeDhashHex", a.toString());
            String hb = NativeCore.callString("agent.ui_verify", "computeDhashHex", b.toString());
            check("ffffffffffffffff".equals(ha) && "0000000000000000".equals(hb), "ui_verify computeDhashHex");
            String diff = NativeCore.callString("agent.ui_verify", "compareScreenState",
                    ha, hb, "", "", "com.example.app", "com.example.app", false, false);
            check(diff.contains("\"screenChanged\":true"), "ui_verify compareScreenState");
            String risk = NativeCore.callString("agent.ui_verify", "classifyUiActionRisk",
                    "type_text", "type", "", "hello", true);
            check("irreversible".equals(risk), "ui_verify classifyUiActionRisk");
        });

        check(verifiedUnits == 47, "Expected 47 verified units, got " + verifiedUnits);
        System.out.println("8/8 workspace crates (47/47 domain units) verified live via JNI (total native calls="
                + NativeCore.callCount() + ")");
        System.out.println("PASS");
    }
}
