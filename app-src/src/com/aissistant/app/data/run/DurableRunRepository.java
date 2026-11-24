package com.aissistant.app.data.run;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Storage repository providing atomic writes, corruption recovery, schema versioning,
 * legacy migration, and bounded retention for durable task runs.
 */
public final class DurableRunRepository {

    public static final int DEFAULT_MAX_RETAINED_RUNS = 60;

    private final File runsDir;
    private final File backupDir;
    private final int maxRetainedRuns;

    public DurableRunRepository(File baseDir) {
        this(baseDir, DEFAULT_MAX_RETAINED_RUNS);
    }

    public DurableRunRepository(File baseDir, int maxRetainedRuns) {
        this.runsDir = new File(baseDir, "runs");
        this.backupDir = new File(baseDir, "runs_backup");
        this.maxRetainedRuns = Math.max(1, maxRetainedRuns);
        if (!runsDir.exists()) runsDir.mkdirs();
        if (!backupDir.exists()) backupDir.mkdirs();
    }

    public File runsDir() { return runsDir; }

    /**
     * Atomically saves a RunRecord using write-to-temp and rename, with automatic backup.
     */
    public synchronized boolean save(RunRecord record) {
        if (record == null || !validRunId(record.run().runId()) || !ensureDirectories()) return false;
        String runId = record.run().runId();
        File targetFile = fileFor(runsDir, runId, ".json");
        File backupFile = fileFor(backupDir, runId, ".bak");
        File tempFile = null;
        if (targetFile == null || backupFile == null) return false;

        try {
            tempFile = File.createTempFile("run-" + runId + "-", ".tmp", runsDir);
            writeAndSync(tempFile, record.toJson().toString(2).getBytes(StandardCharsets.UTF_8));

            // A failed backup must leave the current primary untouched.
            if (targetFile.exists() && targetFile.length() > 0) {
                if (!backupExisting(targetFile, backupFile)) return false;
            }

            moveReplacing(tempFile, targetFile);
            tempFile = null;
            pruneOldRuns();
            return true;
        } catch (Exception error) {
            return false;
        } finally {
            if (tempFile != null && tempFile.exists()) tempFile.delete();
        }
    }

    /**
     * Loads a RunRecord by ID. Automatically recovers from .bak if the primary file is corrupted.
     */
    public synchronized RunRecord load(String runId) {
        if (!validRunId(runId) || !ensureDirectories()) return null;
        File targetFile = fileFor(runsDir, runId, ".json");
        File backupFile = fileFor(backupDir, runId, ".bak");
        if (targetFile == null || backupFile == null) return null;

        RunRecord record = readRecordFromFile(targetFile);
        if (record != null) return record;

        // Corruption recovery: attempt reading backup
        if (backupFile.exists()) {
            record = readRecordFromFile(backupFile);
            if (record != null) {
                // Restore the known-good bytes directly. Do not overwrite the backup with corrupt primary bytes.
                restoreBackup(backupFile, targetFile);
                return record;
            }
        }
        return null;
    }

