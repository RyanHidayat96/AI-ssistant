package com.aissistant.app.data.run;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ordered execution plan backed by Rust {@code data-domain-rs} validation and state transitions.
 */
public final class Plan {

    private final int version;
    private final List<PlanStep> steps;
    private final long updatedAtMs;

    public Plan(int version, List<PlanStep> steps, long updatedAtMs) {
        this.version = Math.max(1, version);
        this.steps = steps == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(steps));
        this.updatedAtMs = updatedAtMs > 0 ? updatedAtMs : System.currentTimeMillis();
    }

    public static Plan empty() {
        return new Plan(1, Collections.emptyList(), System.currentTimeMillis());
    }

    public int version() { return version; }
    public List<PlanStep> steps() { return steps; }
    public long updatedAtMs() { return updatedAtMs; }

    public PlanStep activeStep() {
        for (PlanStep step : steps) {
            if (PlanStep.STATUS_IN_PROGRESS.equals(step.status())) return step;
        }
        return null;
    }

    public boolean hasSingleActiveStepInvariant() {
        int activeCount = 0;
        for (PlanStep s : steps) {
            if (PlanStep.STATUS_IN_PROGRESS.equals(s.status())) activeCount++;
        }
        return activeCount <= 1;
    }

    public boolean hasZeroActiveSteps() {
        for (PlanStep s : steps) {
            if (PlanStep.STATUS_IN_PROGRESS.equals(s.status())) return false;
        }
        return true;
    }

    public static List<PlanStep> normalizeSteps(List<PlanStep> rawSteps) {
        if (rawSteps == null) return Collections.emptyList();
        JSONArray in = new JSONArray();
        for (PlanStep s : rawSteps) {
            if (s != null) in.put(s.toJson());
        }
        return parseSteps(AissistantCoreNative.callString(
                "data-domain-rs", "planNormalizeSteps", in.toString()));
    }

    public Plan applyToolUpdate(JSONArray rawSteps, long nowMs) {
        String resRaw = AissistantCoreNative.callString(
                "data-domain-rs", "planApplyToolUpdate",
                toJson().toString(), rawSteps == null ? "null" : rawSteps.toString(), nowMs);
        try {
            JSONObject res = new JSONObject(resRaw);
            if (!res.optBoolean("ok", false)) {
                throw new IllegalArgumentException(res.optString("iae", "Invalid plan update"));
            }
            return fromJson(res.optJSONObject("plan"));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalArgumentException("Invalid plan update", e);
        }
    }

    public Plan finalizeTerminal(long nowMs, String outcome) {
        return transitionJson(AissistantCoreNative.callString(
                "data-domain-rs", "planFinalizeTerminal",
                toJson().toString(), nowMs, outcome == null ? "" : outcome));
    }

    public boolean isTerminal() {
        return AissistantCoreNative.callBoolean(
                "data-domain-rs", "planIsTerminal", toJson().toString());
    }

    public boolean hasVerifiedSuccess() {
        return AissistantCoreNative.callBoolean(
                "data-domain-rs", "planHasVerifiedSuccess", toJson().toString());
    }

    public Plan startStep(String stepId, long nowMs) {
        return transitionStep("start", stepId, null, nowMs);
    }

    public Plan completeStep(String stepId, String evidenceId, long nowMs) {
        return transitionStep("complete", stepId, evidenceId, nowMs);
    }

    public Plan blockStep(String stepId, String reason, long nowMs) {
        return transitionStep("block", stepId, reason, nowMs);
    }

    public Plan skipStep(String stepId, long nowMs) {
        return transitionStep("skip", stepId, null, nowMs);
    }

    private Plan transitionStep(String op, String stepId, String evOrReason, long nowMs) {
        return transitionJson(AissistantCoreNative.callString(
                "data-domain-rs", "planTransitionStep",
                toJson().toString(), op, stepId == null ? "" : stepId, evOrReason, nowMs));
    }

    private Plan transitionJson(String raw) {
        try {
            return fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return this;
        }
    }

    private static List<PlanStep> parseSteps(String raw) {
        List<PlanStep> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(PlanStep.fromJson(o));
            }
        } catch (Throwable ignored) { }
        return list;
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("version", version);
            json.put("updated_at_ms", updatedAtMs);
            JSONArray arr = new JSONArray();
            for (PlanStep step : steps) {
                arr.put(step.toJson());
            }
            json.put("steps", arr);
        } catch (JSONException ignored) { }
        return json;
    }

    public static Plan fromJson(JSONObject json) {
        if (json == null) return empty();
        int ver = json.optInt("version", 1);
        long updated = json.optLong("updated_at_ms", System.currentTimeMillis());
        JSONArray arr = json.optJSONArray("steps");
        List<PlanStep> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(PlanStep.fromJson(o));
            }
        }
        return new Plan(ver, list, updated);
    }
}
