package com.aissistant.app;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.data.run.Plan;
import com.aissistant.app.data.run.ToolContract;
import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.runtime.ContextCompactor;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Phase 8 proof: reusable-memory lifecycle, bounded context pack, selective storage cleanup. */
public final class MemoryLifecycleAndStorageTest {
    private MemoryLifecycleAndStorageTest() { }

    public static void run() throws Exception {
        testReusableMemoryLifecycle();
        testContextPackIsBoundedAndContractAware();
        testSelectiveCleanupPreservesActiveAndSharedState();
        System.out.println("MemoryLifecycleAndStorageTest: PASS");
    }

    private static void testReusableMemoryLifecycle() throws Exception {
        File root = Files.createTempDirectory("memory-lifecycle-").toFile();
        AgentMemory memory = new AgentMemory(root, "active");
        memory.saveLearning("Verified tool route is available after capability validation on this device.");
        File learnings = new File(root, "agent-memory/learnings.jsonl");
        JSONObject row = new JSONObject(Files.readAllLines(learnings.toPath(), StandardCharsets.UTF_8).get(0));
        check("USER_APPROVED_LEARNING".equals(row.optString("tier")), "learning tier durable");
        check(row.optString("id").startsWith("mem_"), "learning has stable lifecycle id");
        check(memory.readLearnings().contains("EXPLICIT_SAVE_LEARNING_TOOL"), "learning exposes provenance");
        check(memory.invalidateReusableMemory(row.optString("id")), "learning invalidates by id");
        check(!memory.readLearnings().contains("Verified tool route"), "invalidated learning omitted from context");

        memory.saveDeviceFact("Accessibility is currently enabled for this device.", "ACCESSIBILITY_PROBE",
                System.currentTimeMillis() + 60_000L);
        memory.saveDeviceFact("Expired device state must not return.", "OLD_PROBE",
                System.currentTimeMillis() - 1L);
        String facts = memory.readDeviceFacts();
        check(facts.contains("Accessibility is currently enabled") && facts.contains("ACCESSIBILITY_PROBE"),
                "fresh device fact has provenance");
        check(!facts.contains("Expired device state"), "expired device fact excluded");
    }

    private static void testContextPackIsBoundedAndContractAware() throws Exception {
        List<JSONObject> messages = new ArrayList<>();
        messages.add(new JSONObject().put("role", "user").put("content", "Complete bounded task with verified result."));
        for (int i = 0; i < 12; i++) {
            messages.add(new JSONObject().put("role", "assistant").put("content", repeat('a', 1800)));
            messages.add(new JSONObject().put("role", "tool").put("content", repeat('b', 1800)));
        }
        ToolContract contract = new ToolContract("v1", "input/schema", "output/schema",
                ToolInvocation.EFFECT_WORKSPACE_MUTATION, "KEY_REQUIRED_FOR_EFFECT", "test",
                "LIVE_VALIDATION", 10_000L, 4_000, true, "Revalidate path before reuse.");
        ToolInvocation invocation = new ToolInvocation("tool-1", "agent_tool_require",
                ToolInvocation.EFFECT_WORKSPACE_MUTATION, "idemp", "require tool", "validated",
                ToolInvocation.STATE_VERIFIED, System.currentTimeMillis(), 1L, contract);
        Evidence evidence = new Evidence("e1", "probe", System.currentTimeMillis(), "hash",
                Evidence.CONFIDENCE_HIGH, 0L, Evidence.REL_OBSERVED, "validated route", "local");
        int original = ContextCompactor.calculateCharCount(messages);
        ContextCompactor.CompactionResult result = ContextCompactor.compact(messages, 9_000,
                "Complete bounded task with verified result.", Plan.empty(), Collections.singletonList(evidence),
                Collections.singletonList(invocation), "none");
        check(result.compacted && result.compactedCharCount < original, "history becomes bounded context pack");
        String checkpoint = result.compactedMessages.get(1).optString("content");
        check(checkpoint.contains("CURRENT TOOL CONTRACTS") && checkpoint.contains("agent_tool_require"),
                "context pack includes current tool contract");
        check(checkpoint.contains("e1"), "context pack includes fresh evidence handle");
        ContextCompactor.CompactionResult repeated = ContextCompactor.compact(result.compactedMessages, 9_000,
                "goal", Plan.empty(), Collections.singletonList(evidence), Collections.singletonList(invocation), "");
        check(!repeated.compacted, "bounded context does not grow every provider turn");
    }

    private static void testSelectiveCleanupPreservesActiveAndSharedState() throws Exception {
        File root = Files.createTempDirectory("storage-cleanup-").toFile();
        AgentMemory active = new AgentMemory(root, "active");
        AgentMemory historical = new AgentMemory(root, "historical");
        active.saveCheckpoint("active checkpoint");
        historical.evidence("probe", "historical evidence");
        active.saveLearning("Verified durable user learning survives historical evidence cleanup.");
        File memoryRoot = new File(root, "agent-memory");
        Files.write(new File(memoryRoot, "tool-routes.json").toPath(), "[]".getBytes(StandardCharsets.UTF_8));
        File cache = new File(root, "agent-cache");
        File exports = new File(root, "agent-exports");
        check(cache.mkdirs() && exports.mkdirs(), "test storage directories created");
        Files.write(new File(cache, "tmp").toPath(), "cache".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(exports, "run.json").toPath(), "export".getBytes(StandardCharsets.UTF_8));

        StorageMaintenance.clearHistoricalEvidence(root, "active");
        check(new File(memoryRoot, "active/checkpoint.txt").isFile(), "active task checkpoint survives cleanup");
        check(!new File(memoryRoot, "historical").exists(), "historical evidence session removed");
        check(new File(memoryRoot, "learnings.jsonl").isFile(), "durable learning survives cleanup");
        check(new File(memoryRoot, "tool-routes.json").isFile(), "shared tool registry survives cleanup");
        StorageMaintenance.clearCache(root);
        StorageMaintenance.clearSessionExports(root);
        check(!new File(root, "agent-cache").exists() && !new File(root, "agent-exports").exists(),
                "cache and staged exports clean independently");
    }

    private static String repeat(char value, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
