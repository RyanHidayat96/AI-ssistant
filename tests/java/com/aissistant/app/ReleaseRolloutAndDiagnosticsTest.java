package com.aissistant.app;

import com.aissistant.app.runtime.RunActivityShadow;
import com.aissistant.app.runtime.RunActivitySummary;
import com.aissistant.app.runtime.RuntimeDiagnostics;
import org.json.JSONArray;
import org.json.JSONObject;

/** Phase 10 proof: local diagnostics stay content-free and every rollout flag has safe defaults. */
public final class ReleaseRolloutAndDiagnosticsTest {
    private ReleaseRolloutAndDiagnosticsTest() { }

    public static void run() throws Exception {
        check(ReleaseRollout.knownFlags().size() == 9, "all release paths have independent flags");
        check(ReleaseRollout.knownFlags().contains(ReleaseRollout.PROGRESSIVE_HISTORY)
                        && ReleaseRollout.knownFlags().contains(ReleaseRollout.EXPORT),
                "history and export flags remain independently reversible");
        for (String flag : ReleaseRollout.knownFlags()) {
            check(ReleaseRollout.defaultEnabled(flag), "existing deployed behavior defaults enabled: " + flag);
        }
        check(!ReleaseRollout.isKnown("unknown_flag") && !ReleaseRollout.defaultEnabled("unknown_flag"),
                "unknown release flag cannot activate code");
        ReleaseRollout.Migration migration = ReleaseRollout.migrationFrom(0);
        check(migration.changed && migration.toVersion == ReleaseRollout.CURRENT_MIGRATION_VERSION,
                "forward migration advances marker once");
        check(!ReleaseRollout.migrationFrom(migration.toVersion).changed,
                "repeat migration is idempotent");

        RuntimeDiagnostics.resetForTests();
        RuntimeDiagnostics.count("provider.retry");
        RuntimeDiagnostics.duration("tool.command", 37L);
        RuntimeDiagnostics.gauge("storage.managed_bytes", 123L);
        RuntimeDiagnostics.count("not valid / secret=abc");
        RuntimeDiagnostics.Snapshot metrics = RuntimeDiagnostics.snapshot();
        check(metrics.metric("provider.retry").count == 1L, "diagnostics count whitelisted metric only");
        check(metrics.metric("tool.command").totalMs == 37L, "diagnostics retain duration without payload");
        check(metrics.metric("storage.managed_bytes").lastValue == 123L, "diagnostics retain scalar gauge only");
        check(metrics.metrics().size() == 3, "invalid payload-like metric name rejected");

        JSONArray bubbles = new JSONArray()
                .put(new JSONObject().put("role", "agent_progress").put("text", "checked target"))
                .put(new JSONObject().put("role", "tool").put("text", "$ echo ok"));
        RunActivitySummary.Counts counts = RunActivitySummary.count(bubbles, 0, bubbles.length());
        check(RunActivityShadow.compare(bubbles, 0, bubbles.length(), counts).matches,
                "shadow projection matches raw activity without mutating it");
        RuntimeDiagnostics.Snapshot shadow = RuntimeDiagnostics.snapshot();
        check(shadow.metric("activity.shadow_match").count == 1L, "shadow parity captured locally");

        String activity = java.nio.file.Files.readString(java.nio.file.Path.of(
                "app-src/src/com/aissistant/app/MainActivity.java"));
        String store = java.nio.file.Files.readString(java.nio.file.Path.of(
                "app-src/src/com/aissistant/app/data/Store.java"));
        check(activity.contains("RuntimeDiagnostics.duration(\"tool.command\"")
                        && activity.contains("RunActivityShadow.compare")
                        && activity.contains("ReleaseRollout.PROGRESSIVE_HISTORY")
                        && activity.contains("ReleaseRollout.TOOL_REGISTRY")
                        && activity.contains("ReleaseRollout.EXPORT")
                        && activity.contains("activityUiEnabled"),
                "Android owner records redacted performance and projection health");
        check(store.contains("releaseFlagEnabled") && store.contains("migrateReleaseState"),
                "settings own per-flag rollback and forward migration marker");
        System.out.println("ReleaseRolloutAndDiagnosticsTest: PASS");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
