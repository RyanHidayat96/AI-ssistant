package com.aissistant.app.local;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Manages an isolated on-device {@code libllama_server.so} child process speaking OpenAI SSE
 * over loopback {@code 127.0.0.1}. Process isolation prevents native GGUF/OOM faults from
 * tearing down the Android agent UI or foreground service.
 */
public final class LocalLlmManager {

    public static final int EXTERNAL_API_PORT = 4891;
    public static final String EXTERNAL_API_KEY = "local";
    private static final String LIB_NAME = "libllama_server.so";

    public static final class Config {
        public final String modelPath;
        public final int ctxSize;
        public final int threads;
        public final int batchThreads;
        public final boolean exposeExternalApi;
        public final boolean useJinja;
        public final String cpuMask;
        public final String batchCpuMask;
        public final String kvCacheTypeK;
        public final String kvCacheTypeV;
        public final String backendMode;
        public final String deviceArg;
        public final int gpuLayers;

        public Config(String modelPath, int ctxSize, int threads, boolean exposeExternalApi) {
            this(modelPath, ctxSize, threads,
                    Math.max(threads, LocalModelCatalog.recommendedBatchThreads(Runtime.getRuntime().availableProcessors())),
                    exposeExternalApi, shouldEnableJinja(modelPath, true),
                    "", "", LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE, LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE,
                    LocalHardwareProfile.BACKEND_AUTO, "none", 0);
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads, boolean exposeExternalApi) {
            this(modelPath, ctxSize, threads, batchThreads, exposeExternalApi,
                    shouldEnableJinja(modelPath, true),
                    "", "", LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE, LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE,
                    LocalHardwareProfile.BACKEND_AUTO, "none", 0);
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads,
                      boolean exposeExternalApi, boolean useJinja) {
            this(modelPath, ctxSize, threads, batchThreads, exposeExternalApi, useJinja,
                    "", "", LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE, LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE,
                    LocalHardwareProfile.BACKEND_AUTO, "none", 0);
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads,
                      boolean exposeExternalApi, boolean useJinja,
                      String cpuMask, String batchCpuMask, String kvCacheTypeK, String kvCacheTypeV) {
            this(modelPath, ctxSize, threads, batchThreads, exposeExternalApi, useJinja,
                    cpuMask, batchCpuMask, kvCacheTypeK, kvCacheTypeV,
                    LocalHardwareProfile.BACKEND_AUTO, "none", 0);
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads,
                      boolean exposeExternalApi, boolean useJinja,
                      String cpuMask, String batchCpuMask, String kvCacheTypeK, String kvCacheTypeV,
                      String backendMode, String deviceArg, int gpuLayers) {
            this.modelPath = modelPath == null ? "" : modelPath.trim();
            this.ctxSize = Math.max(1024, ctxSize);
            this.threads = Math.max(1, threads);
            this.batchThreads = Math.max(this.threads, batchThreads);
            this.exposeExternalApi = exposeExternalApi;
            this.useJinja = useJinja;
            this.cpuMask = cpuMask == null ? "" : cpuMask.trim();
            this.batchCpuMask = batchCpuMask == null ? "" : batchCpuMask.trim();
            this.kvCacheTypeK = (kvCacheTypeK == null || kvCacheTypeK.trim().isEmpty())
                    ? LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE : kvCacheTypeK.trim();
            this.kvCacheTypeV = (kvCacheTypeV == null || kvCacheTypeV.trim().isEmpty())
                    ? LocalHardwareProfile.DEFAULT_KV_CACHE_TYPE : kvCacheTypeV.trim();
            this.backendMode = LocalHardwareProfile.normalizeBackendMode(backendMode, false);
            this.deviceArg = (deviceArg == null || deviceArg.trim().isEmpty()) ? "none" : deviceArg.trim();
            this.gpuLayers = "none".equalsIgnoreCase(this.deviceArg) ? 0 : LocalHardwareProfile.clampGpuLayers(gpuLayers);
        }

        boolean hasOptionalTuningFlags() {
            return !cpuMask.isEmpty() || !batchCpuMask.isEmpty() || !"f16".equalsIgnoreCase(kvCacheTypeV);
        }

