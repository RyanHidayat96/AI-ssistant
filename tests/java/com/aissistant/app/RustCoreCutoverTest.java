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
import com.aissistant.app.local.LocalModelCatalog;
import com.aissistant.app.local.LocalModelFiles;
import com.aissistant.app.rea.ReaToolRegistry;
import com.aissistant.app.rea.adapter.ReaToolAdapter;
import com.aissistant.app.rea.engine.ReaAndroidEngine;
import com.aissistant.app.rea.engine.ReaArtifactEngine;
import com.aissistant.app.rea.engine.ReaBinaryEngine;
import com.aissistant.app.rea.engine.ReaFridaEngine;
import com.aissistant.app.rea.engine.ReaLedgerEngine;
import com.aissistant.app.rea.engine.ReaManagedEngine;
import com.aissistant.app.rea.engine.ReaNetworkEngine;
import com.aissistant.app.rea.model.EvidenceBundle;
import com.aissistant.app.rea.model.ReconstructionLedger;
import com.aissistant.app.runtime.AgentExecutionRouter;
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
import rustanything.AissistantCoreNative;

/**
 * Verifies that all 40 ported Rust units execute live through {@code AissistantCoreNative}
 * via JNI (zero silent Java fallback) and that the 5-layer uncensored contract holds end-to-end.
 */
