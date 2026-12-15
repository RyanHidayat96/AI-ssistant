package com.aissistant.app.local;

import com.aissistant.core.NativeCore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade backed by {@code aissistant-data} for GGUF file utilities.
 */
public final class LocalModelFiles {

    /** 256 MB safety buffer so OS storage stays healthy after downloading a model. */
    public static final long STORAGE_HEADROOM_BYTES = 256L * 1024L * 1024L;

    private LocalModelFiles() { }

    /** Validates GGUF magic header ('G','G','U','F') and supported version (2 or 3). */
    public static boolean validateGgufHeader(File file) {
        if (file == null) return false;
        return NativeCore.callBoolean("data.local_models", "validateGgufHeader", file.getPath());
    }

    public static String sanitizeFilename(String rawName) {
        return NativeCore.callString(
                "data.local_models", "sanitizeFilename",
                rawName == null ? "" : rawName,
                System.currentTimeMillis());
    }

    public static List<File> listGgufFiles(File dir) {
        if (dir == null) return Collections.emptyList();
        List<String> names = NativeCore.callStringList("data.local_models", "listGgufFiles", dir.getPath());
        if (names.isEmpty()) return Collections.emptyList();
        List<File> out = new ArrayList<>(names.size());
        for (String name : names) {
            out.add(new File(dir, name));
        }
        return out;
    }

    public static boolean deleteModelFile(File dir, String filename) {
        if (dir == null || filename == null || filename.trim().isEmpty()) return false;
        return NativeCore.callBoolean("data.local_models", "deleteModelFile", dir.getPath(), filename);
    }

    public static boolean hasEnoughSpace(long freeBytes, long requiredBytes) {
        return NativeCore.callBoolean("data.local_models", "hasEnoughSpace", freeBytes, requiredBytes);
    }

    public static boolean shouldEnableJinja(String modelPath, boolean toolsEnabled) {
        if (!toolsEnabled) return false;
        String low = modelPath == null ? "" : modelPath.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("gemma-2") || low.contains("gemma2")) return false;
        return true;
    }
}
