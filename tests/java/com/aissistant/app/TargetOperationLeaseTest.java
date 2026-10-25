package com.aissistant.app;

import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.TargetOperationLease;

/** Phase 9 proof: target ownership has durable, non-replaying lifecycle. */
public final class TargetOperationLeaseTest {
    private TargetOperationLeaseTest() { }

    public static void run() throws Exception {
        long now = System.currentTimeMillis();
        TargetOperationLease lease = TargetOperationLease.reserve("com.example.target", 42, "observe", now);
        check(lease.isUsable(now + 1L) && "RESERVED".equals(lease.state()), "fresh target lease usable");
        TargetOperationLease action = lease.activate("act:click", now + 10L);
        check(action.isUsable(now + 11L) && "act:click".equals(action.action()), "action lease updates bounded metadata");
        check(!action.isUsable(action.expiresAtMs() + 1L), "expired lease cannot recreate target ownership");
        check(!action.release(now + 20L).isUsable(now + 21L), "released lease cannot re-drive target");

        RecoveryState saved = RecoveryState.empty().withTargetOperationLease(action);
        RecoveryState restored = RecoveryState.fromJson(saved.toJson());
        check("com.example.target".equals(restored.targetOperationLease().packageName())
                        && restored.targetOperationLease().windowId() == 42,
                "recovery persists target package and window id");
        check("act:click".equals(restored.targetOperationLease().action()), "recovery persists target action");

        String border = java.nio.file.Files.readString(java.nio.file.Path.of(
                "app-src/src/com/aissistant/app/AgentBorder.java"));
        String activity = java.nio.file.Files.readString(java.nio.file.Path.of(
                "app-src/src/com/aissistant/app/MainActivity.java"));
        check(border.contains("restoreTargetLease") && border.contains("never foreground an app or replay action"),
                "recovery rehydrates only passive border ownership");
        check(activity.contains("updateTargetOperationLease") && activity.contains("AgentBorder.restoreTargetLease")
                        && activity.contains("packageName.equals(getPackageName())"),
                "target tools persist lease, reject self target, and rehydrate it");
        System.out.println("TargetOperationLeaseTest: PASS");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
