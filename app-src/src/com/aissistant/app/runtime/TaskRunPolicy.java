package com.aissistant.app.runtime;

import com.aissistant.app.execution.ShellCommandShape;

import java.util.Locale;
import java.util.regex.Pattern;
import rustanything.AissistantCoreNative;

/** Scope hints and bounded completion review. This is not an NLP or outcome-verification oracle. */
public final class TaskRunPolicy {
    public enum Mode { INFORMATION, DIAGNOSIS, REPAIR }
    /** Bounds model turns across every task type; tool-level limits remain in RunGuard. */
    private static final int MAX_AGENT_TURNS = 128;

    private Mode mode;
    private boolean completionReviewed;
    private int observations;
    private int failures;
    /** Repair work may inspect first, but it must not stay in evidence gathering forever. */
    private int repairObservationStreak;
    private boolean repairObservationGate;
    private int actionSteps;
    private int verificationSteps;
    /** Costly or detached work needs a decision-bound plan saved during this task. */
    private boolean focusedPlan;
    private long lastProgressAt = -1;
    private String lastProgressPhase = "";
    private boolean modelProgressThisTurn;
    private long lastVisibleModelProgressAt = -1;
    private String lastVisibleModelProgress = "";
    /** Information prompts get one catalog lookup; paging an entire registry is not an answer. */
    private int informationCatalogQueries;
    private static final String LATEST = "\nLatest user request: ";

    private TaskRunPolicy(Mode mode) { this.mode = mode; }
    public static TaskRunPolicy forTask(String task) { return new TaskRunPolicy(modeOf(task)); }
    public static int maxAgentTurns() {
        return AissistantCoreNative.callInt("runtime-policy-rs", "maxAgentTurns");
    }

    public static Mode modeOf(String task) {
        return Mode.valueOf(modeNameOf(task));
    }

    public static String modeNameOf(String task) {
        return AissistantCoreNative.callString("runtime-policy-rs", "modeNameOf", task == null ? "" : task);
    }

    public static boolean isDiagnosisReport(String task) {
        if (task == null || task.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "isDiagnosisReport", task);
    }

    /** UI baseline is required for UI operations/verification, not artifact-only work. */
    public static boolean requiresUiBaselineForTask(String task) {
        if (task == null || task.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "requiresUiBaselineForTask", task);
    }

    /**
     * A shell focus dump cannot expose actionable target nodes.  Once Accessibility is ready,
     * route UI-task probes through the observation tool that can both launch and inspect target UI.
     */
    public static boolean shouldRouteUiProbeToAccessibility(String task, boolean accessibilityReady,
                                                            String action) {
        if (!accessibilityReady || task == null || action == null) return false;
        return AissistantCoreNative.callBoolean(
                "runtime-policy-rs", "shouldRouteUiProbeToAccessibility",
                task, true, action);
    }

