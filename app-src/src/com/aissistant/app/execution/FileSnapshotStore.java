package com.aissistant.app.execution;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Lightweight bounded per-workspace snapshot history under <workDir>/.snapshots/
 * so edit_file and write_file can safely rollback on mobile without Git subprocess overhead.
 */
public final class FileSnapshotStore {

    public static final int MAX_SNAPSHOTS = 32;
    private static final long MAX_SNAPSHOT_BYTES = 2L * 1024L * 1024L;

    public static final class SnapshotEntry {
        public final String id;
        public final String normalizedPath;
        public final boolean existedBefore;
        public final File snapshotFile;
        public final long byteCount;
        public final long timestampMs;

        SnapshotEntry(String id, String normalizedPath, boolean existedBefore,
                      File snapshotFile, long byteCount, long timestampMs) {
            this.id = id;
            this.normalizedPath = normalizedPath;
            this.existedBefore = existedBefore;
            this.snapshotFile = snapshotFile;
            this.byteCount = byteCount;
            this.timestampMs = timestampMs;
        }
    }

    public static final class PopResult {
        public final boolean found;
        public final SnapshotEntry entry;
        public final byte[] priorBytes;
        public final String error;

        private PopResult(boolean found, SnapshotEntry entry, byte[] priorBytes, String error) {
            this.found = found;
            this.entry = entry;
            this.priorBytes = priorBytes;
            this.error = error == null ? "" : error;
        }

        static PopResult hit(SnapshotEntry entry, byte[] priorBytes) {
            return new PopResult(true, entry, priorBytes, "");
        }

        static PopResult miss(String error) {
            return new PopResult(false, null, null, error);
        }
    }

    private final File snapshotDir;
    private final ArrayDeque<SnapshotEntry> entries = new ArrayDeque<SnapshotEntry>();
    private int seq = 0;

    public FileSnapshotStore(File workDir) {
        File base = workDir != null ? workDir : new File(".");
        this.snapshotDir = new File(base, ".snapshots");
    }

    public synchronized String captureBeforeWrite(String normalizedPath,
                                                  boolean existedBefore,
                                                  byte[] priorBytes) {
        if (normalizedPath == null || normalizedPath.trim().isEmpty()) {
            return "";
        }
        if (existedBefore && priorBytes != null && priorBytes.length > MAX_SNAPSHOT_BYTES) {
            return "";
        }
        if (!snapshotDir.exists() && !snapshotDir.mkdirs()) {
            return "";
        }
        seq++;
        long now = System.currentTimeMillis();
        String id = "snap_" + seq + "_" + (now % 100000L);
        File snapFile = null;
        long bytesLen = priorBytes == null ? 0L : priorBytes.length;

        if (existedBefore && priorBytes != null) {
            String safeBase = new File(normalizedPath).getName().replaceAll("[^a-zA-Z0-9._-]", "_");
            snapFile = new File(snapshotDir, id + "_" + safeBase);
            try {
                try (FileOutputStream fos = new FileOutputStream(snapFile)) {
                    fos.write(priorBytes);
                }
            } catch (IOException ignored) {
                return "";
            }
        }

        SnapshotEntry entry = new SnapshotEntry(id, normalizedPath, existedBefore, snapFile, bytesLen, now);
        entries.addLast(entry);
        while (entries.size() > MAX_SNAPSHOTS) {
            SnapshotEntry evicted = entries.removeFirst();
            deleteQuietly(evicted.snapshotFile);
        }
        return id;
    }

    public synchronized PopResult popLatest(String optionalNormalizedPath) {
        if (entries.isEmpty()) {
            return PopResult.miss("No snapshots recorded in this session.");
        }
        SnapshotEntry match = null;
        boolean filterPath = optionalNormalizedPath != null && !optionalNormalizedPath.trim().isEmpty();
        Iterator<SnapshotEntry> desc = entries.descendingIterator();
        while (desc.hasNext()) {
            SnapshotEntry candidate = desc.next();
            if (!filterPath || candidate.normalizedPath.equals(optionalNormalizedPath)) {
                match = candidate;
                break;
            }
        }
        if (match == null) {
            return PopResult.miss("No snapshot found for path: " + optionalNormalizedPath);
        }

        byte[] priorBytes = null;
        if (match.existedBefore) {
            if (match.snapshotFile == null || !match.snapshotFile.exists()) {
                return PopResult.miss("Snapshot file missing on disk for " + match.normalizedPath);
            }
            try {
                priorBytes = Files.readAllBytes(match.snapshotFile.toPath());
            } catch (IOException err) {
                return PopResult.miss("Failed to read snapshot: " + err.getMessage());
            }
        }

        entries.remove(match);
        deleteQuietly(match.snapshotFile);
        return PopResult.hit(match, priorBytes);
    }

    public synchronized List<SnapshotEntry> listSnapshots() {
        return new ArrayList<SnapshotEntry>(entries);
    }

    public synchronized int size() {
        return entries.size();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
