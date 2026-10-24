package com.aissistant.app.ui.composer;

import com.aissistant.app.ui.theme.AppTheme;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Visual model selector chip placed directly in or above the composer bar,
 * allowing fast one-tap model switching per turn without leaving the chat view.
 */
public final class ModelSelectorChip {

    private final String modelId;
    private final String modelName;
    private final String providerName;
    private final boolean supportsVision;
    private final boolean supportsThinking;
    private final boolean isLocal;

    public ModelSelectorChip(String modelId, String modelName, String providerName,
                            boolean supportsVision, boolean supportsThinking, boolean isLocal) {
        this.modelId = modelId == null ? "" : modelId.trim();
        this.modelName = modelName == null || modelName.trim().isEmpty() ? "Default Model" : modelName.trim();
        this.providerName = providerName == null ? "" : providerName.trim();
        this.supportsVision = supportsVision;
        this.supportsThinking = supportsThinking;
        this.isLocal = isLocal;
    }

    public String modelId() { return modelId; }
    public String modelName() { return modelName; }
    public String providerName() { return providerName; }
    public boolean supportsVision() { return supportsVision; }
    public boolean supportsThinking() { return supportsThinking; }
    public boolean isLocal() { return isLocal; }

    /**
     * Formats the display label shown inside the chip capsule.
     */
    public String chipText() {
        String icon = isLocal ? "💻" : (supportsVision ? "👁️" : "⚡");
        String name = modelName;
        if (!providerName.isEmpty() && !providerName.equalsIgnoreCase("default")
                && !name.toLowerCase().contains(providerName.toLowerCase())) {
            return icon + " " + name + " • " + providerName;
        }
        return icon + " " + name;
    }

    public int backgroundColor() {
        return AppTheme.COLOR_SURFACE_CARD;
    }

    public int iconColor() {
        return AppTheme.COLOR_ACCENT_BRAND;
    }

    public int textColor() {
        return AppTheme.COLOR_TEXT_PRIMARY;
    }

    public int cornerRadiusDp() {
        return AppTheme.RADIUS_CHIP_DP;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("model_id", modelId);
            o.put("model_name", modelName);
            o.put("provider_name", providerName);
            o.put("vision", supportsVision);
            o.put("thinking", supportsThinking);
            o.put("local", isLocal);
            o.put("label", chipText());
        } catch (JSONException ignored) { }
        return o;
    }

    public static ModelSelectorChip fromJson(JSONObject o) {
        if (o == null) return new ModelSelectorChip("", "Default Model", "", false, false, false);
        return new ModelSelectorChip(
                o.optString("model_id", o.optString("id", "")),
                o.optString("model_name", o.optString("name", "Default Model")),
                o.optString("provider_name", o.optString("provider", "")),
                o.optBoolean("vision", false),
                o.optBoolean("thinking", false),
                o.optBoolean("local", false)
        );
    }
}