        Config withoutOptionalTuningFlags() {
            return new Config(modelPath, ctxSize, threads, batchThreads, exposeExternalApi, useJinja,
                    "", "", kvCacheTypeK, "f16", backendMode, deviceArg, gpuLayers);
        }

        Config withCpuFallback() {
            return new Config(modelPath, ctxSize, threads, batchThreads, exposeExternalApi, useJinja,
                    cpuMask, batchCpuMask, kvCacheTypeK, kvCacheTypeV,
                    LocalHardwareProfile.BACKEND_CPU, "none", 0);
        }

        String backendLabel(boolean fellBack) {
            if (fellBack) return "CPU (Fallback)";
            if (gpuLayers > 0 && LocalHardwareProfile.BACKEND_OPENCL.equals(backendMode)) {
                return "OpenCL \u00b7 " + gpuLayers + "L";
            }
            if (gpuLayers > 0 && LocalHardwareProfile.BACKEND_VULKAN.equals(backendMode)) {
                return "Vulkan \u00b7 " + gpuLayers + "L";
            }
            return LocalHardwareProfile.BACKEND_CPU.equals(backendMode) ? "CPU Only" : "CPU (Auto)";
        }

        boolean matches(Config other) {
            return other != null
                    && modelPath.equals(other.modelPath)
                    && ctxSize == other.ctxSize
                    && threads == other.threads
                    && batchThreads == other.batchThreads
                    && exposeExternalApi == other.exposeExternalApi
                    && useJinja == other.useJinja
                    && cpuMask.equals(other.cpuMask)
                    && batchCpuMask.equals(other.batchCpuMask)
                    && kvCacheTypeK.equals(other.kvCacheTypeK)
                    && kvCacheTypeV.equals(other.kvCacheTypeV)
                    && backendMode.equals(other.backendMode)
                    && deviceArg.equals(other.deviceArg)
                    && gpuLayers == other.gpuLayers;
        }
    }

    public static boolean shouldEnableJinja(String modelPath, boolean toolsEnabled) {
        return LocalModelFiles.shouldEnableJinja(modelPath, toolsEnabled);
    }

    public static final class Endpoint {
        public final String baseUrl;
        public final String apiKey;
        public final String modelPath;
        public final int port;
        public final boolean externalExposed;
        public final String activeBackendLabel;
        public final boolean fellBackToCpu;
        public final String fallbackReason;
        public final boolean activeGpuOffload;

        Endpoint(String baseUrl, String apiKey, String modelPath, int port, boolean externalExposed,
                 String activeBackendLabel, boolean fellBackToCpu, String fallbackReason,
                 boolean activeGpuOffload) {
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.modelPath = modelPath;
            this.port = port;
            this.externalExposed = externalExposed;
            this.activeBackendLabel = activeBackendLabel == null ? "CPU" : activeBackendLabel;
            this.fellBackToCpu = fellBackToCpu;
            this.fallbackReason = fallbackReason == null ? "" : fallbackReason;
            this.activeGpuOffload = activeGpuOffload;
        }
    }

    public interface LoadCb {
        void onStatus(String message);
    }

    private static final LocalLlmManager INSTANCE = new LocalLlmManager();
    public static LocalLlmManager get() { return INSTANCE; }

    private final Object stateLock = new Object();
    private final Object loadMutex = new Object();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private volatile Process process;
    private volatile Config activeConfig;
    private volatile Endpoint activeEndpoint;
    private volatile Context appContext;
    private volatile Integer lastExitCodeValue;
    private volatile boolean loadCancelled;
    private volatile double lastTokensPerSec;
    private ScheduledFuture<?> idleTask;
    private int activeRequests;
    private boolean pendingTrimUnload;
    private PowerManager.WakeLock inferWakeLock;
    private final ArrayDeque<String> stderrTail = new ArrayDeque<>(24);

    private LocalLlmManager() {
        LocalModelGuard.setLocalProcessProbe(new LocalModelGuard.LocalProcessProbe() {
            @Override public boolean isProcessAlive() { return LocalLlmManager.this.isProcessAlive(); }
            @Override public boolean wasLikelyOom() { return LocalLlmManager.this.wasLikelyOom(); }
        });
    }

