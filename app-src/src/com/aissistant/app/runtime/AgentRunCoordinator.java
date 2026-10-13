package com.aissistant.app.runtime;

import org.json.JSONArray;

/**
 * Owns lifecycle state shared by an agent run and its continuation.
 *
 * <p>Android/UI code decides how a run starts and executes tools. This class owns only
 * durable-in-memory lifecycle facts: the transient transcript span and the ordered task-step
 * controller. A continuation keeps both objects; a new task replaces both.</p>
 */
public final class AgentRunCoordinator {
    private final RunActivityTracker activity = new RunActivityTracker();
    private TaskStepController steps = new TaskStepController();
    private boolean active;

    /** Starts a new logical task. It must be called after its user bubble is appended. */
    public synchronized void begin(int bubbleCount) {
        activity.begin(bubbleCount);
        steps = new TaskStepController();
        active = true;
    }

    /** Reuses one logical task across a short in-run user steering continuation. */
    public synchronized boolean resume() {
        return active;
    }

    /** Begins one model turn without exposing mutable lifecycle internals to UI code. */
    public synchronized TaskStepController beginTurn(int turn) {
        steps.beginTurn(turn);
        return steps;
    }

    public synchronized TaskStepController steps() { return steps; }
    public synchronized boolean active() { return active; }
    public synchronized int activityStart() { return active ? activity.start() : -1; }

    /** Ends once; the returned range lets the renderer hide only transient activity. */
    public synchronized RunActivityTracker.CompletedActivity finish(JSONArray bubbles) {
        active = false;
        return activity.finish(bubbles);
    }

    /** Clears all task-local lifecycle state after branch replacement or session reset. */
    public synchronized void reset() {
        activity.reset();
        steps = new TaskStepController();
        active = false;
    }
}
