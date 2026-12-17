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

        public Config(String modelPath, int ctxSize, int threads, boolean exposeExternalApi) {
            this(modelPath, ctxSize, threads,
                    Math.max(threads, LocalModelCatalog.recommendedBatchThreads(Runtime.getRuntime().availableProcessors())),
                    exposeExternalApi, shouldEnableJinja(modelPath, true));
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads, boolean exposeExternalApi) {
            this(modelPath, ctxSize, threads, batchThreads, exposeExternalApi,
                    shouldEnableJinja(modelPath, true));
        }

        public Config(String modelPath, int ctxSize, int threads, int batchThreads,
                      boolean exposeExternalApi, boolean useJinja) {
            this.modelPath = modelPath == null ? "" : modelPath.trim();
            this.ctxSize = Math.max(1024, ctxSize);
            this.threads = Math.max(1, threads);
            this.batchThreads = Math.max(this.threads, batchThreads);
            this.exposeExternalApi = exposeExternalApi;
            this.useJinja = useJinja;
        }

        boolean matches(Config other) {
            return other != null
                    && modelPath.equals(other.modelPath)
                    && ctxSize == other.ctxSize
                    && threads == other.threads
                    && batchThreads == other.batchThreads
                    && exposeExternalApi == other.exposeExternalApi
                    && useJinja == other.useJinja;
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

        Endpoint(String baseUrl, String apiKey, String modelPath, int port, boolean externalExposed) {
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.modelPath = modelPath;
            this.port = port;
            this.externalExposed = externalExposed;
        }
    }

    public interface LoadCb {
        void onStatus(String message);
    }

    private static final LocalLlmManager INSTANCE = new LocalLlmManager();
    public static LocalLlmManager get() { return INSTANCE; }

    private final Object lock = new Object();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private Process process;
    private Config activeConfig;
    private Endpoint activeEndpoint;
    private volatile boolean loadCancelled;
    private volatile double lastTokensPerSec;
    private ScheduledFuture<?> idleTask;
    private int activeRequests;
    private boolean pendingTrimUnload;
    private final ArrayDeque<String> stderrTail = new ArrayDeque<>(24);

    private LocalLlmManager() { }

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

    public void cancelLoad() {
        loadCancelled = true;
    }

    public Endpoint currentEndpoint() {
        synchronized (lock) {
            if (process != null && process.isAlive() && activeEndpoint != null) {
                return activeEndpoint;
            }
            return null;
        }
    }

    public double lastTokensPerSec() {
        return lastTokensPerSec;
    }

    public void setLastTokensPerSec(double tps) {
        if (tps > 0.0) lastTokensPerSec = tps;
    }

    public Endpoint ensureLoaded(Context ctx, Config cfg, LoadCb cb) throws IOException {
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

        loadCancelled = false;
        PowerManager.WakeLock wake = null;
        try {
            synchronized (lock) {
                if (process != null && process.isAlive()
                        && activeConfig != null && activeConfig.matches(cfg)
                        && activeEndpoint != null && checkHealth(activeEndpoint.port)) {
                    return activeEndpoint;
                }
                stopLocked();
                cancelIdleLocked();

                int port = cfg.exposeExternalApi ? EXTERNAL_API_PORT : findFreeLoopbackPort();
                String token = cfg.exposeExternalApi ? EXTERNAL_API_KEY : generateToken();

                if (cb != null) cb.onStatus("starting local engine");
                try {
                    PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aissistant:llama-load");
                        wake.acquire(180_000L);
                    }
                } catch (Throwable ignored) { }

                List<String> cmd = new ArrayList<>();
                cmd.add(bin.getAbsolutePath());
                cmd.add("--model");
                cmd.add(modelFile.getAbsolutePath());
                cmd.add("--host");
                cmd.add("127.0.0.1");
                cmd.add("--port");
                cmd.add(String.valueOf(port));
                cmd.add("--api-key");
                cmd.add(token);
                cmd.add("--ctx-size");
                cmd.add(String.valueOf(cfg.ctxSize));
                cmd.add("--threads");
                cmd.add(String.valueOf(cfg.threads));
                cmd.add("--threads-batch");
                cmd.add(String.valueOf(cfg.batchThreads));
                cmd.add("--parallel");
                cmd.add("1");
                cmd.add("--batch-size");
                cmd.add("512");
                cmd.add("--ubatch-size");
                cmd.add("512");
                cmd.add("--flash-attn");
                cmd.add("auto");
                cmd.add("--cache-type-k");
                cmd.add("q8_0");
                cmd.add("--context-shift");
                if (cfg.useJinja) {
                    cmd.add("--jinja");
                    cmd.add("--reasoning-format");
                    cmd.add("auto");
                }
                cmd.add("--cache-reuse");
                cmd.add("256");
                cmd.add("--repeat-penalty");
                cmd.add("1.1");
                cmd.add("--no-webui");
                cmd.add("--log-colors");
                cmd.add("off");

                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                String libDir = ctx.getApplicationInfo().nativeLibraryDir;
                if (libDir != null && !libDir.isEmpty()) {
                    pb.environment().put("LD_LIBRARY_PATH", libDir);
                }
                synchronized (stderrTail) { stderrTail.clear(); }
                Process p = pb.start();
                process = p;
                startOutputDrain(p);

                long deadline = System.currentTimeMillis() + 90_000L;
                while (System.currentTimeMillis() < deadline) {
                    if (loadCancelled) {
                        stopLocked();
                        throw new IOException("stopped");
                    }
                    if (!p.isAlive()) {
                        int exit = p.exitValue();
                        String tail = recentLogs();
                        stopLocked();
                        throw new IOException("local engine exited (" + exit + ")"
                                + (tail.isEmpty() ? "" : ": " + tail));
                    }
                    if (checkHealth(port)) {
                        activeConfig = cfg;
                        activeEndpoint = new Endpoint(
                                "http://127.0.0.1:" + port + "/v1",
                                token,
                                modelFile.getAbsolutePath(),
                                port,
                                cfg.exposeExternalApi
                        );
                        android.util.Log.i("AIssistant", "local engine ready port=" + port
                                + " ctx=" + cfg.ctxSize + " threads=" + cfg.threads);
                        return activeEndpoint;
                    }
                    try {
                        Thread.sleep(250L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        stopLocked();
                        throw new IOException("interrupted while loading local model");
                    }
                }
                stopLocked();
                throw new IOException("local model load timed out after 90s");
            }
        } finally {
            if (wake != null && wake.isHeld()) {
                try { wake.release(); } catch (Throwable ignored) { }
            }
        }
    }

    public void beginRequest() {
        synchronized (lock) {
            activeRequests++;
            pendingTrimUnload = false;
            cancelIdleLocked();
        }
    }

    public void endRequest(final long idleMs) {
        final boolean triggerTrimUnload;
        synchronized (lock) {
            if (activeRequests > 0) activeRequests--;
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
        synchronized (lock) {
            touchActivityLocked(idleMs);
        }
    }

    private void touchActivityLocked(final long idleMs) {
        cancelIdleLocked();
        if (activeRequests > 0 || idleMs <= 0L || process == null || !process.isAlive()) return;
        idleTask = scheduler.schedule(new Runnable() {
            @Override public void run() {
                synchronized (lock) {
                    if (activeRequests > 0) return;
                }
                unload();
            }
        }, idleMs, TimeUnit.MILLISECONDS);
    }

    public void onTrimMemory(int level) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_COMPLETE) return;
        final boolean defer;
        synchronized (lock) {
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
        android.util.Log.i("AIssistant", "unloading local engine on TRIM_MEMORY_COMPLETE level=" + level);
        scheduler.execute(new Runnable() {
            @Override public void run() {
                synchronized (lock) {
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
        synchronized (lock) {
            pendingTrimUnload = false;
            cancelIdleLocked();
            stopLocked();
            lastTokensPerSec = 0.0;
        }
    }

    private void cancelIdleLocked() {
        if (idleTask != null) {
            idleTask.cancel(false);
            idleTask = null;
        }
    }

    private void stopLocked() {
        activeConfig = null;
        activeEndpoint = null;
        if (process != null) {
            Process p = process;
            process = null;
            try {
                p.destroy();
                if (!p.waitFor(2000L, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Throwable ignored) {
                try { p.destroyForcibly(); } catch (Throwable ignored2) { }
            }
        }
    }

    private void startOutputDrain(final Process p) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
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
