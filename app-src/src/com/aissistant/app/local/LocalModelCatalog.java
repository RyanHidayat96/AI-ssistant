package com.aissistant.app.local;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Curated on-device uncensored GGUF catalog parser and Android hardware sizing advisor.
 * Pure Java with zero Android framework dependencies so JVM tests can exercise every rule.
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
            JSONArray arr = new JSONArray(json);
            List<Entry> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                String filename = o.optString("filename", "").trim();
                String url = o.optString("url", "").trim();
                if (id.isEmpty() || filename.isEmpty() || url.isEmpty()) continue;
                out.add(new Entry(
                        id,
                        o.optString("name", id),
                        filename,
                        url,
                        o.optLong("sizeBytes", 0L),
                        o.optInt("minRamGb", 4),
                        o.optInt("defaultCtx", 4096),
                        o.optBoolean("supportsTools", false),
                        o.optBoolean("uncensored", true),
                        o.optString("badge", ""),
                        o.optBoolean("recommended", false)
                ));
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /** Evaluates whether the device has enough total RAM for a catalog model's footprint. */
    public static RamVerdict assessRam(long totalRamBytes, int minRamGb) {
        if (totalRamBytes <= 0L || minRamGb <= 0) return RamVerdict.OK;
        double totalGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0);
        if (totalGb < minRamGb * 0.85) return RamVerdict.INSUFFICIENT;
        if (totalGb < minRamGb) return RamVerdict.TIGHT;
        return RamVerdict.OK;
    }

    /** Targets performance cores on big.LITTLE ARM SoCs (half of cores, clamped 2..6). */
    public static int recommendedThreads(int availableProcessors) {
        int cpus = Math.max(1, availableProcessors);
        return Math.max(2, Math.min(6, cpus / 2));
    }

    /** Uses more cores for parallel prompt prefill while leaving headroom for Android UI. */
    public static int recommendedBatchThreads(int availableProcessors) {
        int cpus = Math.max(1, availableProcessors);
        return Math.min(8, Math.max(recommendedThreads(cpus), cpus - 2));
    }

    /** Scales default context window to available device RAM to avoid KV-cache OOM. */
    public static int recommendedCtxSize(long totalRamBytes) {
        if (totalRamBytes <= 0L) return 4096;
        double totalGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0);
        if (totalGb >= 7.5) return 8192;
        if (totalGb >= 5.0) return 4096;
        return 2048;
    }

    public static String formatSizeGb(long bytes) {
        if (bytes <= 0L) return "0.0 GB";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 0.1) return String.format(Locale.US, "%.1f GB", gb);
        double mb = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.0f MB", Math.max(1.0, mb));
    }
}
