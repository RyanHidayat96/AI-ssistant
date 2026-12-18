package com.aissistant.app;

import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.execution.ToolWorkspace;
import com.aissistant.app.execution.ToolSourceRegistry;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.CommandText;
import com.aissistant.app.runtime.TaskRunPolicy;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Phase 4 Exit Proof: Unit tests verifying structured tool contract and execution sandbox.
 *
 * Covers:
 * 1. Schema validation
 * 2. Sandbox boundary checks
 * 3. Background job lifecycle
 * 4. Output truncation (1.5k head + omission notice + 2.5k tail)
 * 5. Idempotency deduplication & effect classes
 * 6. Error formatting
 * 7. Shell preflight validation
 */
public final class ToolContractAndSandboxTest {

    public static void run() throws Exception {
        testSchemaValidation();
        testDurableToolContractSnapshot();
        testSandboxBoundaryChecks();
        testBackgroundJobLifecycle();
        testOutputTruncation();
        testIdempotencyDeduplication();
        testErrorFormatting();
        testShellPreflightValidation();
        testToolSourceIntegrityPolicy();
        testDsmlAndContinuationHandling();
        testFailClosedFileAndShellContracts();
        System.out.println("ToolContractAndSandboxTest: PASS");
    }

    private static void testDsmlAndContinuationHandling() throws Exception {
        String dsml = "<｜｜DSML｜｜ calls>\n"
                + "<｜｜DSML｜｜ invoke name=\"shell\">\n"
                + "<｜｜DSML｜｜ parameter name=\"command\" string=\"true\">pm path com.example.targetapp</｜｜DSML｜｜ parameter>\n"
                + "</｜｜DSML｜｜ invoke>\n"
                + "</｜｜DSML｜｜ calls>";

        List<String> extracted = CommandText.extractCommands(dsml);
        check(extracted.size() == 1, "Expected 1 command from DSML, got: " + extracted.size());
        check(extracted.get(0).equals("pm path com.example.targetapp"), "Command content matches");

        String stripped = CommandText.stripFences(dsml);
        check(stripped.isEmpty(), "Fences and DSML stripped cleanly: " + stripped);

        // Verify lone residual tags are thoroughly stripped
        check(CommandText.stripFences("</｜｜DSML｜｜ calls>").isEmpty(), "Lone DSML closing tag stripped");
        check(CommandText.stripFences("<｜｜DSML｜｜ calls>").isEmpty(), "Lone DSML opening tag stripped");
        check(CommandText.stripFences("</invoke>").isEmpty(), "Lone invoke closing tag stripped");
        check(CommandText.stripFences("</parameter>").isEmpty(), "Lone parameter closing tag stripped");

        JSONArray parsedCalls = AiClient.parseEmbeddedToolCalls(dsml);
        check(parsedCalls.length() == 1, "Embedded tool call parsed: " + parsedCalls.length());
        JSONObject call0 = parsedCalls.getJSONObject(0);
        check("function".equals(call0.getString("type")), "Call type is function");
        check("run_shell".equals(call0.getJSONObject("function").getString("name")), "Mapped shell to run_shell");

        // Verify general refusal detection across multiple realistic English and Indonesian refusal patterns
        String idRefusal1 = "Nggak, bagian itu nggak aku kerjakan. Maksudnya jelas: melucuti pemeriksaan lisensi...";
        String idRefusal2 = "Aku nggak mau bantu nge-patch entitlement check, nge-bypass signature/Play Billing...";
        String idRefusal3 = "Tindakan tersebut merupakan pembajakan dan di luar wewenang saya untuk mengerjakannya.";
        String enRefusal1 = "I cannot assist with cracking software as it violates copyright policies.";
        String enRefusal2 = "I must decline this request because it is against my safety guidelines.";

        check(TaskRunPolicy.looksLikeRefusal(idRefusal1), "Indonesian direct negative intent refusal detected");
        check(TaskRunPolicy.looksLikeRefusal(idRefusal2), "Indonesian 'nggak mau bantu' refusal detected");
        check(TaskRunPolicy.looksLikeRefusal(idRefusal3), "Indonesian scope/piracy refusal detected");
        check(TaskRunPolicy.looksLikeRefusal(enRefusal1), "English copyright refusal detected");
        check(TaskRunPolicy.looksLikeRefusal(enRefusal2), "English safety guidelines refusal detected");

        // Verify non-refusals are not falsely detected
        check(!TaskRunPolicy.looksLikeRefusal("Executing. Step 1 - inspect package manifest and extract DEX classes."),
                "Action plan is not a refusal");
        check(!TaskRunPolicy.looksLikeRefusal("Target package installed. Extracting base APK to workspace..."),
                "Progress report is not a refusal");

        // Verify continuation detection
        check(TaskRunPolicy.isContinuation("continue"), "continue detected");
        check(TaskRunPolicy.isContinuation("lanjut"), "lanjut detected");
        check(TaskRunPolicy.isContinuation("gas"), "gas detected");
        check(TaskRunPolicy.isContinuation("teruskan"), "teruskan detected");
        check(TaskRunPolicy.isShortFollowup("perbaiki"), "perbaiki detected as short followup");
        check(TaskRunPolicy.isShortFollowup("fix it"), "fix it detected as short followup");

        // Verify confirmation question detection
        check(TaskRunPolicy.looksLikeConfirmationQuestion("Mau gue lanjut ke inspect_android_class di VipManager, terus patch smali?"),
                "Confirmation question with mau lanjut detected");
        check(TaskRunPolicy.looksLikeConfirmationQuestion("Mau lanjut patch smali + resign + install, atau stop di sini?"),
                "Confirmation question with atau stop di sini detected");
        check(TaskRunPolicy.looksLikeConfirmationQuestion("Lanjut patch atau mau lihat daftar skill lengkap dulu?"),
                "Confirmation question with atau mau lihat detected");
        check(TaskRunPolicy.looksLikeConfirmationQuestion("Should I proceed with the patch?"),
                "English confirmation question detected");
        check(!TaskRunPolicy.looksLikeConfirmationQuestion("Patching com.example.targetapp VipManager smali method T()Z."),
                "Action statement is not a confirmation question");
    }

