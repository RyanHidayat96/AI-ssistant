package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Thin JNI facade over Rust {@code agent-domain-rs} session checkpoints, memory, and evidence. */
final class AgentMemory {
    private final String sessionDir;
    private final File dir;
    private int sequence;

    AgentMemory(File files, String session) {
        this.sessionDir = AissistantCoreNative.callString(
                "agent-domain-rs", "memorySessionDir", files.getAbsolutePath(), session);
        this.dir = new File(this.sessionDir);
    }

    String checkpoint() {
        return AissistantCoreNative.callString("agent-domain-rs", "memoryCheckpointRead", sessionDir);
    }

    String saveCheckpoint(String summary) throws Exception {
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memoryCheckpointSave", sessionDir, summary));
        throwIfFailed(res);
        return res.optString("message", "");
    }

    void saveRuntimeState(String state) throws Exception {
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memoryRuntimeStateSave", sessionDir, state));
        throwIfFailed(res);
    }

    String runtimeState() {
        return AissistantCoreNative.callString("agent-domain-rs", "memoryRuntimeStateRead", sessionDir);
    }

    void clearRuntimeState() {
        AissistantCoreNative.invoke("agent-domain-rs", "memoryRuntimeStateClear", void.class, sessionDir);
    }

    public static void validateLearningCandidate(String text) {
        try {
            JSONObject res = new JSONObject(AissistantCoreNative.callString(
                    "agent-domain-rs", "memoryValidateLearning", text));
            if (!res.optBoolean("ok", false)) {
                throw new IllegalArgumentException(res.optString("iae", "Invalid learning"));
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable ignored) { }
    }

    String saveLearning(String summary) throws Exception {
        String text = summary == null ? "" : summary.trim();
        String recJson = MemoryRecord.durableLearning(text).toJson().toString();
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memorySaveLearning", sessionDir, summary, recJson));
        throwIfFailed(res);
        return res.optString("message", "");
    }

    String saveDeviceFact(String summary, String provenance, long expiryMs) throws Exception {
        String text = summary == null ? "" : summary.trim();
        String recJson = MemoryRecord.deviceFact(text, provenance, expiryMs).toJson().toString();
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memorySaveDeviceFact", sessionDir, summary, recJson));
        throwIfFailed(res);
        return res.optString("message", "");
    }

    boolean invalidateReusableMemory(String id) throws Exception {
        return AissistantCoreNative.callBoolean(
                "agent-domain-rs", "memoryInvalidateReusable", sessionDir, id);
    }

    String readLearnings() {
        return AissistantCoreNative.callString("agent-domain-rs", "memoryReadLearnings", sessionDir);
    }

    String readDeviceFacts() {
        return AissistantCoreNative.callString("agent-domain-rs", "memoryReadDeviceFacts", sessionDir);
    }

    String evidence(String action, String output) throws Exception {
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memorySaveEvidence", sessionDir, ++sequence, action, output));
        throwIfFailed(res);
        return res.optString("id", "");
    }

    String evidencePath(String id) {
        if (id == null || !id.matches("e-[0-9]+-[0-9]+\\.txt")) return "";
        return new File(dir, id).getAbsolutePath();
    }

    static boolean isEvidenceReadAction(String action) {
        if (action == null) return false;
        String text = action.trim();
        return text.startsWith("read_evidence") || text.startsWith("list_evidence");
    }

    String listEvidence(int page) throws Exception {
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memoryListEvidence", sessionDir, page));
        throwIfFailed(res);
        return res.optString("text", "");
    }

    String readEvidence(String id, int offset) throws Exception {
        JSONObject res = new JSONObject(AissistantCoreNative.callString(
                "agent-domain-rs", "memoryReadEvidence", sessionDir, id, offset));
        throwIfFailed(res);
        return res.optString("text", "");
    }

    void clear() {
        AissistantCoreNative.invoke("agent-domain-rs", "memoryClear", void.class, sessionDir);
        sequence = 0;
    }

    static String excerpt(String text, int cap) {
        return AissistantCoreNative.callString("agent-domain-rs", "memoryExcerpt", text, cap);
    }

    static List<JSONObject> restore(JSONArray bubbles) throws Exception {
        List<JSONObject> result = new ArrayList<>();
        if (bubbles == null) return result;
        JSONArray arr = new JSONArray(AissistantCoreNative.callString(
                "agent-domain-rs", "memoryRestore", bubbles.toString()));
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj != null) result.add(obj);
        }
        return result;
    }

    private static void throwIfFailed(JSONObject res) throws IOException {
        if (res.optBoolean("ok", false)) return;
        if (res.has("iae")) throw new IllegalArgumentException(res.optString("iae"));
        throw new IOException(res.optString("io", "Memory operation failed"));
    }
}
