package com.aissistant.app;

import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.runtime.AgentRunCoordinator;
import com.aissistant.app.runtime.PlanCardRenderer;
import com.aissistant.app.runtime.RunActivitySummary;
import com.aissistant.app.runtime.RunActivityTracker;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Phase 6 Exit Proof: Unit and rendering tests verifying plan invariant enforcement,
 * step status transitions, live-to-final card replacement, and preserved activity logs.
 */
public final class PlanEngineAndActivityUxTest {

    public static void run() throws Exception {
        testPlanInvariantEnforcement();
        testTerminalRunZeroActiveSteps();
        testStepStatusTransitions();
        testStructuredToolPlanUpdate();
        testActionContractPlanStep();
        testVerifiedPlanStepNeedsDurableEvidence();
        testCoordinatorPersistsPlanEvidenceToolAndRecovery();
        testStepDescriptionWordBounding();
        testLiveProgressRendering();
        testFinalReportCardRendering();
        testActivityCardMetadata();
        testPreservedActivityLogs();
        System.out.println("PlanEngineAndActivityUxTest: PASS");
    }

    /** 1. Single-active-step invariant enforcement */
    private static void testPlanInvariantEnforcement() {
        List<PlanStep> steps = new ArrayList<>();
        steps.add(new PlanStep("s1", "Extract base APK", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        steps.add(new PlanStep("s2", "Decompile bytecode with JADX", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        steps.add(new PlanStep("s3", "Apply patch to classes", PlanStep.STATUS_PENDING, 0L, 0L, ""));

        Plan plan = new Plan(1, steps, System.currentTimeMillis());
        check(plan.hasSingleActiveStepInvariant(), "Initial plan with zero active steps satisfies invariant");
        check(plan.activeStep() == null, "No active step initially");

        // Start step 1 -> step 1 is active
        long now = System.currentTimeMillis();
        Plan p2 = plan.startStep("s1", now);
        check(p2.hasSingleActiveStepInvariant(), "Plan with one active step satisfies invariant");
        check("s1".equals(p2.activeStep().id()), "Step 1 is active");

        // Start step 2 -> step 2 becomes active, step 1 is demoted to pending
        Plan p3 = p2.startStep("s2", now + 1000L);
        check(p3.hasSingleActiveStepInvariant(), "Starting step 2 demotes step 1; satisfies invariant");
        check("s2".equals(p3.activeStep().id()), "Step 2 is active");
        for (PlanStep s : p3.steps()) {
            if ("s1".equals(s.id())) check(PlanStep.STATUS_PENDING.equals(s.status()), "Step 1 was demoted to pending");
        }

        // Test normalizeSteps when raw list has multiple in_progress steps
        List<PlanStep> badRaw = new ArrayList<>();
        badRaw.add(new PlanStep("r1", "First step", PlanStep.STATUS_IN_PROGRESS, 10L, 0L, ""));
        badRaw.add(new PlanStep("r2", "Second step", PlanStep.STATUS_IN_PROGRESS, 20L, 0L, ""));
        List<PlanStep> normalized = Plan.normalizeSteps(badRaw);
        Plan normPlan = new Plan(1, normalized, now);
        check(normPlan.hasSingleActiveStepInvariant(), "Normalized plan enforces single-active-step invariant");
        check("r1".equals(normPlan.activeStep().id()), "First active step kept");
    }

    /** 2. Terminal runs have zero active steps */
    private static void testTerminalRunZeroActiveSteps() {
        List<PlanStep> steps = new ArrayList<>();
        steps.add(new PlanStep("s1", "First step", PlanStep.STATUS_COMPLETED, 10L, 20L, "ev_1"));
        steps.add(new PlanStep("s2", "Active step", PlanStep.STATUS_IN_PROGRESS, 25L, 0L, ""));
        Plan plan = new Plan(1, steps, System.currentTimeMillis());

        check(!plan.hasZeroActiveSteps(), "Plan has active step before finalization");

        // Finalize completed -> active step completed
        Plan completedPlan = plan.finalizeTerminal(System.currentTimeMillis(), TaskRun.OUTCOME_COMPLETED);
        check(completedPlan.hasZeroActiveSteps(), "Completed terminal plan has zero active steps");
        check(completedPlan.hasSingleActiveStepInvariant(), "Completed terminal plan satisfies single active invariant");

        // Finalize stopped -> active step marked blocked/stopped
        Plan stoppedPlan = plan.finalizeTerminal(System.currentTimeMillis(), TaskRun.OUTCOME_STOPPED);
        check(stoppedPlan.hasZeroActiveSteps(), "Stopped terminal plan has zero active steps");
    }

    /** 3. Step status transitions */
    private static void testStepStatusTransitions() {
        List<PlanStep> steps = new ArrayList<>();
        steps.add(new PlanStep("s1", "Extract files", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        steps.add(new PlanStep("s2", "Patch files", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        steps.add(new PlanStep("s3", "Verify files", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        Plan plan = new Plan(1, steps, System.currentTimeMillis());

        long t1 = 1000L;
        Plan p1 = plan.startStep("s1", t1);
        check(PlanStep.STATUS_IN_PROGRESS.equals(p1.steps().get(0).status()), "s1 transitioned to in_progress");

        long t2 = 2000L;
        Plan p2 = p1.completeStep("s1", "ev_extract_01", t2);
        check(PlanStep.STATUS_COMPLETED.equals(p2.steps().get(0).status()), "s1 transitioned to completed");
        check("ev_extract_01".equals(p2.steps().get(0).verificationEvidenceId()), "s1 holds evidence ID");

        Plan p3 = p2.blockStep("s2", "Missing required permission", 3000L);
        check(PlanStep.STATUS_BLOCKED.equals(p3.steps().get(1).status()), "s2 transitioned to blocked");

        Plan p4 = p3.skipStep("s3", 4000L);
        check(PlanStep.STATUS_SKIPPED.equals(p4.steps().get(2).status()), "s3 transitioned to skipped");
    }

    /** Tool updates must preserve plan invariant and reject malformed execution state. */
    private static void testStructuredToolPlanUpdate() throws Exception {
        Plan initial = Plan.empty();
        JSONArray raw = new JSONArray()
                .put(new JSONObject().put("id", "inspect").put("text", "Inspect current target state")
                        .put("status", "completed"))
                .put(new JSONObject().put("id", "repair").put("text", "Apply smallest verified repair")
                        .put("status", "in_progress"));
        Plan updated = initial.applyToolUpdate(raw, 1000L);
        check(updated.steps().size() == 2, "Tool plan stores all requested steps");
        check("repair".equals(updated.activeStep().id()), "Tool plan stores active step");
        check(updated.hasSingleActiveStepInvariant(), "Tool plan preserves one-active invariant");

        JSONArray invalid = new JSONArray()
                .put(new JSONObject().put("id", "first").put("text", "Inspect target window state")
                        .put("status", "in_progress"))
                .put(new JSONObject().put("id", "second").put("text", "Execute verified target action")
                        .put("status", "in_progress"));
        boolean rejected = false;
        try { initial.applyToolUpdate(invalid, 1000L); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Tool plan rejects multiple active steps");
    }

    private static void testActionContractPlanStep() throws Exception {
        JSONArray raw = new JSONArray().put(new JSONObject()
                .put("id", "submit").put("text", "Submit verified target change")
                .put("status", "in_progress").put("success_predicate", "Fresh target shows saved state")
                .put("effect_class", "SYSTEM_MUTATION").put("fallback_boundary", "Stop after one failed verification"));
        Plan active = Plan.empty().applyToolUpdate(raw, 1000L);
        PlanStep step = active.activeStep();
        check("Fresh target shows saved state".equals(step.successPredicate()),
                "Plan stores success predicate");
        check("SYSTEM_MUTATION".equals(step.effectClass()), "Plan stores effect class");
        check(!active.hasVerifiedSuccess(), "Active predicate is not verified");
        Plan complete = active.completeStep("submit", "ev_saved", 2000L);
        check(complete.hasVerifiedSuccess(), "Completed predicate with evidence verifies success");
        Plan restored = Plan.fromJson(complete.toJson());
        check(restored.hasVerifiedSuccess() && "Stop after one failed verification".equals(
                restored.steps().get(0).fallbackBoundary()), "Action contract survives JSON");
    }

    /** A model cannot mark a predicate complete without run-owned fresh evidence. */
    private static void testVerifiedPlanStepNeedsDurableEvidence() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("plan-contract-test").toFile();
        DurableRunRepository repository = new DurableRunRepository(root);
        AgentRunCoordinator coordinator = new AgentRunCoordinator();
        coordinator.attachRepository(repository);
        coordinator.begin("run_plan_contract", "session", "Save requested setting", TaskRun.MODE_REPAIR, 0);
        JSONArray raw = new JSONArray().put(new JSONObject()
                .put("id", "save").put("text", "Save requested setting").put("status", "in_progress")
                .put("success_predicate", "Fresh target state shows saved setting"));
        coordinator.updatePlan(coordinator.currentRecord().plan().applyToolUpdate(raw, 1000L));
        check(!coordinator.completeActivePlanStepFromEvidence("ev_missing"),
                "Plan cannot complete from unknown evidence handle");
        coordinator.recordEvidence(new Evidence("ev_saved", "observe_app", 1000L, "",
                Evidence.CONFIDENCE_HIGH, 0L, Evidence.REL_OBSERVED, "Saved setting visible", ""));
        check(coordinator.completeActivePlanStepFromEvidence("ev_saved"),
                "Fresh durable evidence completes active action contract");
        check(coordinator.currentRecord().plan().hasVerifiedSuccess(),
                "Completed action contract drives verified plan success");
        check(!coordinator.completeActivePlanStepFromEvidence("ev_saved"),
                "Completed plan step cannot be completed twice");
    }

    /** Coordinator persistence must receive all runtime facts created by a tool turn. */
    private static void testCoordinatorPersistsPlanEvidenceToolAndRecovery() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("run-coordinator-test").toFile();
        DurableRunRepository repository = new DurableRunRepository(root);
        AgentRunCoordinator coordinator = new AgentRunCoordinator();
        coordinator.attachRepository(repository);
        coordinator.begin("run_test", "session_test", "Repair target", TaskRun.MODE_REPAIR, 0);

        JSONArray steps = new JSONArray().put(new JSONObject()
                .put("id", "inspect").put("text", "Inspect current target state").put("status", "in_progress"));
        coordinator.updatePlan(coordinator.currentRecord().plan().applyToolUpdate(steps, 1000L));
        coordinator.recordEvidence(new Evidence("ev_test", "run_shell", 1000L, "", Evidence.CONFIDENCE_MEDIUM,
                0L, Evidence.REL_OBSERVED, "Observed target package", "/tmp/ev_test.txt"));
        coordinator.recordToolAttempt(new ToolInvocation("call_test", "run_shell", ToolInvocation.EFFECT_READ_ONLY,
                "idemp_test", "pm path target", "", ToolInvocation.STATE_UNVERIFIED, 1000L, 0L));
        coordinator.recordToolInvocation(new ToolInvocation("call_test", "run_shell", ToolInvocation.EFFECT_READ_ONLY,
                "idemp_test", "pm path target", "package:/target.apk", ToolInvocation.STATE_VERIFIED, 1000L, 10L));
        coordinator.updateRecovery(new RecoveryState(2000L, 0, "", false, false, "network available", "timeout"));

        RunRecord persisted = repository.load("run_test");
        check(persisted != null, "Coordinator saves active run after runtime updates");
        check("inspect".equals(persisted.plan().activeStep().id()), "Persisted run includes tool-updated plan");
        check(persisted.evidenceList().size() == 1, "Persisted run includes captured evidence");
        check(persisted.toolInvocations().size() == 1, "Persisted run includes tool invocation");
        check(persisted.recoveryState().providerWaitUntilMs() == 2000L, "Persisted run includes recovery state");

        coordinator.recordToolInvocation(new ToolInvocation("call_secret", "run_shell",
                ToolInvocation.EFFECT_READ_ONLY, "idemp_secret", "api_key=private-token-123456",
                "Authorization: Bearer private-token-123456", ToolInvocation.STATE_VERIFIED, 2000L, 1L));
        RunRecord redacted = repository.load("run_test");
        ToolInvocation secret = redacted.toolInvocations().get(1);
        check(!secret.inputsSummary().contains("private-token-123456")
                        && !secret.resultSummary().contains("private-token-123456"),
                "Durable tool record redacts credential-like values");
    }

    /** 4. Step description word-bounding */
    private static void testStepDescriptionWordBounding() {
        check(PlanStep.isStepDescriptionWordBounded("Extract base APK from target package"), "6 words is bounded");
        check(PlanStep.isStepDescriptionWordBounded("Decompile classes bytecode using JADX"), "5 words is bounded");

        check(!PlanStep.isStepDescriptionWordBounded("Done"), "1 word is below minimum");
        check(!PlanStep.isStepDescriptionWordBounded("This is an excessively long and unnecessarily verbose plan step description that keeps going on and on"),
                "17 words is above maximum");

        String normalized = PlanStep.normalizeStepDescription(
                "This is an excessively long and unnecessarily verbose plan step description", 6);
        check(normalized.split("\\s+").length == 6, "Normalized to exactly 6 words");
    }

    /** 5. Live progress bubble rendering */
    private static void testLiveProgressRendering() {
        List<PlanStep> steps = new ArrayList<>();
        steps.add(new PlanStep("s1", "Extract base APK", PlanStep.STATUS_COMPLETED, 1000L, 2000L, "ev_1"));
        steps.add(new PlanStep("s2", "Decompile bytecode with JADX", PlanStep.STATUS_IN_PROGRESS, 2000L, 0L, ""));
        steps.add(new PlanStep("s3", "Apply patch to classes", PlanStep.STATUS_PENDING, 0L, 0L, ""));
        Plan plan = new Plan(2, steps, 2500L);

        long start = 1000L;
        long now = 46000L; // 45s elapsed
        String liveCard = PlanCardRenderer.renderLiveProgress(plan, start, now);

        check(liveCard.contains("Working on step 2 of 3"), "Live status line contains step index and total");
        check(liveCard.contains("45s elapsed"), "Live status line contains elapsed time");
        check(liveCard.contains("<details><summary><b>Plan Progress (1/3 completed)</b></summary>"),
                "Collapsible progress details header present");
        check(liveCard.contains("✔ `[completed]` Extract base APK"), "Completed step formatted");
        check(liveCard.contains("▶ `[active]` **Decompile bytecode with JADX**"), "Active step formatted");
        check(liveCard.contains("⏳ `[pending]` Apply patch to classes"), "Pending step formatted");
        check(liveCard.contains("**Current Step:** Decompile bytecode with JADX"), "Active step callout present");
    }

    /** 6. Final report card rendering */
    private static void testFinalReportCardRendering() {
        List<PlanStep> steps = new ArrayList<>();
        steps.add(new PlanStep("s1", "Extract base APK", PlanStep.STATUS_COMPLETED, 1000L, 2000L, "ev_1"));
        steps.add(new PlanStep("s2", "Decompile bytecode with JADX", PlanStep.STATUS_COMPLETED, 2000L, 4000L, "ev_2"));
        steps.add(new PlanStep("s3", "Apply patch to classes", PlanStep.STATUS_COMPLETED, 4000L, 6000L, "ev_3"));
        Plan plan = new Plan(4, steps, 6000L);

        List<String> evidence = Arrays.asList(
                "/data/local/tmp/app/base.apk (SHA256: abcdef123456)",
                "/data/local/tmp/app/classes.dex (verified patch)"
        );

        String finalCard = PlanCardRenderer.renderFinalReport(
                plan, TaskRun.OUTCOME_COMPLETED, 1000L, 136000L, evidence
        );

        check(finalCard.contains("✅ **Task Completed** (3/3 steps completed in 2m 15s)"),
                "Final card header and elapsed time formatted");
        check(finalCard.contains("<details><summary><b>Step Timeline & Outcomes</b></summary>"),
                "Expandable timeline details block present");
        check(finalCard.contains("- ✔ [completed] Extract base APK (evidence: `ev_1`)"),
                "Step outcome with evidence ID citation present");
        check(finalCard.contains("evidence: `ev_2`"), "Evidence citation present");
        check(finalCard.contains("/data/local/tmp/app/base.apk"), "Artifact path present in evidence list");
    }

    /** Compact command cards expose duration/failure without rendering all raw output. */
    private static void testActivityCardMetadata() {
        JSONArray bubbles = new JSONArray();
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_TOOL).put("text", "$ build target").put("t", 1_000L));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_TOOL).put("text", "warning: cache cold").put("t", 2_000L));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_TOOL).put("text", "[exit 1]").put("t", 4_000L));
        RunActivitySummary.ToolGroup group = RunActivitySummary.toolGroup(bubbles, 0, 3);
        check(group.commands == 1 && group.outputs == 2 && group.failed && group.durationSeconds() == 3L,
                "collapsed command card keeps command count, latest outcome, failure, and duration");
        check(RunActivitySummary.warningCount(bubbles, 0, 3) == 2,
                "activity card retains warning/failure count while raw details are collapsed");
        check("1m 5s".equals(RunActivitySummary.elapsedLabel(1_000L, 66_000L, 99_000L)),
                "elapsed label freezes at terminal end time");
        check("8s".equals(RunActivitySummary.elapsedLabel(1_000L, 0L, 9_000L)),
                "elapsed label advances only for a live card");
    }

    /** 7. Preserved activity logs during card replacement */
    private static void testPreservedActivityLogs() throws Exception {
        JSONArray bubbles = new JSONArray();
        bubbles.put(new JSONObject().put("role", "user").put("text", "Decompile and patch target"));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_PROGRESS).put("text", "Starting extraction"));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_TOOL).put("text", "$ unzip base.apk"));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_PROGRESS).put("text", "Extraction complete"));
        bubbles.put(new JSONObject().put("role", RunActivitySummary.ROLE_TOOL).put("text", "$ jadx classes.dex"));

        RunActivityTracker tracker = new RunActivityTracker();
        tracker.begin(1);

        RunActivityTracker.CompletedActivity completed = tracker.finish(bubbles);
        check(completed != null, "Completed activity tracked");
        check(completed.from == 1, "From index preserved");
        check(completed.to == 5, "To index preserved");
        check(completed.counts.updates == 2, "Updates counted accurately");
        check(completed.counts.commands == 2, "Commands counted accurately");

        // Verify underlying raw bubbles were never deleted
        check(bubbles.length() == 5, "All raw bubbles preserved intact in transcript");
        check("Decompile and patch target".equals(bubbles.getJSONObject(0).getString("text")), "Original user prompt preserved");
        check("$ jadx classes.dex".equals(bubbles.getJSONObject(4).getString("text")), "Raw tool output preserved");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