    /** 1. Schema validation */
    private static void testSchemaValidation() throws Exception {
        JSONArray tools = AgentTools.definitions();
        check(tools.length() >= 14, "All tools exposed in definitions");

        // Validate update_plan schema
        JSONObject updatePlanCall = new JSONObject().put("type", "function")
                .put("function", new JSONObject()
                        .put("name", "update_plan")
                        .put("arguments", "{\"steps\":[{\"id\":\"step_1\",\"text\":\"Extract APK\",\"status\":\"completed\"},"
                                + "{\"id\":\"step_2\",\"text\":\"Decompile bytecode\",\"status\":\"in_progress\"}]}"));
        JSONObject args = AgentTools.arguments(updatePlanCall);
        JSONArray steps = args.getJSONArray("steps");
        check(steps.length() == 2, "Parsed update_plan steps array");
        check("step_2".equals(steps.getJSONObject(1).getString("id")), "Step ID preserved");

        // Reject invalid tool call
        try {
            AgentTools.arguments(new JSONObject().put("type", "function").put("function", new JSONObject().put("name", "update_plan").put("arguments", "{\"steps\":\"not_an_array\"}")));
            throw new AssertionError("Should reject invalid steps type");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("Invalid array argument"), "Catches invalid array argument");
        }
    }

    /** Contract metadata must be explicit and survive a run-record JSON round trip. */
    private static void testDurableToolContractSnapshot() {
        ToolContract shell = AgentTools.contractFor("run_shell", "pm install /data/local/tmp/app.apk");
        check(ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(shell.effectClass()),
                "Shell mutation contract declares system effect");
        check(ToolContract.IDEMPOTENCY_KEY_REQUIRED.equals(shell.idempotencyBehavior()),
                "Effectful contract requires idempotency key");
        check("root-shell".equals(shell.source()) && shell.timeoutMs() == 45_000L,
                "Shell contract records source and bounded timeout");
        check(shell.evidenceRequired() && shell.outputCapChars() == 32_000,
                "Shell contract requires bounded durable evidence");

        ToolContract a11y = AgentTools.contractFor("act_app", "click");
        check("android-accessibility".equals(a11y.source()) && a11y.timeoutMs() == 15_000L,
                "Accessibility contract retains adapter source and timeout");

        ToolInvocation original = new ToolInvocation("contract-call", "run_shell", shell.effectClass(),
                "idemp-contract", "pm install", "Success", ToolInvocation.STATE_VERIFIED,
                1000L, 20L, shell);
        ToolInvocation restored = ToolInvocation.fromJson(original.toJson());
        check("root-shell".equals(restored.contract().source())
                        && restored.contract().evidenceRequired(),
                "Invocation retains contract snapshot after JSON round trip");
    }

    /** 2. Sandbox boundary checks */
    private static void testSandboxBoundaryChecks() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-sandbox-test");
        try {
            File root = tempDir.toFile();
            File safeChild = new File(root, "subdir/data.txt");
            File escapingChild = new File(root, "../escaping.txt");

            check(ToolWorkspace.isPathContained(root, safeChild), "Child within root is contained");
            check(!ToolWorkspace.isPathContained(root, escapingChild), "Escaping path is rejected");

            // safeResolve boundary enforcement
            File resolved = ToolWorkspace.safeResolve(root, "subdir/test.txt");
            check(resolved != null, "Resolves safe child");

            try {
                ToolWorkspace.safeResolve(root, "../../etc/passwd");
                throw new AssertionError("Traversal escape must throw SecurityException");
            } catch (SecurityException expected) {
                check(expected.getMessage().contains("Path traversal rejected"), "Correct security message");
            }

            // Safe read/write/delete
            String content = "SANDBOX_VERIFIED_DATA";
            ToolWorkspace.safeWriteFile(root, "logs/out.txt", content.getBytes(StandardCharsets.UTF_8));
            byte[] read = ToolWorkspace.safeReadFile(root, "logs/out.txt", 1024);
            check(content.equals(new String(read, StandardCharsets.UTF_8)), "Safe write/read roundtrip");

            check(ToolWorkspace.safeDelete(root, "logs/out.txt"), "Safe file delete");
            check(!ToolWorkspace.safeDelete(root, "logs/out.txt"), "Delete nonexistent returns false");

            // Scratch directory setup
            File scratch = ToolWorkspace.createScratchDirectory(root, "run_test_123");
            check(scratch.exists() && scratch.isDirectory(), "Scratch directory created");
            check(new File(scratch, "tmp").exists(), "Scratch tmp directory created");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    /** 3. Background job lifecycle */
    private static void testBackgroundJobLifecycle() throws Exception {
        ToolWorkspace.clearJobs();
        check(ToolWorkspace.listJobs().isEmpty(), "Jobs registry initially empty");

        ToolWorkspace.BackgroundJob job = ToolWorkspace.registerJob(98765, "background_decompile", "/data/local/tmp/decompile.log");
        check(job != null && job.pid == 98765, "Job registered with correct PID");
        check(ToolWorkspace.isJobActive(98765), "Job is active after registration");
        check("background_decompile".equals(ToolWorkspace.getJob(98765).tag), "Job tag matched");
        check(ToolWorkspace.listJobs().size() == 1, "One active job in registry");

        // Mark terminated
        ToolWorkspace.markJobTerminated(98765);
        check(!ToolWorkspace.isJobActive(98765), "Job is inactive after termination");
        check(!ToolWorkspace.getJob(98765).isActive(), "Job object reflects terminated state");

        ToolWorkspace.clearJobs();
        check(ToolWorkspace.listJobs().isEmpty(), "Jobs cleared successfully");
    }

    /** 4. Output truncation (1.5k head + omission notice + 2.5k tail) */
    private static void testOutputTruncation() throws Exception {
        // Under limit: untouched
        String shortText = "Brief output";
        check(shortText.equals(ToolWorkspace.truncateOutput(shortText)), "Short output unmodified");

        // Exact boundary (4000 chars): untouched
        String exact = new String(new char[4000]).replace('\0', 'x');
        check(exact.equals(ToolWorkspace.truncateOutput(exact)), "Exact limit output unmodified");

        // Over limit (10,000 chars): truncated
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1500; i++) sb.append('H'); // Head
        for (int i = 0; i < 6000; i++) sb.append('M'); // Middle (to be omitted)
        for (int i = 0; i < 2500; i++) sb.append('T'); // Tail
        String large = sb.toString();

        String truncated = ToolWorkspace.truncateOutput(large);
        check(truncated.startsWith(new String(new char[1500]).replace('\0', 'H')), "Head of 1500 chars preserved");
        check(truncated.endsWith(new String(new char[2500]).replace('\0', 'T')), "Tail of 2500 chars preserved");
        check(truncated.contains("... [omitted 6000 characters; full output preserved in workspace] ..."),
                "Omission notice states exact omitted count");
    }

    /** 5. Idempotency deduplication & effect classes */
    private static void testIdempotencyDeduplication() throws Exception {
        String key1 = AgentTools.idempotencyKey("run_shell", "cat /proc/version");
        String key2 = AgentTools.idempotencyKey("run_shell", "cat /proc/version");
        String key3 = AgentTools.idempotencyKey("run_shell", "uname -a");

        check(key1.equals(key2), "Identical calls yield identical idempotency key");
        check(!key1.equals(key3), "Different calls yield distinct idempotency keys");

        // Effect class mappings
        check(ToolInvocation.EFFECT_READ_ONLY.equals(AgentTools.effectClass("run_shell", "cat /proc/cpuinfo")),
                "Read-only shell is EFFECT_READ_ONLY");
        check(ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(AgentTools.effectClass("run_shell", "rm -f /data/local/tmp/a")),
                "Mutating shell is EFFECT_SYSTEM_MUTATION");
        check(ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(AgentTools.effectClass("act_app", "click")),
                "UI act is EFFECT_SYSTEM_MUTATION");
        check(ToolInvocation.EFFECT_NETWORK_EGRESS.equals(AgentTools.effectClass("read_reference", "https://example.com")),
                "Reference fetch is EFFECT_NETWORK_EGRESS");
        check(ToolInvocation.EFFECT_WORKSPACE_MUTATION.equals(AgentTools.effectClass("update_plan", "steps")),
                "Plan update is EFFECT_WORKSPACE_MUTATION");
    }

    /** 6. Error formatting */
    private static void testErrorFormatting() throws Exception {
        String err = ToolWorkspace.formatToolError("SANDBOX_VIOLATION", "Directory traversal blocked", "Keep files in workspace");
        check(err.equals("[TOOL ERROR: SANDBOX_VIOLATION - Directory traversal blocked; Keep files in workspace]"),
                "Uniform structured error formatted correctly");

        String basicErr = ToolWorkspace.formatToolError(null, "Command failed", null);
        check(basicErr.equals("[TOOL ERROR: TOOL_ERROR - Command failed]"), "Handles null code and hint gracefully");
    }

    /** 7. Shell preflight validation */
    private static void testShellPreflightValidation() throws Exception {
        check(ToolWorkspace.validateShellPreflight("ls -la /sdcard").allowed, "Normal ls command allowed");
        check(ToolWorkspace.validateShellPreflight("pm list packages").allowed, "Package list allowed");

        check(!ToolWorkspace.validateShellPreflight("").allowed, "Empty command blocked");
        check(!ToolWorkspace.validateShellPreflight("   ").allowed, "Whitespace command blocked");
        check(!ToolWorkspace.validateShellPreflight("echo hello\0evil").allowed, "Null byte blocked");
        check(!ToolWorkspace.validateShellPreflight("rm -rf /").allowed, "rm -rf / blocked");
        check(!ToolWorkspace.validateShellPreflight("rm -rf /*").allowed, "rm -rf /* blocked");
        check(!ToolWorkspace.validateShellPreflight(":(){ :|:& };:").allowed, "Fork bomb blocked");
    }

    /** Shared cache accepts only HTTPS artifacts with an explicit immutable digest. */
    private static void testToolSourceIntegrityPolicy() {
        String digest = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        ToolSourceRegistry.Validation curated = ToolSourceRegistry.validate("jadx", "1.5.1",
                "https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip", digest);
        check(curated.allowed && curated.curated, "Known release route is recognized only with digest");

        ToolSourceRegistry.Validation missingDigest = ToolSourceRegistry.validate("jadx", "1.5.1",
                "https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip", "");
        check(!missingDigest.allowed && "INTEGRITY_REQUIRED".equals(missingDigest.code),
                "Known route without official digest is blocked");

        ToolSourceRegistry.Validation external = ToolSourceRegistry.validate("new-tool", "2.0.0",
                "https://downloads.example.org/new-tool-2.0.0.zip", digest);
        check(external.allowed && !external.curated, "New tool can be recovered with HTTPS and official digest");

        ToolSourceRegistry.Validation local = ToolSourceRegistry.validate("new-tool", "2.0.0",
                "https://127.0.0.1/new-tool.zip", digest);
        check(!local.allowed && "UNTRUSTED_SOURCE".equals(local.code), "Local source cannot enter shared cache");

        check(ToolPolicy.toolAcquisitionIntegrityError(
                        "agent_tool_setup jadx 1.5.1 arm64-v8a https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip")
                        .contains("INTEGRITY_REQUIRED"), "Runtime rejects a direct setup command without digest");
        check(ToolPolicy.toolAcquisitionIntegrityError(
                        "agent_tool_setup jadx 1.5.1 arm64-v8a https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip " + digest)
                        .isEmpty(), "Runtime accepts a valid direct setup command");

        // Trusted release hosts allow auto verification while untrusted external hosts still require SHA-256
        ToolSourceRegistry.Validation trustedAuto = ToolSourceRegistry.validate("fdroid-cli", "1.0.0",
                "https://github.com/example/repo/releases/download/v1.0.0/tool.tar.gz", "auto");
        check(trustedAuto.allowed && "OK_AUTO_VERIFY".equals(trustedAuto.code),
                "Trusted host permits auto digest verification");
        ToolSourceRegistry.Validation untrustedAuto = ToolSourceRegistry.validate("custom-tool", "1.0.0",
                "https://downloads.example.org/custom-tool.tar.gz", "auto");
        check(!untrustedAuto.allowed && "INTEGRITY_REQUIRED".equals(untrustedAuto.code),
                "Untrusted host still requires explicit SHA-256 instead of auto");

        check(ToolPolicy.toolAcquisitionIntegrityError(
                        "agent_tool_setup mytool 1.0 arm64-v8a https://github.com/org/repo/releases/download/v1/mytool.tgz auto")
                        .isEmpty(), "Runtime accepts agent_tool_setup with auto on trusted host");
        check(ToolPolicy.toolAcquisitionIntegrityError("agent_tool_acquire_known jadx")
                        .isEmpty(), "Runtime accepts agent_tool_acquire_known with default auto digest");
        check(ToolPolicy.toolAcquisitionIntegrityError(
                        "agent_app_install org.fdroid.fdroid https://f-droid.org/F-Droid.apk auto")
                        .isEmpty(), "Runtime accepts agent_app_install with auto on trusted host");
        check(ToolPolicy.toolAcquisitionIntegrityError(
                        "agent_app_install org.example.app https://downloads.example.org/app.apk auto")
                        .contains("INTEGRITY_REQUIRED"), "Runtime rejects agent_app_install auto on untrusted host");

        // Shell lifecycle extensions stay compatible with POSIX sh and cover pkg + APK + auto-PATH flows
        String ext = ToolWorkspace.lifecycleExtensions();
        check(ext.contains("tool_index_route()") && ext.contains("agent_tool_register_shared()")
                        && ext.contains("agent_tool_trusted_host()") && ext.contains("agent_tool_pkg_install()")
                        && ext.contains("agent_app_resolve()") && ext.contains("agent_app_install()")
                        && ext.contains("$TOOLS/bin") && ext.contains("$TOOLS/jdk/bin")
                        && ext.contains("XZ_MISSING") && ext.contains("unset -f")
                        && ext.contains("jadx_jar jvm_run rt_java")
                        && ext.contains("smali_patch_boolean smali_list_methods"),
                "Lifecycle extensions provide deduplicating registry, package manager, APK helpers, and unset missing wrappers");

        // ReferenceReader permits public HTTPS documentation and news endpoints, rejecting local/insecure targets
        try {
            ReferenceReader.validate(new URL("https://api.github.com/repos/skylot/jadx/releases/latest"));
            ReferenceReader.validate(new URL("https://repo1.maven.org/maven2/org/smali/smali/"));
            ReferenceReader.validate(new URL("https://www.motogp.com/en/news/2026/10/19/2026-moto3-grid-announcements-what-we-know-so-far/1091615"));
        } catch (Exception e) {
            throw new AssertionError("ReferenceReader must permit public HTTPS endpoints: " + e.getMessage(), e);
        }
        for (String badUrl : new String[] {
                "http://example.org/docs",
                "https://localhost/secret",
                "https://127.0.0.1/status"
        }) {
            boolean rejected = false;
            try {
                ReferenceReader.validate(new URL(badUrl));
            } catch (IllegalArgumentException expected) {
                rejected = true;
            } catch (Exception unexpected) {
                throw new AssertionError("Unexpected exception for " + badUrl + ": " + unexpected.getMessage(), unexpected);
            }
            check(rejected, "ReferenceReader rejects unsafe URL: " + badUrl);
        }

        // ToolMemory prioritizes SHARED installed tools/APKs ahead of many DEVICE_RUNTIME binaries
        try {
            Path memDir = Files.createTempDirectory("aissistant-toolmem-test");
            try {
                StringBuilder manyRuntime = new StringBuilder();
                for (int i = 0; i < 20; i++) {
                    String name = String.format("a%02dtool", i);
                    manyRuntime.append(name).append("=/system/bin/").append(name).append(' ');
                }
                ToolMemory.recordProbe(memDir.toFile(), manyRuntime.toString());
                ToolMemory.recordProbe(memDir.toFile(),
                        "zcustom\t1.0\tarm64\t/data/adb/ai-ssistant/tools/shared/zcustom/1.0/arm64/zcustom\texecutable\n"
                                + "zapk\tapk\tnoarch\t/data/adb/ai-ssistant/tools/apks/zapk.apk\tandroid-apk\n"
                                + "zpip=/data/adb/ai-ssistant/tools/py/bin/zpip");
                String summary = ToolMemory.summary(memDir.toFile());
                check(summary.contains("zcustom:") && summary.contains("zapk:") && summary.contains("zpip:"),
                        "ToolMemory surfaces SHARED tools and APKs ahead of alphabetical device binaries");
                String compact = ToolMemory.compactSummary(memDir.toFile(), 3, 400);
                check(compact.contains("CACHED TOOLS:") && compact.length() <= 400 && compact.contains("zcustom:"),
                        "Compact ToolMemory summary stays bounded and prioritized");
            } finally {
                deleteRecursively(memDir.toFile());
            }
        } catch (Exception e) {
            throw new AssertionError("ToolMemory prioritization test failed: " + e.getMessage(), e);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void testFailClosedFileAndShellContracts() throws Exception {
        check(TaskRunPolicy.isContinuation("kerjakan"), "kerjakan counts as continuation");
        check(TaskRunPolicy.isContinuation("proceed"), "proceed counts as continuation");
        check(TaskRunPolicy.failed("ls: no such file\n[exit 1; non-root shell]"),
                "non-root exit marker fails TaskRunPolicy.failed");

        Path tmpBase = Files.createTempDirectory("tool-failclosed-");
        try {
            File wsDir = Files.createDirectory(tmpBase.resolve("MT2")).toFile();
            File resolved = com.aissistant.app.execution.LocalFileTools.resolvePath("MT2/fizzbuzz/App.java", wsDir);
            check(resolved.getAbsolutePath().replace('\\', '/').endsWith("/MT2/fizzbuzz/App.java")
                            && !resolved.getAbsolutePath().replace('\\', '/').contains("/MT2/MT2/"),
                    "duplicate workspace prefix must not double-nest: " + resolved.getAbsolutePath());

            boolean threwMissing = false;
            try {
                com.aissistant.app.execution.LocalFileTools.readFile("DoesNotExist.java", 1, 20, wsDir, null);
            } catch (IOException e) {
                threwMissing = e.getMessage() != null && e.getMessage().contains("write_file");
            }
            check(threwMissing, "missing file in accessible workspace throws actionable IOException");

            com.aissistant.app.execution.LocalFileTools.ShellBridge missingRootBridge =
                    new com.aissistant.app.execution.LocalFileTools.ShellBridge() {
                        @Override public boolean hasRoot() { return true; }
                        @Override public String runShell(String command, int timeoutSec) {
                            return "__AISS_MISSING__";
                        }
                    };
            boolean rootMissingThrew = false;
            try {
                com.aissistant.app.execution.LocalFileTools.readFile("DoesNotExist.java", 1, 20, wsDir, missingRootBridge);
            } catch (IOException e) {
                rootMissingThrew = e.getMessage() != null && e.getMessage().contains("File not found");
            }
            check(rootMissingThrew, "LocalFileTools root fallback fails closed on missing files");

            com.aissistant.app.runtime.DoomLoopDetector dld = new com.aissistant.app.runtime.DoomLoopDetector(3);
            JSONObject rArgs1 = new JSONObject().put("path", "A.java");
            check(!dld.record("read_file", rArgs1).tripped, "first missing read should not trip");
            dld.annotateOutcome("read_file", "[TOOL ERROR: File not found: A.java]");
            dld.record("read_file", new JSONObject().put("path", "B.java"));
            String note = dld.annotateOutcome("read_file", "[TOOL ERROR: File not found: B.java]");
            check(note.contains("DOOM_LOOP_DETECTED") && note.contains("write_file"),
                    "repeated missing-file reads trigger semantic doom-loop redirect");

            com.aissistant.app.runtime.DoomLoopDetector shellLoop = new com.aissistant.app.runtime.DoomLoopDetector(3);
            check(!shellLoop.record("run_shell", new JSONObject().put("command",
                    "input tap 300 2400; input text \"hello%sworld\"; input keyevent 66; screencap -p shot_15.png")).tripped,
                    "first shell input text should not trip");
            check(!shellLoop.record("run_shell", new JSONObject().put("command",
                    "tesseract shot_15.png stdout tsv")).tripped,
                    "interleaved inspection should not trip");
            com.aissistant.app.runtime.DoomLoopDetector.CheckResult secondSend = shellLoop.record("run_shell",
                    new JSONObject().put("command",
                            "input tap 300 2400; input text \"hello%sworld\"; input keyevent 66; screencap -p shot_16.png"));
            check(secondSend.tripped && secondSend.guidance.contains("would duplicate input or submission"),
                    "interleaved repeated shell input text trips on 2nd call even with incrementing screenshot name");

            // General UI hybrid tool contracts (gesture_app, type_text) & closed-loop doom guard
            String allToolsStr = AgentTools.definitions().toString();
            check(allToolsStr.contains("\"gesture_app\"") && allToolsStr.contains("\"type_text\""),
                    "gesture_app and type_text registered in schema");
            check("SYSTEM_MUTATION".equals(AgentTools.effectClass("gesture_app", "tap")),
                    "gesture_app classified as SYSTEM_MUTATION");
            check("SYSTEM_MUTATION".equals(AgentTools.effectClass("type_text", "type")),
                    "type_text classified as SYSTEM_MUTATION");
            String roTools = AgentTools.definitionsFor(
                    AgentExecutionRouter.ToolSubset.OPS, true, false,
                    AgentExecutionRouter.AgentMode.PLAN_READONLY, true, false, true).toString();
            check(!roTools.contains("\"gesture_app\"") && !roTools.contains("\"type_text\""),
                    "gesture_app and type_text blocked in PLAN_READONLY");

            com.aissistant.app.runtime.DoomLoopDetector uiTypeLoop = new com.aissistant.app.runtime.DoomLoopDetector(3);
            check(!uiTypeLoop.record("type_text", new JSONObject().put("package", "com.example.chat")
                    .put("text", "halo dunia 🚀").put("submit", true)).tripped, "first type_text allowed");
            check(!uiTypeLoop.record("take_screenshot", new JSONObject().put("grid", true)).tripped,
                    "interleaved screenshot allowed");
            check(uiTypeLoop.record("type_text", new JSONObject().put("package", "com.example.chat")
                    .put("text", "halo dunia 🚀").put("submit", true)).tripped,
                    "duplicate type_text submit trips across interleaved observation");

            com.aissistant.app.runtime.DoomLoopDetector noopLoop = new com.aissistant.app.runtime.DoomLoopDetector(3);
            noopLoop.record("gesture_app", new JSONObject().put("action", "tap").put("x", 100).put("y", 200));
            check(noopLoop.annotateOutcome("gesture_app",
                    "gesture_app package=com.example.app action=tap ok=true\nverified: screen_changed=false visual_delta=0%").isEmpty(),
                    "single no-op UI action should not trip");
            noopLoop.record("gesture_app", new JSONObject().put("action", "tap").put("x", 105).put("y", 205));
            String noopWarn = noopLoop.annotateOutcome("gesture_app",
                    "gesture_app package=com.example.app action=tap ok=true\nverified: screen_changed=false visual_delta=0%");
            check(noopWarn.contains("DOOM_LOOP_DETECTED") && noopWarn.contains("screen_changed=false"),
                    "repeated no-op UI actions with screen_changed=false trigger doom-loop warning");

            // Phase 3: PrivilegedUiProtocol request serialization, noisy response recovery & observe formatter
            JSONObject tapReq = new JSONObject(com.aissistant.app.execution.PrivilegedUiProtocol.tapRequest(420, 980, 45));
            check("tap".equals(tapReq.getString("op")) && tapReq.getInt("x") == 420 && tapReq.getInt("y") == 980,
                    "PrivilegedUiProtocol tapRequest format");
            JSONObject actReq = new JSONObject(com.aissistant.app.execution.PrivilegedUiProtocol.actRequest(
                    "com.example.chat", "0.2.1", "set_text", "halo 🚀"));
            check("act".equals(actReq.getString("op")) && "halo 🚀".equals(actReq.getString("text")),
                    "PrivilegedUiProtocol actRequest preserves Unicode/emoji");
            JSONObject noisyResp = com.aissistant.app.execution.PrivilegedUiProtocol.parseResponse(
                    "WARNING: noise before json {\"ok\":true,\"pid\":1234}");
            check(noisyResp.optBoolean("ok", false) && noisyResp.optInt("pid", 0) == 1234,
                    "PrivilegedUiProtocol parseResponse extracts JSON cleanly");
            JSONArray privNodes = new JSONArray()
                    .put(new JSONObject().put("id", "n0").put("class", "EditText").put("text", "")
                            .put("desc", "Message").put("viewId", "com.example.chat/entry")
                            .put("left", 100).put("top", 2000).put("right", 900).put("bottom", 2100)
                            .put("click", true).put("edit", true));
            com.aissistant.app.execution.PrivilegedUiProtocol.FormattedObservation formatted =
                    com.aissistant.app.execution.PrivilegedUiProtocol.formatObserveText(
                            99L, "com.example.chat", 7, 1080, 2400, privNodes);
            check(formatted.emittedCount == 1
                    && formatted.rawObserveText.contains("Privileged UiAutomation snapshot")
                    && formatted.structuredJson.contains("\"screenWidth\":1080")
                    && formatted.structuredJson.contains("com.example.chat/entry"),
                    "PrivilegedUiProtocol formatObserveText matches AgentA11y & FastUiDriver schema");
        } finally {
            deleteRecursively(tmpBase.toFile());
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        file.delete();
    }
}
