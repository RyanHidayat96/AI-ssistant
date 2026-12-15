package com.aissistant.app.local;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade backed by {@code aissistant-data} for GGUF catalog parsing and hardware sizing.
 */
public final class LocalModelCatalog {

    public enum RamVerdict {
        OK,
        TIGHT,
        INSUFFICIENT
    }

    public enum FitTier {
        OPTIMAL,
        BALANCED,
        HEAVY,
        UNSUPPORTED
    }

    public static final class FitAssessment {
        public final FitTier tier;
        public final int ramRatioPct;
        public final boolean storageOk;
        public final String reasonCode;
        public final boolean isTopPick;
        public final long optimalMaxBytes;
        public final long safeMaxBytes;

        public FitAssessment(FitTier tier, int ramRatioPct, boolean storageOk,
                             String reasonCode, boolean isTopPick,
                             long optimalMaxBytes, long safeMaxBytes) {
            this.tier = tier == null ? FitTier.BALANCED : tier;
            this.ramRatioPct = Math.max(0, ramRatioPct);
            this.storageOk = storageOk;
            this.reasonCode = reasonCode == null ? "OK" : reasonCode;
            this.isTopPick = isTopPick;
            this.optimalMaxBytes = Math.max(0L, optimalMaxBytes);
            this.safeMaxBytes = Math.max(0L, safeMaxBytes);
        }

        public static FitAssessment fromJson(JSONObject o) {
            if (o == null) {
                return new FitAssessment(FitTier.BALANCED, 0, true, "OK", false, 0L, 0L);
            }
            FitTier parsedTier;
            try {
                String raw = o.has("fitTier") ? o.optString("fitTier", "BALANCED") : o.optString("tier", "BALANCED");
                parsedTier = FitTier.valueOf(raw);
            } catch (Throwable ignored) {
                parsedTier = FitTier.BALANCED;
            }
            return new FitAssessment(
                    parsedTier,
                    o.optInt("ramRatioPct", 0),
                    o.optBoolean("storageOk", true),
                    o.optString("reasonCode", "OK"),
                    o.optBoolean("isTopPick", false),
                    o.optLong("optimalMaxBytes", 0L),
                    o.optLong("safeMaxBytes", 0L));
        }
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
        public final int qualityScore;
        public final String summary;
        public final String summaryId;
        public final FitAssessment fit;

        public Entry(String id, String name, String filename, String url, long sizeBytes,
                     int minRamGb, int defaultCtx, boolean supportsTools, boolean uncensored,
                     String badge, boolean recommended) {
            this(id, name, filename, url, sizeBytes, minRamGb, defaultCtx, supportsTools,
                    uncensored, badge, recommended, recommended ? 75 : 50, "", "", null);
        }

        public Entry(String id, String name, String filename, String url, long sizeBytes,
                     int minRamGb, int defaultCtx, boolean supportsTools, boolean uncensored,
                     String badge, boolean recommended, int qualityScore, String summary,
                     String summaryId, FitAssessment fit) {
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
            this.qualityScore = Math.max(0, Math.min(100, qualityScore));
            this.summary = summary == null ? "" : summary.trim();
            this.summaryId = summaryId == null ? "" : summaryId.trim();
            this.fit = fit;
        }
    }

    private LocalModelCatalog() { }

    private static Entry entryFromJson(JSONObject o, boolean includeFit) {
        return new Entry(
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
                o.optBoolean("recommended", false),
                o.optInt("qualityScore", 50),
                o.optString("summary", ""),
                o.optString("summaryId", ""),
                includeFit ? FitAssessment.fromJson(o) : null);
    }

    public static List<Entry> parse(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            String normalized = NativeCore.callString("data.local_models", "parseCatalog", json);
            JSONArray arr = new JSONArray(normalized);
            List<Entry> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(entryFromJson(o, false));
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static FitAssessment assessModelFit(long totalRamBytes, long availRamBytes,
                                               long freeStorageBytes, long sizeBytes,
                                               int minRamGb, boolean isArm64, boolean isDownloaded) {
        try {
            String json = NativeCore.callString("data.local_models", "assessModelFit",
                    totalRamBytes, availRamBytes, freeStorageBytes, sizeBytes,
                    minRamGb, isArm64, isDownloaded);
            return FitAssessment.fromJson(new JSONObject(json));
        } catch (Throwable ignored) {
            return new FitAssessment(FitTier.BALANCED, 0, true, "OK", false, 0L, 0L);
        }
    }

    public static List<Entry> rankForDevice(String catalogJson, long totalRamBytes,
                                            long availRamBytes, long freeStorageBytes,
                                            boolean isArm64, List<String> downloadedIds) {
        if (catalogJson == null || catalogJson.trim().isEmpty()) return Collections.emptyList();
        try {
            JSONArray dlArr = new JSONArray();
            if (downloadedIds != null) {
                for (String id : downloadedIds) {
                    if (id != null && !id.trim().isEmpty()) dlArr.put(id.trim());
                }
            }
            String rankedJson = NativeCore.callString("data.local_models", "rankCatalogForDevice",
                    catalogJson, totalRamBytes, availRamBytes, freeStorageBytes, isArm64, dlArr.toString());
            JSONArray arr = new JSONArray(rankedJson);
            List<Entry> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(entryFromJson(o, true));
            }
            return out;
        } catch (Throwable ignored) {
            return parse(catalogJson);
        }
    }

    public static RamVerdict assessRam(long totalRamBytes, int minRamGb) {
        return RamVerdict.valueOf(NativeCore.callString(
                "data.local_models", "assessRam", totalRamBytes, minRamGb));
    }

    public static int recommendedThreads(int availableProcessors) {
        return NativeCore.callInt("data.local_models", "recommendedThreads", availableProcessors);
    }

    public static int recommendedBatchThreads(int availableProcessors) {
        return NativeCore.callInt("data.local_models", "recommendedBatchThreads", availableProcessors);
    }

    public static int recommendedCtxSize(long totalRamBytes) {
        return NativeCore.callInt("data.local_models", "recommendedCtxSize", totalRamBytes);
    }

    public static String formatSizeGb(long bytes) {
        return NativeCore.callString("data.local_models", "formatSizeGb", bytes);
    }
}
