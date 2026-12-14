package com.aissistant.app;

import com.aissistant.app.rea.ReaToolRegistry;
import org.json.JSONArray;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Thin JNI facade backed by `pure-domain-rs` for paged capability discovery. */
final class CapabilityCatalog {
    private CapabilityCatalog() { }

    static String list(String rawCategory, int page, boolean hasRoot, boolean accessibilityReady,
                       File filesDir) throws Exception {
        String category = rawCategory == null || rawCategory.trim().isEmpty()
                ? "overview" : rawCategory.trim().toLowerCase(Locale.US);
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        if ("overview".equals(category)) {
            return AissistantCoreNative.callString("pure-domain-rs", "capOverview",
                    AgentSkills.skillCount(), toolRows().size(), ReaToolRegistry.totalToolCount(),
                    ToolMemory.count(filesDir), hasRoot, accessibilityReady);
        }
        if ("skills".equals(category)) return AgentSkills.list(page);
        if ("tools".equals(category)) return page("Built-in tools", toolRows(), page);
        if ("rea".equals(category)) return page("REA tools", reaRows(), page);
        if ("downloaded".equals(category)) return ToolMemory.list(filesDir, page);
        if ("device".equals(category)) {
            return AissistantCoreNative.callString("pure-domain-rs", "capDevice", hasRoot, accessibilityReady);
        }
        throw new IllegalArgumentException("Unknown capability category. Use overview, skills, tools, rea, downloaded, or device");
    }

    /** Compatibility view before source/provenance registry rollout. No downloaded-tool probing. */
    static String legacyList(int page, boolean hasRoot, boolean accessibilityReady) {
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        return AissistantCoreNative.callString("pure-domain-rs", "capLegacyHeader", hasRoot, accessibilityReady)
                + AgentSkills.list(page);
    }

    private static List<String> toolRows() throws Exception {
        JSONArray definitions = AgentTools.definitions();
        return AissistantCoreNative.callStringList("pure-domain-rs", "capToolRows", definitions.toString());
    }

    private static List<String> reaRows() {
        List<String> names = new ArrayList<>(ReaToolRegistry.allToolNames());
        Collections.sort(names);
        List<String> rows = new ArrayList<>(names.size());
        for (String name : names) {
            rows.add("- " + name + " [" + ReaToolRegistry.clusterFor(name) + ", "
                    + ReaToolRegistry.effectClassFor(name) + "]");
        }
        return rows;
    }

    private static String page(String title, List<String> rows, int page) {
        return AissistantCoreNative.callString(
                "pure-domain-rs", "capPage",
                title, new JSONArray(rows).toString(), page);
    }
}
