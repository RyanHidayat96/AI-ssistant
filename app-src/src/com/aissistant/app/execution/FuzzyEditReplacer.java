package com.aissistant.app.execution;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code execution-fuzzy-rs} 4-strategy cascading replacer.
 */
public final class FuzzyEditReplacer {

    private FuzzyEditReplacer() {}

    public static final class ReplaceResult {
        public final boolean ok;
        public final String strategy;
        public final String updatedContent;
        public final String diffPreview;
        public final int matchLine;
        public final String error;

        private ReplaceResult(boolean ok, String strategy, String updatedContent,
                              String diffPreview, int matchLine, String error) {
            this.ok = ok;
            this.strategy = strategy == null ? "" : strategy;
            this.updatedContent = updatedContent;
            this.diffPreview = diffPreview == null ? "" : diffPreview;
            this.matchLine = matchLine;
            this.error = error == null ? "" : error;
        }

        public static ReplaceResult success(String strategy, String updatedContent,
                                            String diffPreview, int matchLine) {
            return new ReplaceResult(true, strategy, updatedContent, diffPreview, matchLine, "");
        }

        public static ReplaceResult failure(String error) {
            return new ReplaceResult(false, "", null, "", -1, error);
        }
    }

    public static ReplaceResult replace(String content, String oldString,
                                        String newString, boolean replaceAll) {
        String raw = AissistantCoreNative.callString(
                "execution-fuzzy-rs", "fuzzyReplace",
                content, oldString, newString, replaceAll);
        try {
            JSONObject o = new JSONObject(raw);
            if (o.optBoolean("ok", false)) {
                return ReplaceResult.success(
                        o.optString("strategy", ""),
                        o.isNull("updatedContent") ? null : o.optString("updatedContent", ""),
                        o.optString("diffPreview", ""),
                        o.optInt("matchLine", -1));
            }
            return ReplaceResult.failure(o.optString("error", "replace failed"));
        } catch (Throwable e) {
            return ReplaceResult.failure("fuzzyReplace error: " + e.getMessage());
        }
    }

    public static String buildDiffPreview(String before, String after, int hintLine) {
        return AissistantCoreNative.callString(
                "execution-fuzzy-rs", "fuzzyDiffPreview", before, after, hintLine);
    }
}
