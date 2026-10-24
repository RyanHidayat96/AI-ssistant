package com.aissistant.app;

import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.runtime.AgentRunCoordinator;
import com.aissistant.app.runtime.CommandText;
import com.aissistant.app.runtime.RunGuard;
import com.aissistant.app.runtime.TaskRunPolicy;
import com.aissistant.app.runtime.TaskStepController;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phase 2 Exit Proof: Deterministic tests verifying the serial model and tool loop.
 *
 * Covers:
 * 1. Normal completion
 * 2. Multiple tool calls
 * 3. Malformed tool calls
 * 4. Repeat probes
 * 5. Cancellation
 * 6. Partial side effects
 * 7. Context compaction
 * 8. Terminal reports
 */
public final class DeterministicModelLoopTest {

    public static void run() throws Exception {
        testNormalCompletion();
        testMultipleToolCalls();
        testMalformedToolCalls();
        testRepeatProbes();
        testCancellation();
        testPartialSideEffects();
        testInterruptedRunRestore();
        testContextCompaction();
        testTerminalReports();
        System.out.println("DeterministicModelLoopTest: PASS");
    }

    /** 1. Normal completion without tool calls */
    private static void testNormalCompletion() throws Exception {
        TaskStepController controller = new TaskStepController();
        controller.beginTurn(1);

        String mockModelResponse = "Task analysis complete. The issue is fixed.";
        check(CommandText.extractCommands(mockModelResponse).isEmpty(), "Normal completion has no commands");

        TaskStepController.LoopTransition transition = controller.checkBudgetTransition(System.currentTimeMillis(), 1000, false);
        check(transition == TaskStepController.LoopTransition.CONTINUE, "Budget transition allows continuation or finish");

        TaskRun run = new TaskRun("run_norm", "sess_1", "explain issue", TaskRun.MODE_INFO, System.currentTimeMillis(), 0L, TaskRun.OUTCOME_RUNNING);
        TaskRun finished = run.withOutcome(TaskRun.OUTCOME_COMPLETED, System.currentTimeMillis());
        check(finished.isTerminal() && TaskRun.OUTCOME_COMPLETED.equals(finished.outcome()), "Normal completion reaches terminal COMPLETED state");
    }

    /** 2. Multiple tool calls ordered and executed sequentially */
    private static void testMultipleToolCalls() throws Exception {
        TaskStepController controller = new TaskStepController();
        controller.beginTurn(1);

        JSONArray toolCalls = new JSONArray();
        toolCalls.put(new JSONObject()
                .put("id", "call_1")
                .put("function", new JSONObject().put("name", "run_shell").put("arguments", "{\"command\":\"ls -la\"}")));
        toolCalls.put(new JSONObject()
                .put("id", "call_2")
                .put("function", new JSONObject().put("name", "read_reference").put("arguments", "{\"url\":\"https://developer.android.com\"}")));

        List<JSONObject> planned = controller.planToolBatch(toolCalls);
        check(planned.size() == 2, "Both tool calls planned in batch");

        // Execute tool 1
        TaskStepController.ToolValidation v1 = TaskStepController.validateToolCall(planned.get(0));
        check(v1.valid && "run_shell".equals(v1.name), "Tool 1 validated successfully");
        String r1 = "file1.txt\nfile2.txt";
        TaskStepController.Outcome o1 = controller.record(v1.name, v1.arguments.optString("command"), r1);
        check(controller.toolStep() == 1, "Tool step counter incremented to 1");

        // Execute tool 2
        TaskStepController.ToolValidation v2 = TaskStepController.validateToolCall(planned.get(1));
        check(v2.valid && "read_reference".equals(v2.name), "Tool 2 validated successfully");
        String r2 = "HTTP 200 Android Documentation";
        TaskStepController.Outcome o2 = controller.record(v2.name, v2.arguments.optString("url"), r2);
        check(controller.toolStep() == 2, "Tool step counter incremented to 2");
    }

