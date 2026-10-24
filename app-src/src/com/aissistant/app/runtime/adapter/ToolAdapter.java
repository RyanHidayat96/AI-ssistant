package com.aissistant.app.runtime.adapter;

import org.json.JSONObject;
import java.util.Set;

/**
 * Interface for non-core tool adapters ported from Codex plugins.
 * Exposed dynamically based on device prerequisites and executed using Android native APIs.
 */
public interface ToolAdapter {

    /**
     * Unique identifier for this adapter (e.g. "computer_use", "browser", "deep_research").
     */
    String id();

    /**
     * Tool function name exposed to the model (e.g. "android_computer_use").
     */
    String name();

    /**
     * Set of device prerequisites required to activate this adapter.
     */
    Set<String> requiredCapabilities();

    /**
     * Checks if current device capabilities satisfy adapter prerequisites.
     */
    default boolean isSupported(DeviceCapabilities capabilities) {
        return capabilities != null && capabilities.hasAll(requiredCapabilities());
    }

    /**
     * JSON Schema tool definition for OpenAI function calling.
     */
    JSONObject toolDefinition() throws Exception;

    /**
     * Executes the adapter action using Android native implementations.
     */
    String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception;
}