    /** Finds latest unfinished run for one session. Terminal records remain available by id. */
    public synchronized RunRecord loadActiveForSession(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return null;
        File[] files = runsDir.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length == 0) return null;
        Arrays.sort(files, (left, right) -> Long.compare(right.lastModified(), left.lastModified()));
        for (File file : files) {
            RunRecord candidate = readRecordFromFile(file);
            if (candidate != null && !candidate.run().isTerminal()
                    && sessionId.equals(candidate.run().sessionId())) return candidate;
        }
        return null;
    }

    /** All retained records for one chat, oldest first, for portable session export. */
    public synchronized List<RunRecord> loadForSession(String sessionId) {
        List<RunRecord> records = new ArrayList<>();
        if (sessionId == null || sessionId.trim().isEmpty()) return records;
        File[] files = runsDir.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) return records;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            RunRecord record = readRecordFromFile(file);
            if (record != null && sessionId.equals(record.run().sessionId())) records.add(record);
        }
        return records;
    }

    /**
     * Migrates legacy session bubbles into a structured RunRecord.
     * Keeps original data intact and writes a rollback-safe RunRecord.
     */
    public synchronized RunRecord migrateFromLegacySession(String sessionId, String parentMessage,
                                                           List<JSONObject> legacyBubbles) {
        if (sessionId == null || sessionId.isEmpty()) return null;
        String runId = "migrated_" + sessionId;

        long startedAt = System.currentTimeMillis();
        long endedAt = 0L;
        String outcome = TaskRun.OUTCOME_COMPLETED;
        List<RunEvent> events = new ArrayList<>();
        List<ToolInvocation> tools = new ArrayList<>();
        List<PlanStep> planSteps = new ArrayList<>();
        long seq = 1;

        if (legacyBubbles != null) {
            for (int i = 0; i < legacyBubbles.size(); i++) {
                JSONObject b = legacyBubbles.get(i);
                if (b == null) continue;
                String role = b.optString("role", "");
                String text = b.optString("text", "");
                long t = b.optLong("t", startedAt);
                if (i == 0 && t > 0) startedAt = t;
                endedAt = Math.max(endedAt, t);

                if ("user".equals(role)) {
                    events.add(new RunEvent(seq++, t, RunEvent.TYPE_RUN_STARTED, "user", text, "", RunEvent.REDACTION_CLEAN));
                } else if ("agent_progress".equals(role)) {
                    events.add(new RunEvent(seq++, t, RunEvent.TYPE_STEP_STARTED, "agent", text, "", RunEvent.REDACTION_CLEAN));
                    planSteps.add(new PlanStep("step_" + seq, text, PlanStep.STATUS_COMPLETED, t, t, ""));
                } else if ("tool".equals(role)) {
                    events.add(new RunEvent(seq++, t, RunEvent.TYPE_TOOL_RESULT, "tool", text, "", RunEvent.REDACTION_CLEAN));
                    tools.add(new ToolInvocation("tool_" + seq, "shell_legacy", ToolInvocation.EFFECT_SYSTEM_MUTATION,
                            "idemp_" + text.hashCode(), text, text, ToolInvocation.STATE_VERIFIED, t, 0L));
                } else if ("assistant".equals(role)) {
                    events.add(new RunEvent(seq++, t, RunEvent.TYPE_RUN_COMPLETED, "assistant", text, "", RunEvent.REDACTION_CLEAN));
                }
            }
        }

        TaskRun run = new TaskRun(runId, sessionId, parentMessage, TaskRun.MODE_REPAIR, startedAt, endedAt, outcome);
        Plan plan = new Plan(1, planSteps, endedAt);
        RunRecord record = new RunRecord(RunRecord.CURRENT_SCHEMA_VERSION, run, plan, events, tools,
                Collections.emptyList(), RecoveryState.empty());

        return save(record) ? record : null;
    }

    /**
     * Bounded retention: deletes older run files when run count exceeds threshold.
     */
    public synchronized void pruneOldRuns() {
        File[] files = runsDir.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length <= maxRetainedRuns) return;

        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int excess = files.length - maxRetainedRuns;
        for (int i = 0; i < excess; i++) {
            String name = files[i].getName();
            files[i].delete();
            File bak = new File(backupDir, name.replace(".json", ".bak"));
            if (bak.exists()) bak.delete();
        }
    }

    private RunRecord readRecordFromFile(File file) {
        if (!file.exists() || file.length() == 0) return null;
        try {
            FileInputStream fis = new FileInputStream(file);
            BufferedReader reader = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            reader.close();
            JSONObject json = new JSONObject(sb.toString());
            return RunRecord.fromJson(json);
        } catch (Exception error) {
            return null; // Signals corruption
        }
    }

    private boolean ensureDirectories() {
        return (runsDir.exists() || runsDir.mkdirs()) && (backupDir.exists() || backupDir.mkdirs());
    }

    public static boolean validRunId(String runId) {
        if (rustanything.AissistantCoreNative.canUseNative(runId)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "data-run-repo-rs", "validRunId", runId);
        }
        return runId != null && runId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");
    }

    private static File fileFor(File parent, String runId, String suffix) {
        if (!validRunId(runId)) return null;
        return new File(parent, runId + suffix);
    }

    private boolean backupExisting(File src, File backup) {
        File temp = null;
        try {
            temp = File.createTempFile("backup-", ".tmp", backupDir);
            copyAndSync(src, temp);
            moveReplacing(temp, backup);
            temp = null;
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (temp != null && temp.exists()) temp.delete();
        }
    }

    private void restoreBackup(File backup, File target) {
        File temp = null;
        try {
            temp = File.createTempFile("restore-", ".tmp", runsDir);
            copyAndSync(backup, temp);
            moveReplacing(temp, target);
            temp = null;
        } catch (Exception ignored) {
            // Caller can still use the valid in-memory backup record; next load retries restoration.
        } finally {
            if (temp != null && temp.exists()) temp.delete();
        }
    }

    private static void writeAndSync(File destination, byte[] bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(destination)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static void copyAndSync(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
            out.flush();
            out.getFD().sync();
        }
    }

    private static void moveReplacing(File source, File target) throws Exception {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            // Fallback never deletes target first: replace either succeeds or previous file stays intact.
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (UnsupportedOperationException ignored) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
