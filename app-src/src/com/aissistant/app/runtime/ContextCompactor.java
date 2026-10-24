package com.aissistant.app.runtime;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages model context compaction under budget pressure.
 * Retains active user goal, current plan state, decisive facts, and evidence handles,
 * while dropping completed sub-turn chatter and intermediate tool outputs.
 */
public final class ContextCompactor {

    public static final class CompactionResult {
        public final List<JSONObject> compactedMessages;
        public final int originalCharCount;
        public final int compactedCharCount;
        public final boolean compacted;

        public CompactionResult(List<JSONObject> compactedMessages, int originalCharCount, int compactedCharCount, boolean compacted) {
            this.compactedMessages = compactedMessages;
            this.originalCharCount = originalCharCount;
            this.compactedCharCount = compactedCharCount;
            this.compacted = compacted;
        }
    }

    private ContextCompactor() { }

    public static int calculateCharCount(List<JSONObject> messages) {
        if (messages == null) return 0;
        int total = 0;
        for (JSONObject m : messages) {
            if (m != null) total += m.toString().length();
        }
        return total;
    }

    /**
     * Compacts message history when char count exceeds budget.
     * Preserves:
     * - First user message (original goal)
     * - Latest user message (active steering)
     * - A structured summary checkpoint containing current plan, decisive evidence handles, and blockers
     * - Most recent active turn messages
     */
    public static CompactionResult compact(List<JSONObject> messages, int budgetChars, String activeGoal,
                                           Plan currentPlan, List<Evidence> evidenceHandles, String currentBlocker) {
        int originalChars = calculateCharCount(messages);
        if (originalChars <= budgetChars || messages == null || messages.size() <= 4) {
            return new CompactionResult(messages != null ? new ArrayList<>(messages) : new ArrayList<>(), originalChars, originalChars, false);
        }

        // Build structured compaction checkpoint
        StringBuilder checkpoint = new StringBuilder();
        checkpoint.append("[CONTEXT COMPACTION CHECKPOINT]\n");
        if (activeGoal != null && !activeGoal.trim().isEmpty()) {
            checkpoint.append("ACTIVE GOAL: ").append(activeGoal.trim()).append("\n");
        }
        if (currentPlan != null && !currentPlan.steps().isEmpty()) {
            checkpoint.append("CURRENT PLAN (version ").append(currentPlan.version()).append("):\n");
            for (PlanStep s : currentPlan.steps()) {
                checkpoint.append("  - [").append(s.status()).append("] ").append(s.id()).append(": ").append(s.description()).append("\n");
            }
        }
        if (evidenceHandles != null && !evidenceHandles.isEmpty()) {
            checkpoint.append("DECISIVE EVIDENCE HANDLES:\n");
            int count = 0;
            for (Evidence ev : evidenceHandles) {
                if (ev.isVerified()) {
                    checkpoint.append("  * ").append(ev.evidenceId()).append(" (").append(ev.relation()).append("): ")
                            .append(ev.contentSnippet().isEmpty() ? ev.source() : Evidence.boundedSnippet(ev.contentSnippet(), 100))
                            .append("\n");
                    if (++count >= 10) break;
                }
            }
        }
        if (currentBlocker != null && !currentBlocker.trim().isEmpty()) {
            checkpoint.append("CURRENT BLOCKER: ").append(currentBlocker.trim()).append("\n");
        }
        checkpoint.append("NOTE: Intermediate sub-turn chatter was dropped to stay within context budget. Use saved evidence IDs to retrieve prior details.");

        List<JSONObject> compacted = new ArrayList<>();

        // 1. First user message (original goal)
        JSONObject firstUserMsg = null;
        for (JSONObject m : messages) {
            if ("user".equals(m.optString("role"))) {
                firstUserMsg = m;
                break;
            }
        }
        if (firstUserMsg != null) {
            compacted.add(firstUserMsg);
        }

        // 2. Insert compaction checkpoint as a user-role context anchor
        try {
            JSONObject cpMsg = new JSONObject();
            cpMsg.put("role", "user");
            cpMsg.put("content", checkpoint.toString());
            compacted.add(cpMsg);
        } catch (Exception ignored) { }

        // 3. Keep recent turn messages (last 4 messages)
        int keepRecentCount = Math.min(4, messages.size());
        int startIndex = messages.size() - keepRecentCount;
        for (int i = startIndex; i < messages.size(); i++) {
            JSONObject m = messages.get(i);
            if (m != firstUserMsg) {
                compacted.add(m);
            }
        }

        int compactedChars = calculateCharCount(compacted);
        return new CompactionResult(compacted, originalChars, compactedChars, true);
    }
}
