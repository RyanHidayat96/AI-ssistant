package com.aissistant.app.runtime;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.data.run.ToolInvocation;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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
        return compact(messages, budgetChars, activeGoal, currentPlan, evidenceHandles,
                Collections.<ToolInvocation>emptyList(), currentBlocker);
    }

    /**
     * Builds a bounded context pack from durable state. Raw outputs stay addressable through the
     * event/evidence stores; this packet carries only decision-changing state into next model turn.
     */
    public static CompactionResult compact(List<JSONObject> messages, int budgetChars, String activeGoal,
                                           Plan currentPlan, List<Evidence> evidenceHandles,
                                           List<ToolInvocation> recentToolInvocations, String currentBlocker) {
        int originalChars = calculateCharCount(messages);
        if (originalChars <= budgetChars || messages == null || messages.size() <= 4) {
            return new CompactionResult(messages != null ? new ArrayList<>(messages) : new ArrayList<>(), originalChars, originalChars, false);
        }

        // Build structured compaction checkpoint
        StringBuilder checkpoint = new StringBuilder();
        checkpoint.append("[CONTEXT COMPACTION CHECKPOINT]\n");
        if (activeGoal != null && !activeGoal.trim().isEmpty()) {
            checkpoint.append("ACTIVE GOAL: ").append(bound(activeGoal.trim(), 900)).append("\n");
        }
        if (currentPlan != null && !currentPlan.steps().isEmpty()) {
            checkpoint.append("CURRENT PLAN (version ").append(currentPlan.version()).append("):\n");
            int count = 0;
            for (PlanStep s : currentPlan.steps()) {
                checkpoint.append("  - [").append(s.status()).append("] ").append(s.id()).append(": ")
                        .append(bound(s.description(), 180)).append("\n");
                if (++count >= 7) break;
            }
        }
        appendToolContracts(checkpoint, recentToolInvocations);
        if (evidenceHandles != null && !evidenceHandles.isEmpty()) {
            checkpoint.append("DECISIVE EVIDENCE HANDLES:\n");
            int count = 0;
            for (Evidence ev : evidenceHandles) {
                if (ev.isVerified() && !ev.isExpired(System.currentTimeMillis())) {
                    checkpoint.append("  * ").append(ev.evidenceId()).append(" (").append(ev.relation()).append("): ")
                            .append(ev.contentSnippet().isEmpty() ? ev.source() : Evidence.boundedSnippet(ev.contentSnippet(), 140))
                            .append("\n");
                    if (++count >= 8) break;
                }
            }
        }
        if (currentBlocker != null && !currentBlocker.trim().isEmpty()) {
            checkpoint.append("CURRENT BLOCKER: ").append(bound(currentBlocker.trim(), 480)).append("\n");
        }
        checkpoint.append("NOTE: Intermediate sub-turn chatter was dropped to stay within context budget. Use saved evidence IDs to retrieve prior details.");
        // Prevent stacked compaction checkpoints from causing infinite re-compaction loops.
        int checkpointCap = Math.max(900, Math.min(6000, budgetChars / 2));
        String checkpointText = bound(checkpoint.toString(), checkpointCap);

        List<JSONObject> compacted = new ArrayList<>();

        // 1. First user message (original user goal, skipping any earlier compaction checkpoint)
        JSONObject firstUserMsg = null;
        for (JSONObject m : messages) {
            if (m != null && "user".equals(m.optString("role"))
                    && !m.optString("content", "").startsWith("[CONTEXT COMPACTION CHECKPOINT]")) {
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
            cpMsg.put("content", checkpointText);
            compacted.add(cpMsg);
        } catch (Exception ignored) { }

        // 3. Keep a protocol-complete suffix. A retained tool result always carries its matching
        // assistant tool-call message; drop stale prior compaction checkpoints.
        int startIndex = recentProtocolStart(messages);
        for (int i = startIndex; i < messages.size(); i++) {
            JSONObject m = messages.get(i);
            if (m != null && m != firstUserMsg
                    && !m.optString("content", "").startsWith("[CONTEXT COMPACTION CHECKPOINT]")) {
                compacted.add(m);
            }
        }

        int compactedChars = calculateCharCount(compacted);
        return new CompactionResult(compacted, originalChars, compactedChars, true);
    }

    /**
     * Stage 1 OpenCode-style pruning: sweeps backward over history, protecting the
     * most recent protectRecentChars of content and pruning older bulky tool outputs
     * into tiny stubs before triggering full compaction.
     */
    public static int pruneOldToolOutputs(List<JSONObject> messages, int protectRecentChars) {
        if (messages == null || messages.size() <= 4) {
            return 0;
        }
        int keepBudget = Math.max(1500, protectRecentChars);
        int seenRecentChars = 0;
        int prunedCount = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            JSONObject m = messages.get(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            String content = m.optString("content", "");
            int msgChars = m.toString().length();
            if ("system".equals(role) || "[CONTEXT COMPACTION CHECKPOINT]".equals(content)
                    || content.startsWith("[CONTEXT COMPACTION CHECKPOINT]")) {
                continue;
            }
            boolean isToolResult = "tool".equals(role)
                    || ("user".equals(role) && content.startsWith("TOOL OUTPUT:"));
            if (!isToolResult) {
                seenRecentChars += msgChars;
                continue;
            }
            if (seenRecentChars < keepBudget) {
                seenRecentChars += msgChars;
                continue;
            }
            if (content.length() <= 240 || content.startsWith("[Old tool output pruned")) {
                continue;
            }
            String snippet = content.substring(0, Math.min(100, content.length())).replace('\n', ' ').trim();
            String stub = "[Old tool output pruned (" + content.length()
                    + " chars); preview: " + snippet + "...]";
            try {
                m.put("content", stub);
                prunedCount++;
            } catch (Exception ignored) { }
        }
        return prunedCount;
    }

    private static void appendToolContracts(StringBuilder checkpoint, List<ToolInvocation> invocations) {
        if (invocations == null || invocations.isEmpty()) return;
        ArrayList<ToolInvocation> rows = new ArrayList<>(invocations);
        Collections.sort(rows, new Comparator<ToolInvocation>() {
            @Override public int compare(ToolInvocation a, ToolInvocation b) {
                return Long.compare(b.executedAtMs(), a.executedAtMs());
            }
        });
        checkpoint.append("CURRENT TOOL CONTRACTS (revalidate availability before reuse):\n");
        int count = 0;
        for (ToolInvocation invocation : rows) {
            if (invocation == null) continue;
            com.aissistant.app.data.run.ToolContract contract = invocation.contract();
            checkpoint.append("  * ").append(bound(invocation.toolId(), 80)).append(" [")
                    .append(invocation.effectClass()).append(", ").append(invocation.verificationState())
                    .append("] input=").append(bound(contract.inputSchemaRef(), 80))
                    .append(" output=").append(bound(contract.outputSchemaRef(), 80))
                    .append(contract.evidenceRequired() ? " evidence-required" : "")
                    .append(contract.remediation().isEmpty() ? "" : " remediation=" + bound(contract.remediation(), 180))
                    .append("\n");
            if (++count >= 4) break;
        }
    }

    private static int recentProtocolStart(List<JSONObject> messages) {
        int size = messages.size();
        int fallback = Math.max(0, size - 4);
        // If tail has tool results, retain assistant that declared them and all following tools.
        for (int i = size - 1; i >= 0; i--) {
            JSONObject candidate = messages.get(i);
            if (candidate != null && "assistant".equals(candidate.optString("role"))
                    && candidate.optJSONArray("tool_calls") != null) {
                boolean hasFollowingTool = i + 1 < size
                        && "tool".equals(messages.get(i + 1).optString("role"));
                if (hasFollowingTool) return i;
                break;
            }
        }
        return fallback;
    }

    private static String bound(String value, int cap) {
        if (value == null) return "";
        if (value.length() <= cap) return value;
        return value.substring(0, Math.max(0, cap - 48))
                + "\n[... compacted; original remains in local event/evidence history ...]";
    }
}
