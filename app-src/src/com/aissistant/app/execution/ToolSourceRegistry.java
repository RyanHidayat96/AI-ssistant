package com.aissistant.app.execution;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Small, deterministic policy for artifacts stored in the shared tool cache.
 *
 * <p>The registry deliberately does not invent release digests. A source can be a known
 * curated route, or an externally researched HTTPS route, but neither is installable until
 * the caller supplies a published SHA-256 value. This keeps autonomous recovery possible
 * without treating an arbitrary successful download as a trusted tool.</p>
 */
public final class ToolSourceRegistry {
    private static final Pattern PART = Pattern.compile("[A-Za-z0-9._+-]+$");
    private static final Pattern SHA256 = Pattern.compile("(?i)[a-f0-9]{64}$");

    private ToolSourceRegistry() { }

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

    /** Validates a candidate before its bytes enter the persistent shared cache. */
    public static Validation validate(String name, String version, String url, String sha256) {
        if (!part(name) || !part(version)) {
            return deny("INVALID_TOOL_ID", "Tool name and version must use safe identifier characters.");
        }
        if (!SHA256.matcher(nullToEmpty(sha256)).matches()) {
            return deny("INTEGRITY_REQUIRED", "Provide the official 64-character SHA-256 before download.");
        }
        URI uri;
        try {
            uri = URI.create(nullToEmpty(url));
        } catch (IllegalArgumentException e) {
            return deny("INVALID_SOURCE", "Source URL is malformed.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host.isEmpty()
                || uri.getUserInfo() != null || isLocalHost(host)) {
            return deny("UNTRUSTED_SOURCE", "Use a public HTTPS release URL without credentials or local hosts.");
        }
        return new Validation(true, curated(name, version, uri), "OK",
                curated(name, version, uri) ? "Matches a curated release route." :
                        "External source accepted only with caller-supplied official SHA-256.");
    }

    /** Returns true only for sources maintained by this app as known release routes. */
    public static boolean curated(String name, String version, URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();
        String n = nullToEmpty(name).toLowerCase(Locale.ROOT);
        String v = nullToEmpty(version);
        if ("jadx".equals(n)) return "github.com".equals(host)
                && path.equals("/skylot/jadx/releases/download/v" + v + "/jadx-" + v + ".zip");
        if ("apktool".equals(n)) return "github.com".equals(host)
                && path.equals("/iBotPeaches/Apktool/releases/download/v" + v + "/apktool_" + v + ".jar");
        if ("uber-apk-signer".equals(n)) return "github.com".equals(host)
                && path.equals("/patrickfav/uber-apk-signer/releases/download/v" + v + "/uber-apk-signer-" + v + ".jar");
        if ("smali".equals(n) || "baksmali".equals(n)) return "repo1.maven.org".equals(host)
                && path.equals("/maven2/org/smali/" + n + "/" + v + "/" + n + "-" + v + ".jar");
        return false;
    }

    private static boolean part(String value) {
        return value != null && PART.matcher(value).matches();
    }

    private static boolean isLocalHost(String host) {
        return "localhost".equals(host) || host.endsWith(".localhost")
                || host.startsWith("127.") || "::1".equals(host) || host.startsWith("10.")
                || host.startsWith("192.168.") || host.startsWith("169.254.");
    }

    private static Validation deny(String code, String message) {
        return new Validation(false, false, code, message);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
