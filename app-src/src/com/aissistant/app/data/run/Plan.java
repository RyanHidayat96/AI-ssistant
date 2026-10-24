package com.aissistant.app.data.run;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ordered execution plan. Enforces the invariant that at most one step can be in_progress.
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
        List<PlanStep> out = new ArrayList<>(rawSteps.size());
        boolean activeFound = false;
        for (PlanStep s : rawSteps) {
            if (PlanStep.STATUS_IN_PROGRESS.equals(s.status())) {
                if (!activeFound) {
                    activeFound = true;
                    out.add(s);
                } else {
                    out.add(s.withStatus(PlanStep.STATUS_PENDING, s.startedAtMs(), null));
                }
            } else {
                out.add(s);
            }
        }
        return out;
    }

    public Plan finalizeTerminal(long nowMs, String outcome) {
        List<PlanStep> next = new ArrayList<>(steps.size());
        boolean completed = TaskRun.OUTCOME_COMPLETED.equals(outcome);
        for (PlanStep s : steps) {
            if (PlanStep.STATUS_IN_PROGRESS.equals(s.status())) {
                next.add(s.withStatus(completed ? PlanStep.STATUS_COMPLETED : PlanStep.STATUS_BLOCKED, nowMs, null));
            } else {
                next.add(s);
            }
        }
        return new Plan(version + 1, next, nowMs);
    }

    public boolean isTerminal() {
        if (steps.isEmpty()) return true;
        for (PlanStep step : steps) {
            if (PlanStep.STATUS_PENDING.equals(step.status()) || PlanStep.STATUS_IN_PROGRESS.equals(step.status())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Transitions a step to in_progress. Guarantees that any other in_progress step is demoted to pending.
     */
    public Plan startStep(String stepId, long nowMs) {
        List<PlanStep> next = new ArrayList<>(steps.size());
        for (PlanStep step : steps) {
            if (step.id().equals(stepId)) {
                next.add(step.withStatus(PlanStep.STATUS_IN_PROGRESS, nowMs, null));
            } else if (PlanStep.STATUS_IN_PROGRESS.equals(step.status())) {
                next.add(step.withStatus(PlanStep.STATUS_PENDING, nowMs, null));
            } else {
                next.add(step);
            }
        }
        return new Plan(version + 1, next, nowMs);
    }

    public Plan completeStep(String stepId, String evidenceId, long nowMs) {
        List<PlanStep> next = new ArrayList<>(steps.size());
        for (PlanStep step : steps) {
            if (step.id().equals(stepId)) {
                next.add(step.withStatus(PlanStep.STATUS_COMPLETED, nowMs, evidenceId));
            } else {
                next.add(step);
            }
        }
        return new Plan(version + 1, next, nowMs);
    }

    public Plan blockStep(String stepId, String reason, long nowMs) {
        List<PlanStep> next = new ArrayList<>(steps.size());
        for (PlanStep step : steps) {
            if (step.id().equals(stepId)) {
                next.add(step.withStatus(PlanStep.STATUS_BLOCKED, nowMs, reason));
            } else {
                next.add(step);
            }
        }
        return new Plan(version + 1, next, nowMs);
    }

    public Plan skipStep(String stepId, long nowMs) {
        List<PlanStep> next = new ArrayList<>(steps.size());
        for (PlanStep step : steps) {
            if (step.id().equals(stepId)) {
                next.add(step.withStatus(PlanStep.STATUS_SKIPPED, nowMs, null));
            } else {
                next.add(step);
            }
        }
        return new Plan(version + 1, next, nowMs);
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
