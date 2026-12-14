package com.aissistant.app.local;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java GGUF file utilities (header validation, filename sanitization, directory listing,
 * deletion, and storage headroom checks) testable without Android SDK stubs.
 */
public final class LocalModelFiles {

    /** 256 MB safety buffer so OS storage stays healthy after downloading a model. */
    public static final long STORAGE_HEADROOM_BYTES = 256L * 1024L * 1024L;
    private static final int MIN_GGUF_BYTES = 24;

    private LocalModelFiles() { }

    /** Validates GGUF magic header ('G','G','U','F') and supported version (2 or 3). */
    public static boolean validateGgufHeader(File file) {
        if (file == null || !file.isFile() || file.length() < MIN_GGUF_BYTES) return false;
        byte[] buf = new byte[8];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < 8) {
                int n = in.read(buf, off, 8 - off);
                if (n < 0) return false;
                off += n;
            }
        } catch (IOException ignored) {
            return false;
        }
        if (buf[0] != 'G' || buf[1] != 'G' || buf[2] != 'U' || buf[3] != 'F') return false;
        long version = (buf[4] & 0xFFL)
                | ((buf[5] & 0xFFL) << 8)
                | ((buf[6] & 0xFFL) << 16)
                | ((buf[7] & 0xFFL) << 24);
        return version == 2L || version == 3L;
    }

    public static String sanitizeFilename(String rawName) {
        String s = rawName == null ? "" : rawName.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^_+|_+$", "");
        if (s.isEmpty()) s = "local-model-" + System.currentTimeMillis();
        if (!s.toLowerCase(Locale.ROOT).endsWith(".gguf")) s += ".gguf";
        return s;
    }

    public static List<File> listGgufFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return Collections.emptyList();
        List<File> out = new ArrayList<>();
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".gguf")) {
                out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }

    public static boolean deleteModelFile(File dir, String filename) {
        if (dir == null || filename == null || filename.trim().isEmpty()) return false;
        String safe = new File(filename).getName();
        File target = new File(dir, safe);
        File part = new File(dir, safe + ".part");
        boolean removed = false;
        if (part.exists()) removed = part.delete();
        if (target.exists()) removed = target.delete() || removed;
        return removed;
    }

    public static boolean hasEnoughSpace(long freeBytes, long requiredBytes) {
        if (requiredBytes <= 0L) return freeBytes > STORAGE_HEADROOM_BYTES;
        return freeBytes >= requiredBytes + STORAGE_HEADROOM_BYTES;
    }
}
