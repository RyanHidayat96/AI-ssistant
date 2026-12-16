package com.aissistant.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Versioned rollout catalog. Flag values are owned by Store; this class owns valid names/defaults. */
public final class ReleaseRollout {
    public static final int CURRENT_MIGRATION_VERSION = 1;
    public static final String LEDGER = "runtime_ledger_v2";
    public static final String PROGRESSIVE_HISTORY = "runtime_progressive_history_v2";
    public static final String ACTIVITY_UI = "runtime_activity_ui_v2";
    public static final String QUEUE = "runtime_queue_v2";
    public static final String CONTEXT = "runtime_context_v2";
    public static final String TOOL_REGISTRY = "runtime_tool_registry_v2";
    public static final String TARGET_LEASE = "runtime_target_lease_v2";
    public static final String EXPORT = "runtime_export_v2";
    public static final String DIAGNOSTICS = "runtime_diagnostics_v2";

    private static final Set<String> KNOWN = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            LEDGER, PROGRESSIVE_HISTORY, ACTIVITY_UI, QUEUE, CONTEXT, TOOL_REGISTRY, TARGET_LEASE,
            EXPORT, DIAGNOSTICS
    )));

    private ReleaseRollout() { }

    public static Set<String> knownFlags() { return KNOWN; }
    public static boolean isKnown(String name) {
        if (name == null) return false;
        return com.aissistant.core.NativeCore.callBoolean("platform.rollout", "isKnown", name);
    }
    /** Existing behavior is already deployed; flags default enabled and allow per-device rollback. */
    public static boolean defaultEnabled(String name) {
        if (name == null) return false;
        return com.aissistant.core.NativeCore.callBoolean("platform.rollout", "defaultEnabled", name);
    }

    public static Migration migrationFrom(int persistedVersion) {
        int from = Math.max(0, persistedVersion);
        return new Migration(from, Math.max(from, CURRENT_MIGRATION_VERSION), from < CURRENT_MIGRATION_VERSION);
    }

    public static final class Migration {
        public final int fromVersion;
        public final int toVersion;
        public final boolean changed;

        private Migration(int fromVersion, int toVersion, boolean changed) {
            this.fromVersion = fromVersion;
            this.toVersion = toVersion;
            this.changed = changed;
        }
    }
}
