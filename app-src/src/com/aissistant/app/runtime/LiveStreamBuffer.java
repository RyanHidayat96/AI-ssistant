package com.aissistant.app.runtime;

import com.aissistant.app.AiClient;
import com.aissistant.app.RefusalController;
import com.aissistant.app.ui.render.CollapsibleThinkingView;

/**
 * Coordinates 60ms-throttled live streaming state (prose + thinking duration)
 * while enforcing {@link RefusalController} suppression before any text paints.
 * Pure Java so desktop host tests can verify every state transition.
 */
public final class LiveStreamBuffer {

    public static final long THROTTLE_MS = 60L;

    public enum Status {
        IDLE,
        THINKING,
        STREAMING,
        REROUTING
    }

    public static final class Snapshot {
        public final Status status;
        public final String displayContent;
        public final String displayThinking;
        public final long thinkingMs;
        public final boolean refusalSuspected;
        public final boolean shouldPaint;

        public Snapshot(Status status, String displayContent, String displayThinking,
                        long thinkingMs, boolean refusalSuspected, boolean shouldPaint) {
            this.status = status;
            this.displayContent = displayContent == null ? "" : displayContent;
            this.displayThinking = displayThinking == null ? "" : displayThinking;
            this.thinkingMs = Math.max(0L, thinkingMs);
            this.refusalSuspected = refusalSuspected;
            this.shouldPaint = shouldPaint;
        }
    }

    public static final class Result {
        public final String content;
        public final String reasoning;
        public final long thinkingMs;
        public final boolean refusalSuspected;

        public Result(String content, String reasoning, long thinkingMs, boolean refusalSuspected) {
            this.content = content == null ? "" : content;
            this.reasoning = reasoning == null ? "" : reasoning;
            this.thinkingMs = Math.max(0L, thinkingMs);
            this.refusalSuspected = refusalSuspected;
        }
    }

    private String rawContent = "";
    private String rawReasoning = "";
    private boolean refusalSuspected;
    private long thinkingStartMs;
    private long thinkingEndMs;
    private long lastEmitMs;
    private Status lastStatus = Status.IDLE;

    public synchronized void beginAttempt(long nowMs) {
        rawContent = "";
        rawReasoning = "";
        refusalSuspected = false;
        thinkingStartMs = 0L;
        thinkingEndMs = 0L;
        lastEmitMs = 0L;
        lastStatus = Status.IDLE;
    }

    public synchronized Snapshot onDelta(String cumulativeContent, String cumulativeReasoning, long nowMs) {
        String content = cumulativeContent == null ? "" : cumulativeContent;
        String reasoning = cumulativeReasoning == null ? "" : cumulativeReasoning;
        rawContent = content;
        rawReasoning = reasoning;

        String cleanContent = RefusalController.stripExecutionPrefill(content, AiClient.prefillExecutingText());
        CollapsibleThinkingView.ThinkingResult parsed =
                CollapsibleThinkingView.extractThinking(cleanContent, reasoning);
        String visible = parsed.cleanedVisibleText();
        String thoughts = parsed.thoughtText();

        boolean newlySuspected = false;
        if (!refusalSuspected && RefusalController.shouldSuspectStreamRefusal(false, visible)) {
            refusalSuspected = true;
            newlySuspected = true;
        }

        if (refusalSuspected) {
            lastStatus = Status.REROUTING;
            lastEmitMs = nowMs;
            return new Snapshot(Status.REROUTING, "", "", 0L, true, newlySuspected || lastEmitMs == 0L);
        }

        if (!thoughts.isEmpty() && thinkingStartMs == 0L) {
            thinkingStartMs = nowMs > 0L ? nowMs : 1L;
        }
        if (!visible.isEmpty() && thinkingStartMs > 0L && thinkingEndMs == 0L) {
            thinkingEndMs = nowMs >= thinkingStartMs ? nowMs : thinkingStartMs;
        }

        long elapsedThinking = 0L;
        if (thinkingStartMs > 0L) {
            long endRef = thinkingEndMs > 0L ? thinkingEndMs : nowMs;
            elapsedThinking = Math.max(0L, endRef - thinkingStartMs);
        }

        Status status;
        if (!visible.isEmpty()) {
            status = Status.STREAMING;
        } else if (!thoughts.isEmpty()) {
            status = Status.THINKING;
        } else {
            status = Status.IDLE;
        }

        boolean phaseChanged = status != lastStatus;
        boolean elapsedOk = lastEmitMs == 0L || (nowMs - lastEmitMs) >= THROTTLE_MS;
        boolean shouldPaint = status != Status.IDLE && (phaseChanged || elapsedOk);
        if (shouldPaint) {
            lastEmitMs = nowMs;
        }
        lastStatus = status;

        return new Snapshot(status, visible, thoughts, elapsedThinking, false, shouldPaint);
    }

    public synchronized String rawContent() {
        return rawContent;
    }

    public synchronized boolean isRefusalSuspected() {
        return refusalSuspected;
    }

    public synchronized Result finish(long nowMs) {
        String cleanContent = RefusalController.stripExecutionPrefill(rawContent, AiClient.prefillExecutingText());
        CollapsibleThinkingView.ThinkingResult parsed =
                CollapsibleThinkingView.extractThinking(cleanContent, rawReasoning);
        long finalThinkingMs = 0L;
        if (thinkingStartMs > 0L) {
            long endRef = thinkingEndMs > 0L ? thinkingEndMs : Math.max(nowMs, thinkingStartMs);
            finalThinkingMs = Math.max(0L, endRef - thinkingStartMs);
        }
        return new Result(parsed.cleanedVisibleText(), parsed.thoughtText(), finalThinkingMs, refusalSuspected);
    }
}
