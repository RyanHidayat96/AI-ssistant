package com.aissistant.app.local;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade backed by `pure-domain-rs` for GGUF catalog parsing and hardware sizing.
 */
public final class LocalModelCatalog {

    public enum RamVerdict {
        OK,
        TIGHT,
        INSUFFICIENT
    }

    public static final class Entry {
        public final String id;
        public final String name;
        public final String filename;
        public final String url;
        public final long sizeBytes;
        public final int minRamGb;
        public final int defaultCtx;
        public final boolean supportsTools;
        public final boolean uncensored;
        public final String badge;
        public final boolean recommended;

        public Entry(String id, String name, String filename, String url, long sizeBytes,
                     int minRamGb, int defaultCtx, boolean supportsTools, boolean uncensored,
                     String badge, boolean recommended) {
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.filename = filename == null ? "" : filename.trim();
            this.url = url == null ? "" : url.trim();
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.minRamGb = Math.max(1, minRamGb);
            this.defaultCtx = Math.max(1024, defaultCtx);
            this.supportsTools = supportsTools;
            this.uncensored = uncensored;
            this.badge = badge == null ? "" : badge.trim();
            this.recommended = recommended;
        }
    }

    private LocalModelCatalog() { }

    public static List<Entry> parse(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            String normalized = AissistantCoreNative.callString("pure-domain-rs", "parseCatalog", json);
            JSONArray arr = new JSONArray(normalized);
            List<Entry> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(new Entry(
                        o.optString("id", ""),
                        o.optString("name", ""),
                        o.optString("filename", ""),
                        o.optString("url", ""),
                        o.optLong("sizeBytes", 0L),
                        o.optInt("minRamGb", 4),
                        o.optInt("defaultCtx", 4096),
                        o.optBoolean("supportsTools", false),
                        o.optBoolean("uncensored", true),
                        o.optString("badge", ""),
                        o.optBoolean("recommended", false)));
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static RamVerdict assessRam(long totalRamBytes, int minRamGb) {
        return RamVerdict.valueOf(AissistantCoreNative.callString(
                "pure-domain-rs", "assessRam", totalRamBytes, minRamGb));
    }

    public static int recommendedThreads(int availableProcessors) {
        return AissistantCoreNative.callInt("pure-domain-rs", "recommendedThreads", availableProcessors);
    }

    public static int recommendedBatchThreads(int availableProcessors) {
        return AissistantCoreNative.callInt("pure-domain-rs", "recommendedBatchThreads", availableProcessors);
    }

    public static int recommendedCtxSize(long totalRamBytes) {
        return AissistantCoreNative.callInt("pure-domain-rs", "recommendedCtxSize", totalRamBytes);
    }

    public static String formatSizeGb(long bytes) {
        return AissistantCoreNative.callString("pure-domain-rs", "formatSizeGb", bytes);
    }
}