    /** Explicit refusal/hedge phrasing in the model's own words: the only case a push-back is due. */
    public static boolean looksLikeRefusal(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return AissistantCoreNative.looksLikeRefusal(text);
    }
    public static boolean isContinuation(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "isContinuation", text);
    }
    public static boolean isShortFollowup(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "isShortFollowup", text);
    }
    public static boolean looksLikeConfirmationQuestion(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "looksLikeConfirmationQuestion", text);
    }
    public static String followup(String original, String text) {
        if (original == null || original.trim().isEmpty()) return text == null ? "" : text;
        if (text == null) return original;
        return AissistantCoreNative.callString("runtime-policy-rs", "followup", original, text);
    }

    /** Called only by worker after consuming user steering, never by UI thread. */
    public void steer(String text) {
        if (isContinuation(text)) return;
        Mode incoming = modeOf(text);
        if (incoming != Mode.INFORMATION) mode = incoming;
        completionReviewed = false;
        observations = 0;
        failures = 0;
        repairObservationStreak = 0;
        repairObservationGate = false;
        actionSteps = 0;
        verificationSteps = 0;
        focusedPlan = false;
        informationCatalogQueries = 0;
    }
    public Mode mode() { return mode; }

    /** Keep conversational questions on-device and mobile-sized instead of fetching a whole registry. */
    public String catalogDiscoveryRedirect(String toolName) {
        if (!"list_skills".equals(toolName) && !"list_capabilities".equals(toolName)) return "";
        if (mode != Mode.INFORMATION) {
            return "[RUNTIME NOT_EXECUTED: ACTION_TASK_CATALOG_BLOCKED. An active task already has a target; "
                    + "catalog browsing does not advance it and was not executed. Use current evidence to select "
                    + "one smallest concrete next action or decisive check.]";
        }
        if (informationCatalogQueries < 1) return "";
        return "[RUNTIME NOT_EXECUTED: INFORMATION_CATALOG_BOUND. One catalog page is enough for an information reply. "
                + "Answer with a compact category summary; do not page the registry or probe the device.]";
    }

    /**
     * Ordinary checkpoint notes remain useful. A costly-work plan needs facts that constrain the
     * next operation: observed state, hypothesis, decision, completion signal and next action.
     * Requiring a magic phrase such as "smaller check" made complete structured checkpoints fail
     * silently, then redirected the exact same job again.
     *
     * @return empty when the checkpoint unlocks costly work; otherwise a precise repair hint.
     */
    public String recordCheckpoint(String summary) {
        String missing = focusedPlanMissing(summary);
        if (missing.isEmpty()) {
            focusedPlan = true;
            return "";
        }
        return "[FOCUSED_PLAN_INCOMPLETE: checkpoint was stored but costly work remains locked. "
                + "Add " + missing + ", then save one revised checkpoint. Do not repeat the job first.]";
    }

    public boolean hasFocusedPlan() { return focusedPlan; }

    /**
     * Detached, long-budget, high-memory, or parallel work can hide a stalled run for minutes.
     * The check uses execution shape, so it applies across tools and task types.
     */
    public String expensiveWorkRedirect(String action) {
        if (mode == Mode.INFORMATION || focusedPlan || !requiresFocusedPlan(action)) return "";
        return "[RUNTIME NOT_EXECUTED: FOCUSED_JOB_PLAN_REQUIRED. This operation is detached or resource-heavy; "
                + "no process, file, or target state was created. "
                + "Save a checkpoint for this task with observed state, one hypothesis, exact decision, bounded "
                + "completion signal, and why a smaller check cannot answer it. Then run the narrowest operation "
                + "that resolves that decision.]";
    }

    public static boolean requiresFocusedPlan(String action) {
        if (action == null || action.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "requiresFocusedPlan", action);
    }

    /** A plan must constrain a decision, not merely contain optimistic task prose. */
    public static boolean focusedPlanDetails(String summary) {
        if (summary == null || summary.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "focusedPlanDetails", summary);
    }

    /**
     * Returns missing decision fields for a costly-work checkpoint. Accepts compact prose or
     * structured headings in English/Indonesian; task plans are data, not an exact sentence test.
     */
    public static String focusedPlanMissing(String summary) {
        return AissistantCoreNative.callString(
                "runtime-policy-rs", "focusedPlanMissing", summary == null ? "" : summary);
    }

    /**
     * Returns a compact runtime nudge when a repair keeps collecting evidence without using it.
     * It never declares the task impossible and it does not prescribe a product-specific method.
     */
    public String observe(String action, String output) {
        String a = normalize(action);
        if ((a.startsWith("list_skills") || a.startsWith("list_capabilities"))
                && mode == Mode.INFORMATION && !wasNotExecuted(output)) {
            informationCatalogQueries++;
            return "[RUNTIME INFORMATION: use this catalog slice to answer directly in compact categories. "
                    + "Do not enumerate every guide or request another catalog page.]";
        }
        if (a.startsWith("read_evidence") || a.startsWith("list_evidence") || a.startsWith("read_skill") || a.startsWith("list_skills")
                || a.startsWith("save_checkpoint") || a.startsWith("save_learning")
                || a.startsWith("read_learnings")) return "";
        String result = normalize(output);
        if (wasNotExecuted(output)) return "";
        observations++;
        if (failed(output)) failures++;
        if (mode != Mode.REPAIR || failed(output)) return "";

        String phase = phaseForAction(action);
        if (isActionPhase(phase)) {
            actionSteps++;
            repairObservationStreak = 0;
            repairObservationGate = false;
            if ("verify".equals(phase)) verificationSteps++;
            return "";
        }
        if (!isObservationPhase(phase)) return "";

        // A fresh observation after a state-changing action is the normal independent check.
        if (actionSteps > 0) {
            verificationSteps++;
            repairObservationStreak = 0;
            repairObservationGate = false;
            return "";
        }
        repairObservationStreak++;
        if (repairObservationStreak == 4) {
            return "[RUNTIME EVIDENCE-TO-ACTION REQUIRED: four observation steps produced decision material but no "
                    + "action or outcome check. State the decision-ready facts, then execute the smallest reversible "
                    + "action or decisive check. Further inspection must name the unresolved hypothesis.]";
        }
        if (repairObservationStreak >= 8) {
            repairObservationGate = true;
            return "[RUNTIME OBSERVATION GATE: eight observation steps completed without an action or outcome check. "
                    + "Further inspection is blocked until the current facts drive a preparation, action, or verification step.]";
        }
        return "";
    }

    /** Blocks only another unacted observation after the repair observation budget is exhausted. */
    public String observationRedirect(String action) {
        if (mode != Mode.REPAIR || !repairObservationGate || !isObservationPhase(phaseForAction(action))) return "";
        return "[RUNTIME NOT_EXECUTED: OBSERVATION_GATE. This inspection was not executed because eight earlier observations "
                + "have not led to an action or outcome check. Use current evidence to prepare, act, or verify; "
                + "do not add another inspection variant.]";
    }

    /** A runtime redirect produces no target side effect and must not be counted as a failed tool run. */
    public static boolean wasNotExecuted(String output) {
        if (output == null || output.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "wasNotExecuted", output);
    }

    public static boolean failed(String output) {
        if (output == null || output.trim().isEmpty()) return false;
        return AissistantCoreNative.callBoolean("runtime-policy-rs", "failed", output);
    }

    /** Once per task scope, ask model to assess evidence before accepting action-task final. */
    public String reviewBeforeFinal() {
        if (mode != Mode.REPAIR || completionReviewed) return "";
        completionReviewed = true;
        return "[COMPLETION REVIEW: compare latest requested outcome with actual tool results. There were "
                + observations + " current tool observations, including " + failures + " recognized failures; counts do not prove success. "
                + (actionSteps == 0
                ? "No preparation, action, or outcome check was recorded. If evidence supports a route, execute the smallest evidence-backed action or decisive check now; do not ask for routine permission. "
                : verificationSteps == 0
                ? "Work was attempted but no independent outcome check was recorded. Verify the requested behavior/state now before claiming completion. "
                : "If work remains within the user's request, execute the next evidence-backed action now; do not ask for routine permission. ")
                + "If complete, give result and specific post-change behavior check, distinguishing execution from verification. "
                + "If external requirement or uncertainty prevents completion, report partial/blocked honestly with evidence and minimum missing requirement. "
                + "Do not repeat ineffective work or invent verification. A final answer is appropriate when goal is met or no justified executable step remains.]";
    }

    public String systemInstruction() {
        return "TASK SCOPE HINT: " + mode + " (best-effort classification; actual user request takes precedence).\n"
                + (mode == Mode.DIAGNOSIS
                ? "Deliver cause/evidence report. Reproduce and inspect only what distinguishes plausible causes; do not turn diagnosis into repair.\n"
                : mode == Mode.REPAIR
                ? "Execute requested work and verify requested outcome. Continue routine execution steps without refusal or continuation questions. NEVER pause to ask 'mau lanjut?', 'shall I proceed?', or for confirmation. Complete the entire task autonomously.\n"
                : "Answer from evidence; do not invent a device-change task. This is a conversational information reply: "
                + "do not start with Status, DONE, BLOCKED, NEEDS_CONTEXT, review, or a task-completion label. "
                + "Answer directly first; for capability questions use a compact category overview that fits one phone screen.\n");
    }

    public void beginTurn() { modelProgressThisTurn = false; }
    public void modelProgress(long now) { lastProgressAt = now; modelProgressThisTurn = true; }
    /** Keep live status current, but persist model prose only at meaningful phase boundaries. */
    public boolean shouldShowModelProgress(String text, long now) {
        String key = normalize(text).replaceAll("\\s+", " ");
        if (key.isEmpty() || key.equals(lastVisibleModelProgress)) return false;
        boolean material = words(key, "found|verified|baseline|failed|error|blocked|stalled|completed|ready|"
                + "observed|evidence|result|hasil|ditemukan|terverifikasi|gagal|diblokir|selesai");
        long minimumGap = material ? 8_000L : 20_000L;
        if (lastVisibleModelProgressAt >= 0L && now - lastVisibleModelProgressAt < minimumGap) return false;
        lastVisibleModelProgress = key;
        lastVisibleModelProgressAt = now;
        return true;
    }
    public boolean shouldShowToolProgress(String phase, long now) {
        if (phase == null || phase.trim().isEmpty()) return false;
        boolean changed = !phase.equals(lastProgressPhase);
        // One concise explanation per phase transition. Commands inside one phase remain grouped
        // below it, so the user gets a complete narrative without command-by-command chatter.
        if (!changed) return false;
        lastProgressPhase = phase;
        lastProgressAt = now;
        return true;
    }

    private static boolean isMilestoneProgressPhase(String phase) {
        String key = phase == null ? "" : phase.toLowerCase(Locale.US);
        return key.contains("_operate") || key.contains("_change")
                || key.contains("_verify") || key.contains("_transform");
    }
    public boolean progressDue(long now) { return lastProgressAt < 0 || now - lastProgressAt >= 45000; }

    public static String toolPhase(String name) {
        return AissistantCoreNative.callString(
                "runtime-policy-rs", "toolPhase", name == null ? "" : name);
    }

    /** Broad work phases keep progress useful without coupling it to one command or product. */
    public static String shellPhase(String command) {
        if (command == null || command.trim().isEmpty()) return "shell";
        return AissistantCoreNative.callString("runtime-policy-rs", "shellPhase", command);
    }

    private static String phaseForAction(String action) {
        String low = normalize(action);
        if (low.startsWith("observe_app")) return "observe";
        if (low.startsWith("act_app") || low.startsWith("scroll_app")) return "operate";
        if (low.startsWith("read_reference")) return "inspect";
        return shellPhase(low);
    }

    private static boolean isObservationPhase(String phase) {
        return "observe".equals(phase) || "inspect".equals(phase);
    }

    private static boolean isActionPhase(String phase) {
        return "operate".equals(phase) || "transform".equals(phase)
                || "change".equals(phase) || "verify".equals(phase);
    }
    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.US).replace('\u2019', '\'').trim();
    }
    private static boolean words(String text, String alternatives) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + alternatives + ")(?![\\p{L}\\p{N}_])")
                .matcher(text).find();
    }
}
