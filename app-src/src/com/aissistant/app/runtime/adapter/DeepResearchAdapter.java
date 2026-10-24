package com.aissistant.app.runtime.adapter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Research schema reference. Public reference tools remain the verified current route.
 */
public final class DeepResearchAdapter implements ToolAdapter {

    public static final String ADAPTER_ID = "deep_research";
    public static final String TOOL_NAME = "deep_research_query";

    private final Set<String> required;

    public DeepResearchAdapter() {
        this.required = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                DeviceCapabilities.CAP_NETWORK_SEARCH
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
        fn.put("description", "Execute autonomous deep research pass: topic mapping, primary source discovery, and contradiction analysis.");
        JSONObject params = new JSONObject();
        params.put("type", "object");
        JSONObject props = new JSONObject();

        JSONObject topic = new JSONObject().put("type", "string").put("description", "Research topic or question");
        props.put("topic", topic);
        JSONObject passType = new JSONObject().put("type", "string")
                .put("enum", new JSONArray(Arrays.asList("domain_map", "source_triangulation", "synthesis")))
                .put("description", "Research iteration pass");
        props.put("pass", passType);

        params.put("properties", props);
        params.put("required", new JSONArray(Arrays.asList("topic", "pass")));
        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        return ToolAdapter.unavailableResult(ADAPTER_ID);
    }
}
