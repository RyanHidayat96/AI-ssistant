package com.aissistant.app.execution;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Small, deterministic policy for artifacts stored in the shared tool cache.
 *
 * <p>The registry validates public HTTPS sources and enforces integrity verification: callers
 * may supply a published 64-character SHA-256 digest, or pass {@code "auto"} only for curated
 * or trusted public upstream release hosts so the computed digest is verified and recorded.</p>
 */
public final class ToolSourceRegistry {
    private static final Pattern PART = Pattern.compile("[A-Za-z0-9._+-]+$");
    private static final Pattern SHA256 = Pattern.compile("(?i)[a-f0-9]{64}$");
    private static final Set<String> TRUSTED_RELEASE_HOSTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "raw.githubusercontent.com",
            "repo1.maven.org",
            "f-droid.org",
            "files.pythonhosted.org",
            "registry.npmjs.org",
            "gitlab.com",
            "deb.debian.org",
            "packages.termux.dev",
            "packages-cf.termux.dev"
    )));

    private ToolSourceRegistry() { }

    public static boolean isTrustedReleaseHost(String host) {
        if (host == null) return false;
        return TRUSTED_RELEASE_HOSTS.contains(host.trim().toLowerCase(Locale.ROOT));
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

    /** Validates a candidate before its bytes enter the persistent shared cache. */
    public static Validation validate(String name, String version, String url, String sha256) {
        if (!part(name) || !part(version)) {
            return deny("INVALID_TOOL_ID", "Tool name and version must use safe identifier characters.");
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
        String digest = nullToEmpty(sha256).trim();
        if ("auto".equalsIgnoreCase(digest)) {
            if (isTrustedReleaseHost(host)) {
                return new Validation(true, curated(name, version, uri), "OK_AUTO_VERIFY",
                        "Trusted public release host accepted; SHA-256 will be computed and recorded after artifact verification.");
            }
            return deny("INTEGRITY_REQUIRED", "External host requires an explicit 64-character SHA-256 digest.");
        }
        if (!SHA256.matcher(digest).matches()) {
            return deny("INTEGRITY_REQUIRED", "Provide the official 64-character SHA-256 before download.");
        }
        return new Validation(true, curated(name, version, uri), "OK",
                curated(name, version, uri) ? "Matches a curated release route." :
                        "External source accepted only with caller-supplied official SHA-256.");
    }

    /** Validates a third-party Android APK download before caching and installation. */
    public static Validation validateApkSource(String name, String url, String sha256) {
        return validate(name, "apk", url, sha256);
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
