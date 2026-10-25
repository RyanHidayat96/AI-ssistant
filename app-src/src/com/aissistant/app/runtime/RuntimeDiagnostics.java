package com.aissistant.app.runtime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Small in-process health ledger. It records only whitelisted metric names, counts, and elapsed
 * time; prompts, command text, provider bodies, paths, keys, and model output never enter it.
 */
public final class RuntimeDiagnostics {
    private static final int MAX_METRICS = 48;
    private static final Map<String, Metric> METRICS = new LinkedHashMap<>();

    private RuntimeDiagnostics() { }

    public static synchronized void count(String name) {
        Metric metric = get(name);
        if (metric != null) metric.count++;
    }

    public static synchronized void duration(String name, long elapsedMs) {
        Metric metric = get(name);
        if (metric == null) return;
        metric.count++;
        metric.totalMs += Math.max(0L, elapsedMs);
        metric.maxMs = Math.max(metric.maxMs, Math.max(0L, elapsedMs));
    }

    /** Current bounded gauge such as managed local storage bytes; values carry no content. */
    public static synchronized void gauge(String name, long value) {
        Metric metric = get(name);
        if (metric == null) return;
        metric.lastValue = Math.max(0L, value);
    }

    public static synchronized Snapshot snapshot() {
        LinkedHashMap<String, MetricValue> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Metric> entry : METRICS.entrySet()) {
            Metric value = entry.getValue();
            copy.put(entry.getKey(), new MetricValue(value.count, value.totalMs, value.maxMs, value.lastValue));
        }
        return new Snapshot(copy);
    }

    /** Test seam; production code only appends redacted metric aggregates. */
    public static synchronized void resetForTests() { METRICS.clear(); }

    private static Metric get(String name) {
        String key = safeName(name);
        if (key.isEmpty()) return null;
        Metric existing = METRICS.get(key);
        if (existing != null) return existing;
        if (METRICS.size() >= MAX_METRICS) return null;
        Metric created = new Metric();
        METRICS.put(key, created);
        return created;
    }

    private static String safeName(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
        return key.matches("[a-z][a-z0-9_.-]{0,63}") ? key : "";
    }

    private static final class Metric {
        long count;
        long totalMs;
        long maxMs;
        long lastValue;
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
        public MetricValue metric(String name) { return metrics.get(safeName(name)); }
    }
}
