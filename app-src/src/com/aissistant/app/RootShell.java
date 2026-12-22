package com.aissistant.app;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * Runs shell commands on the device as root (uid 0) through the root-manager `su` binary.
 *
 * The app itself is unprivileged: every privileged action goes through this one door, which is
 * what makes the assistant able to touch anything on the device - app data, /system, the kernel
 * (via /dev, insmod, sysfs), other apps' processes - without the app holding any special
 * permission of its own.
 */
public final class RootShell {

    /** hard cap on captured output so a chatty command cannot exhaust memory */
    static final int MAX_OUT = 48 * 1024;

    /** what to say while the root manager has not granted root to this app yet */
    static final String NO_ROOT_HINT =
            "root not granted yet.\n"
          + "Open KernelSU, Magisk, APatch, or your root manager; go to Superuser; enable AI-ssistant "
          + "(or approve the request when it pops up), then tap the status pill to re-check.\n"
          + "Nothing runs as uid 0 until that is done.";

    /** null = unknown, TRUE = su works, FALSE = denied (then fail fast instead of hanging) */
    private static volatile Boolean granted = null;
    private static volatile boolean lastPermissionDenied = false;

    /** the command running right now, so Stop can kill it instead of waiting the timeout out */
    private static volatile Process live;
    private static volatile boolean cancelled;

    /** where the running script records its process-group id, so Stop can kill its whole tree */
    private static final String PGFILE = "/data/local/tmp/.aissistant_pg";
    private static volatile java.io.File appCacheDir;

    static void setAppCacheDir(java.io.File dir) {
        appCacheDir = dir;
    }

    private static String unprivPgFile() {
        java.io.File dir = appCacheDir;
        if (dir == null) return "";
        return new java.io.File(dir, ".aissistant_unpriv_pg").getAbsolutePath();
    }

    static boolean suBinaryExists() {
        String[] candidates = {
                "/system/bin/su", "/system/xbin/su", "/sbin/su",
                "/su/bin/su", "/vendor/bin/su",
                "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "/data/adb/magisk/su"
        };
        for (String p : candidates) {
            try {
                if (new java.io.File(p).exists()) return true;
            } catch (Throwable ignored) { }
        }
        String path = System.getenv("PATH");
        if (path != null && !path.isEmpty()) {
            for (String dir : path.split(":")) {
                if (dir == null || dir.isEmpty()) continue;
                try {
                    if (new java.io.File(dir, "su").exists()) return true;
                } catch (Throwable ignored) { }
            }
        }
        return false;
    }

    static Boolean state() { return granted; }

    static boolean lastSuPermissionDenied() { return lastPermissionDenied; }

    static boolean isSuPermissionDeniedOutput(String output) {
        if (output == null) return false;
        return output.contains("Permission denied")
                || output.contains("error=13")
                || output.contains("Operation not permitted");
    }

