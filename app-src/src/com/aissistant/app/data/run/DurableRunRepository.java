package com.aissistant.app.data.run;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Storage repository providing atomic writes, corruption recovery, schema versioning,
 * legacy migration, and bounded retention for durable task runs, backed by Rust {@code data.run_repo}.
 */
public final class DurableRunRepository {

    public static final int DEFAULT_MAX_RETAINED_RUNS = 60;

    private final File baseDir;
    private final File runsDir;
    private final File backupDir;
    private final int maxRetainedRuns;

    public DurableRunRepository(File baseDir) {
        this(baseDir, DEFAULT_MAX_RETAINED_RUNS);
    }

    public DurableRunRepository(File baseDir, int maxRetainedRuns) {
        this.baseDir = baseDir;
        this.runsDir = new File(baseDir, "runs");
        this.backupDir = new File(baseDir, "runs_backup");
        this.maxRetainedRuns = Math.max(1, maxRetainedRuns);
        if (!runsDir.exists()) runsDir.mkdirs();
        if (!backupDir.exists()) backupDir.mkdirs();
    }

    public File runsDir() { return runsDir; }
    public File baseDir() { return baseDir; }
    public int maxRetainedRuns() { return maxRetainedRuns; }

    /** Atomically saves a RunRecord using write-to-temp and rename, with automatic backup. */
    public synchronized boolean save(RunRecord record) {
        if (record == null || baseDir == null) return false;
        return NativeCore.callBoolean(
                "data.run_repo", "save",
                baseDir.getAbsolutePath(),
                maxRetainedRuns,
                record.run().runId(),
                record.toJson().toString());
    }

    /** Loads a RunRecord by ID. Automatically recovers from .bak if the primary file is corrupted. */
    public synchronized RunRecord load(String runId) {
        if (baseDir == null || runId == null || runId.isEmpty()) return null;
        String raw = NativeCore.callString(
                "data.run_repo", "load", baseDir.getAbsolutePath(), runId);
        return parseRecord(raw);
    }

    /** Finds latest unfinished run for one session. Terminal records remain available by id. */
    public synchronized RunRecord loadActiveForSession(String sessionId) {
        if (baseDir == null || sessionId == null || sessionId.trim().isEmpty()) return null;
        String raw = NativeCore.callString(
                "data.run_repo", "loadActiveForSession",
                baseDir.getAbsolutePath(), sessionId);
        return parseRecord(raw);
    }

    /** All retained records for one chat, oldest first, for portable session export. */
    public synchronized List<RunRecord> loadForSession(String sessionId) {
        List<RunRecord> records = new ArrayList<>();
        if (baseDir == null || sessionId == null || sessionId.trim().isEmpty()) return records;
        String raw = NativeCore.callString(
                "data.run_repo", "loadForSession",
                baseDir.getAbsolutePath(), sessionId);
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) records.add(RunRecord.fromJson(o));
            }
        } catch (Throwable ignored) { }
        return records;
    }

    /** Migrates legacy session bubbles into a structured RunRecord and persists it atomically. */
    public synchronized RunRecord migrateFromLegacySession(String sessionId, String parentMessage,
                                                           List<JSONObject> legacyBubbles) {
        if (baseDir == null || sessionId == null || sessionId.isEmpty()) return null;
        JSONArray bubbles = new JSONArray();
        if (legacyBubbles != null) {
            for (JSONObject b : legacyBubbles) {
                if (b != null) bubbles.put(b);
            }
        }
        String raw = NativeCore.callString(
                "data.run_repo", "migrateFromLegacySession",
                baseDir.getAbsolutePath(),
                maxRetainedRuns,
                sessionId,
                parentMessage == null ? "" : parentMessage,
                bubbles.toString(),
                System.currentTimeMillis());
        return parseRecord(raw);
    }

    /** Bounded retention: deletes older run files when run count exceeds threshold. */
    public synchronized void pruneOldRuns() {
        if (baseDir == null) return;
        NativeCore.callBoolean(
                "data.run_repo", "pruneOldRuns",
                baseDir.getAbsolutePath(), maxRetainedRuns);
    }

    public static boolean validRunId(String runId) {
        if (runId == null || runId.isEmpty()) return false;
        return NativeCore.callBoolean("data.run_repo", "validRunId", runId);
    }

    private static RunRecord parseRecord(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return RunRecord.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }
}
