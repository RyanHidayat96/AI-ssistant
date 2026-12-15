package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Thin JNI facade backed by {@code aissistant-runtime} for bounded in-process health metrics.
 */
public final class RuntimeDiagnostics {
    private RuntimeDiagnostics() { }

    public static void count(String name) {
        if (name != null) NativeCore.callBoolean("runtime.diagnostics", "diagCount", name);
    }

    public static void duration(String name, long elapsedMs) {
        if (name != null) NativeCore.callBoolean("runtime.diagnostics", "diagDuration", name, elapsedMs);
    }

    public static void gauge(String name, long value) {
        if (name != null) NativeCore.callBoolean("runtime.diagnostics", "diagGauge", name, value);
    }

    public static Snapshot snapshot() {
        LinkedHashMap<String, MetricValue> copy = new LinkedHashMap<>();
        try {
            String raw = NativeCore.callString("runtime.diagnostics", "diagSnapshotJson");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "");
                if (!name.isEmpty()) {
                    copy.put(name, new MetricValue(
                            o.optLong("count", 0L),
                            o.optLong("totalMs", 0L),
                            o.optLong("maxMs", 0L),
                            o.optLong("lastValue", 0L)));
                }
            }
        } catch (Throwable ignored) { }
        return new Snapshot(copy);
    }

    /** Test seam; production code only appends redacted metric aggregates. */
    public static void resetForTests() {
        NativeCore.callBoolean("runtime.diagnostics", "diagResetForTests");
    }

    public static final class MetricValue {
        public final long count;
        public final long totalMs;
        public final long maxMs;
        public final long lastValue;

        private MetricValue(long count, long totalMs, long maxMs, long lastValue) {
            this.count = count;
            this.totalMs = totalMs;
            this.maxMs = maxMs;
            this.lastValue = lastValue;
        }
    }

    public static final class Snapshot {
        private final Map<String, MetricValue> metrics;

        private Snapshot(Map<String, MetricValue> metrics) {
            this.metrics = Collections.unmodifiableMap(metrics);
        }

        public Map<String, MetricValue> metrics() { return metrics; }

        public MetricValue metric(String name) {
            String key = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
            return metrics.get(key);
        }
    }
}
