package com.aissistant.app.ui.overlay;

import com.aissistant.app.ui.theme.AppTheme;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * State coordinator and geometry model for the Android Floating Task Bubble:
 * Enables background multitasking (monitoring agent runs, shell output, and tool progress
 * while user operates other applications) with smooth edge-snapping and mini-card presentation.
 */
public final class FloatingTaskBubble {

    public static final String STATE_IDLE = "IDLE";
    public static final String STATE_WORKING = "WORKING";
    public static final String STATE_WAITING_APPROVAL = "WAITING_APPROVAL";
    public static final String STATE_STOPPED = "STOPPED";
    public static final String STATE_COMPLETED = "COMPLETED";

    public static final String ACTION_EXPAND = "expand";
    public static final String ACTION_COLLAPSE = "collapse";
    public static final String ACTION_OPEN_APP = "open_app";
    public static final String ACTION_STOP = "stop";

    public static final int BUBBLE_SIZE_DP = 56;
    public static final int MINI_CARD_WIDTH_DP = 260;
    public static final int MINI_CARD_MAX_HEIGHT_DP = 180;

    public static final class Position {
        public final int x;
        public final int y;
        public final boolean isAttachedToRight;

        public Position(int x, int y, boolean isAttachedToRight) {
            this.x = x;
            this.y = y;
            this.isAttachedToRight = isAttachedToRight;
        }
    }

    private String state = STATE_IDLE;
    private int x = 0;
    private int y = 200;
    private boolean isAttachedToRight = true;
    private boolean isExpanded = false;
    private String stepProgress = "";
    private String latestCommand = "";
    private long startedAtMs = 0L;

    public FloatingTaskBubble() { }

    public synchronized String state() {
        return state;
    }

    public synchronized void setState(String newState) {
        if (newState != null && !newState.isEmpty()) {
            this.state = newState;
        }
    }

    public synchronized Position position() {
        return new Position(x, y, isAttachedToRight);
    }

    public synchronized boolean isExpanded() {
        return isExpanded;
    }

    public synchronized void setExpanded(boolean expanded) {
        this.isExpanded = expanded;
    }

    public synchronized String stepProgress() {
        return stepProgress;
    }

    public synchronized String latestCommand() {
        return latestCommand;
    }

    public synchronized long startedAtMs() {
        return startedAtMs;
    }

    public synchronized void updateTask(String stepProgress, String latestCommand) {
        this.stepProgress = stepProgress == null ? "" : stepProgress.trim();
        this.latestCommand = latestCommand == null ? "" : latestCommand.trim();
        if (this.startedAtMs <= 0L) {
            this.startedAtMs = System.currentTimeMillis();
        }
        this.state = STATE_WORKING;
    }

    public synchronized void resetTask() {
        this.state = STATE_IDLE;
        this.stepProgress = "";
        this.latestCommand = "";
        this.startedAtMs = 0L;
        this.isExpanded = false;
    }

    /**
     * Calculates magnetic edge-snapping coordinates for the floating bubble.
     * Snaps to either the left or right edge of the screen, clamping y within screen bounds.
     */
    public synchronized Position snapToEdge(int currentX, int currentY, int screenWidth, int screenHeight, int topMargin, int bottomMargin) {
        int midPoint = screenWidth / 2;
        boolean attachRight = currentX >= midPoint;
        int targetX = attachRight ? (screenWidth - BUBBLE_SIZE_DP) : 0;

        int minY = Math.max(0, topMargin);
        int maxY = Math.max(minY, screenHeight - bottomMargin - BUBBLE_SIZE_DP);
        int targetY = Math.max(minY, Math.min(currentY, maxY));

        this.x = targetX;
        this.y = targetY;
        this.isAttachedToRight = attachRight;

        return new Position(targetX, targetY, attachRight);
    }

    /**
     * Formats status summary line for the mini-card.
     */
    public synchronized String miniCardStatusText(long nowMs) {
        long elapsedSec = startedAtMs > 0 ? Math.max(0L, (nowMs - startedAtMs) / 1000L) : 0L;
        long mins = elapsedSec / 60;
        long secs = elapsedSec % 60;
        String elapsedStr = mins > 0 ? (mins + "m " + secs + "s") : (secs + "s");

        String indicator = STATE_WORKING.equals(state) ? "⚡" : (STATE_COMPLETED.equals(state) ? "✔" : "⏹");
        return indicator + " " + (stepProgress.isEmpty() ? state : stepProgress) + " (" + elapsedStr + ")";
    }

    public int badgeColor() {
        if (STATE_WORKING.equals(state)) return AppTheme.COLOR_ACCENT_BRAND;
        if (STATE_WAITING_APPROVAL.equals(state)) return AppTheme.COLOR_ACCENT_WARNING;
        if (STATE_COMPLETED.equals(state)) return AppTheme.COLOR_ACCENT_CYAN;
        return AppTheme.COLOR_TEXT_MUTED;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state);
            o.put("x", x);
            o.put("y", y);
            o.put("attached_right", isAttachedToRight);
            o.put("is_expanded", isExpanded);
            o.put("step_progress", stepProgress);
            o.put("latest_command", latestCommand);
            o.put("started_at_ms", startedAtMs);
        } catch (JSONException ignored) { }
        return o;
    }
}
