package com.aissistant.app;

import com.aissistant.app.data.SessionMetadata;
import com.aissistant.app.runtime.AgentRunCoordinator;
import com.aissistant.app.runtime.ComposerIntent;
import com.aissistant.app.runtime.ComposerIntentQueue;
import com.aissistant.app.runtime.TurnSnapshot;
import org.json.JSONArray;
import org.json.JSONObject;

/** Phase 7 contract: durable controls survive restart and never create duplicate user work. */
public final class ComposerIntentQueueTest {
    private ComposerIntentQueueTest() { }

    public static void run() throws Exception {
        JSONObject session = new JSONObject().put("id", "session-intents").put("bubbles", new JSONArray());
        JSONObject model = new JSONObject().put("id", "model-a").put("providerId", "provider-a");
        JSONObject snapshot = TurnSnapshot.capture(model, 2, new JSONArray().put("android-debug"),
                "/private/path", "capture.png", "@com.example.target");
        ComposerIntent send = new ComposerIntent("intent-send", "message-send", ComposerIntent.TYPE_SEND,
                "Repair target", snapshot, 100L, ComposerIntent.STATE_QUEUED);
        check(ComposerIntentQueue.enqueue(session, send), "first client message enters durable queue");
        check(!ComposerIntentQueue.enqueue(session, send), "same client message cannot enqueue twice");
        model.put("id", "changed-after-submit");
        check("model-a".equals(send.turnSnapshot().optString("model_id")), "turn snapshot is immutable copy");

        ComposerIntent dispatched = ComposerIntentQueue.dispatchNext(session);
        check(dispatched != null && ComposerIntent.STATE_DISPATCHING.equals(dispatched.state()), "coordinator claims one queued intent");
        check(ComposerIntentQueue.recoverInFlight(session) == 1, "restart returns only in-flight intent to queue");
        dispatched = ComposerIntentQueue.dispatchNext(session);
        check(dispatched != null && "message-send".equals(dispatched.clientMessageId()), "recovered queue keeps original client ID");
        check(ComposerIntentQueue.acknowledge(session, dispatched.intentId())
                        && ComposerIntentQueue.complete(session, dispatched.intentId()),
                "acknowledged intent reaches terminal state exactly once");

        ComposerIntent steerA = new ComposerIntent("intent-a", "message-a", ComposerIntent.TYPE_STEER,
                "Use observed result", snapshot, 101L, ComposerIntent.STATE_QUEUED);
        ComposerIntent steerB = new ComposerIntent("intent-b", "message-b", ComposerIntent.TYPE_STEER,
                "Then verify", snapshot, 102L, ComposerIntent.STATE_QUEUED);
        AgentRunCoordinator coordinator = new AgentRunCoordinator();
        coordinator.begin("run-intent", "session-intents", "Repair target", "REPAIR", 0);
        check(coordinator.enqueueComposerIntent(session, steerA) && coordinator.enqueueComposerIntent(session, steerB),
                "coordinator owns steering queue admission");
        check("intent-a".equals(coordinator.dispatchNextComposerIntent(session).intentId())
                        && "intent-b".equals(coordinator.dispatchNextComposerIntent(session).intentId()),
                "FIFO steering dispatch remains deterministic");
        check(coordinator.currentRecord().events().size() >= 5, "durable run records control lifecycle events");
        check(SessionMetadata.ensure(session).optJSONArray("composer_intents") != null,
                "queue persists in session metadata, outside transcript");

        JSONObject compatibilitySession = new JSONObject().put("id", "session-legacy-queue")
                .put("bubbles", new JSONArray());
        AgentRunCoordinator compatibility = new AgentRunCoordinator();
        compatibility.setQueueEnabled(false);
        compatibility.setLedgerEnabled(false);
        compatibility.begin("run-legacy-queue", "session-legacy-queue", "Repair target", "REPAIR", 0);
        ComposerIntent direct = new ComposerIntent("intent-direct", "message-direct", ComposerIntent.TYPE_SEND,
                "Direct legacy send", snapshot, 103L, ComposerIntent.STATE_QUEUED);
        check(compatibility.enqueueComposerIntent(compatibilitySession, direct)
                        && compatibility.dispatchComposerIntent(compatibilitySession, direct.intentId()) != null
                        && compatibility.completeComposerIntent(compatibilitySession, direct.intentId()),
                "queue rollback uses in-memory immediate delivery without durable queue mutation");
        check(!SessionMetadata.ensure(compatibilitySession).has("composer_intents")
                        && compatibility.currentRecord().events().isEmpty(),
                "queue and ledger rollback preserve old compatibility behavior");
        System.out.println("ComposerIntentQueueTest: PASS");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
