package com.aissistant.app.runtime.adapter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Computer-use schema reference. Core Accessibility tools own the verified Android path.
 */
public final class ComputerUseAdapter implements ToolAdapter {

    public static final String ADAPTER_ID = "computer_use";
    public static final String TOOL_NAME = "android_computer_use";

    private final Set<String> required;

    public ComputerUseAdapter() {
        this.required = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                DeviceCapabilities.CAP_ACCESSIBILITY
        )));
    }

    @Override
    public String id() { return ADAPTER_ID; }

    @Override
    public String name() { return TOOL_NAME; }

    @Override
    public Set<String> requiredCapabilities() { return required; }

    @Override
    public JSONObject toolDefinition() throws Exception {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");
        JSONObject fn = new JSONObject();
        fn.put("name", TOOL_NAME);
        fn.put("description", "Perform Android UI actions (tap, swipe, text input, view hierarchy dump) via native Accessibility.");
        JSONObject params = new JSONObject();
        params.put("type", "object");
        JSONObject props = new JSONObject();

        JSONObject action = new JSONObject();
        action.put("type", "string");
        action.put("enum", new JSONArray(Arrays.asList("dump_hierarchy", "tap", "swipe", "input_text", "key_event")));
        action.put("description", "UI interaction action");
        props.put("action", action);

        JSONObject x = new JSONObject().put("type", "integer").put("description", "X coordinate (0-1000 normalized or absolute pixels)");
        props.put("x", x);
        JSONObject y = new JSONObject().put("type", "integer").put("description", "Y coordinate (0-1000 normalized or absolute pixels)");
        props.put("y", y);
        JSONObject text = new JSONObject().put("type", "string").put("description", "Text string to input");
        props.put("text", text);

        params.put("properties", props);
        params.put("required", new JSONArray(Collections.singletonList("action")));
        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        return ToolAdapter.unavailableResult(ADAPTER_ID);
    }
}
