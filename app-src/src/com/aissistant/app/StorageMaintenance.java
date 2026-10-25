package com.aissistant.app;

import java.io.File;

/** Storage accounting and selective cleanup with explicit ownership boundaries. */
final class StorageMaintenance {
    private StorageMaintenance() { }

    static long managedBytes(File filesDir) {
        if (filesDir == null) return 0L;
        long evidence = sizeOf(new File(filesDir, "agent-memory"));
        long cache = sizeOf(new File(filesDir, "agent-cache"));
        long exports = sizeOf(new File(filesDir, "agent-exports"));
        long attachments = sizeOf(new File(filesDir, "attachments"));
        return evidence + cache + exports + attachments;
    }

    /** Keeps active session directory plus durable learnings/tool route records in memory root. */
    static long clearHistoricalEvidence(File filesDir, String activeSessionId) {
        if (filesDir == null) return 0L;
        File root = new File(filesDir, "agent-memory");
        File[] children = root.listFiles();
        if (children == null) return 0L;
        String active = safeSegment(activeSessionId);
        long removed = 0L;
        for (File child : children) {
            if (!child.isDirectory() || child.getName().equals(active)) continue;
            removed += deleteTree(child);
        }
        return removed;
    }

    /** Deletes local renderer/cache material only. Never touches tools or durable run state. */
    static long clearCache(File filesDir) {
        return filesDir == null ? 0L : deleteTree(new File(filesDir, "agent-cache"));
    }

    /** Export staging is separate from shared tools and from current session evidence. */
    static long clearSessionExports(File filesDir) {
        return filesDir == null ? 0L : deleteTree(new File(filesDir, "agent-exports"));
    }

    static long sizeOf(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return Math.max(0L, file.length());
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) total += sizeOf(child);
        return total;
    }

    private static long deleteTree(File file) {
        if (file == null || !file.exists()) return 0L;
        long removed = sizeOf(file);
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
        return removed;
    }

    private static String safeSegment(String value) {
        String safe = value == null ? "default" : value.replaceAll("[^A-Za-z0-9_.-]", "_");
        return safe.isEmpty() || ".".equals(safe) || "..".equals(safe) ? "default" : safe;
    }

    static String human(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return (bytes / 1024L) + " KB";
        return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024d * 1024d));
    }
}