    static void cancel() {
        cancelled = true;
        Process p = live;
        if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
        final boolean killAsRoot = Boolean.TRUE.equals(granted);
        final String localPg = unprivPgFile();
        // kill the process GROUP the script was started in, or long children keep running
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                Process q = null;
                try {
                    if (killAsRoot) {
                        q = new ProcessBuilder(suCommand(Boolean.TRUE.equals(mountMasterSupported),
                                "-c", "kill -9 -$(cat " + PGFILE + " 2>/dev/null) 2>/dev/null; rm -f " + PGFILE)).start();
                    } else if (!localPg.isEmpty()) {
                        String qpg = posixQuote(localPg);
                        q = new ProcessBuilder("/system/bin/sh", "-c",
                                "kill -9 -$(cat " + qpg + " 2>/dev/null) 2>/dev/null; rm -f " + qpg).start();
                    }
                    if (q != null) q.waitFor(4, TimeUnit.SECONDS);
                } catch (Throwable ignored) {
                } finally {
                    if (q != null) q.destroy();
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private static void killPgFile(final String pgFile, final boolean asRoot) {
        if (pgFile == null || pgFile.isEmpty()) return;
        Process q = null;
        try {
            if (asRoot) {
                q = new ProcessBuilder(suCommand(Boolean.TRUE.equals(mountMasterSupported),
                        "-c", "kill -9 -$(cat " + pgFile + " 2>/dev/null) 2>/dev/null; rm -f " + pgFile)).start();
            } else {
                String qpg = posixQuote(pgFile);
                q = new ProcessBuilder("/system/bin/sh", "-c",
                        "kill -9 -$(cat " + qpg + " 2>/dev/null) 2>/dev/null; rm -f " + qpg).start();
            }
            if (q != null) q.waitFor(2, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
        } finally {
            if (q != null) q.destroy();
        }
    }

    static void resetCancel() { cancelled = false; }

    /** POSIX single-quote a string so it can be nested inside another shell command */
    private static String q(String s) {
        return posixQuote(s);
    }

    public static String posixQuote(String s) {
        return com.aissistant.core.NativeCore.callString(
                "execution.rootshell", "posixQuote", s == null ? "" : s);
    }

    public static String wrapSpawnCommand(String pgFile, String script) {
        return com.aissistant.core.NativeCore.callString(
                "execution.rootshell", "wrapSpawnCommand",
                pgFile == null ? "" : pgFile,
                script == null ? "" : script);
    }

    public static String wrapPersistentCommand(String script, String marker, String id) {
        return com.aissistant.core.NativeCore.callString(
                "execution.rootshell", "wrapPersistentCommand",
                script == null ? "" : script,
                marker == null ? "" : marker,
                id == null ? "" : id);
    }

    public static int parseExitMarkerCode(String line, String markerPrefix) {
        if (line == null || markerPrefix == null) return -1;
        return com.aissistant.core.NativeCore.callInt(
                "execution.rootshell", "parseExitMarkerCode", line, markerPrefix);
    }

    private RootShell() { }

    /** probe `su` with a short budget so a denied request cannot block the UI thread */
    static boolean available() {
        lastPermissionDenied = false;
        if (!suBinaryExists()) {
            granted = Boolean.FALSE;
            closeShell();
            return false;
        }
        // A user may approve root after an earlier denial. Status probes deliberately retry;
        // normal commands still fail fast while the denial is cached.
        String out = run("id -u", 10, true);
        boolean ok = out != null && out.trim().startsWith("0");
        granted = ok ? Boolean.TRUE : Boolean.FALSE;
        lastPermissionDenied = !ok && isSuPermissionDeniedOutput(out);
        if (ok) shellBroken = false;
        else {
            mountMasterSupported = null;
            closeShell();
        }
        return ok;
    }

    /** Ensure root capability is detected at least once before a device-capable turn. */
    static boolean ensureDetected() {
        Boolean cur = granted;
        if (cur != null) return cur.booleanValue();
        return available();
    }

    /** explicitly ask the root manager again after a cached denial */
    static String requestRoot(int timeoutSec) {
        resetCancel();
        lastPermissionDenied = false;
        String out = run("id", timeoutSec, true);
        boolean ok = out != null && out.trim().startsWith("uid=0");
        granted = ok ? Boolean.TRUE : Boolean.FALSE;
        lastPermissionDenied = !ok && isSuPermissionDeniedOutput(out);
        if (ok) shellBroken = false;
        return out;
    }

    /** run a script as root, merged stdout+stderr, bounded by timeoutSec */
    static String run(String script, int timeoutSec) {
        return run(script, timeoutSec, false);
    }

    // ---- persistent root shell -----------------------------------------------------------------
    // Spawning `su -c ...` for every step costs a process per poll (the executor polls UI
    // conditions). One long-lived root shell serves them all; the spawn path stays as fallback.

    private static Process shell;
    private static java.io.Writer shellIn;
    private static java.io.BufferedReader shellOut;
    private static final Object shellLock = new Object();
    private static final String MARK = "__AISS_RC_";
    private static volatile boolean shellBroken = false;
    private static volatile Boolean mountMasterSupported = null;

    static java.util.List<String> suCommand(boolean useMountMaster, String... args) {
        java.util.List<String> cmd = new java.util.ArrayList<>(2 + (args == null ? 0 : args.length));
        cmd.add("su");
        if (useMountMaster) cmd.add("--mount-master");
        if (args != null) {
            for (String a : args) {
                if (a != null) cmd.add(a);
            }
        }
        return cmd;
    }

    static boolean looksLikeUnsupportedSuMountMaster(String output) {
        if (output == null || output.isEmpty()) return false;
        String low = output.toLowerCase(java.util.Locale.US);
        return low.contains("unrecognized option")
                || low.contains("unknown option")
                || low.contains("invalid option")
                || low.contains("usage: su");
    }

    static void closeShell() {
        synchronized (shellLock) {
            Process p = shell;
            shell = null;
            shellIn = null;
            shellOut = null;
            if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
        }
    }

    /** start `su` once (preferring global mount namespace) and confirm uid 0. */
    private static boolean openShellLocked() {
        if (shell != null) return true;
        if (shellBroken) return false;
        if (!Boolean.FALSE.equals(mountMasterSupported)) {
            int probe = tryOpenShellLocked(true);
            if (probe == 1) {
                mountMasterSupported = Boolean.TRUE;
                return true;
            }
            if (probe == -1) {
                shellBroken = true;
                return false;
            }
            mountMasterSupported = Boolean.FALSE;
        }
        if (tryOpenShellLocked(false) == 1) {
            return true;
        }
        shellBroken = true;
        return false;
    }

    /** Returns 1 when uid=0 shell is up, -1 on hard permission denial, 0 on handshake/flag failure. */
    private static int tryOpenShellLocked(boolean useMountMaster) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(suCommand(useMountMaster));
            pb.redirectErrorStream(true);
            p = pb.start();
            final java.io.Writer w = new java.io.OutputStreamWriter(p.getOutputStream(), "UTF-8");
            final java.io.BufferedReader r =
                    new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            final String id = String.valueOf(System.nanoTime());
            w.write("id -u < /dev/null; echo " + MARK + id + "_$?\n");
            w.flush();
            final String[] lines = new String[6];
            final int[] n = new int[1];
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        String line;
                        while ((line = r.readLine()) != null && n[0] < lines.length) {
                            lines[n[0]++] = line;
                            if (line.startsWith(MARK + id + "_")) return;
                        }
                    } catch (Throwable ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
            t.join(5000);
            boolean uid0 = false, done = false;
            StringBuilder diag = new StringBuilder();
            for (int i = 0; i < n[0]; i++) {
                String line = lines[i];
                if (line == null) continue;
                diag.append(line).append('\n');
                if (line.startsWith(MARK + id + "_")) done = true;
                else if (line.trim().equals("0")) uid0 = true;
            }
            if (uid0 && done) {
                shell = p;
                shellIn = w;
                shellOut = r;
                granted = Boolean.TRUE;
                android.util.Log.i("AIssistant", "root shell: persistent session up (mountMaster=" + useMountMaster + ")");
                return 1;
            }
            String diagStr = diag.toString();
            android.util.Log.e("AIssistant", "root shell: handshake failed (uid0=" + uid0 + ", mountMaster=" + useMountMaster + ")");
            if (isSuPermissionDeniedOutput(diagStr)) {
                if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
                return -1;
            }
        } catch (Throwable t) {
            android.util.Log.e("AIssistant", "root shell: " + t);
            if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
            if (isSuPermissionDeniedOutput(t.getMessage())) {
                return -1;
            }
            return 0;
        }
        if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
        return 0;
    }

    /** null = the persistent shell could not serve this call (caller falls back to spawning) */
    private static String runInShell(String script, int timeoutSec) {
        synchronized (shellLock) {
            if (!openShellLocked()) return null;
            final String id = String.valueOf(System.nanoTime());
            try {
                // Marker starts on its own line even when command output has no trailing newline.
                shellIn.write(wrapPersistentCommand(script, MARK, id));
                shellIn.flush();
            } catch (Throwable t) {
                closeShell();
                shellBroken = true;
                return "[uncertain delivery: shell write failed; inspect state before retrying]";
            }
            final StringBuilder sb = new StringBuilder();
            final int[] rc = new int[]{-1};
            final java.util.concurrent.atomic.AtomicBoolean sawMark = new java.util.concurrent.atomic.AtomicBoolean();
            final java.io.BufferedReader r = shellOut;
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        String line;
                        while ((line = r.readLine()) != null) {
                            String prefix = MARK + id + "_";
                            if (line.startsWith(prefix)) {
                                rc[0] = parseExitMarkerCode(line, prefix);
                                sawMark.set(true);
                                return;
                            }
                            if (sb.length() < MAX_OUT) sb.append(line).append('\n');
                        }
                    } catch (Throwable ignored) { }
                }
            });
            reader.setDaemon(true);
            reader.start();
            long deadline = System.currentTimeMillis() + Math.max(1, timeoutSec) * 1000L;
            while (!sawMark.get()) {
                if (cancelled) {
                    closeShell();                      // killing the session kills the running command
                    return "[stopped by user]";
                }
                if (System.currentTimeMillis() > deadline) {
                    killPgFile(PGFILE, true);
                    closeShell();
                    return trim(sb.toString()) + "\n[timeout after " + timeoutSec + "s]";
                }
                if (!reader.isAlive() && !sawMark.get()) {
                    closeShell();
                    return trim(sb.toString()) + "\n[shell exited unexpectedly]";
                }
                try { reader.join(120); } catch (Throwable ignored) { }
            }
            String out = trim(sb.toString());
            return out + (rc[0] == 0 || rc[0] < 0 ? "" : "\n[exit " + rc[0] + "]");
        }
    }

    /** `retryRoot` is reserved for status probes and an explicit user root request. */
    private static String run(String script, int timeoutSec, boolean retryRoot) {
        if (!retryRoot && Boolean.FALSE.equals(granted)) return runUnprivileged(script, timeoutSec);
        // long/batch commands keep their own process so the shared shell stays free for UI polling
        String fast = timeoutSec >= 60 ? null : runInShell(script, timeoutSec);
        if (fast != null) return fast;
        String result = runSpawn(script, timeoutSec);
        if (!retryRoot && isRootUnavailable(result)) {
            if (Boolean.TRUE.equals(granted)) {
                String probe = runSpawn("id -u", 5);
                if (probe != null && probe.trim().startsWith("0")) {
                    return result;
                }
            }
            granted = Boolean.FALSE;
            closeShell();
            return runUnprivileged(script, timeoutSec);
        }
        return result;
    }

    private static boolean isRootUnavailable(String output) {
        return isRootUnavailableOutput(output);
    }

    public static boolean isRootUnavailableOutput(String output) {
        if (output == null) return true;
        return com.aissistant.core.NativeCore.callBoolean(
                "execution.rootshell", "isRootUnavailableOutput", output);
    }

    /** Execute the same bounded script as the app UID when su is unavailable. Protected paths
     * fail normally, while chat, app-private workspaces, system-readable probes and UI helpers
     * remain usable on a non-root device. */
    private static String runUnprivileged(String script, int timeoutSec) {
        Process p = null;
        final String pg = unprivPgFile();
        try {
            String launch = script == null ? "" : script;
            if (!pg.isEmpty()) {
                String inner = "echo $$ > " + posixQuote(pg) + "; " + launch;
                String qInner = posixQuote(inner);
                launch = "if command -v setsid >/dev/null 2>&1; then setsid sh -c " + qInner
                        + "; else sh -c " + qInner + "; fi";
            }
            p = new ProcessBuilder("/system/bin/sh", "-c", launch)
                    .redirectErrorStream(true).start();
            live = p;
            try { p.getOutputStream().close(); } catch (Throwable ignored) { }
            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    try (InputStream is = proc.getInputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) >= 0) {
                            if (sb.length() < MAX_OUT) {
                                sb.append(new String(buf, 0, Math.min(n, MAX_OUT - sb.length()), "UTF-8"));
                            }
                        }
                    } catch (Throwable ignored) { }
                }
            });
            reader.setDaemon(true);
            reader.start();
            boolean finished = false;
            long deadline = System.currentTimeMillis() + Math.max(1, timeoutSec) * 1000L;
            while (true) {
                if (p.waitFor(200, TimeUnit.MILLISECONDS)) { finished = true; break; }
                if (cancelled) {
                    p.destroyForcibly();
                    reader.join(1500);
                    return trim(sb.toString()) + "\n[stopped by user; non-root shell]";
                }
                if (System.currentTimeMillis() > deadline) break;
            }
            if (!finished) {
                killPgFile(pg, false);
                p.destroyForcibly();
                reader.join(1500);
                return trim(sb.toString()) + "\n[timeout after " + timeoutSec + "s; non-root shell]";
            }
            reader.join(2000);
            String out = trim(sb.toString());
            return out + (p.exitValue() == 0 ? "" : "\n[exit " + p.exitValue() + "; non-root shell]");
        } catch (Throwable t) {
            return "sandbox shell unavailable: " + t;
        } finally {
            if (live == p) live = null;
            if (p != null) p.destroy();
            if (!pg.isEmpty()) {
                try { new java.io.File(pg).delete(); } catch (Throwable ignored) { }
            }
        }
    }

    /** fallback: one `su -c` process per call (used when the persistent shell is unavailable) */
    private static String runSpawn(String script, int timeoutSec) {
        boolean tryMm = !Boolean.FALSE.equals(mountMasterSupported);
        String result = runSpawnWithFlag(script, timeoutSec, tryMm);
        if (tryMm && mountMasterSupported == null && looksLikeUnsupportedSuMountMaster(result)) {
            mountMasterSupported = Boolean.FALSE;
            return runSpawnWithFlag(script, timeoutSec, false);
        }
        return result;
    }

    private static String runSpawnWithFlag(String script, int timeoutSec, boolean useMountMaster) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    suCommand(useMountMaster, "-c", wrapSpawnCommand(PGFILE, script)));
            pb.redirectErrorStream(true);
            p = pb.start();
            live = p;
            try { p.getOutputStream().close(); } catch (Throwable ignored) { }

            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    InputStream is = null;
                    try {
                        is = proc.getInputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) >= 0) {
                            if (sb.length() < MAX_OUT) {
                                sb.append(new String(buf, 0, n, "UTF-8"));
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { if (is != null) is.close(); } catch (Throwable ignored) { }
                    }
                }
            });
            reader.setDaemon(true);
            reader.start();

            boolean finished = false;
            long deadline = System.currentTimeMillis() + Math.max(1, timeoutSec) * 1000L;
            while (true) {
                if (p.waitFor(200, TimeUnit.MILLISECONDS)) { finished = true; break; }
                if (cancelled) {
                    p.destroyForcibly();
                    reader.join(1500);
                    return trim(sb.toString()) + "\n[stopped by user]";
                }
                if (System.currentTimeMillis() > deadline) break;
            }
            if (!finished) {
                killPgFile(PGFILE, true);
                p.destroyForcibly();
                reader.join(1500);
                return trim(sb.toString()) + "\n[timeout after " + timeoutSec + "s]";
            }
            reader.join(2000);
            int rc = p.exitValue();
            String out = trim(sb.toString());
            return out + (rc == 0 ? "" : "\n[exit " + rc + "]");
        } catch (Throwable t) {
            return "root shell unavailable: " + t
                    + "\n(grant root to AI-ssistant in KernelSU, Magisk, APatch, or your root manager, then retry)";
        } finally {
            if (live == p) live = null;
            if (p != null) p.destroy();
        }
    }

    private static String trim(String s) {
        return trimOutput(s);
    }

    public static String trimOutput(String s) {
        if (s == null) return "";
        return com.aissistant.core.NativeCore.callString(
                "execution.rootshell", "trimOutput", s);
    }

    /** single-line probe used by the UI status pill */
    static String probe() {
        String out = run("id; echo ---; getprop ro.build.version.release; echo ---; getprop ro.product.model", 20);
        return out == null ? "" : out.trim();
    }
}