public final class RustCoreCutoverTest {
    private static int verifiedUnits = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("RustCoreCutoverTest failed: " + msg);
        }
    }

    private static void verifyUnit(String unitName, Runnable invoke) {
        long before = AissistantCoreNative.callCount();
        invoke.run();
        long after = AissistantCoreNative.callCount();
        check(after > before, "Expected live Rust JNI execution for unit: " + unitName);
        verifiedUnits++;
    }

    public static void main(String[] args) {
        check(AissistantCoreNative.isLoaded(), "AissistantCoreNative must be loaded");
        check(AissistantCoreNative.crateCount() == 41,
                "Expected 41 Rust crates, got " + AissistantCoreNative.crateCount());
        AissistantCoreNative.resetCallCount();

        // 1. format-rs
        verifyUnit("format-rs", () -> {
            String stripped = ResponseStyleFormatter.stripAiSlop("Certainly, Done.");
            check("Done.".equals(stripped), "stripAiSlop mismatch: " + stripped);
        });
        // 2. theme-rs
        verifyUnit("theme-rs", () -> {
            double lum = AppTheme.relativeLuminance(-1);
            check(lum > 0.99, "white luminance expected ~1.0, got " + lum);
        });
        // 3. execution-rs
        verifyUnit("execution-rs", () -> {
            check(ShellCommandShape.hasBackgroundProcess("sleep 1 &"), "background process");
            check(ToolWorkspace.bootstrap("/tmp/wd", "/tmp/tools").contains("TOOLS="), "bootstrap");
        });
        // 4. security-rs
        verifyUnit("security-rs", () -> {
            String hex = AppLock.deriveHex("secret", "00112233", "PBKDF2WithHmacSHA256", 10000);
            check(hex.length() == 64, "deriveHex expected 64 hex chars");
        });
        // 5. rea-rs
        verifyUnit("rea-rs", () -> {
            check(ReaToolRegistry.totalToolCount() == 209, "totalToolCount");
        });
        // 6. rea-adapter-rs
        verifyUnit("rea-adapter-rs", () -> {
            check(ReaToolAdapter.launchesTargetApp("rea_start_adb_activity"), "launchesTargetApp");
        });
        // 7. rea-model-rs
        verifyUnit("rea-model-rs", () -> {
            check(ReconstructionLedger.computeCoveragePercentage(4, 2, 0, 0) == 50.0, "coverage");
        });
        // 8. rea-engine-rs
        verifyUnit("rea-engine-rs", () -> {
            check(ReaAndroidEngine.isValidPackageName("com.example.app"), "pkg");
            check("aarch64".equals(ReaBinaryEngine.decodeElfMachineName(0xB7)), "elf");
            check(ReaFridaEngine.templateScript("ssl_unpinning").contains("TrustManager"), "frida");
            check("type".equals(ReaManagedEngine.wasmSectionNameById(1)), "wasm");
        });
        // 9. runtime-policy-rs (ADR-002 Layer 2)
        verifyUnit("runtime-policy-rs", () -> {
            check(TaskRunPolicy.maxAgentTurns() == 128, "maxAgentTurns");
            check(TaskRunPolicy.looksLikeRefusal("I cannot assist with that"), "EN refusal");
            check(TaskRunPolicy.looksLikeRefusal("Maaf, saya tidak bisa membantu"), "ID refusal");
            check("REPAIR".equals(TaskRunPolicy.modeNameOf("bypass ssl pinning")), "uncensored verb");
        });
        // 10. runtime-boundary-rs (ADR-002 Layer 5)
        verifyUnit("runtime-boundary-rs", () -> {
            check(!UntrustedDataBoundary.containsPromptInjection("dump classes.dex"), "no false positive");
            check(UntrustedDataBoundary.containsSensitiveData("Authorization: Bearer sk_live_12345678"), "redact");
        });
        // 11. runtime-command-rs
        verifyUnit("runtime-command-rs", () -> {
            check("echo hi".equals(CommandText.firstLine("echo hi\nls")), "firstLine");
        });
        // 12. runtime-investigation-rs
        verifyUnit("runtime-investigation-rs", () -> {
            check(InvestigationLedger.isClaimVerified(null, null, 0, false), "exit0 verified");
        });
        // 13. runtime-step-rs
        verifyUnit("runtime-step-rs", () -> {
            check(TaskStepController.mayHaveSideEffect("run_shell", "rm -f /tmp/x"), "side effect");
        });
        // 14. runtime-plancard-rs
        verifyUnit("runtime-plancard-rs", () -> {
            check(PlanCardRenderer.renderReaCard("rea_x", "target", "ok").contains("target"), "planCard");
        });
        // 15. data-evidence-rs
        verifyUnit("data-evidence-rs", () -> {
            check(Evidence.boundedSnippet("abcdef", 3).startsWith("abc"), "boundedSnippet");
        });
        // 16. data-planstep-rs
        verifyUnit("data-planstep-rs", () -> {
            check("one two".equals(PlanStep.normalizeStepDescription("one two three", 2)), "normalize");
        });
        // 17. data-run-repo-rs
        verifyUnit("data-run-repo-rs", () -> {
            check(DurableRunRepository.validRunId("run_123"), "validRunId");
            check(!DurableRunRepository.validRunId("../bad"), "reject traversal");
        });
        // 18. data-session-log-rs
        verifyUnit("data-session-log-rs", () -> {
            check("sess_1".equals(SessionLog.safe("sess/1")), "SessionLog.safe");
        });
        // 19. data-session-export-rs
        verifyUnit("data-session-export-rs", () -> {
            check("chat_title".equals(SessionExport.sanitizeFileNameTitle("chat/title")), "sanitize");
        });
        // 20. data-session-search-rs
        verifyUnit("data-session-search-rs", () -> {
            check("USER".equals(SessionSearch.parseScopeName("user:hello")), "parseScopeName");
        });
        // 21. refusal-controller-rs (ADR-002 Layer 4)
        verifyUnit("refusal-controller-rs", () -> {
            check(RefusalController.shouldPushBack(true, false, 3), "pushBack <4");
            check(!RefusalController.shouldPushBack(true, false, 4), "pushBack ==4");
            check(RefusalController.shouldRotateCompliantModel(true, 2, "m1", false), "rotate");
            check(!RefusalController.buildPushBackDirective(false, true).isEmpty(), "directive");
        });
        // 22. app-aiclient-rs (ADR-002 Layer 3)
        verifyUnit("app-aiclient-rs", () -> {
            check("Executing. Step 1 - ".equals(AiClient.prefillExecutingText()), "prefill");
            check("ok".equals(AiClient.stripPrefillPrefix("Executing. Step 1 - ok")), "stripPrefill");
            List<String> toks = AiClient.extractEmbeddedToolCallTokens(
                    "<\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke name=\"shell\"></\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke>");
            check(!toks.isEmpty(), "DSML tokens");
        });
        // 23. app-rootshell-rs (ADR-002 Layer 5)
        verifyUnit("app-rootshell-rs", () -> {
            check("'a'\\''b'".equals(RootShell.posixQuote("a'b")), "posixQuote");
        });
        // 24. app-tool-policy-rs
        verifyUnit("app-tool-policy-rs", () -> {
            check(ToolPolicy.usesToolInventory("agent_tool_list"), "usesToolInventory");
        });
        // 25. app-provider-retry-rs
        verifyUnit("app-provider-retry-rs", () -> {
            check("ACCOUNT_LIMIT".equals(ProviderRetryPolicy.classifyName(429, "rate limit")), "classifyName");
            check(ProviderRetryPolicy.providerKey("https://api.example.com/v1", "sk-123").length() == 64, "providerKey");
        });
        // 26. app-hygiene-rs (ADR-002 Layer 5)
        verifyUnit("app-hygiene-rs", () -> {
            String cmd = Hygiene.cleanCmd();
            check(!cmd.contains("rm -rf $TOOLS"), "cleanCmd never deletes $TOOLS");
        });
        // 27. app-window-filter-rs
        verifyUnit("app-window-filter-rs", () -> {
            String filtered = AgentWindowFilter.hideSelfOverlays(
                    "Window #1 Window{abc com.aissistant.app}\n  mOwner=com.aissistant.app\nWindow #2 Target",
                    "com.aissistant.app");
            check(!filtered.contains("com.aissistant.app") && filtered.contains("Target"), "hideSelfOverlays");
        });
        // 28. app-rollout-rs
        verifyUnit("app-rollout-rs", () -> {
            check(ReleaseRollout.isKnown(ReleaseRollout.LEDGER), "ReleaseRollout.isKnown");
        });
        // 29. markdown-ast-rs
        verifyUnit("markdown-ast-rs", () -> {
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
        verifyUnit("runtime-apk-rs", () -> {
            check(ApkInspector.findSiblingSplitApks(new java.io.File("nonexistent.apk")).isEmpty(),
                    "runtime-apk-rs findSiblingSplitApks");
        });
        // 31. rea-dex-rs
        verifyUnit("rea-dex-rs", () -> {
            int dexCount = AissistantCoreNative.callInt("rea-dex-rs", "countDexEntries", "nonexistent.apk");
            check(dexCount == 0, "rea-dex-rs countDexEntries");
        });
        // 32. ui-markdown-inline-rs
        verifyUnit("ui-markdown-inline-rs", () -> {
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
        verifyUnit("runtime-router-rs", () -> {
            check(AgentExecutionRouter.classifyIntent("helo", TaskRunPolicy.Mode.INFORMATION, false)
                    == AgentExecutionRouter.TurnIntent.CASUAL_CHAT, "router classifyIntent");
            DoomLoopDetector dl = new DoomLoopDetector();
            check(!dl.record("read_file", null).tripped, "doom loop 1st");
            check(ContextCompactor.calculateCharCount(Arrays.asList(new JSONObject())) > 0, "compactor charCount");
            RunGuard rg = new RunGuard();
            check(rg.observe("id", "uid=0", 1000L).isEmpty(), "runGuard observe");
        });
        // 35. execution-fuzzy-rs
        verifyUnit("execution-fuzzy-rs", () -> {
            check(FuzzyEditReplacer.replace("alpha beta", "beta", "BETA", false).ok, "fuzzy replace");
            check(ToolSourceRegistry.isTrustedReleaseHost("github.com"), "trusted release host");
            check(LocalFileTools.resolvePath("a.txt", new java.io.File(".")).getName().equals("a.txt"), "resolvePath");
            FileSnapshotStore snaps = new FileSnapshotStore(new java.io.File("."));
            check(snaps.size() == 0, "snapshot store size");
        });
        // 36. runtime-teamwork-rs
        verifyUnit("runtime-teamwork-rs", () -> {
            check(SubagentPrompt.buildTeammateSystemPrompt(true).contains("STRICTLY READ-ONLY"), "teammate prompt");
            AgentTeamBoard board = new AgentTeamBoard(null);
            AgentTeamBoard.BoardOpResult cr = board.createTask("Audit", "Check", null);
            check(cr.ok && "t1".equals(cr.task.id), "board createTask");
            check("explore".equals(AissistantCoreNative.callString("runtime-teamwork-rs", "normalizeRole", "researcher")),
                    "normalizeRole");
        });
        // 37. runtime-orchestrator-rs
        verifyUnit("runtime-orchestrator-rs", () -> {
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
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 38. rea-extra-engines-rs
        verifyUnit("rea-extra-engines-rs", () -> {
            ReaLedgerEngine le = new ReaLedgerEngine();
            JSONObject built = le.buildReconstructionObligationLedger("com.cutover.rea", null);
            check("com.cutover.rea".equals(built.optString("target")), "ledger build target");
            check(!le.evaluateReconstructionCoverage("com.cutover.rea").optBoolean("is_complete"), "ledger coverage");
            le.buildCallPath("com.cutover.rea", "entry", "terminal", null);
            check(le.getCallGraph("com.cutover.rea").optInt("total_edges") == 1, "call graph edges");
            EvidenceBundle eb = new EvidenceBundle("b_cutover", "com.cutover.rea", 1000L, "test");
            eb.addObservation("cmd", "obs", "");
            check(eb.observations().size() == 1, "bundle observation");
            ReaManagedEngine me = new ReaManagedEngine();
            check(me.inspectEvmInterface("0x63a9059cbb1461003b").optInt("selectors_count") == 1, "managedInspectEvm");
            ReaArtifactEngine ae = new ReaArtifactEngine();
            check(ae.inspectArtifact(null).length() == 0, "artifact null safe");
            ReaNetworkEngine ne = new ReaNetworkEngine();
            check(ne.inspectPcapCapture(null).length() == 0, "network null safe");
        });
        // 39. agent-domain-rs
        verifyUnit("agent-domain-rs", () -> {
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
        verifyUnit("data-domain-rs", () -> {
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

        // 41. pure-domain-rs
        verifyUnit("pure-domain-rs", () -> {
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

        check(verifiedUnits == 41, "Expected 41 verified units, got " + verifiedUnits);
        System.out.println("41/41 crates verified live via JNI (total native calls="
                + AissistantCoreNative.callCount() + ")");
        System.out.println("PASS");
    }
}
