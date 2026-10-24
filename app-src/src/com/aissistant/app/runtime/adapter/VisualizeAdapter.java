package com.aissistant.app.runtime.adapter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Visualization schema reference. It remains unavailable until an artifact writer and verifier exist.
 */
public final class VisualizeAdapter implements ToolAdapter {

    public static final String ADAPTER_ID = "visualize";
    public static final String TOOL_NAME = "render_vector_graphic";

    private final Set<String> required;

    public VisualizeAdapter() {
        this.required = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                DeviceCapabilities.CAP_NATIVE_GRAPHICS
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
        fn.put("description", "Generate Android VectorDrawable XML or SVG asset for mobile UI visualization.");
        JSONObject params = new JSONObject();
        params.put("type", "object");
        JSONObject props = new JSONObject();

        JSONObject format = new JSONObject().put("type", "string")
                .put("enum", new JSONArray(Arrays.asList("vector_drawable", "svg")))
                .put("description", "Vector graphics format");
        props.put("format", format);
        JSONObject markup = new JSONObject().put("type", "string").put("description", "XML or SVG markup content");
        props.put("markup", markup);

        params.put("properties", props);
        params.put("required", new JSONArray(Arrays.asList("format", "markup")));
        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        return ToolAdapter.unavailableResult(ADAPTER_ID);
    }
}
