package com.aissistant.app.runtime;

import com.aissistant.app.AgentTools;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Pure-Java execution helpers extracted from {@code MainActivity}: bounded parallel dispatch
 * for pure read-only tool calls (preserving exact original call order) and tool-exchange-safe
 * compaction split calculation.
 */
public final class ToolBatchExecutor {

    public interface ToolInvoker {
        String invoke(String toolName, JSONObject args) throws Exception;
    }

    public static final class PrefetchBatch {
        public final String[] results;
        public final long[] durationsMs;
        public final int parallelCount;

        PrefetchBatch(String[] results, long[] durationsMs, int parallelCount) {
            this.results = results;
            this.durationsMs = durationsMs;
            this.parallelCount = parallelCount;
        }
    }

    private ToolBatchExecutor() { }

    public static PrefetchBatch prefetchReadOnly(JSONArray rawToolCalls, int plannedCount,
                                                 int maxThreads, ToolInvoker invoker) {
        int total = rawToolCalls == null ? 0 : rawToolCalls.length();
        String[] results = new String[total];
        long[] durations = new long[total];
        Arrays.fill(durations, -1L);
        if (rawToolCalls == null || invoker == null || plannedCount < 2 || total < 2) {
            return new PrefetchBatch(results, durations, 0);
        }

        int scanLimit = Math.min(total, plannedCount);
        final List<Integer> indices = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<JSONObject> argList = new ArrayList<>();
        for (int i = 0; i < scanLimit; i++) {
            JSONObject call = rawToolCalls.optJSONObject(i);
            TaskStepController.ToolValidation val = TaskStepController.validateToolCall(call);
            if (val.valid && AgentTools.isParallelSafeReadOnly(val.name)
                    && !"read_evidence".equals(val.name)
                    && !"list_evidence".equals(val.name)) {
                indices.add(i);
                names.add(val.name);
                argList.add(val.arguments);
            }
        }
        if (indices.size() < 2) {
            return new PrefetchBatch(results, durations, 0);
        }

        int workers = Math.min(Math.max(1, maxThreads), indices.size());
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<?>> futures = new ArrayList<>(indices.size());
        try {
            for (int k = 0; k < indices.size(); k++) {
                final int slot = indices.get(k);
                final String name = names.get(k);
                final JSONObject args = argList.get(k);
                futures.add(pool.submit(() -> {
                    long t0 = System.currentTimeMillis();
                    try {
                        results[slot] = invoker.invoke(name, args);
                    } catch (Exception ex) {
                        results[slot] = "[TOOL ERROR: " + ex.getMessage()
                                + "; no fallback shell execution. Correct the arguments or approach.]";
                    }
                    durations[slot] = Math.max(0L, System.currentTimeMillis() - t0);
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Throwable ignored) { }
            }
        } finally {
            pool.shutdownNow();
        }
        return new PrefetchBatch(results, durations, indices.size());
    }

    public static int findSafeCompactionSplitIndex(List<JSONObject> list, int keepRecentMin) {
        if (list == null || list.isEmpty()) return 0;
        int split = Math.max(1, list.size() - Math.max(2, keepRecentMin));
        while (split > 1 && split < list.size()) {
            JSONObject cur = list.get(split);
            if (cur != null && "tool".equals(cur.optString("role", ""))) {
                split--;
                continue;
            }
            break;
        }
        return split;
    }
}
