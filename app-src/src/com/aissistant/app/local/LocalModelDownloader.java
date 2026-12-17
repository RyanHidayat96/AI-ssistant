package com.aissistant.app.local;

import android.content.Context;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Resumable HTTP downloader for local GGUF models with Range resume, redirect handling,
 * progress throttling, WakeLock protection, and GGUF header verification before finalizing.
 */
public final class LocalModelDownloader {

    public interface Callback {
        void onProgress(long downloadedBytes, long totalBytes, long bytesPerSec);
        void onCompleted(File modelFile);
        void onPaused(long downloadedBytes, long totalBytes);
        void onError(String message);
    }

    private static final int MODE_RUN = 0;
    private static final int MODE_PAUSE = 1;
    private static final int MODE_CANCEL = 2;
    private static final int MAX_REDIRECTS = 6;

    private static final class DownloadTask {
        final AtomicInteger mode = new AtomicInteger(MODE_RUN);
        volatile HttpURLConnection activeConn;
    }

    private static final Map<String, DownloadTask> activeTasks = new ConcurrentHashMap<>();

    private LocalModelDownloader() { }

    public static boolean isDownloading(String modelId) {
        return modelId != null && activeTasks.containsKey(modelId);
    }

    public static void pause(String modelId) {
        stopTask(modelId, MODE_PAUSE);
    }

    public static void cancel(String modelId) {
        stopTask(modelId, MODE_CANCEL);
    }

    public static boolean clearPartial(Context ctx, String filename) {
        if (ctx == null || filename == null || filename.trim().isEmpty()) return false;
        File dir = LocalModelStore.modelsDir(ctx);
        String safe = LocalModelStore.sanitizeFilename(filename);
        File part = new File(dir, safe + ".part");
        return part.exists() && part.delete();
    }

    private static void stopTask(String modelId, int targetMode) {
        DownloadTask task = modelId == null ? null : activeTasks.get(modelId);
        if (task == null) return;
        task.mode.set(targetMode);
        final HttpURLConnection c = task.activeConn;
        if (c != null) {
            Thread killer = new Thread(new Runnable() {
                @Override public void run() {
                    try { c.disconnect(); } catch (Throwable ignored) { }
                }
            }, "gguf-dl-stop");
            killer.setDaemon(true);
            killer.start();
        }
    }

