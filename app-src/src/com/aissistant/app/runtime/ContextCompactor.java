package com.aissistant.app.runtime;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.PlanStep;
import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.data.run.ToolInvocation;
import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade over Rust {@code runtime-router-rs} context compactor & Stage-1 pruner.
 */
public final class ContextCompactor {

    public static final class CompactionResult {
        public final List<JSONObject> compactedMessages;
        public final int originalCharCount;
        public final int compactedCharCount;
        public final boolean compacted;

        public CompactionResult(List<JSONObject> compactedMessages, int originalCharCount,
                                int compactedCharCount, boolean compacted) {
            this.compactedMessages = compactedMessages;
            this.originalCharCount = originalCharCount;
            this.compactedCharCount = compactedCharCount;
            this.compacted = compacted;
        }
    }

    private ContextCompactor() { }

    public static int calculateCharCount(List<JSONObject> messages) {
        if (messages == null) return 0;
        return (int) AissistantCoreNative.callLong(
                "runtime-router-rs", "compactorCharCount", toJsonArray(messages).toString());
    }

    public static CompactionResult compact(List<JSONObject> messages, int budgetChars, String activeGoal,
                                           Plan currentPlan, List<Evidence> evidenceHandles, String currentBlocker) {
        return compact(messages, budgetChars, activeGoal, currentPlan, evidenceHandles,
                Collections.<ToolInvocation>emptyList(), currentBlocker);
    }

    public static CompactionResult compact(List<JSONObject> messages, int budgetChars, String activeGoal,
                                           Plan currentPlan, List<Evidence> evidenceHandles,
                                           List<ToolInvocation> recentToolInvocations, String currentBlocker) {
        int originalChars = localCharCount(messages);
        if (messages == null || originalChars <= budgetChars || messages.size() <= 4) {
            return new CompactionResult(messages != null ? new ArrayList<>(messages) : new ArrayList<>(),
                    originalChars, originalChars, false);
        }

        JSONObject payload = new JSONObject();
        try {
            payload.put("messages", toJsonArray(messages));
            payload.put("originalCharCount", originalChars);
            payload.put("budgetChars", budgetChars);
            payload.put("activeGoal", activeGoal == null ? "" : activeGoal);
            if (currentPlan != null && !currentPlan.steps().isEmpty()) {
                JSONObject pObj = new JSONObject();
                pObj.put("version", currentPlan.version());
                JSONArray st = new JSONArray();
                for (PlanStep s : currentPlan.steps()) {
                    st.put(new JSONObject().put("id", s.id()).put("status", s.status()).put("description", s.description()));
                }
                pObj.put("steps", st);
                payload.put("plan", pObj);
            }
            if (evidenceHandles != null && !evidenceHandles.isEmpty()) {
                long now = System.currentTimeMillis();
                JSONArray evArr = new JSONArray();
                for (Evidence ev : evidenceHandles) {
                    if (ev == null) continue;
                    evArr.put(new JSONObject()
                            .put("evidenceId", ev.evidenceId())
                            .put("relation", ev.relation())
                            .put("source", ev.source())
                            .put("contentSnippet", ev.contentSnippet())
                            .put("verified", ev.isVerified())
                            .put("expired", ev.isExpired(now)));
                }
                payload.put("evidence", evArr);
            }
            if (recentToolInvocations != null && !recentToolInvocations.isEmpty()) {
                JSONArray invArr = new JSONArray();
                for (ToolInvocation inv : recentToolInvocations) {
                    if (inv == null) continue;
                    ToolContract c = inv.contract();
                    invArr.put(new JSONObject()
                            .put("toolId", inv.toolId())
                            .put("effectClass", inv.effectClass())
                            .put("verificationState", inv.verificationState())
                            .put("executedAtMs", inv.executedAtMs())
                            .put("inputSchemaRef", c.inputSchemaRef())
                            .put("outputSchemaRef", c.outputSchemaRef())
                            .put("evidenceRequired", c.evidenceRequired())
                            .put("remediation", c.remediation()));
                }
                payload.put("toolInvocations", invArr);
            }
            payload.put("currentBlocker", currentBlocker == null ? "" : currentBlocker);

            String raw = AissistantCoreNative.callString(
                    "runtime-router-rs", "compactorCompact", payload.toString());
            JSONObject res = new JSONObject(raw);
            if (!res.optBoolean("compacted", false)) {
                return new CompactionResult(new ArrayList<>(messages), originalChars, originalChars, false);
            }

            List<JSONObject> compacted = new ArrayList<>();
            int firstIdx = res.optInt("firstUserIndex", -1);
            if (firstIdx >= 0 && firstIdx < messages.size() && messages.get(firstIdx) != null) {
                compacted.add(messages.get(firstIdx));
            }
            JSONObject cpMsg = new JSONObject();
            cpMsg.put("role", "user");
            cpMsg.put("content", res.optString("checkpointText", ""));
            compacted.add(cpMsg);

            JSONArray suffix = res.optJSONArray("suffixIndices");
            if (suffix != null) {
                for (int i = 0; i < suffix.length(); i++) {
                    int idx = suffix.optInt(i, -1);
                    if (idx >= 0 && idx < messages.size() && messages.get(idx) != null) {
                        compacted.add(messages.get(idx));
                    }
                }
            }
            int compactedChars = localCharCount(compacted);
            return new CompactionResult(compacted, originalChars, compactedChars, true);
        } catch (Throwable e) {
            return new CompactionResult(new ArrayList<>(messages), originalChars, originalChars, false);
        }
    }

    public static int pruneOldToolOutputs(List<JSONObject> messages, int protectRecentChars) {
        if (messages == null || messages.size() <= 4) {
            return 0;
        }
        String raw = AissistantCoreNative.callString(
                "runtime-router-rs", "compactorPrune",
                toJsonArray(messages).toString(), protectRecentChars);
        try {
            JSONObject res = new JSONObject(raw);
            JSONArray updates = res.optJSONArray("updates");
            int applied = 0;
            if (updates != null) {
                for (int i = 0; i < updates.length(); i++) {
                    JSONObject u = updates.optJSONObject(i);
                    if (u == null) continue;
                    int idx = u.optInt("index", -1);
                    if (idx >= 0 && idx < messages.size() && messages.get(idx) != null) {
                        messages.get(idx).put("content", u.optString("content", ""));
                        applied++;
                    }
                }
            }
            return applied;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static JSONArray toJsonArray(List<JSONObject> messages) {
        JSONArray arr = new JSONArray();
        for (JSONObject m : messages) {
            arr.put(m != null ? m : JSONObject.NULL);
        }
        return arr;
    }

    private static int localCharCount(List<JSONObject> messages) {
        if (messages == null) return 0;
        int total = 0;
        for (JSONObject m : messages) {
            if (m != null) total += m.toString().length();
        }
        return total;
    }
}