    /** 3. Malformed tool calls caught safely without crash */
    private static void testMalformedToolCalls() throws Exception {
        TaskStepController controller = new TaskStepController();
        controller.beginTurn(1);

        // Missing function name
        JSONObject badCall1 = new JSONObject().put("function", new JSONObject().put("arguments", "{}"));
        TaskStepController.ToolValidation v1 = TaskStepController.validateToolCall(badCall1);
        check(!v1.valid && v1.error.contains("Missing function name"), "Catches missing function name");

        // Malformed JSON arguments
        JSONObject badCall2 = new JSONObject().put("function", new JSONObject().put("name", "run_shell").put("arguments", "NOT_JSON{{{"));
        TaskStepController.ToolValidation v2 = TaskStepController.validateToolCall(badCall2);
        check(!v2.valid && v2.error.contains("Malformed JSON arguments"), "Catches malformed JSON arguments");

        // Null function
        JSONObject badCall3 = new JSONObject().put("id", "call_3");
        TaskStepController.ToolValidation v3 = TaskStepController.validateToolCall(badCall3);
        check(!v3.valid && v3.error.contains("Missing 'function' object"), "Catches missing function object");
    }

    /** 4. Repeat probes detected and bounded by RunGuard */
    private static void testRepeatProbes() throws Exception {
        RunGuard guard = new RunGuard();
        String probeCmd = "which java";
        String emptyResult = "";

        // First probe
        guard.observe(probeCmd, emptyResult);
        check(!guard.reportOnly(), "First probe not exhausted");

        // Repeat identical probe 15 times to hit stagnation
        for (int i = 0; i < 15; i++) {
            guard.observe(probeCmd, emptyResult);
        }
        check(guard.reportOnly(), "RunGuard detects repeated stagnant probe and marks exhausted");
    }

