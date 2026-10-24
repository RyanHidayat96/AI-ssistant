package com.aissistant.app.runtime.adapter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Browser schema reference. It remains unavailable until a verified Android CDP executor is bound.
 */
public final class BrowserAdapter implements ToolAdapter {

    public static final String ADAPTER_ID = "browser";
    public static final String TOOL_NAME = "android_browser_action";

    private final Set<String> required;

    public BrowserAdapter() {
        this.required = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                DeviceCapabilities.CAP_BROWSER_CDP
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
        fn.put("description", "Execute browser navigation, CDP inspection, or web extraction on Android.");
        JSONObject params = new JSONObject();
        params.put("type", "object");
        JSONObject props = new JSONObject();

        JSONObject action = new JSONObject();
        action.put("type", "string");
        action.put("enum", new JSONArray(Arrays.asList("navigate", "snapshot_dom", "evaluate_js", "capture_screenshot")));
        action.put("description", "Browser automation action");
        props.put("action", action);

        JSONObject url = new JSONObject().put("type", "string").put("description", "Target URL to navigate");
        props.put("url", url);
        JSONObject script = new JSONObject().put("type", "string").put("description", "JavaScript expression to evaluate");
        props.put("script", script);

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
