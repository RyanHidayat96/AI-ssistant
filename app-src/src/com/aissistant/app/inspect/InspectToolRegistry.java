package com.aissistant.app.inspect;

import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.core.NativeCore;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Central registry for all 209 inspection and reverse-engineering tools.
 * Provides tool definitions, parameter schemas, effect classifications,
 * and functional clustering.
 */
public final class InspectToolRegistry {

    public static final String CLUSTER_ANDROID_ADB = "android_adb";
    public static final String CLUSTER_BINARY_NATIVE = "binary_native";
    public static final String CLUSTER_DYNAMIC_FRIDA = "dynamic_frida";
    public static final String CLUSTER_MANAGED_RUNTIME = "managed_runtime";
    public static final String CLUSTER_WEB_JAVASCRIPT = "web_javascript";
    public static final String CLUSTER_NETWORK_PACKET = "network_packet";
    public static final String CLUSTER_RECONSTRUCTION_LEDGER = "reconstruction_ledger";
    public static final String CLUSTER_DEBUGGER_BRIDGE = "debugger_bridge";

    public static final class ToolMeta {
        public final String name;
        public final String cluster;
        public final String effectClass;
        public final String description;

        public ToolMeta(String name, String cluster, String effectClass, String description) {
            this.name = name;
            this.cluster = cluster;
            this.effectClass = effectClass;
            this.description = description;
        }
    }

    private InspectToolRegistry() { }

    public static String normalizeToolName(String name) {
        if (name == null) return "";
        return NativeCore.callString("inspect.registry", "normalizeToolName", name);
    }

    public static int totalToolCount() {
        return NativeCore.callInt("inspect.registry", "totalToolCount");
    }

    public static boolean hasTool(String name) {
        if (name == null) return false;
        return NativeCore.callBoolean("inspect.registry", "hasTool", name);
    }

    public static Set<String> allToolNames() {
        Set<String> all = new HashSet<>(256);
        String[] clusters = {
                CLUSTER_ANDROID_ADB, CLUSTER_BINARY_NATIVE, CLUSTER_DYNAMIC_FRIDA,
                CLUSTER_MANAGED_RUNTIME, CLUSTER_WEB_JAVASCRIPT, CLUSTER_NETWORK_PACKET,
                CLUSTER_RECONSTRUCTION_LEDGER, CLUSTER_DEBUGGER_BRIDGE
        };
        for (String cluster : clusters) {
            all.addAll(toolsForCluster(cluster));
        }
        return Collections.unmodifiableSet(all);
    }

    public static String clusterFor(String name) {
        if (name == null) return "";
        return NativeCore.callString("inspect.registry", "clusterFor", name);
    }

    public static String effectClassFor(String name) {
        if (name == null) return ToolInvocation.EFFECT_READ_ONLY;
        return NativeCore.callString("inspect.registry", "effectClassFor", name);
    }

    public static String descriptionFor(String name) {
        if (name == null) return "";
        return NativeCore.callString("inspect.registry", "descriptionFor", name);
    }

    public static List<String> toolsForCluster(String cluster) {
        if (cluster == null) return Collections.emptyList();
        return Collections.unmodifiableList(
                NativeCore.callStringList("inspect.registry", "toolsForCluster", cluster));
    }

    public static JSONObject schemaFor(String name) {
        String norm = normalizeToolName(name);
        if (norm.isEmpty() || !hasTool(norm)) return null;
        JSONObject def = new JSONObject();
        try {
            def.put("name", norm);
            def.put("description", descriptionFor(norm));
            JSONObject params = new JSONObject();
            params.put("type", "object");
            JSONObject props = new JSONObject();
            JSONObject target = new JSONObject();
            target.put("type", "string");
            target.put("description", "Target path, symbol, package, or identifier");
            props.put("target", target);
            JSONObject opts = new JSONObject();
            opts.put("type", "object");
            opts.put("description", "Tool-specific option parameters");
            props.put("options", opts);
            params.put("properties", props);
            def.put("parameters", params);
        } catch (JSONException ignored) { }
        return def;
    }
}