package com.aissistant.app.runtime;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-Java parser and diagnostic helpers for on-device Wireless Debugging (ADB TLS).
 * Kept free of Android SDK dependencies so host reliability tests can verify it directly.
 */
public final class WirelessAdbParsing {

    public static final String PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp";
    public static final String CONNECT_SERVICE_TYPE = "_adb-tls-connect._tcp";

    private WirelessAdbParsing() {}

    public static final class ReplyInput {
        public final boolean valid;
        public final int port;
        public final String code;
        public final boolean explicitPort;

        public ReplyInput(boolean valid, int port, String code, boolean explicitPort) {
            this.valid = valid;
            this.port = port;
            this.code = code == null ? "" : code;
            this.explicitPort = explicitPort;
        }
    }

    public enum GrantOutcome {
        GRANTED,
        OEM_SECURITY_BLOCKED,
        NOT_PAIRED,
        CONNECT_FAILED,
        EXEC_FAILED,
        INVALID_INPUT
    }

    public static final class GrantDiagnosis {
        public final GrantOutcome outcome;
        public final String detail;

        public GrantDiagnosis(GrantOutcome outcome, String detail) {
            this.outcome = outcome;
            this.detail = detail == null ? "" : detail;
        }
    }

    public static int parsePortText(String rawText) {
        if (rawText == null) return -1;
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) return -1;
        int colon = trimmed.lastIndexOf(':');
        if (colon >= 0) {
            trimmed = trimmed.substring(colon + 1).trim();
        }
        if (trimmed.isEmpty() || trimmed.length() > 5) return -1;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        try {
            int p = Integer.parseInt(trimmed);
            return (p >= 1 && p <= 65535) ? p : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    public static String sanitizeCode(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty() || t.length() > 32) return "";
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c <= ' ' || c > '~') return "";
        }
        return t;
    }

    private static boolean isSixDigits(String s) {
        if (s == null || s.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * Parses inline reply text from the notification or quick setup input.
     * Supports: "123456" (uses discoveredPairPort), "37123 123456",
     * "37123:123456", "127.0.0.1:37123 123456", or "123456 37123".
     */
    public static ReplyInput parseInlineReply(String rawText, int discoveredPairPort) {
        int fallbackPort = (discoveredPairPort >= 1 && discoveredPairPort <= 65535) ? discoveredPairPort : -1;
        if (rawText == null) {
            return new ReplyInput(false, fallbackPort, "", false);
        }
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) {
            return new ReplyInput(false, fallbackPort, "", false);
        }

        String[] rawTokens = trimmed.split("[\\s,/]+");
        List<String> tokens = new ArrayList<>();
        for (String tok : rawTokens) {
            if (tok != null && !tok.isEmpty()) tokens.add(tok);
        }
        if (tokens.isEmpty()) {
            return new ReplyInput(false, fallbackPort, "", false);
        }

        if (tokens.size() == 1) {
            String single = tokens.get(0);
            int colon = single.lastIndexOf(':');
            if (colon > 0 && colon < single.length() - 1) {
                int p = parsePortText(single.substring(0, colon));
                String c = sanitizeCode(single.substring(colon + 1));
                if (p > 0 && !c.isEmpty()) {
                    return new ReplyInput(true, p, c, true);
                }
            }
            String c = sanitizeCode(single);
            return new ReplyInput(!c.isEmpty() && fallbackPort > 0, fallbackPort, c, false);
        }

        String a = tokens.get(0);
        String b = tokens.get(1);
        int portA = parsePortText(a);
        int portB = parsePortText(b);
        String codeA = sanitizeCode(a);
        String codeB = sanitizeCode(b);

        // Prefer treating explicit host:port or non-6-digit number as port.
        if (a.indexOf(':') >= 0 && portA > 0 && !codeB.isEmpty()) {
            return new ReplyInput(true, portA, codeB, true);
        }
        if (b.indexOf(':') >= 0 && portB > 0 && !codeA.isEmpty()) {
            return new ReplyInput(true, portB, codeA, true);
        }
        if (isSixDigits(codeB) && portA > 0 && !isSixDigits(a)) {
            return new ReplyInput(true, portA, codeB, true);
        }
        if (isSixDigits(codeA) && portB > 0 && !isSixDigits(b)) {
            return new ReplyInput(true, portB, codeA, true);
        }
        if (portA > 0 && !codeB.isEmpty()) {
            return new ReplyInput(true, portA, codeB, true);
        }
        if (portB > 0 && !codeA.isEmpty()) {
            return new ReplyInput(true, portB, codeA, true);
        }
        return new ReplyInput(false, fallbackPort, codeA.isEmpty() ? codeB : codeA, false);
    }

    private static String normalizeHostLiteral(String host) {
        if (host == null) return "";
        String s = host.trim();
        if (s.startsWith("[") && s.endsWith("]") && s.length() > 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        int pct = s.indexOf('%');
        if (pct > 0) {
            s = s.substring(0, pct);
        }
        return s;
    }

    /**
     * Orders candidate hosts so localhost loopback (instant <1ms ECONNREFUSED when not bound
     * or zero-hop loopback when bound to 0.0.0.0/::) and mDNS Wi-Fi IPv4 run first,
     * followed by local interface IPv4, ::1, and non-link-local IPv6 addresses.
     */
    public static List<String> buildHostCandidates(
            String preferredHost,
            Collection<InetAddress> mdnsAddrs,
            Collection<InetAddress> ifaceAddrs) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();

        String pref = normalizeHostLiteral(preferredHost);
        if (!pref.isEmpty()) {
            ordered.add(pref);
        }

        // Loopback IPv4 first after explicit user preference: <1ms if refused, immune to AP isolation if open.
        ordered.add("127.0.0.1");

        if (mdnsAddrs != null) {
            for (InetAddress addr : mdnsAddrs) {
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    String h = normalizeHostLiteral(addr.getHostAddress());
                    if (!h.isEmpty()) ordered.add(h);
                }
            }
        }
        if (ifaceAddrs != null) {
            for (InetAddress addr : ifaceAddrs) {
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    String h = normalizeHostLiteral(addr.getHostAddress());
                    if (!h.isEmpty()) ordered.add(h);
                }
            }
        }

        ordered.add("::1");

        if (mdnsAddrs != null) {
            for (InetAddress addr : mdnsAddrs) {
                if (addr instanceof Inet6Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                    String h = normalizeHostLiteral(addr.getHostAddress());
                    if (!h.isEmpty()) ordered.add(h);
                }
            }
        }
        if (ifaceAddrs != null) {
            for (InetAddress addr : ifaceAddrs) {
                if (addr instanceof Inet6Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                    String h = normalizeHostLiteral(addr.getHostAddress());
                    if (!h.isEmpty()) ordered.add(h);
                }
            }
        }
        return new ArrayList<>(ordered);
    }

    public static String toJsonArrayString(List<String> items) {
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (String item : items) {
                if (item != null && !item.trim().isEmpty()) {
                    arr.put(item.trim());
                }
            }
        }
        return arr.toString();
    }

    public static String grantWriteSecureSettingsCommand(String packageName) {
        String pkg = packageName == null ? "" : packageName.trim();
        if (pkg.isEmpty() || !pkg.matches("[a-zA-Z0-9._]+")) {
            throw new IllegalArgumentException("invalid package name: " + packageName);
        }
        return "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS"
                + " || cmd package grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS";
    }

    public static GrantDiagnosis diagnoseExecResult(String rawJson, boolean verifiedGranted) {
        if (verifiedGranted) {
            return new GrantDiagnosis(GrantOutcome.GRANTED, "");
        }
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return new GrantDiagnosis(GrantOutcome.EXEC_FAILED, "empty response");
        }
        try {
            JSONObject obj = new JSONObject(rawJson);
            String kind = obj.optString("error_kind", "");
            String err = obj.optString("error", "");
            String out = obj.optString("stdout", "");
            String serr = obj.optString("stderr", "");
            String combined = (serr + " " + out + " " + err).trim();
            String lower = combined.toLowerCase(Locale.ROOT);

            if ("not_paired".equals(kind)) {
                return new GrantDiagnosis(GrantOutcome.NOT_PAIRED, err);
            }
            if ("connect_failed".equals(kind)) {
                return new GrantDiagnosis(GrantOutcome.CONNECT_FAILED, err);
            }
            if ("invalid_input".equals(kind) || "key_error".equals(kind)) {
                return new GrantDiagnosis(GrantOutcome.INVALID_INPUT, err);
            }
            if (lower.contains("securityexception")
                    || lower.contains("neither user 2000")
                    || lower.contains("not changeable")
                    || lower.contains("permission denial")
                    || lower.contains("persist.security")
                    || lower.contains("miui")) {
                return new GrantDiagnosis(GrantOutcome.OEM_SECURITY_BLOCKED, combined);
            }
            boolean ok = obj.optBoolean("ok", false);
            int code = obj.optInt("exit_code", -1);
            if (ok && code == 0) {
                // Command exited 0, yet checkSelfPermission still says not granted: treat cautiously.
                return new GrantDiagnosis(GrantOutcome.EXEC_FAILED,
                        combined.isEmpty() ? "exit 0 but permission still denied" : combined);
            }
            return new GrantDiagnosis(GrantOutcome.EXEC_FAILED,
                    combined.isEmpty() ? ("exit " + code) : combined);
        } catch (Throwable t) {
            return new GrantDiagnosis(GrantOutcome.EXEC_FAILED, rawJson);
        }
    }
}
