package com.aissistant.app.local;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java CPU topology probe and {@code llama-server} argument builder backed by Rust
 * {@code aissistant-data}. Contains zero {@code android.*} dependencies for JVM testability.
 */
public final class LocalHardwareProfile {

    public static final String DEFAULT_KV_CACHE_TYPE = "q8_0";

    public static final class Plan {
        public final int decodeThreads;
        public final int batchThreads;
        public final String decodeCpuMask;
        public final String batchCpuMask;
        public final int perfCores;
        public final int totalCores;
        public final String summary;

        public Plan(int decodeThreads, int batchThreads, String decodeCpuMask,
                    String batchCpuMask, int perfCores, int totalCores, String summary) {
            this.decodeThreads = Math.max(1, decodeThreads);
            this.batchThreads = Math.max(this.decodeThreads, batchThreads);
            this.decodeCpuMask = decodeCpuMask == null ? "" : decodeCpuMask.trim();
            this.batchCpuMask = batchCpuMask == null ? "" : batchCpuMask.trim();
            this.perfCores = Math.max(0, perfCores);
            this.totalCores = Math.max(0, totalCores);
            this.summary = summary == null ? "auto" : summary;
        }
    }

    private static volatile Plan cached;

    private LocalHardwareProfile() { }

    public static Plan detect() {
        Plan cur = cached;
        if (cur != null) return cur;
        List<Long> freqs = readMaxFreqsKhz();
        Plan plan;
        if (freqs.isEmpty()) {
            int cpus = Math.max(1, Runtime.getRuntime().availableProcessors());
            int d = LocalModelCatalog.recommendedThreads(cpus);
            int b = Math.max(d, LocalModelCatalog.recommendedBatchThreads(cpus));
            plan = new Plan(d, b, "", "", 0, cpus, cpus + " cores (fallback)");
        } else {
            plan = planFromMaxFreqKhz(freqs);
        }
        cached = plan;
        return plan;
    }

    public static Plan planFromMaxFreqKhz(List<Long> maxKhz) {
        JSONArray arr = new JSONArray();
        if (maxKhz != null) {
            for (Long v : maxKhz) {
                arr.put(v == null ? 0L : Math.max(0L, v));
            }
        }
        try {
            String raw = NativeCore.callString("data.local_models", "computeCpuTopologyPlan", arr.toString());
            if (raw != null && !raw.isEmpty()) {
                JSONObject obj = new JSONObject(raw);
                return new Plan(
                        obj.optInt("decodeThreads", 4),
                        obj.optInt("batchThreads", 6),
                        obj.optString("decodeCpuMask", ""),
                        obj.optString("batchCpuMask", ""),
                        obj.optInt("perfCores", 0),
                        obj.optInt("totalCores", arr.length()),
                        obj.optString("summary", "auto"));
            }
        } catch (Throwable ignored) { }
        int cpus = Math.max(1, arr.length() > 0 ? arr.length() : Runtime.getRuntime().availableProcessors());
        int d = LocalModelCatalog.recommendedThreads(cpus);
        int b = Math.max(d, LocalModelCatalog.recommendedBatchThreads(cpus));
        return new Plan(d, b, "", "", 0, cpus, cpus + " cores");
    }

    public static String resolveEffectiveCpuMask(int userThreads, Plan hw) {
        if (hw == null || hw.decodeCpuMask.isEmpty()) return "";
        if (userThreads <= 0) return hw.decodeCpuMask;
        if (hw.perfCores > 0 && userThreads <= hw.perfCores) return hw.decodeCpuMask;
        return "";
    }

    public static List<String> buildLlamaServerArgs(
            String binPath, String modelPath, int port, String token,
            int ctxSize, int threads, int batchThreads, boolean useJinja,
            String cpuMask, String batchCpuMask, String kvCacheTypeK, String kvCacheTypeV) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binPath);
        cmd.add("--model");
        cmd.add(modelPath);
        cmd.add("--host");
        cmd.add("127.0.0.1");
        cmd.add("--port");
        cmd.add(String.valueOf(port));
        cmd.add("--api-key");
        cmd.add(token);
        cmd.add("--ctx-size");
        cmd.add(String.valueOf(ctxSize));
        cmd.add("--threads");
        cmd.add(String.valueOf(threads));
        cmd.add("--threads-batch");
        cmd.add(String.valueOf(batchThreads));
        if (cpuMask != null && !cpuMask.trim().isEmpty()) {
            cmd.add("--cpu-mask");
            cmd.add(cpuMask.trim());
        }
        if (batchCpuMask != null && !batchCpuMask.trim().isEmpty()) {
            cmd.add("--cpu-mask-batch");
            cmd.add(batchCpuMask.trim());
        }
        cmd.add("--parallel");
        cmd.add("1");
        cmd.add("--batch-size");
        cmd.add("512");
        cmd.add("--ubatch-size");
        cmd.add("512");
        cmd.add("--flash-attn");
        cmd.add("auto");
        String kType = (kvCacheTypeK == null || kvCacheTypeK.trim().isEmpty())
                ? DEFAULT_KV_CACHE_TYPE : kvCacheTypeK.trim();
        String vType = (kvCacheTypeV == null || kvCacheTypeV.trim().isEmpty())
                ? DEFAULT_KV_CACHE_TYPE : kvCacheTypeV.trim();
        cmd.add("--cache-type-k");
        cmd.add(kType);
        cmd.add("--cache-type-v");
        cmd.add(vType);
        if (useJinja) {
            cmd.add("--jinja");
            cmd.add("--reasoning-format");
            cmd.add("auto");
            cmd.add("--no-context-shift");
        } else {
            cmd.add("--context-shift");
        }
        cmd.add("--cache-reuse");
        cmd.add("256");
        cmd.add("--repeat-penalty");
        cmd.add("1.1");
        cmd.add("--no-webui");
        cmd.add("--log-colors");
        cmd.add("off");
        return cmd;
    }

    public static boolean looksLikeUnsupportedFlagError(String logs) {
        if (logs == null || logs.isEmpty()) return false;
        String low = logs.toLowerCase(Locale.US);
        boolean badFlag = low.contains("unknown argument")
                || low.contains("invalid argument")
                || low.contains("unrecognized option")
                || low.contains("invalid value");
        if (!badFlag) return false;
        return low.contains("--cpu-mask")
                || low.contains("--cpu-mask-batch")
                || low.contains("--cache-type-v")
                || low.contains("cpu-mask")
                || low.contains("cache-type-v");
    }

    private static List<Long> readMaxFreqsKhz() {
        List<Long> freqs = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            File cpuDir = new File("/sys/devices/system/cpu/cpu" + i);
            if (!cpuDir.isDirectory()) break;
            File maxFile = new File(cpuDir, "cpufreq/cpuinfo_max_freq");
            long val = 0L;
            if (maxFile.isFile()) {
                try (BufferedReader br = new BufferedReader(new FileReader(maxFile))) {
                    String line = br.readLine();
                    if (line != null) val = Long.parseLong(line.trim());
                } catch (Throwable ignored) {
                    val = 0L;
                }
            }
            freqs.add(Math.max(0L, val));
        }
        return freqs;
    }
}