    public static void downloadAsync(final Context ctx, final LocalModelCatalog.Entry entry, final Callback cb) {
        if (ctx == null || entry == null || entry.url.isEmpty()) {
            if (cb != null) cb.onError("invalid model download entry");
            return;
        }
        final DownloadTask task = new DownloadTask();
        if (activeTasks.putIfAbsent(entry.id, task) != null) {
            if (cb != null) cb.onError("download already active");
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                runDownload(ctx.getApplicationContext(), entry, task, cb);
            }
        }, "gguf-dl-" + entry.id);
        t.setDaemon(true);
        t.start();
    }

    private static void runDownload(Context ctx, LocalModelCatalog.Entry entry,
                                    DownloadTask task, Callback cb) {
        File dir = LocalModelStore.modelsDir(ctx);
        String filename = LocalModelStore.sanitizeFilename(entry.filename);
        File finalFile = new File(dir, filename);
        File partFile = new File(dir, filename + ".part");
        PowerManager.WakeLock wake = null;
        HttpURLConnection conn = null;

        File completedFile = null;
        boolean notifyPaused = false;
        long pausedBytes = 0L;
        long pausedTotal = entry.sizeBytes;
        String errorMsg = null;

        try {
            if (finalFile.isFile() && LocalModelStore.validateGgufHeader(finalFile)) {
                completedFile = finalFile;
                return;
            }
            long existing = partFile.isFile() ? Math.max(0L, partFile.length()) : 0L;
            long remainingNeed = Math.max(0L, entry.sizeBytes - existing);
            long free = LocalModelStore.freeBytes(dir);
            if (!LocalModelStore.hasEnoughSpace(free, remainingNeed)) {
                errorMsg = "not enough free storage (needs "
                        + LocalModelCatalog.formatSizeGb(remainingNeed + LocalModelStore.STORAGE_HEADROOM_BYTES) + ")";
                return;
            }

            try {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aissistant:gguf-dl");
                    wake.acquire(60L * 60L * 1000L);
                }
            } catch (Throwable ignored) { }

            conn = openWithRedirects(entry.url, existing, task);
            int code = conn.getResponseCode();
            boolean append = (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L);
            if (code == HttpURLConnection.HTTP_OK) {
                existing = 0L;
                append = false;
            } else if (code == 416) {
                if (partFile.exists()) partFile.delete();
                existing = 0L;
                conn.disconnect();
                conn = openWithRedirects(entry.url, 0L, task);
                code = conn.getResponseCode();
            }
            if (task.mode.get() != MODE_RUN) {
                notifyPaused = true;
                if (task.mode.get() == MODE_CANCEL) {
                    if (partFile.exists()) partFile.delete();
                    pausedBytes = 0L;
                } else {
                    pausedBytes = partFile.isFile() ? partFile.length() : existing;
                }
                return;
            }
            if (code < 200 || code >= 300) {
                errorMsg = "HTTP " + code + " downloading " + filename;
                return;
            }

            long contentLen = conn.getContentLengthLong();
            long total = contentLen > 0L ? (existing + contentLen) : entry.sizeBytes;
            pausedTotal = total;
            if (!append && contentLen > 0L && !LocalModelStore.hasEnoughSpace(free, contentLen)) {
                errorMsg = "not enough free storage";
                return;
            }

            byte[] buf = new byte[64 * 1024];
            long downloaded = existing;
            long windowBytes = 0L;
            long windowStart = System.currentTimeMillis();
            long lastEmit = 0L;

            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile, append)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    int m = task.mode.get();
                    if (m != MODE_RUN) {
                        out.flush();
                        notifyPaused = true;
                        pausedBytes = downloaded;
                        break;
                    }
                    if (n == 0) continue;
                    out.write(buf, 0, n);
                    downloaded += n;
                    windowBytes += n;
                    long now = System.currentTimeMillis();
                    if (now - lastEmit >= 350L) {
                        long dt = Math.max(1L, now - windowStart);
                        long bps = (windowBytes * 1000L) / dt;
                        if (dt >= 2000L) {
                            windowBytes = 0L;
                            windowStart = now;
                        }
                        lastEmit = now;
                        if (cb != null) cb.onProgress(downloaded, total, bps);
                    }
                }
                out.flush();
            }

            if (task.mode.get() == MODE_CANCEL) {
                if (partFile.exists()) partFile.delete();
                notifyPaused = true;
                pausedBytes = 0L;
                return;
            }
            if (task.mode.get() == MODE_PAUSE || notifyPaused) {
                notifyPaused = true;
                pausedBytes = partFile.isFile() ? partFile.length() : downloaded;
                return;
            }

            if (total > 0L && downloaded < total) {
                pausedBytes = partFile.isFile() ? partFile.length() : downloaded;
                errorMsg = "download incomplete (" + downloaded + " / " + total + " bytes); tap Resume";
                return;
            }
            if (total <= 0L && entry.sizeBytes > 0L && downloaded < (long) (entry.sizeBytes * 0.98)) {
                pausedBytes = partFile.isFile() ? partFile.length() : downloaded;
                errorMsg = "download truncated (" + downloaded + " bytes); tap Resume";
                return;
            }
            if (!LocalModelStore.validateGgufHeader(partFile)) {
                partFile.delete();
                errorMsg = "downloaded file is not a valid GGUF model";
                return;
            }
            if (finalFile.exists()) finalFile.delete();
            if (!partFile.renameTo(finalFile)) {
                errorMsg = "failed to move downloaded GGUF into place";
                return;
            }
            completedFile = finalFile;
        } catch (Throwable t) {
            int m = task.mode.get();
            if (m == MODE_CANCEL) {
                if (partFile.exists()) partFile.delete();
                notifyPaused = true;
                pausedBytes = 0L;
            } else if (m == MODE_PAUSE) {
                notifyPaused = true;
                pausedBytes = partFile.isFile() ? partFile.length() : 0L;
            } else {
                errorMsg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
        } finally {
            task.activeConn = null;
            activeTasks.remove(entry.id, task);
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) { }
            }
            if (wake != null && wake.isHeld()) {
                try { wake.release(); } catch (Throwable ignored) { }
            }
        }

        // Dispatch terminal callbacks ONLY after activeTasks has been cleared so UI re-renders
        // see isDownloading(entry.id) == false and immediately switch Pause -> Resume.
        if (cb == null) return;
        if (completedFile != null) {
            cb.onCompleted(completedFile);
        } else if (notifyPaused) {
            cb.onPaused(pausedBytes, pausedTotal);
        } else if (errorMsg != null) {
            cb.onError(errorMsg);
        }
    }

    private static HttpURLConnection openWithRedirects(String startUrl, long rangeOffset,
                                                     DownloadTask task) throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (task.mode.get() != MODE_RUN) throw new IOException("stopped");
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            task.activeConn = conn;
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(25000);
            conn.setReadTimeout(45000);
            conn.setRequestProperty("User-Agent", "AI-ssistant/1.3 (Android)");
            if (rangeOffset > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeOffset + "-");
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new IOException("redirect without Location header");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("too many HTTP redirects");
    }
}
