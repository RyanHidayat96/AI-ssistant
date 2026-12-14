package com.aissistant.app.runtime;

import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Thin JNI handle facade over Rust {@code runtime-orchestrator-rs} throttled stream buffer.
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

    private final long nativeHandle = NativeCore.callLong(
            "runtime.orchestrator", "streamBufferNew");

    public synchronized void beginAttempt(long nowMs) {
        NativeCore.invoke(
                "runtime.orchestrator", "streamBufferBeginAttempt", void.class, nativeHandle, nowMs);
    }

    public synchronized Snapshot onDelta(String cumulativeContent, String cumulativeReasoning, long nowMs) {
        String raw = NativeCore.callString(
                "runtime.orchestrator", "streamBufferOnDelta",
                nativeHandle, cumulativeContent, cumulativeReasoning, nowMs);
        try {
            JSONObject o = new JSONObject(raw);
            return new Snapshot(
                    Status.valueOf(o.optString("status", "IDLE")),
                    o.optString("displayContent", ""),
                    o.optString("displayThinking", ""),
                    o.optLong("thinkingMs", 0L),
                    o.optBoolean("refusalSuspected", false),
                    o.optBoolean("shouldPaint", false));
        } catch (Throwable ignored) {
            return new Snapshot(Status.IDLE, "", "", 0L, false, false);
        }
    }

    public synchronized String rawContent() {
        return NativeCore.callString(
                "runtime.orchestrator", "streamBufferRawContent", nativeHandle);
    }

    public synchronized boolean isRefusalSuspected() {
        return NativeCore.callBoolean(
                "runtime.orchestrator", "streamBufferIsRefusalSuspected", nativeHandle);
    }

    public synchronized Result finish(long nowMs) {
        String raw = NativeCore.callString(
                "runtime.orchestrator", "streamBufferFinish", nativeHandle, nowMs);
        try {
            JSONObject o = new JSONObject(raw);
            return new Result(
                    o.optString("content", ""),
                    o.optString("reasoning", ""),
                    o.optLong("thinkingMs", 0L),
                    o.optBoolean("refusalSuspected", false));
        } catch (Throwable ignored) {
            return new Result("", "", 0L, false);
        }
    }
}
