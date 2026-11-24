package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import rustanything.AissistantCoreNative;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Bounded evidence artifact with provenance, relation tier, and integrity verification.
 */
public final class Evidence {

    public static final String REL_OBSERVED = "OBSERVED";
    public static final String REL_DERIVED = "DERIVED";
    public static final String REL_HYPOTHESIS = "HYPOTHESIS";
    public static final String REL_DECISION = "DECISION";

    public static final String CONFIDENCE_HIGH = "HIGH";
    public static final String CONFIDENCE_MEDIUM = "MEDIUM";
    public static final String CONFIDENCE_LOW = "LOW";

    private final String evidenceId;
    private final String source;
    private final long captureTimeMs;
    private final String sha256;
    private final String confidence;
    private final long expiryMs;
    private final String relation;
    private final String contentSnippet;
    private final String rawPath;

    public Evidence(String evidenceId, String source, long captureTimeMs, String sha256,
                    String confidence, long expiryMs, String relation,
                    String contentSnippet, String rawPath) {
        this.evidenceId = evidenceId == null ? "" : evidenceId;
        this.source = source == null ? "unknown" : UntrustedDataBoundary.redactSensitiveData(source);
        this.captureTimeMs = captureTimeMs > 0 ? captureTimeMs : System.currentTimeMillis();
        this.sha256 = sha256 == null ? "" : sha256;
        this.confidence = confidence == null ? CONFIDENCE_MEDIUM : confidence;
        this.expiryMs = expiryMs;
        this.relation = relation == null ? REL_OBSERVED : relation;
        this.contentSnippet = UntrustedDataBoundary.redactSensitiveData(contentSnippet);
        this.rawPath = rawPath == null ? "" : rawPath;
    }

    public String evidenceId() { return evidenceId; }
    public String source() { return source; }
    public long captureTimeMs() { return captureTimeMs; }
    public String sha256() { return sha256; }
    public String confidence() { return confidence; }
    public long expiryMs() { return expiryMs; }
    public String relation() { return relation; }
    public String contentSnippet() { return contentSnippet; }
    public String rawPath() { return rawPath; }

    public boolean isVerified() {
        return (rawPath != null && !rawPath.isEmpty())
                || (sha256 != null && !sha256.isEmpty())
                || CONFIDENCE_HIGH.equals(confidence);
    }

    public Evidence withRelation(String newRelation) {
        return new Evidence(evidenceId, source, captureTimeMs, sha256, confidence, expiryMs, newRelation, contentSnippet, rawPath);
    }

    public static String contentAddressedId(String source, String content) {
        if (AissistantCoreNative.canUseNative(source, content)) {
            return AissistantCoreNative.callString(
                    "data-evidence-rs", "contentAddressedId", source, content);
        }
        String input = (source == null ? "" : source) + ":" + (content == null ? "" : content);
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("ev_");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "ev_" + Integer.toHexString(input.hashCode());
        }
    }

    public static String boundedSnippet(String content, int maxChars) {
        if (AissistantCoreNative.canUseNative(content)) {
            return AissistantCoreNative.callString(
                    "data-evidence-rs", "boundedSnippet", content, maxChars);
        }
        if (content == null) return "";
        if (content.length() <= maxChars) return content;
        return content.substring(0, maxChars) + "... [truncated]";
    }

    public boolean isExpired(long nowMs) {
        return expiryMs > 0 && nowMs > expiryMs;
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("evidence_id", evidenceId);
            json.put("source", source);
            json.put("capture_time_ms", captureTimeMs);
            json.put("sha256", sha256);
            json.put("confidence", confidence);
            json.put("expiry_ms", expiryMs);
            json.put("relation", relation);
            json.put("content_snippet", contentSnippet);
            json.put("raw_path", rawPath);
        } catch (JSONException ignored) { }
        return json;
    }

    public static Evidence fromJson(JSONObject json) {
        if (json == null) return new Evidence("", "", 0L, "", CONFIDENCE_LOW, 0L, REL_OBSERVED, "", "");
        return new Evidence(
                json.optString("evidence_id", ""),
                json.optString("source", ""),
                json.optLong("capture_time_ms", 0L),
                json.optString("sha256", ""),
                json.optString("confidence", CONFIDENCE_MEDIUM),
                json.optLong("expiry_ms", 0L),
                json.optString("relation", REL_OBSERVED),
                json.optString("content_snippet", ""),
                json.optString("raw_path", "")
        );
    }
}