    /** 5. Cancellation bounds future tools but preserves prior evidence */
    private static void testCancellation() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-cancel-test");
        try {
            DurableRunRepository repo = new DurableRunRepository(tempDir.toFile());
            AgentRunCoordinator coordinator = new AgentRunCoordinator();
            coordinator.attachRepository(repo);

            coordinator.begin("run_cancel", "sess_c", "Heavy decompile task", TaskRun.MODE_REPAIR, 0);

            // Tool 1 completes
            ToolInvocation inv1 = new ToolInvocation("inv_1", "run_shell", ToolInvocation.EFFECT_READ_ONLY,
                    "idemp_1", "ls", "base.apk", ToolInvocation.STATE_VERIFIED, System.currentTimeMillis(), 10L);
            coordinator.recordToolInvocation(inv1);

            // User cancels / stops
            coordinator.finish(new JSONArray(), TaskRun.OUTCOME_STOPPED);
            coordinator.updateRecovery(new RecoveryState(0L, 0, "", false, true, "", "Cancelled by user"));

            RunRecord saved = repo.load("run_cancel");
            check(saved != null, "Run record persisted on cancel");
            check(TaskRun.OUTCOME_STOPPED.equals(saved.run().outcome()), "Outcome is STOPPED");
            check(saved.toolInvocations().size() == 1, "Tool 1 result preserved despite cancellation");
            check(saved.recoveryState().isCancelled(), "RecoveryState reflects cancellation");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    /** 6. Partial side effects tracked with recovery state */
    private static void testPartialSideEffects() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-partial-test");
        try {
            DurableRunRepository repo = new DurableRunRepository(tempDir.toFile());
            AgentRunCoordinator coordinator = new AgentRunCoordinator();
            coordinator.attachRepository(repo);

            coordinator.begin("run_part", "sess_p", "Patch binary", TaskRun.MODE_REPAIR, 0);

            // Mutating Tool 1 succeeds (side effect applied)
            ToolInvocation inv1 = new ToolInvocation("inv_1", "run_shell", ToolInvocation.EFFECT_SYSTEM_MUTATION,
                    "idemp_mkdir", "mkdir -p /data/local/tmp/work", "", ToolInvocation.STATE_VERIFIED, System.currentTimeMillis(), 15L);
            coordinator.recordToolInvocation(inv1);

            // Tool 2 fails mid-batch
            ToolInvocation inv2 = new ToolInvocation("inv_2", "run_shell", ToolInvocation.EFFECT_SYSTEM_MUTATION,
                    "idemp_patch", "apply_patch", "Patch failed: chunk mismatch", ToolInvocation.STATE_FAILED, System.currentTimeMillis(), 20L);
            coordinator.recordToolInvocation(inv2);

            // Partial effect flagged in recovery state
            coordinator.updateRecovery(new RecoveryState(0L, 0, "", true, false, "reconcile_filesystem", "Patch chunk mismatch"));

            RunRecord saved = repo.load("run_part");
            check(saved.recoveryState().partialToolEffect(), "Partial tool effect is recorded in RecoveryState");
            check(saved.hasExecutedIdempotentTool("idemp_mkdir"), "Succeeded tool 1 remains verified in idempotency index");
            check(!saved.hasExecutedIdempotentTool("idemp_patch"), "Failed tool 2 is not verified in idempotency index");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    /** Process recreation restores active run, plan, controller state, and idempotency history. */
    private static void testInterruptedRunRestore() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-restore-test");
        try {
            DurableRunRepository repo = new DurableRunRepository(tempDir.toFile());
            AgentRunCoordinator original = new AgentRunCoordinator();
            original.attachRepository(repo);
            original.begin("run_restore", "sess_restore", "Repair target", TaskRun.MODE_REPAIR, 0);
            original.beginTurn(3);
            original.steps().record("observe_app", "target", "TARGET WINDOW com.example.target");
            original.persistStepState();
            original.recordToolInvocation(new ToolInvocation("call_restore", "observe_app", ToolInvocation.EFFECT_READ_ONLY,
                    "idemp_observe", "observe target", "TARGET WINDOW", ToolInvocation.STATE_VERIFIED, 1000L, 10L));

            RunRecord stored = repo.loadActiveForSession("sess_restore");
            check(stored != null, "Interrupted active run is discoverable by session");
            AgentRunCoordinator restored = new AgentRunCoordinator();
            restored.attachRepository(repo);
            restored.restore(stored, 0);
            check(restored.active(), "Restored run remains resumable");
            check(restored.steps().modelTurn() == 3, "Restored controller preserves model turn");
            check(restored.steps().toolStep() == 1, "Restored controller preserves tool step");
            check(restored.hasExecutedIdempotentTool("idemp_observe"), "Restored run preserves idempotency history");

            restored.finish(new JSONArray(), TaskRun.OUTCOME_STOPPED);
            check(repo.loadActiveForSession("sess_restore") == null, "Terminal run is not offered for automatic resume");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    /** 7. Context compaction triggered when char/token budget is exceeded */
    private static void testContextCompaction() throws Exception {
        TaskStepController controller = new TaskStepController(40, 8, 900_000L, 32_000, 50_000);

        check(!controller.isContextCompactionNeeded(30_000), "No compaction needed under 50k chars");
        check(controller.isContextCompactionNeeded(55_000), "Compaction triggered when chars exceed 50k budget");

        // Output byte truncation
        String hugeOutput = new String(new char[40_000]).replace('\0', 'A');
        String bounded = controller.boundToolOutput(hugeOutput);
        check(bounded.length() <= controller.maxOutputChars() + 200, "Tool output is bounded to maxOutputChars");
        check(bounded.contains("output truncated"), "Truncation indicator inserted");
    }

    /** 8. Terminal reports on budget exhaustion */
    private static void testTerminalReports() throws Exception {
        // Controller with max 2 iterations
        TaskStepController controller = new TaskStepController(2, 8, 900_000L, 32_000, 100_000);
        controller.beginTurn(1);
        check(controller.checkBudgetTransition(System.currentTimeMillis(), 1000, false) == TaskStepController.LoopTransition.CONTINUE,
                "Turn 1 allows continuation");

        controller.beginTurn(2);
        check(controller.checkBudgetTransition(System.currentTimeMillis(), 1000, false) == TaskStepController.LoopTransition.FINISH,
                "Turn 2 budget exhausted triggers FINISH transition for final report");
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
