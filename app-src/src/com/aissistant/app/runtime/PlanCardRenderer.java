package com.aissistant.app.runtime;

import com.aissistant.app.data.run.Plan;
import rustanything.AissistantCoreNative;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.data.run.TaskRun;

import java.util.List;

/**
 * Renders plan state for the mobile dark-bubble chat interface:
 * 1. Live Progress Bubble (active runs): status line, collapsible completed steps, active step, remaining steps, elapsed time.
 * 2. Expandable Final Report Card (terminal runs): summary badge, step timeline, evidence citations.
 */
public final class PlanCardRenderer {

    private PlanCardRenderer() { }

    /**
     * Renders the live progress bubble during an active run.
     */
    public static String renderLiveProgress(Plan plan, long startedAtMs, long nowMs) {
        StringBuilder sb = new StringBuilder();
        long elapsedSec = Math.max(0L, (nowMs - startedAtMs) / 1000L);
        long mins = elapsedSec / 60;
        long secs = elapsedSec % 60;
        String elapsedStr = mins > 0 ? (mins + "m " + secs + "s") : (secs + "s");

        PlanStep active = plan != null ? plan.activeStep() : null;
        int total = plan != null ? plan.steps().size() : 0;
        int completedCount = 0;
        if (plan != null) {
            for (PlanStep s : plan.steps()) {
                if (PlanStep.STATUS_COMPLETED.equals(s.status())) completedCount++;
            }
        }

        int activeIndex = completedCount + (active != null ? 1 : 0);
        sb.append("⚡ **Working on step ").append(activeIndex).append(" of ").append(total)
                .append("** (").append(elapsedStr).append(" elapsed)\n");

        if (plan != null && !plan.steps().isEmpty()) {
            sb.append("\n<details><summary><b>Plan Progress (").append(completedCount).append("/").append(total).append(" completed)</b></summary>\n\n");
            for (PlanStep s : plan.steps()) {
                if (PlanStep.STATUS_COMPLETED.equals(s.status())) {
                    sb.append("  ✔ `[completed]` ").append(s.description()).append("\n");
                } else if (PlanStep.STATUS_IN_PROGRESS.equals(s.status())) {
                    sb.append("  ▶ `[active]` **").append(s.description()).append("**\n");
                } else if (PlanStep.STATUS_BLOCKED.equals(s.status())) {
                    sb.append("  ✖ `[blocked]` ").append(s.description()).append("\n");
                } else if (PlanStep.STATUS_SKIPPED.equals(s.status())) {
                    sb.append("  ↷ `[skipped]` ").append(s.description()).append("\n");
                } else {
                    sb.append("  ⏳ `[pending]` ").append(s.description()).append("\n");
                }
            }
            sb.append("\n</details>\n");
        }

        if (active != null) {
            sb.append("\n**Current Step:** ").append(active.description());
        }

        return sb.toString().trim();
    }

    /**
     * Renders the expandable final report card when a run reaches terminal state.
     * Replaces the live progress card while preserving evidence citations and activity logs.
     */
    public static String renderFinalReport(Plan plan, String outcome, long startedAtMs, long completedAtMs, List<String> evidenceCitations) {
        StringBuilder sb = new StringBuilder();
        long elapsedSec = Math.max(0L, (completedAtMs - startedAtMs) / 1000L);
        long mins = elapsedSec / 60;
        long secs = elapsedSec % 60;
        String elapsedStr = mins > 0 ? (mins + "m " + secs + "s") : (secs + "s");

        String badge = TaskRun.OUTCOME_COMPLETED.equals(outcome) ? "✅ **Task Completed**"
                : TaskRun.OUTCOME_STOPPED.equals(outcome) ? "⏹ **Task Stopped**"
                : TaskRun.OUTCOME_BLOCKED.equals(outcome) ? "⛔ **Task Blocked**"
                : "❌ **Task Failed**";

        int total = plan != null ? plan.steps().size() : 0;
        int completedCount = 0;
        if (plan != null) {
            for (PlanStep s : plan.steps()) {
                if (PlanStep.STATUS_COMPLETED.equals(s.status())) completedCount++;
            }
        }

        sb.append(badge).append(" (").append(completedCount).append("/").append(total)
                .append(" steps completed in ").append(elapsedStr).append(")\n\n");

        if (plan != null && !plan.steps().isEmpty()) {
            sb.append("<details><summary><b>Step Timeline & Outcomes</b></summary>\n\n");
            for (PlanStep s : plan.steps()) {
                String icon = PlanStep.STATUS_COMPLETED.equals(s.status()) ? "✔"
                        : PlanStep.STATUS_BLOCKED.equals(s.status()) ? "✖"
                        : PlanStep.STATUS_SKIPPED.equals(s.status()) ? "↷"
                        : "⏳";
                sb.append("- ").append(icon).append(" [").append(s.status()).append("] ").append(s.description());
                if (!s.verificationEvidenceId().isEmpty()) {
                    sb.append(" (evidence: `").append(s.verificationEvidenceId()).append("`)");
                }
                sb.append("\n");
            }
            sb.append("\n</details>\n");
        }

        if (evidenceCitations != null && !evidenceCitations.isEmpty()) {
            sb.append("\n**Evidence & Artifacts:**\n");
            for (String ev : evidenceCitations) {
                sb.append("- ").append(ev).append("\n");
            }
        }

        return sb.toString().trim();
    }

    /**
     * Renders a mobile card for REA reverse engineering findings.
     */
    public static String renderReaCard(String toolName, String target, String summary) {
        if (AissistantCoreNative.canUseNative(toolName, target, summary)) {
            return AissistantCoreNative.callString(
                    "runtime-plancard-rs", "renderReaCard", toolName, target, summary);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("🔬 **REA [").append(toolName != null ? toolName.toUpperCase() : "TOOL").append("]**");
        if (target != null && !target.isEmpty()) {
            sb.append(" `").append(target).append("`");
        }
        sb.append("\n");
        if (summary != null && !summary.isEmpty()) {
            sb.append("> ").append(summary.replace("\n", "\n> "));
        }
        return sb.toString().trim();
    }
}
