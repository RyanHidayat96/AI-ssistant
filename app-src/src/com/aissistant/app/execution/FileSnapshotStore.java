package com.aissistant.app.execution;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Thin JNI handle facade over Rust {@code aissistant-execution} per-workspace snapshot history.
 */
public final class FileSnapshotStore {

    public static final int MAX_SNAPSHOTS = 32;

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

    private final long nativeHandle;

    public FileSnapshotStore(File workDir) {
        String base = workDir != null ? workDir.getAbsolutePath() : ".";
        this.nativeHandle = NativeCore.callLong(
                "execution.fuzzy", "snapshotStoreNew", base);
    }

    long nativeHandle() {
        return nativeHandle;
    }

    public synchronized String captureBeforeWrite(String normalizedPath,
                                                  boolean existedBefore,
                                                  byte[] priorBytes) {
        String b64 = priorBytes == null ? null : Base64.getEncoder().encodeToString(priorBytes);
        return NativeCore.callString(
                "execution.fuzzy", "snapshotCapture",
                nativeHandle, normalizedPath, existedBefore, b64);
    }

    public synchronized PopResult popLatest(String optionalNormalizedPath) {
        String raw = NativeCore.callString(
                "execution.fuzzy", "snapshotPopLatest",
                nativeHandle, optionalNormalizedPath);
        try {
            JSONObject o = new JSONObject(raw);
            if (!o.optBoolean("found", false)) {
                return PopResult.miss(o.optString("error", "No snapshot found."));
            }
            SnapshotEntry entry = entryFromJson(o.getJSONObject("entry"));
            byte[] prior = o.isNull("priorB64")
                    ? null
                    : Base64.getDecoder().decode(o.optString("priorB64", ""));
            return PopResult.hit(entry, prior);
        } catch (Throwable e) {
            return PopResult.miss("Failed to pop snapshot: " + e.getMessage());
        }
    }

    public synchronized List<SnapshotEntry> listSnapshots() {
        String raw = NativeCore.callString(
                "execution.fuzzy", "snapshotList", nativeHandle);
        List<SnapshotEntry> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) out.add(entryFromJson(item));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public synchronized int size() {
        return NativeCore.callInt(
                "execution.fuzzy", "snapshotSize", nativeHandle);
    }

    public synchronized JSONArray collectTurnBaseline() {
        String raw = NativeCore.callString(
                "execution.fuzzy", "snapshotCollectTurnBaseline", nativeHandle);
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private static SnapshotEntry entryFromJson(JSONObject e) {
        String fp = e.optString("snapshotFilePath", "");
        File file = fp.isEmpty() ? null : new File(fp);
        return new SnapshotEntry(
                e.optString("id", ""),
                e.optString("normalizedPath", ""),
                e.optBoolean("existedBefore", false),
                file,
                e.optLong("byteCount", 0L),
                e.optLong("timestampMs", 0L));
    }
}
