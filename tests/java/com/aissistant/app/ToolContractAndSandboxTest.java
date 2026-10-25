package com.aissistant.app;

import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.execution.ToolWorkspace;
import com.aissistant.app.execution.ToolSourceRegistry;
import com.aissistant.app.runtime.CommandText;
import com.aissistant.app.runtime.TaskRunPolicy;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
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
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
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
