package com.aissistant.app.execution;

import android.content.Context;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Manages the persistent root {@link PrivilegedUiDaemon} child process via {@code su -c "CLASSPATH=... app_process ..."}.
 * Provides ~10ms persistent touch/key injection and privileged {@code UiAutomation} tree inspection
 * when root is granted, with automatic crash recovery and retry cooldowns.
 */
public final class PrivilegedUiClient {

    private static final long STARTUP_COOLDOWN_MS = 20_000L;
    private static final long DEFAULT_TIMEOUT_MS = 4_000L;

    private static Process proc;
    private static BufferedWriter inWriter;
    private static BufferedReader outReader;
    private static long lastFailedStartMs = 0L;
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aiss-priv-ui");
        t.setDaemon(true);
        return t;
    });

    private PrivilegedUiClient() { }

    private static synchronized boolean ensureStarted(Context ctx) {
        if (ctx == null) return false;
        if (proc != null && proc.isAlive() && inWriter != null && outReader != null) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastFailedStartMs < STARTUP_COOLDOWN_MS) {
            return false;
        }
        closeProcess();
        try {
            String apkPath = ctx.getApplicationContext().getApplicationInfo().sourceDir;
            if (apkPath == null || apkPath.trim().isEmpty()) {
                lastFailedStartMs = System.currentTimeMillis();
                return false;
            }
            String quotedApk = "'" + apkPath.replace("'", "'\\''") + "'";
            String cmd = "CLASSPATH=" + quotedApk
                    + " /system/bin/app_process /system/bin "
                    + PrivilegedUiDaemon.class.getName();
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            final Process p = pb.start();
            proc = p;
            inWriter = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            outReader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));

            Thread errDrain = new Thread(() -> {
                try (BufferedReader eb = new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    while (eb.readLine() != null) { /* drain stderr to avoid buffer deadlock */ }
                } catch (Throwable ignored) { }
            }, "aiss-priv-err");
            errDrain.setDaemon(true);
            errDrain.start();

            JSONObject ping = exchangeLocked(PrivilegedUiProtocol.pingRequest(), DEFAULT_TIMEOUT_MS);
            if (ping.optBoolean("ok", false)) {
                android.util.Log.i("AIssistant", "PrivilegedUiDaemon ready pid=" + ping.optInt("pid", -1)
                        + " inputReady=" + ping.optBoolean("inputReady", false));
                return true;
            }
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "PrivilegedUiDaemon start failed: " + t.getMessage());
        }
        lastFailedStartMs = System.currentTimeMillis();
        closeProcess();
        return false;
    }

    private static JSONObject exchangeLocked(final String reqLine, long timeoutMs) {
        final BufferedWriter w = inWriter;
        final BufferedReader r = outReader;
        if (w == null || r == null) {
            return PrivilegedUiProtocol.parseResponse(null);
        }
        Future<String> f = IO_EXEC.submit(new Callable<String>() {
            @Override public String call() throws Exception {
                w.write(reqLine);
                w.write('\n');
                w.flush();
                return r.readLine();
            }
        });
        try {
            String respLine = f.get(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
            return PrivilegedUiProtocol.parseResponse(respLine);
        } catch (Throwable t) {
            f.cancel(true);
            closeProcess();
            return PrivilegedUiProtocol.parseResponse(null);
        }
    }

    private static synchronized JSONObject call(Context ctx, String reqLine, long timeoutMs) {
        if (!ensureStarted(ctx)) {
            return PrivilegedUiProtocol.parseResponse(null);
        }
        JSONObject res = exchangeLocked(reqLine, timeoutMs);
        if (!res.optBoolean("ok", false) && "empty response".equals(res.optString("error", ""))) {
            // Single crash recovery attempt if child exited unexpectedly.
            lastFailedStartMs = 0L;
            if (ensureStarted(ctx)) {
                res = exchangeLocked(reqLine, timeoutMs);
            }
        }
        return res;
    }

    public static boolean tap(Context ctx, int x, int y, int durationMs) {
        return call(ctx, PrivilegedUiProtocol.tapRequest(x, y, durationMs), DEFAULT_TIMEOUT_MS).optBoolean("ok", false);
    }

    public static boolean doubleTap(Context ctx, int x, int y) {
        return call(ctx, PrivilegedUiProtocol.doubleTapRequest(x, y), DEFAULT_TIMEOUT_MS).optBoolean("ok", false);
    }

    public static boolean longPress(Context ctx, int x, int y, int durationMs) {
        long tmo = Math.max(DEFAULT_TIMEOUT_MS, durationMs + 2000L);
        return call(ctx, PrivilegedUiProtocol.longPressRequest(x, y, durationMs), tmo).optBoolean("ok", false);
    }

    public static boolean swipe(Context ctx, int x, int y, int x2, int y2, int durationMs) {
        long tmo = Math.max(DEFAULT_TIMEOUT_MS, durationMs + 2000L);
        return call(ctx, PrivilegedUiProtocol.swipeRequest(x, y, x2, y2, durationMs), tmo).optBoolean("ok", false);
    }

    public static boolean keyEvent(Context ctx, int keyCode) {
        return call(ctx, PrivilegedUiProtocol.keyRequest(keyCode), DEFAULT_TIMEOUT_MS).optBoolean("ok", false);
    }

    public static JSONObject observe(Context ctx, String packageName) {
        return call(ctx, PrivilegedUiProtocol.observeRequest(packageName), 6_000L);
    }

    public static JSONObject act(Context ctx, String packageName, String path, String action, String text) {
        return call(ctx, PrivilegedUiProtocol.actRequest(packageName, path, action, text), 5_000L);
    }

    public static synchronized void shutdown() {
        try {
            if (proc != null && proc.isAlive() && inWriter != null && outReader != null) {
                exchangeLocked(PrivilegedUiProtocol.shutdownRequest(), 1200L);
            }
        } catch (Throwable ignored) { }
        closeProcess();
    }

    private static void closeProcess() {
        try { if (inWriter != null) inWriter.close(); } catch (Throwable ignored) { }
        try { if (outReader != null) outReader.close(); } catch (Throwable ignored) { }
        try { if (proc != null) proc.destroyForcibly(); } catch (Throwable ignored) { }
        inWriter = null;
        outReader = null;
        proc = null;
    }
}