    public static boolean isArm64Device() {
        if (Build.SUPPORTED_64_BIT_ABIS != null) {
            for (String abi : Build.SUPPORTED_64_BIT_ABIS) {
                if ("arm64-v8a".equals(abi)) return true;
            }
        }
        return false;
    }

    public static File runtimeBinaryFile(Context ctx) {
        if (ctx == null || ctx.getApplicationInfo() == null) return null;
        String dir = ctx.getApplicationInfo().nativeLibraryDir;
        if (dir == null || dir.isEmpty()) return null;
        return new File(dir, LIB_NAME);
    }

    public static boolean isRuntimeBinaryAvailable(Context ctx) {
        if (!isArm64Device()) return false;
        File bin = runtimeBinaryFile(ctx);
        if (bin == null || !bin.isFile()) return false;
        if (!bin.canExecute()) {
            try { bin.setExecutable(true, false); } catch (Throwable ignored) { }
        }
        return bin.canExecute();
    }

    private static volatile List<LocalHardwareProfile.GpuDevice> cachedGpuDevices;
    private static final java.util.Set<String> gpuBlockedModels =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private static String gpuBlockKey(String modelPath, String backendMode) {
        return (modelPath == null ? "" : modelPath.trim())
                + "|" + LocalHardwareProfile.normalizeBackendMode(backendMode, false);
    }

    public static boolean isGpuBlockedFor(String modelPath, String backendMode) {
        return gpuBlockedModels.contains(gpuBlockKey(modelPath, backendMode));
    }

    public static void markGpuBlockedFor(String modelPath, String backendMode) {
        gpuBlockedModels.add(gpuBlockKey(modelPath, backendMode));
    }

    public static void clearGpuBlockedCache() {
        gpuBlockedModels.clear();
    }

    private static void configureChildProcessEnv(Context ctx, ProcessBuilder pb) {
        String libDir = (ctx != null && ctx.getApplicationInfo() != null)
                ? ctx.getApplicationInfo().nativeLibraryDir : null;
        if (libDir != null && !libDir.isEmpty()) {
            File libDirFile = new File(libDir);
            if (libDirFile.isDirectory()) {
                pb.directory(libDirFile);
            }
        }
        pb.environment().put("LD_LIBRARY_PATH", LocalHardwareProfile.buildNativeLibraryPath(libDir));
        // Disable upstream llama.cpp A8X coopk_dp4a Q4_K prefill kernel that miscompiles
        // on Adreno 830 OpenCL compiler E031.47 (already off on A6X/A7X).
        pb.environment().put("GGML_OPENCL_COOPK_DP4A", "0");
        File cacheRoot = ctx != null ? ctx.getCacheDir() : null;
        if (cacheRoot != null) {
            File llamaCache = new File(cacheRoot, "llama-cache");
            if (!llamaCache.isDirectory()) {
                try { llamaCache.mkdirs(); } catch (Throwable ignored) { }
            }
            File target = llamaCache.isDirectory() ? llamaCache : cacheRoot;
            String cachePath = target.getAbsolutePath();
            pb.environment().put("HOME", cachePath);
            pb.environment().put("XDG_CACHE_HOME", cachePath);
            pb.environment().put("TMPDIR", cachePath);
        }
    }

