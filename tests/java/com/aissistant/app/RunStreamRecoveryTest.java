package com.aissistant.app;

import com.aissistant.app.data.run.DurableRunRepository;
import com.aissistant.app.data.run.RecoveryState;
import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.runtime.AgentRunCoordinator;
import com.aissistant.app.runtime.RunStreamCursor;
import org.json.JSONObject;

/** Phase 2 proof for stream cursor, gap recovery, and persisted runtime state. */
public final class RunStreamRecoveryTest {
    private RunStreamRecoveryTest() { }

    public static void run() throws Exception {
        testCursorRules();
        testRecoveryStateCompatibility();
        testCoordinatorGapRecoveryPersists();
        System.out.println("RunStreamRecoveryTest: PASS");
    }

    private static void testCursorRules() {
        RunStreamCursor cursor = new RunStreamCursor(1L, 1L);
        check(cursor.observe(1L, 1L) == RunStreamCursor.Disposition.DUPLICATE,
                "already acknowledged event is duplicate");
        check(cursor.observe(1L, 3L) == RunStreamCursor.Disposition.GAP,
                "missing sequence is a gap");
        check(cursor.expectedSequence() == 2L, "gap does not advance acknowledgement");
        check(cursor.observe(1L, 2L) == RunStreamCursor.Disposition.ACCEPTED,
                "expected sequence is accepted");
        check(cursor.observe(1L, 3L) == RunStreamCursor.Disposition.ACCEPTED,
                "replayed missing tail is then accepted");
        check(cursor.observe(0L, 1L) == RunStreamCursor.Disposition.STALE_EPOCH,
                "older epoch is stale");
        check(cursor.observe(2L, 2L) == RunStreamCursor.Disposition.GAP,
                "new epoch must begin at sequence one");
        check(cursor.observe(2L, 1L) == RunStreamCursor.Disposition.ACCEPTED,
                "new epoch begins at sequence one");
    }

    private static void testRecoveryStateCompatibility() {
        JSONObject legacy = new JSONObject();
        legacy.put("provider_wait_until_ms", 5L);
        RecoveryState restored = RecoveryState.fromJson(legacy);
        check(RecoveryState.RUN_STATE_RUNNING.equals(restored.runState()),
                "legacy recovery defaults to running state");
        RecoveryState waiting = restored.withProviderWait(50L, "offline")
                .withRuntime(RecoveryState.RUN_STATE_WAITING_PROVIDER, RecoveryState.PROVIDER_WAITING,
                        3L, 7L, "before_model_request");
        RecoveryState roundTrip = RecoveryState.fromJson(waiting.toJson());
        check(roundTrip.streamEpoch() == 3L && roundTrip.lastAcknowledgedSequence() == 7L,
                "stream cursor persists in recovery state");
        check(RecoveryState.RUN_STATE_WAITING_PROVIDER.equals(roundTrip.runState()),
                "run lifecycle persists in recovery state");
    }

    private static void testCoordinatorGapRecoveryPersists() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("stream-recovery").toFile();
        try {
            DurableRunRepository repository = new DurableRunRepository(root);
            AgentRunCoordinator coordinator = new AgentRunCoordinator();
            coordinator.attachRepository(repository);
            coordinator.begin("run_stream", "session", "prompt", TaskRun.MODE_INFO, 0);

            RunStreamCursor.Disposition gap = coordinator.ingestStreamEvent(event("run_stream:e1:s3", 3L, "late"));
            check(gap == RunStreamCursor.Disposition.GAP, "coordinator reports stream gap");
            check(RecoveryState.RUN_STATE_RECOVERING.equals(coordinator.lifecycleState()),
                    "gap changes lifecycle to recovering");
            RunRecord storedGap = repository.load("run_stream");
            check(storedGap != null && storedGap.recoveryState().lastAcknowledgedSequence() == 1L,
                    "gap keeps last acknowledged sequence durable");

            check(coordinator.ingestStreamEvent(event("run_stream:e1:s2", 2L, "middle"))
                            == RunStreamCursor.Disposition.ACCEPTED,
                    "replay from expected sequence is accepted");
            check(coordinator.ingestStreamEvent(event("run_stream:e1:s3", 3L, "late"))
                            == RunStreamCursor.Disposition.ACCEPTED,
                    "gap tail is accepted after replay");
            RunRecord restored = repository.load("run_stream");
            check(restored.recoveryState().lastAcknowledgedSequence() == 3L,
                    "recovered acknowledgement persists");
            check(RecoveryState.RUN_STATE_RUNNING.equals(restored.recoveryState().runState()),
                    "successful replay returns lifecycle to running");
        } finally {
            delete(root);
        }
    }

    private static RunEvent event(String eventId, long sequence, String text) {
        return new RunEvent(eventId, "run_stream", "turn_1", 1L, sequence, 1000L + sequence,
                RunEvent.TYPE_STEP_STARTED, 2, RunEvent.VISIBILITY_VISIBLE, RunEvent.EFFECT_NONE,
                "", "", "", 0L, "provider", text, "", RunEvent.REDACTION_CLEAN);
    }

    private static void delete(java.io.File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            java.io.File[] children = file.listFiles();
            if (children != null) for (java.io.File child : children) delete(child);
        }
        file.delete();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
