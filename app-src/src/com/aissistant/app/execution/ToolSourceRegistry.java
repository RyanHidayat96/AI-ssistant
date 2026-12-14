package com.aissistant.app.execution;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.net.URI;

/**
 * Thin JNI facade over Rust {@code execution-fuzzy-rs} artifact source integrity policy.
 */
public final class ToolSourceRegistry {

    private ToolSourceRegistry() { }

    public static boolean isTrustedReleaseHost(String host) {
        return AissistantCoreNative.callBoolean(
                "execution-fuzzy-rs", "isTrustedReleaseHost", host);
    }

    public static final class Validation {
        public final boolean allowed;
        public final boolean curated;
        public final String code;
        public final String message;

        private Validation(boolean allowed, boolean curated, String code, String message) {
            this.allowed = allowed;
            this.curated = curated;
            this.code = code;
            this.message = message;
        }
    }

    public static Validation validate(String name, String version, String url, String sha256) {
        String raw = AissistantCoreNative.callString(
                "execution-fuzzy-rs", "validateToolSource", name, version, url, sha256);
        try {
            JSONObject o = new JSONObject(raw);
            return new Validation(
                    o.optBoolean("allowed", false),
                    o.optBoolean("curated", false),
                    o.optString("code", "INVALID_SOURCE"),
                    o.optString("message", ""));
        } catch (Throwable e) {
            return new Validation(false, false, "INVALID_SOURCE", "Source validation error.");
        }
    }

    public static Validation validateApkSource(String name, String url, String sha256) {
        return validate(name, "apk", url, sha256);
    }

    public static boolean curated(String name, String version, URI uri) {
        if (uri == null) return false;
        return AissistantCoreNative.callBoolean(
                "execution-fuzzy-rs", "isCuratedToolSource",
                name, version, uri.getHost(), uri.getPath());
    }
}
