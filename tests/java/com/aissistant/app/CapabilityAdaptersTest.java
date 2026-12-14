package com.aissistant.app;

import com.aissistant.app.runtime.adapter.DeviceCapabilities;

/**
 * Capability probe checks.
 */
public final class CapabilityAdaptersTest {

    public static void run() throws Exception {
        testCapabilityProbe();
        System.out.println("CapabilityAdaptersTest: PASS");
    }

    /** 1. Capability probe */
    private static void testCapabilityProbe() {
        DeviceCapabilities minimal = DeviceCapabilities.probe(false, false, false, false);
        check(minimal.has(DeviceCapabilities.CAP_STORAGE), "Storage capability present by default");
        check(minimal.has(DeviceCapabilities.CAP_NATIVE_GRAPHICS), "Graphics capability present by default");
        check(!minimal.has(DeviceCapabilities.CAP_ROOT_SHELL), "No root in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_ACCESSIBILITY), "No accessibility in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_BROWSER_CDP), "No CDP in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_NETWORK_SEARCH), "No network in minimal probe");

        DeviceCapabilities full = DeviceCapabilities.probe(true, true, true, true);
        check(full.has(DeviceCapabilities.CAP_ROOT_SHELL), "Root enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_ACCESSIBILITY), "Accessibility enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_BROWSER_CDP), "CDP enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_NETWORK_SEARCH), "Network enabled in full probe");

        // Immutable modifications
        DeviceCapabilities modified = minimal.with(DeviceCapabilities.CAP_ROOT_SHELL);
        check(modified.has(DeviceCapabilities.CAP_ROOT_SHELL), "with() added root capability");
        check(!minimal.has(DeviceCapabilities.CAP_ROOT_SHELL), "Original instance unchanged");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
