package com.aissistant.app.local;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Android SAF/storage wrapper over {@link LocalModelFiles} for on-device GGUF files.
 */
public final class LocalModelStore {

    public static final long STORAGE_HEADROOM_BYTES = LocalModelFiles.STORAGE_HEADROOM_BYTES;

    public interface ImportProgressCb {
        void onProgress(long copiedBytes, long totalBytes);
        boolean isCancelled();
    }

    private LocalModelStore() { }

    public static boolean validateGgufHeader(File file) {
        return LocalModelFiles.validateGgufHeader(file);
    }

    public static String sanitizeFilename(String rawName) {
        return LocalModelFiles.sanitizeFilename(rawName);
    }

    public static List<File> listGgufFiles(File dir) {
        return LocalModelFiles.listGgufFiles(dir);
    }

    public static boolean deleteModelFile(File dir, String filename) {
        return LocalModelFiles.deleteModelFile(dir, filename);
    }

    public static boolean hasEnoughSpace(long freeBytes, long requiredBytes) {
        return LocalModelFiles.hasEnoughSpace(freeBytes, requiredBytes);
    }

    public static File modelsDir(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        File base = ext != null ? ext : ctx.getFilesDir();
        File dir = new File(base, "models");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static long freeBytes(File dir) {
        if (dir == null) return 0L;
        try {
            if (!dir.exists()) dir.mkdirs();
            StatFs stat = new StatFs(dir.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Throwable ignored) {
            return dir.getUsableSpace();
        }
    }

    public static long deviceTotalRamBytes(Context ctx) {
        if (ctx == null) return 0L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return Math.max(0L, mi.totalMem);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static long deviceAvailableRamBytes(Context ctx) {
        if (ctx == null) return 0L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return Math.max(0L, mi.availMem);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static String deviceProfileLabel() {
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String deviceName;
        if (model.isEmpty()) {
            deviceName = brand.isEmpty() ? "Android" : brand;
        } else if (!brand.isEmpty() && !model.toLowerCase(java.util.Locale.US).startsWith(brand.toLowerCase(java.util.Locale.US))) {
            deviceName = brand + " " + model;
        } else {
            deviceName = model;
        }
        String soc = "";
        if (Build.VERSION.SDK_INT >= 31) {
            String s = Build.SOC_MODEL;
            if (s != null && !s.trim().isEmpty() && !Build.UNKNOWN.equalsIgnoreCase(s.trim())) {
                soc = s.trim();
            }
        }
        if (soc.isEmpty() && Build.HARDWARE != null && !Build.HARDWARE.trim().isEmpty()) {
            soc = Build.HARDWARE.trim();
        }
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        String abi = LocalLlmManager.isArm64Device() ? "arm64" : "unsupported-abi";
        StringBuilder sb = new StringBuilder(deviceName);
        if (!soc.isEmpty()) sb.append(" · ").append(soc);
        sb.append(" · ").append(cores).append("-core ").append(abi);
        return sb.toString();
    }

    public static String queryDisplayName(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return "";
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Throwable ignored) { }
        return uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment();
    }

    public static long querySize(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return -1L;
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Throwable ignored) { }
        return -1L;
    }

    /** Copies an external SAF URI into {@code modelsDir}, validates its GGUF header, and renames atomically. */
    public static File importFromUri(Context ctx, Uri uri, String preferredName, ImportProgressCb cb)
            throws IOException {
        File dir = modelsDir(ctx);
        String name = sanitizeFilename(
                (preferredName == null || preferredName.trim().isEmpty())
                        ? queryDisplayName(ctx, uri)
                        : preferredName);
        long total = querySize(ctx, uri);
        long avail = freeBytes(dir);
        if (total > 0L && !hasEnoughSpace(avail, total)) {
            throw new IOException("insufficient storage for " + name);
        }

        File part = new File(dir, name + ".import.part");
        File dest = new File(dir, name);
        if (dest.exists()) {
            String stem = name.substring(0, name.length() - 5);
            dest = new File(dir, stem + "-" + (System.currentTimeMillis() % 10000L) + ".gguf");
        }
        ContentResolver cr = ctx.getContentResolver();
        byte[] buf = new byte[64 * 1024];
        long copied = 0L;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("cannot open selected file");
            try (FileOutputStream out = new FileOutputStream(part, false)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (cb != null && cb.isCancelled()) {
                        throw new IOException("import cancelled");
                    }
                    if (n == 0) continue;
                    out.write(buf, 0, n);
                    copied += n;
                    if (cb != null) cb.onProgress(copied, total);
                }
                out.flush();
            }
            if (!validateGgufHeader(part)) {
                throw new IOException("not a valid GGUF v2/v3 file");
            }
            if (!part.renameTo(dest)) {
                throw new IOException("failed to finalize imported GGUF file");
            }
            return dest;
        } finally {
            if (part.exists()) part.delete();
        }
    }
}
