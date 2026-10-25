package com.aissistant.app;

import com.aissistant.app.rea.ReaToolRegistry;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Compact, paged discovery surface for capabilities; never dumps whole registries into chat. */
final class CapabilityCatalog {
    private static final int PAGE_SIZE = 12;

    private CapabilityCatalog() { }

    static String list(String rawCategory, int page, boolean hasRoot, boolean accessibilityReady,
                       File filesDir) throws Exception {
        String category = rawCategory == null || rawCategory.trim().isEmpty()
                ? "overview" : rawCategory.trim().toLowerCase(Locale.US);
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        if ("overview".equals(category)) return overview(hasRoot, accessibilityReady, filesDir);
        if ("skills".equals(category)) return AgentSkills.list(page);
        if ("tools".equals(category)) return page("Built-in tools", toolRows(), page);
        if ("rea".equals(category)) return page("REA tools", reaRows(), page);
        if ("downloaded".equals(category)) return ToolMemory.list(filesDir, page);
        if ("device".equals(category)) return device(hasRoot, accessibilityReady);
        throw new IllegalArgumentException("Unknown capability category. Use overview, skills, tools, rea, downloaded, or device");
    }

    /** Compatibility view before source/provenance registry rollout. No downloaded-tool probing. */
    static String legacyList(int page, boolean hasRoot, boolean accessibilityReady) {
        if (page < 1) throw new IllegalArgumentException("Capability page must be at least 1");
        return "Capability catalog compatibility mode.\n"
                + "- root_shell: " + (hasRoot ? "available" : "unavailable") + "\n"
                + "- accessibility_service: " + (accessibilityReady ? "available" : "unavailable") + "\n\n"
                + AgentSkills.list(page);
    }

    private static String overview(boolean hasRoot, boolean accessibilityReady, File filesDir) throws Exception {
        return "Capability catalog:\n"
                + "- skills: " + AgentSkills.skillCount() + " bundled guides, paged\n"
                + "- tools: " + toolRows().size() + " built-in tool contracts, paged\n"
                + "- rea: " + ReaToolRegistry.totalToolCount() + " registered REA operations, paged\n"
                + "- downloaded: " + ToolMemory.count(filesDir) + " reusable local tool routes, paged\n"
                + "- device: root=" + (hasRoot ? "available" : "unavailable")
                + ", accessibility=" + (accessibilityReady ? "ready" : "unavailable") + "\n"
                + "Use list_capabilities with category and page. Example: {\"category\":\"rea\",\"page\":1}.";
    }

    private static String device(boolean hasRoot, boolean accessibilityReady) {
        return "Device capabilities:\n"
                + "- root_shell: " + (hasRoot ? "available" : "unavailable") + "\n"
                + "- accessibility_service: " + (accessibilityReady ? "available" : "unavailable") + "\n"
                + "- local_storage: available\n"
                + "- network_reference: runtime-dependent\n"
                + "Availability is a current probe, not permission to assume an action succeeded.";
    }

    private static List<String> toolRows() throws Exception {
        JSONArray definitions = AgentTools.definitions();
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < definitions.length(); i++) {
            JSONObject fn = definitions.getJSONObject(i).getJSONObject("function");
            String name = fn.optString("name", "tool");
            String description = fn.optString("description", "").replaceAll("\\s+", " ").trim();
            if (description.length() > 130) description = description.substring(0, 127) + "...";
            rows.add("- " + name + ": " + description);
        }
        Collections.sort(rows);
        return rows;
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
        int pages = Math.max(1, (rows.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (page > pages) throw new IllegalArgumentException(title + " page out of range; choose 1 through " + pages);
        int start = (page - 1) * PAGE_SIZE;
        int end = Math.min(rows.size(), start + PAGE_SIZE);
        StringBuilder out = new StringBuilder(title).append(' ').append(start + 1).append('-').append(end)
                .append(" of ").append(rows.size()).append(" (page ").append(page).append('/').append(pages).append("):\n");
        for (int i = start; i < end; i++) out.append(rows.get(i)).append('\n');
        if (page < pages) out.append("Next page: call list_capabilities with {\"category\":\"")
                .append(title.startsWith("REA") ? "rea" : "tools").append("\",\"page\":").append(page + 1).append("}.");
        return out.toString().trim();
    }
}