    public static List<LocalHardwareProfile.GpuDevice> probeAvailableGpuDevices(Context ctx) {
        List<LocalHardwareProfile.GpuDevice> cached = cachedGpuDevices;
        if (cached != null) return cached;
        List<LocalHardwareProfile.GpuDevice> empty = java.util.Collections.emptyList();
        if (ctx == null || !isRuntimeBinaryAvailable(ctx)) {
            return empty;
        }
        File bin = runtimeBinaryFile(ctx);
        if (bin == null || !bin.isFile()) return empty;
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), "--list-devices");
            pb.redirectErrorStream(true);
            configureChildProcessEnv(ctx, pb);
            p = pb.start();
            final Process proc = p;
            final StringBuilder out = new StringBuilder();
            Thread dr = new Thread(new Runnable() {
                @Override public void run() {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null && out.length() < 8192) {
                            out.append(line).append('\n');
                        }
                    } catch (Throwable ignored) { }
                }
            }, "llama-gpu-probe");
            dr.setDaemon(true);
            dr.start();
            if (!p.waitFor(6L, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return empty;
            }
            dr.join(1000L);
            List<LocalHardwareProfile.GpuDevice> parsed = LocalHardwareProfile.parseListDevicesOutput(out.toString());
            cachedGpuDevices = java.util.Collections.unmodifiableList(parsed);
            android.util.Log.i("AIssistant", "GPU probe: "
                    + (parsed.isEmpty() ? "none" : LocalHardwareProfile.formatDetectedGpusSummary(parsed)));
            return cachedGpuDevices;
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "GPU probe failed: " + t.getMessage());
            return empty;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) { }
            }
        }
    }

    public static List<LocalHardwareProfile.GpuDevice> cachedGpuDevices() {
        List<LocalHardwareProfile.GpuDevice> cached = cachedGpuDevices;
        return cached == null ? java.util.Collections.emptyList() : cached;
    }

    public void cancelLoad() {
        loadCancelled = true;
    }

    /** Lock-free read so UI callers never block on a 90s cold model startup. */
    public Endpoint currentEndpoint() {
        Process p = process;
        Endpoint ep = activeEndpoint;
        if (p != null && p.isAlive() && ep != null) {
            return ep;
        }
        return null;
    }

    public boolean isProcessAlive() {
        Process p = process;
        return p != null && p.isAlive();
    }

    public Integer lastExitCode() {
        return lastExitCodeValue;
    }

    public boolean wasLikelyOom() {
        Integer exit = lastExitCodeValue;
        if (exit != null && (exit == 137 || exit == 9)) return true;
        String logs = recentLogs().toLowerCase(java.util.Locale.US);
        return logs.contains("out of memory")
                || logs.contains("bad_alloc")
                || logs.contains("failed to allocate")
                || logs.contains("unable to allocate")
                || logs.contains("mmap failed");
    }

    public double lastTokensPerSec() {
        return lastTokensPerSec;
    }

    public void setLastTokensPerSec(double tps) {
        if (tps > 0.0) lastTokensPerSec = tps;
    }

    public Endpoint ensureLoaded(Context ctx, Config cfg, LoadCb cb) throws IOException {
        return ensureLoaded(ctx, cfg, cb, false);
    }

    public Endpoint ensureLoaded(Context ctx, Config cfg, LoadCb cb, boolean acquireRequest) throws IOException {
        if (ctx == null || cfg == null || cfg.modelPath.isEmpty()) {
            throw new IOException("no local model path configured");
        }
        if (!isArm64Device()) {
            throw new IOException("on-device GGUF inference requires a 64-bit ARM device (arm64-v8a)");
        }
        File bin = runtimeBinaryFile(ctx);
        if (bin == null || !bin.isFile()) {
            throw new IOException("local runtime binary missing (" + LIB_NAME + ")");
        }
        if (!bin.canExecute()) {
            try { bin.setExecutable(true, false); } catch (Throwable ignored) { }
        }
        File modelFile = new File(cfg.modelPath);
        if (!LocalModelStore.validateGgufHeader(modelFile)) {
            throw new IOException("invalid or missing GGUF file: " + modelFile.getName());
        }

        appContext = ctx.getApplicationContext();
        loadCancelled = false;
        PowerManager.WakeLock wake = null;
        try {
            synchronized (loadMutex) {
                Process curProc = process;
                Config curCfg = activeConfig;
                Endpoint curEp = activeEndpoint;
                if (curProc != null && curProc.isAlive()
                        && curCfg != null && curCfg.matches(cfg)
                        && curEp != null && checkHealth(curEp.port)) {
                    if (acquireRequest) beginRequest();
                    return curEp;
                }
                long waitBusyDeadline = System.currentTimeMillis() + 3_000L;
                while (System.currentTimeMillis() < waitBusyDeadline) {
                    int inFlight;
                    synchronized (stateLock) { inFlight = activeRequests; }
                    if (inFlight <= 0 || !isProcessAlive()) break;
                    try { Thread.sleep(150L); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted while waiting for local engine");
                    }
                }
                Process oldProc;
                synchronized (stateLock) {
                    if (activeRequests > 0 && isProcessAlive()) {
                        throw new IOException("local engine busy with another active request");
                    }
                    oldProc = detachProcessLocked();
                    cancelIdleLocked();
                }
                terminateProcess(oldProc);

                if (cfg.exposeExternalApi) {
                    try (ServerSocket checkPort = new ServerSocket(EXTERNAL_API_PORT)) {
                        checkPort.setReuseAddress(true);
                    } catch (IOException portBusy) {
                        throw new IOException("local API port " + EXTERNAL_API_PORT
                                + " is already in use by another process");
                    }
                }
                int port = cfg.exposeExternalApi ? EXTERNAL_API_PORT : findFreeLoopbackPort();
                String token = cfg.exposeExternalApi ? EXTERNAL_API_KEY : generateToken();

                if (cb != null) cb.onStatus("starting local engine");
                try {
                    PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aissistant:llama-load");
                        wake.acquire(180_000L);
                    }
                } catch (Throwable ignored) { }

                Config effectiveCfg = cfg;
                boolean retriedSafeFlags = false;
                boolean retriedGpuFallback = false;
                String gpuFallbackReason = "";
                if (effectiveCfg.gpuLayers > 0
                        && isGpuBlockedFor(effectiveCfg.modelPath, effectiveCfg.backendMode)) {
                    retriedGpuFallback = true;
                    gpuFallbackReason = "GPU disabled for this model after previous failure";
                    effectiveCfg = effectiveCfg.withCpuFallback();
                }
                while (true) {
                    List<String> cmd = LocalHardwareProfile.buildLlamaServerArgs(
                            bin.getAbsolutePath(),
                            modelFile.getAbsolutePath(),
                            port,
                            token,
                            effectiveCfg.ctxSize,
                            effectiveCfg.threads,
                            effectiveCfg.batchThreads,
                            effectiveCfg.useJinja,
                            effectiveCfg.cpuMask,
                            effectiveCfg.batchCpuMask,
                            effectiveCfg.kvCacheTypeK,
                            effectiveCfg.kvCacheTypeV,
                            effectiveCfg.deviceArg,
                            effectiveCfg.gpuLayers);

                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.redirectErrorStream(true);
                    configureChildProcessEnv(ctx, pb);
                    synchronized (stderrTail) { stderrTail.clear(); }
                    lastExitCodeValue = null;
                    Process p = pb.start();
                    process = p;
                    startOutputDrain(p);

                    boolean retryLoop = false;
                    long deadline = System.currentTimeMillis() + 90_000L;
                    while (System.currentTimeMillis() < deadline) {
                        if (loadCancelled) {
                            synchronized (stateLock) { oldProc = detachProcessLocked(); }
                            terminateProcess(oldProc);
                            throw new IOException("stopped");
                        }
                        if (!p.isAlive()) {
                            int exit = p.exitValue();
                            lastExitCodeValue = exit;
                            String tail = recentLogs();
                            synchronized (stateLock) { oldProc = detachProcessLocked(); }
                            terminateProcess(oldProc);
                            if (!retriedGpuFallback && effectiveCfg.gpuLayers > 0) {
                                retriedGpuFallback = true;
                                retryLoop = true;
                                gpuFallbackReason = "exit " + exit
                                        + (tail.isEmpty() ? "" : ": " + tail);
                                markGpuBlockedFor(cfg.modelPath, cfg.backendMode);
                                android.util.Log.w("AIssistant",
                                        "local GPU backend failed (" + effectiveCfg.backendMode
                                                + ", " + effectiveCfg.gpuLayers + "L); falling back to CPU: "
                                                + gpuFallbackReason);
                                effectiveCfg = effectiveCfg.withCpuFallback();
                                break;
                            }
                            if (!retriedSafeFlags && effectiveCfg.hasOptionalTuningFlags()
                                    && LocalHardwareProfile.looksLikeUnsupportedFlagError(tail)) {
                                retriedSafeFlags = true;
                                retryLoop = true;
                                android.util.Log.w("AIssistant",
                                        "local engine rejected optional tuning flags; retrying safe defaults: " + tail);
                                effectiveCfg = effectiveCfg.withoutOptionalTuningFlags();
                                break;
                            }
                            String oomHint = wasLikelyOom() ? " (low memory / OOM)" : "";
                            throw new IOException("local engine exited (" + exit + ")" + oomHint
                                    + (tail.isEmpty() ? "" : ": " + tail));
                        }
                        if (checkHealth(port)) {
                            String activeLabel = effectiveCfg.backendLabel(retriedGpuFallback);
                            Endpoint readyEp = new Endpoint(
                                    "http://127.0.0.1:" + port + "/v1",
                                    token,
                                    modelFile.getAbsolutePath(),
                                    port,
                                    cfg.exposeExternalApi,
                                    activeLabel,
                                    retriedGpuFallback,
                                    gpuFallbackReason,
                                    effectiveCfg.gpuLayers > 0 && !retriedGpuFallback
                            );
                            synchronized (stateLock) {
                                activeConfig = cfg;
                                activeEndpoint = readyEp;
                                pendingTrimUnload = false;
                                if (acquireRequest) beginRequestLocked();
                            }
                            android.util.Log.i("AIssistant", "local engine ready port=" + port
                                    + " backend=" + activeLabel
                                    + " device=" + effectiveCfg.deviceArg
                                    + " ngl=" + effectiveCfg.gpuLayers
                                    + " ctx=" + effectiveCfg.ctxSize
                                    + " threads=" + effectiveCfg.threads
                                    + " batchThreads=" + effectiveCfg.batchThreads
                                    + " mask=" + (effectiveCfg.cpuMask.isEmpty() ? "none" : effectiveCfg.cpuMask)
                                    + " kv=" + effectiveCfg.kvCacheTypeK + "/" + effectiveCfg.kvCacheTypeV);
                            return readyEp;
                        }
                        try {
                            Thread.sleep(250L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            synchronized (stateLock) { oldProc = detachProcessLocked(); }
                            terminateProcess(oldProc);
                            throw new IOException("interrupted while loading local model");
                        }
                    }
                    if (retryLoop) continue;
                    synchronized (stateLock) { oldProc = detachProcessLocked(); }
                    terminateProcess(oldProc);
                    if (!retriedGpuFallback && effectiveCfg.gpuLayers > 0) {
                        retriedGpuFallback = true;
                        gpuFallbackReason = "timeout after 90s on " + effectiveCfg.backendMode;
                        markGpuBlockedFor(cfg.modelPath, cfg.backendMode);
                        android.util.Log.w("AIssistant",
                                "local GPU backend timed out; falling back to CPU: " + gpuFallbackReason);
                        effectiveCfg = effectiveCfg.withCpuFallback();
                        continue;
                    }
                    throw new IOException("local model load timed out after 90s");
                }
            }
        } finally {
            if (wake != null && wake.isHeld()) {
                try { wake.release(); } catch (Throwable ignored) { }
            }
        }
    }

    public void beginRequest() {
        synchronized (stateLock) {
            beginRequestLocked();
        }
    }

    private void beginRequestLocked() {
        activeRequests++;
        pendingTrimUnload = false;
        cancelIdleLocked();
        if (activeRequests == 1 && appContext != null) {
            try {
                if (inferWakeLock == null) {
                    PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        inferWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aissistant:llama-infer");
                        inferWakeLock.setReferenceCounted(false);
                    }
                }
                if (inferWakeLock != null && !inferWakeLock.isHeld()) {
                    inferWakeLock.acquire(300_000L);
                }
            } catch (Throwable ignored) { }
        }
    }

    public void endRequest(final long idleMs) {
        final boolean triggerTrimUnload;
        synchronized (stateLock) {
            if (activeRequests > 0) activeRequests--;
            if (activeRequests == 0) {
                releaseInferWakeLockLocked();
            }
            triggerTrimUnload = activeRequests == 0 && pendingTrimUnload;
            if (triggerTrimUnload) {
                pendingTrimUnload = false;
                cancelIdleLocked();
            } else if (activeRequests == 0) {
                touchActivityLocked(idleMs);
            }
        }
        if (triggerTrimUnload) {
            android.util.Log.i("AIssistant", "executing deferred local engine trim unload");
            scheduler.execute(new Runnable() {
                @Override public void run() {
                    unload();
                }
            });
        }
    }

    public void touchActivity(final long idleMs) {
        synchronized (stateLock) {
            touchActivityLocked(idleMs);
        }
    }

    private void touchActivityLocked(final long idleMs) {
        cancelIdleLocked();
        Process p = process;
        if (activeRequests > 0 || idleMs <= 0L || p == null || !p.isAlive()) return;
        idleTask = scheduler.schedule(new Runnable() {
            @Override public void run() {
                synchronized (stateLock) {
                    if (activeRequests > 0) return;
                }
                unload();
            }
        }, idleMs, TimeUnit.MILLISECONDS);
    }

    public void onTrimMemory(int level) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            return;
        }
        final boolean defer;
        synchronized (stateLock) {
            if (process == null && activeEndpoint == null) return;
            if (activeRequests > 0) {
                pendingTrimUnload = true;
                defer = true;
            } else {
                defer = false;
            }
        }
        if (defer) {
            android.util.Log.i("AIssistant", "deferring local engine trim unload while request active level=" + level);
            return;
        }
        android.util.Log.i("AIssistant", "unloading local engine on memory trim level=" + level);
        scheduler.execute(new Runnable() {
            @Override public void run() {
                synchronized (stateLock) {
                    if (activeRequests > 0) {
                        pendingTrimUnload = true;
                        return;
                    }
                }
                unload();
            }
        });
    }

    public void unload() {
        Process oldProc;
        synchronized (stateLock) {
            pendingTrimUnload = false;
            cancelIdleLocked();
            releaseInferWakeLockLocked();
            oldProc = detachProcessLocked();
            lastTokensPerSec = 0.0;
        }
        terminateProcess(oldProc);
    }

    private void cancelIdleLocked() {
        if (idleTask != null) {
            idleTask.cancel(false);
            idleTask = null;
        }
    }

    private void releaseInferWakeLockLocked() {
        if (inferWakeLock != null && inferWakeLock.isHeld()) {
            try { inferWakeLock.release(); } catch (Throwable ignored) { }
        }
    }

    private Process detachProcessLocked() {
        activeConfig = null;
        activeEndpoint = null;
        Process old = process;
        process = null;
        return old;
    }

    private void terminateProcess(Process p) {
        if (p == null) return;
        try {
            p.destroy();
            if (!p.waitFor(2000L, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                p.waitFor(1000L, TimeUnit.MILLISECONDS);
            }
            if (!p.isAlive()) {
                lastExitCodeValue = p.exitValue();
            }
        } catch (Throwable ignored) {
            try { p.destroyForcibly(); } catch (Throwable ignored2) { }
        }
    }

    private void startOutputDrain(final Process p) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    int loggedCaps = 0;
                    while ((line = br.readLine()) != null) {
                        if (loggedCaps < 16) {
                            String low = line.toLowerCase(java.util.Locale.US);
                            if (low.contains("load_backend")
                                    || low.contains("system_info")
                                    || low.contains("dotprod")
                                    || low.contains("i8mm")
                                    || low.contains("kleidiai")
                                    || low.contains("ggml_opencl")
                                    || low.contains("ggml_vulkan")
                                    || low.contains("offloaded")
                                    || low.contains("using device")
                                    || low.contains("cpu :")
                                    || low.contains("ggml-cpu")) {
                                loggedCaps++;
                                android.util.Log.i("AIssistant", "llama: " + line);
                            }
                        }
                        synchronized (stderrTail) {
                            if (stderrTail.size() >= 20) stderrTail.removeFirst();
                            stderrTail.addLast(line);
                        }
                    }
                } catch (Throwable ignored) { }
            }
        }, "llama-server-log");
        t.setDaemon(true);
        t.start();
    }

    private String recentLogs() {
        synchronized (stderrTail) {
            if (stderrTail.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (String s : stderrTail) {
                if (sb.length() > 0) sb.append(" | ");
                sb.append(s);
            }
            String raw = sb.toString().replaceAll("\\u001B\\[[;\\d]*m", "");
            return raw.length() > 260 ? raw.substring(raw.length() - 260) : raw;
        }
    }

    private static boolean checkHealth(int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/health").openConnection();
            c.setConnectTimeout(1000);
            c.setReadTimeout(1000);
            c.setRequestMethod("GET");
            return c.getResponseCode() == 200;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) { }
            }
        }
    }

    private static int findFreeLoopbackPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            s.setReuseAddress(true);
            return s.getLocalPort();
        }
    }

    private static String generateToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte v : b) sb.append(String.format("%02x", v & 0xFF));
        return sb.toString();
    }
}
