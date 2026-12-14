package com.aissistant.app.runtime.adapter;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Tracks available hardware, OS, and network prerequisites on the Android device.
 * Adapters are exposed to the model only when their required capabilities are met.
 */
public final class DeviceCapabilities {

    public static final String CAP_ROOT_SHELL = "root_shell";
    public static final String CAP_ACCESSIBILITY = "accessibility_service";
    public static final String CAP_BROWSER_CDP = "browser_cdp";
    public static final String CAP_NETWORK_SEARCH = "network_search";
    public static final String CAP_NATIVE_GRAPHICS = "native_graphics";
    public static final String CAP_STORAGE = "storage";
    public static final String CAP_FRIDA_RUNTIME = "frida_runtime";

    private final Set<String> capabilities;

    public DeviceCapabilities(Set<String> capabilities) {
        this.capabilities = capabilities != null
                ? Collections.unmodifiableSet(new HashSet<>(capabilities))
                : Collections.emptySet();
    }

    public static DeviceCapabilities empty() {
        return new DeviceCapabilities(Collections.emptySet());
    }

    public boolean has(String capability) {
        return capabilities.contains(capability);
    }

    public boolean hasAll(Set<String> required) {
        if (required == null || required.isEmpty()) return true;
        return capabilities.containsAll(required);
    }

    public Set<String> all() {
        return capabilities;
    }

    public DeviceCapabilities with(String capability) {
        Set<String> next = new HashSet<>(capabilities);
        next.add(capability);
        return new DeviceCapabilities(next);
    }

    public DeviceCapabilities without(String capability) {
        Set<String> next = new HashSet<>(capabilities);
        next.remove(capability);
        return new DeviceCapabilities(next);
    }

    /**
     * Probes current device runtime capabilities.
     */
    public static DeviceCapabilities probe(boolean hasRoot, boolean hasAccessibility, boolean hasNetwork, boolean hasCdp) {
        Set<String> set = new HashSet<>();
        set.add(CAP_STORAGE);
        set.add(CAP_NATIVE_GRAPHICS);
        if (hasRoot) set.add(CAP_ROOT_SHELL);
        if (hasAccessibility) set.add(CAP_ACCESSIBILITY);
        if (hasNetwork) set.add(CAP_NETWORK_SEARCH);
        if (hasCdp) set.add(CAP_BROWSER_CDP);
        return new DeviceCapabilities(set);
    }
}
