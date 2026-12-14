package com.aissistant.app;

/**
 * Defense in depth for shell diagnostics returned to the model.
 *
 * Target-window Accessibility never exposes this app's nodes. This parser removes self-owned
 * entries from shell diagnostics too, including dumps where the package name appears after the
 * block header. Raw visual capture uses its own short exclusive phase.
 */
public final class AgentWindowFilter {
    private AgentWindowFilter() { }

    public static String hideSelfOverlays(String raw, String packageName) {
        if (raw == null || raw.isEmpty() || packageName == null || packageName.isEmpty()) {
            return raw == null ? "" : raw;
        }
        return rustanything.AissistantCoreNative.hideSelfOverlays(raw, packageName);
    }
}
