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

    public static final String BACKEND_INHERIT = "";
    public static final String BACKEND_AUTO = "auto";
    public static final String BACKEND_CPU = "cpu";
    public static final String BACKEND_OPENCL = "opencl";
    public static final String BACKEND_VULKAN = "vulkan";
    public static final int DEFAULT_GPU_LAYERS_ON_ENABLE = 99;
    public static final int MAX_GPU_LAYERS = 99;

    public static final class GpuDevice {
        public final String name;
        public final String kind;
        public final String description;

        public GpuDevice(String name, String kind, String description) {
            this.name = name == null ? "" : name.trim();
            this.kind = kind == null ? "other" : kind.trim().toLowerCase(Locale.US);
            this.description = description == null ? "" : description.trim();
        }
    }

    public static final class AccelResolution {
        public final String backendMode;
        public final String deviceArg;
        public final int gpuLayers;
        public final String label;

        public AccelResolution(String backendMode, String deviceArg, int gpuLayers, String label) {
            this.backendMode = backendMode == null ? BACKEND_AUTO : backendMode;
            this.deviceArg = (deviceArg == null || deviceArg.trim().isEmpty()) ? "none" : deviceArg.trim();
            this.gpuLayers = Math.max(0, Math.min(MAX_GPU_LAYERS, gpuLayers));
            this.label = label == null ? "CPU" : label;
        }
    }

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

    public static String normalizeBackendMode(String raw, boolean allowInherit) {
        if (raw == null) return allowInherit ? BACKEND_INHERIT : BACKEND_AUTO;
        String low = raw.trim().toLowerCase(Locale.US);
        if (low.isEmpty() || "inherit".equals(low)) {
            return allowInherit ? BACKEND_INHERIT : BACKEND_AUTO;
        }
        if (BACKEND_CPU.equals(low)) return BACKEND_CPU;
        if (BACKEND_OPENCL.equals(low)) return BACKEND_OPENCL;
        if (BACKEND_VULKAN.equals(low)) return BACKEND_VULKAN;
        if (BACKEND_AUTO.equals(low)) return BACKEND_AUTO;
        return allowInherit ? BACKEND_INHERIT : BACKEND_AUTO;
    }

    public static int clampGpuLayers(int layers) {
        return Math.max(0, Math.min(MAX_GPU_LAYERS, layers));
    }

    public static List<GpuDevice> parseListDevicesOutput(String raw) {
        List<GpuDevice> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        boolean inSection = false;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            String t = line == null ? "" : line.trim();
            if (t.isEmpty()) continue;
            if (t.toLowerCase(Locale.US).startsWith("available devices")) {
                inSection = true;
                continue;
            }
            if (!inSection) continue;
            if ("(none)".equalsIgnoreCase(t) || "none".equalsIgnoreCase(t)) continue;
            int colon = t.indexOf(':');
            if (colon <= 0) continue;
            String name = t.substring(0, colon).trim();
            String desc = t.substring(colon + 1).trim();
            if (name.isEmpty()) continue;
            String nl = name.toLowerCase(Locale.US);
            String dl = desc.toLowerCase(Locale.US);
            String kind = "other";
            if (nl.contains("opencl") || dl.contains("opencl")) {
                kind = BACKEND_OPENCL;
            } else if (nl.contains("vulkan") || dl.contains("vulkan")) {
                kind = BACKEND_VULKAN;
            }
            out.add(new GpuDevice(name, kind, desc));
        }
        return out;
    }

    public static boolean hasDeviceKind(List<GpuDevice> devices, String kind) {
        if (devices == null || kind == null) return false;
        for (GpuDevice d : devices) {
            if (d != null && kind.equalsIgnoreCase(d.kind)) return true;
        }
        return false;
    }

    public static String formatDetectedGpusSummary(List<GpuDevice> devices) {
        if (devices == null || devices.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (GpuDevice d : devices) {
            if (d == null || d.name.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(d.name);
            if (!d.description.isEmpty()) {
                int paren = d.description.indexOf('(');
                String shortDesc = paren > 0 ? d.description.substring(0, paren).trim() : d.description;
                if (!shortDesc.isEmpty()) sb.append(" (").append(shortDesc).append(")");
            }
        }
        return sb.toString();
    }

    public static AccelResolution resolveAcceleration(
            String globalBackend, int globalGpuLayers,
            String modelBackendOverride, int modelGpuLayersOverride,
            List<GpuDevice> detectedDevices) {
        String modOverride = normalizeBackendMode(modelBackendOverride, true);
        String effMode = modOverride.isEmpty() ? normalizeBackendMode(globalBackend, false) : modOverride;
        int effLayers = modelGpuLayersOverride >= 0
                ? clampGpuLayers(modelGpuLayersOverride)
                : clampGpuLayers(globalGpuLayers);
        if (BACKEND_AUTO.equals(effMode)) {
            return new AccelResolution(BACKEND_AUTO, "none", 0, "CPU (Auto)");
        }
        if (BACKEND_CPU.equals(effMode) || effLayers <= 0) {
            return new AccelResolution(effMode, "none", 0, "CPU Only");
        }
        if (BACKEND_OPENCL.equals(effMode)) {
            String dev = "GPUOpenCL";
            if (detectedDevices != null) {
                for (GpuDevice d : detectedDevices) {
                    if (d != null && BACKEND_OPENCL.equals(d.kind)) { dev = d.name; break; }
                }
            }
            return new AccelResolution(BACKEND_OPENCL, dev, effLayers, "OpenCL \u00b7 " + effLayers + "L");
        }
        if (BACKEND_VULKAN.equals(effMode)) {
            String dev = "Vulkan0";
            if (detectedDevices != null) {
                for (GpuDevice d : detectedDevices) {
                    if (d != null && BACKEND_VULKAN.equals(d.kind)) { dev = d.name; break; }
                }
            }
            return new AccelResolution(BACKEND_VULKAN, dev, effLayers, "Vulkan \u00b7 " + effLayers + "L");
        }
        return new AccelResolution(BACKEND_AUTO, "none", 0, "CPU (Auto)");
    }

    public static List<String> buildLlamaServerArgs(
            String binPath, String modelPath, int port, String token,
            int ctxSize, int threads, int batchThreads, boolean useJinja,
            String cpuMask, String batchCpuMask, String kvCacheTypeK, String kvCacheTypeV) {
        return buildLlamaServerArgs(binPath, modelPath, port, token, ctxSize, threads, batchThreads,
                useJinja, cpuMask, batchCpuMask, kvCacheTypeK, kvCacheTypeV, "none", 0);
    }

    public static List<String> buildLlamaServerArgs(
            String binPath, String modelPath, int port, String token,
            int ctxSize, int threads, int batchThreads, boolean useJinja,
            String cpuMask, String batchCpuMask, String kvCacheTypeK, String kvCacheTypeV,
            String deviceArg, int gpuLayers) {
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
        String effDev = (deviceArg == null || deviceArg.trim().isEmpty()) ? "none" : deviceArg.trim();
        int effLayers = "none".equalsIgnoreCase(effDev) ? 0 : Math.max(0, Math.min(MAX_GPU_LAYERS, gpuLayers));
        cmd.add("--device");
        cmd.add(effDev);
        cmd.add("--n-gpu-layers");
        cmd.add(String.valueOf(effLayers));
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
                || low.contains("--device")
                || low.contains("--n-gpu-layers")
                || low.contains("cpu-mask")
                || low.contains("cache-type-v");
    }

    public static boolean looksLikeGpuBackendFailure(String logs) {
        if (logs == null || logs.isEmpty()) return false;
        String low = logs.toLowerCase(Locale.US);
        return low.contains("ggml_vulkan")
                || low.contains("vkcreate")
                || low.contains("devicelost")
                || low.contains("device lost")
                || low.contains("device fault")
                || low.contains("ggml_opencl")
                || low.contains("clgetplatform")
                || low.contains("clbuildprogram")
                || low.contains("invalid device")
                || low.contains("device not found")
                || low.contains("no suitable queue")
                || low.contains("failed to allocate")
                || low.contains("out of memory")
                || low.contains("sigsegv")
                || low.contains("segmentation fault");
    }

    public static String buildNativeLibraryPath(String nativeLibDir) {
        String base = "/system/lib64:/vendor/lib64:/system/vendor/lib64";
        if (nativeLibDir == null || nativeLibDir.trim().isEmpty()) {
            return base;
        }
        return nativeLibDir.trim() + ":" + base;
    }

    public static boolean looksLikeDegenerateGpuOutput(String text, String reasoning) {
        return isDegenerateSample(text) || isDegenerateSample(reasoning);
    }

    private static boolean isDividerChar(char c) {
        return c == '-' || c == '=' || c == '_' || c == '*' || c == '#'
                || c == '~' || c == '.' || c == '|' || c == '/' || c == '\\';
    }

    private static boolean isDegenerateSample(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        int len = trimmed.length();
        if (len < 24) return false;

        // Rule 1: Unicode replacement / C0 control-char flood
        int badChars = 0;
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            if (c == '\uFFFD' || (c < 0x20 && c != '\n' && c != '\r' && c != '\t')) {
                badChars++;
                if (badChars >= 6) return true;
            }
        }

        // Rule 2: Single non-whitespace, non-divider character collapse
        int run = 0;
        char prev = 0;
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || isDividerChar(c)) {
                run = 0;
                prev = 0;
                continue;
            }
            if (c == prev) {
                run++;
            } else {
                prev = c;
                run = 1;
            }
            boolean hexLike = (c == '0' || c == 'f' || c == 'F');
            if (hexLike) {
                if (run >= 40 || (run >= 24 && run * 10 >= len * 6)) return true;
            } else if (run >= 24) {
                return true;
            }
        }

        // Rule 3: Repeating short gibberish motif (periods 2..12 over last 256 chars)
        if (len >= 48) {
            int start = Math.max(0, len - 256);
            String tail = trimmed.substring(start);
            int tLen = tail.length();
            for (int p = 2; p <= 12; p++) {
                int minTotal = Math.max(24, p * 6);
                if (tLen < minTotal) continue;
                for (int i = 0; i <= tLen - minTotal; i++) {
                    boolean hasContent = false;
                    for (int k = 0; k < p; k++) {
                        char kc = tail.charAt(i + k);
                        if (!Character.isWhitespace(kc) && !isDividerChar(kc)) {
                            hasContent = true;
                            break;
                        }
                    }
                    if (!hasContent) continue;
                    int reps = 1;
                    while (i + (reps + 1) * p <= tLen) {
                        boolean match = true;
                        for (int k = 0; k < p; k++) {
                            if (tail.charAt(i + k) != tail.charAt(i + reps * p + k)) {
                                match = false;
                                break;
                            }
                        }
                        if (!match) break;
                        reps++;
                    }
                    if (reps >= 6 && reps * p >= 24) {
                        return true;
                    }
                }
            }
        }
        return false;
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
