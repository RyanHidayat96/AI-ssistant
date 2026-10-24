package com.aissistant.app.runtime.adapter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic registry managing capability-based tool adapters.
 * Exposes adapters to the model only when device prerequisites are met,
 * and rejects calls when prerequisites are missing.
 */
public final class CapabilityAdapterRegistry {

    private final Map<String, ToolAdapter> adapters = new ConcurrentHashMap<>();

    public CapabilityAdapterRegistry() { }

    public static CapabilityAdapterRegistry defaultRegistry() {
        CapabilityAdapterRegistry registry = new CapabilityAdapterRegistry();
        registry.registerAdapter(new ComputerUseAdapter());
        registry.registerAdapter(new BrowserAdapter());
        registry.registerAdapter(new DeepResearchAdapter());
        registry.registerAdapter(new VisualizeAdapter());
        return registry;
    }

    public void registerAdapter(ToolAdapter adapter) {
        if (adapter != null) {
            adapters.put(adapter.id(), adapter);
        }
    }

    public boolean unregisterAdapter(String adapterId) {
        if (adapterId != null) {
            return adapters.remove(adapterId) != null;
        }
        return false;
    }

    public ToolAdapter getAdapter(String adapterId) {
        return adapterId != null ? adapters.get(adapterId) : null;
    }

    public ToolAdapter getAdapterByToolName(String toolName) {
        if (toolName == null) return null;
        for (ToolAdapter adapter : adapters.values()) {
            if (adapter.name().equals(toolName)) return adapter;
        }
        return null;
    }

    public List<ToolAdapter> allAdapters() {
        return Collections.unmodifiableList(new ArrayList<>(adapters.values()));
    }

    public List<ToolAdapter> supportedAdapters(DeviceCapabilities capabilities) {
        List<ToolAdapter> list = new ArrayList<>();
        for (ToolAdapter adapter : adapters.values()) {
            if (adapter.isOperational() && adapter.isSupported(capabilities)) {
                list.add(adapter);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * Builds OpenAI function calling tool definitions for currently supported adapters.
     */
    public JSONArray buildToolDefinitions(DeviceCapabilities capabilities) throws Exception {
        JSONArray arr = new JSONArray();
        for (ToolAdapter adapter : supportedAdapters(capabilities)) {
            arr.put(adapter.toolDefinition());
        }
        return arr;
    }

    /**
     * Dispatches tool invocation to matching adapter with capability verification.
     */
    public String dispatch(String toolName, JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        ToolAdapter adapter = getAdapterByToolName(toolName);
        if (adapter == null) {
            return "[TOOL ERROR: UNREGISTERED_TOOL - Adapter not found for: " + toolName + "]";
        }
        if (!adapter.isSupported(capabilities)) {
            return "[TOOL ERROR: PREREQUISITE_MISSING - Required device capabilities missing for adapter: "
                    + adapter.id() + "; required: " + adapter.requiredCapabilities() + "]";
        }
        if (!adapter.isOperational()) return ToolAdapter.unavailableResult(adapter.id());
        return adapter.execute(arguments, capabilities);
    }
}
