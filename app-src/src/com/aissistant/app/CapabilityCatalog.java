package com.aissistant.app;

import com.aissistant.app.inspect.InspectToolRegistry;
import org.json.JSONArray;
import com.aissistant.core.NativeCore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Thin JNI facade backed by {@code aissistant-agent} for paged capability discovery. */
final class CapabilityCatalog {
    private CapabilityCatalog() { }

    static String list(String rawCategory, int page, boolean hasRoot, boolean accessibilityReady,
                       File filesDir) throws Exception {
        String category = rawCategory == null || rawCategory.trim().isEmpty()
                ? "overview" : rawCategory.trim().toLowerCase(Locale.US);
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        if ("overview".equals(category)) {
            return NativeCore.callString("agent.capability", "capOverview",
                    AgentSkills.skillCount(), toolRows().size(), InspectToolRegistry.totalToolCount(),
                    ToolMemory.count(filesDir), hasRoot, accessibilityReady);
        }
        if ("skills".equals(category)) return AgentSkills.list(page);
        if ("tools".equals(category)) return page("Built-in tools", toolRows(), page);
        if ("inspect".equals(category)) return page("Inspect tools", inspectRows(), page);
        if ("downloaded".equals(category)) return ToolMemory.list(filesDir, page);
        if ("device".equals(category)) {
            return NativeCore.callString("agent.capability", "capDevice", hasRoot, accessibilityReady);
        }
        throw new IllegalArgumentException("Unknown capability category. Use overview, skills, tools, inspect, downloaded, or device");
    }

    /** Compatibility view before source/provenance registry rollout. No downloaded-tool probing. */
    static String legacyList(int page, boolean hasRoot, boolean accessibilityReady) {
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        return NativeCore.callString("agent.capability", "capLegacyHeader", hasRoot, accessibilityReady)
                + AgentSkills.list(page);
    }

    private static List<String> toolRows() throws Exception {
        JSONArray definitions = AgentTools.definitions();
        return NativeCore.callStringList("agent.capability", "capToolRows", definitions.toString());
    }

    private static List<String> inspectRows() {
        List<String> names = new ArrayList<>(InspectToolRegistry.allToolNames());
        Collections.sort(names);
        List<String> rows = new ArrayList<>(names.size());
        for (String name : names) {
            rows.add("- " + name + " [" + InspectToolRegistry.clusterFor(name) + ", "
                    + InspectToolRegistry.effectClassFor(name) + "]");
        }
        return rows;
    }

    private static String page(String title, List<String> rows, int page) {
        return NativeCore.callString(
                "agent.capability", "capPage",
                title, new JSONArray(rows).toString(), page);
    }
}
