package com.aissistant.app;

import com.aissistant.app.data.run.RunEvent;
import com.aissistant.app.data.run.RunRecord;
import com.aissistant.app.data.run.TaskRun;
import com.aissistant.app.runtime.RunEventProjector;
import org.json.JSONObject;

/** Focused Phase 1 proof for canonical event identity, legacy reads, dedupe, and projection. */
public final class RunEventLedgerTest {
    private RunEventLedgerTest() { }

    public static void run() {
        testCanonicalRoundTrip();
        testOwnershipAndPayloadReference();
        testLegacyEventAdapter();
        testDedupeAndTerminalMonotonicity();
        testProjectionUsesStableOrdering();
        testMissingSequenceAndReplayStayStable();
        System.out.println("RunEventLedgerTest: PASS");
    }

    private static void testOwnershipAndPayloadReference() {
        RunEvent event = new RunEvent("run_ownership:e1:s1", "run_ownership", "turn_1", 1L, 1L,
                1000L, RunEvent.TYPE_ARTIFACT_PRODUCED, 3, RunEvent.VISIBILITY_VISIBLE,
                "WORKSPACE_MUTATION", "turn_1", "prior", "idempotent", "profile:work",
                "blob:sha256:abc", 0L, "tool", "artifact ready", "evidence_1", RunEvent.REDACTION_CLEAN);
        RunEvent restored = RunEvent.fromJson(event.toJson());
        check("profile:work".equals(restored.profileScope()) && "blob:sha256:abc".equals(restored.payloadRef()),
                "ownership and payload references survive canonical replay");
    }

    private static void testCanonicalRoundTrip() {
        RunEvent event = new RunEvent("run_1:e2:s3", "run_1", "turn_2", 2L, 3L,
                1000L, RunEvent.TYPE_TOOL_RESULT, 2, RunEvent.VISIBILITY_VISIBLE,
                "READ_ONLY", "tool_batch_1", "request_1", "idemp_1", 0L,
                "tool", "result", "ev_1", RunEvent.REDACTION_CLEAN);
        RunEvent restored = RunEvent.fromJson(event.toJson());
        check("run_1:e2:s3".equals(restored.eventId()), "event identity survives JSON");
        check("run_1".equals(restored.runId()) && "turn_2".equals(restored.turnId()),
                "run and turn identity survive JSON");
        check(restored.epoch() == 2L && restored.sequence() == 3L,
                "epoch and sequence survive JSON");
        check("tool_batch_1".equals(restored.correlationId()), "correlation survives JSON");
        check(RunEvent.PROFILE_SCOPE_DEVICE_DEFAULT.equals(restored.profileScope())
                        && restored.payloadRef().isEmpty(),
                "v2 events receive safe default ownership and payload reference");
    }

    private static void testLegacyEventAdapter() {
        JSONObject legacy = new JSONObject();
        legacy.put("sequence", 7L);
        legacy.put("timestamp_ms", 2000L);
        legacy.put("event_type", RunEvent.TYPE_STEP_STARTED);
        legacy.put("source", "runtime");
        legacy.put("payload_summary", "Inspect target");
        RunEvent restored = RunEvent.fromJson(legacy);
        check(restored.eventId().startsWith("legacy:7:2000:"), "legacy event receives deterministic identity");
        check(restored.payloadVersion() == 1 && restored.epoch() == 0L,
                "legacy event preserves v1 compatibility defaults");
    }

    private static void testDedupeAndTerminalMonotonicity() {
        RunRecord record = RunRecord.createNew("run_2", "session", "prompt", TaskRun.MODE_REPAIR);
        RunEvent started = event("run_2:e1:s1", 1L, RunEvent.TYPE_RUN_STARTED, "start");
        check(record.addEvent(started), "first event appends");
        check(!record.addEvent(started), "same event ID never appends twice");
        RunEvent completed = event("run_2:e1:s2", 2L, RunEvent.TYPE_RUN_COMPLETED, "complete");
        check(record.addEvent(completed), "first terminal event appends");
        check(!record.addEvent(event("run_2:e1:s3", 3L, RunEvent.TYPE_TOOL_RESULT, "late")),
                "late event cannot reopen terminal ledger");
        record.setRun(record.run().withOutcome(TaskRun.OUTCOME_COMPLETED, 3000L));
        record.setRun(record.run().withOutcome(TaskRun.OUTCOME_STOPPED, 4000L));
        check(TaskRun.OUTCOME_COMPLETED.equals(record.run().outcome()),
                "terminal task outcome is monotonic");
    }

    private static void testProjectionUsesStableOrdering() {
        RunRecord record = RunRecord.createNew("run_3", "session", "prompt", TaskRun.MODE_INFO);
        check(record.addEvent(event("run_3:e1:s2", 2L, RunEvent.TYPE_STEP_STARTED, "second")),
                "later sequence appends");
        check(record.addEvent(event("run_3:e1:s1", 1L, RunEvent.TYPE_RUN_STARTED, "first")),
                "earlier sequence appends then sorts");
        RunEventProjector.Projection projection = RunEventProjector.project(record);
        check(projection.visibleEvents().size() == 2, "visible projection includes both events");
        check("run_3:e1:s1".equals(projection.visibleEvents().get(0).eventId()),
                "projection ordering uses epoch/sequence");
        check("second".equals(projection.latestVisible().payloadSummary()),
                "projection identifies latest visible milestone");
    }

    private static void testMissingSequenceAndReplayStayStable() {
        RunRecord record = RunRecord.createNew("run_4", "session", "prompt", TaskRun.MODE_INFO);
        check(record.addEvent(event("run_4:e2:s1", 1L, RunEvent.TYPE_RUN_STARTED, "first")),
                "first epoch event appends");
        check(record.addEvent(new RunEvent("run_4:e2:s3", "run_4", "turn_1", 2L, 3L, 1003L,
                RunEvent.TYPE_STEP_STARTED, 2, RunEvent.VISIBILITY_VISIBLE, RunEvent.EFFECT_NONE,
                "", "", "", 0L, "runtime", "gap retained", "", RunEvent.REDACTION_CLEAN)),
                "missing sequence does not discard later durable event");
        String first = record.toJson().toString();
        String replay = RunRecord.fromJson(new JSONObject(first)).toJson().toString();
        check(first.equals(replay), "ledger JSON replay is byte-stable for canonical events");
        RunEventProjector.Projection projection = RunEventProjector.project(record);
        check(projection.sequence() == 3L && projection.visibleEvents().size() == 2,
                "projection exposes latest sequence without inventing missing event");
    }

    private static RunEvent event(String id, long sequence, String type, String payload) {
        return new RunEvent(id, "run", "turn_1", 1L, sequence, 1000L + sequence,
                type, 2, RunEvent.VISIBILITY_VISIBLE, RunEvent.EFFECT_NONE,
                "", "", "", 0L, "runtime", payload, "", RunEvent.REDACTION_CLEAN);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
