package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Thin JNI facade over Rust {@code data-domain-rs} workspace instructions
 * ({@code AGENTS.md} / {@code CLAUDE.md}) and custom {@code SKILL.md} discovery.
 */
public final class DynamicWorkspaceLoader {

    public static final int MAX_INSTRUCTIONS_CHARS = 2500;

    public static final class CustomSkill {
        public final String id;
        public final String description;
        public final String keywords;
        public final File sourceFile;
        public final String content;

        public CustomSkill(String id, String description, String keywords,
                           File sourceFile, String content) {
            this.id = id;
            this.description = description;
            this.keywords = keywords;
            this.sourceFile = sourceFile;
            this.content = content;
        }
    }

    private DynamicWorkspaceLoader() {}

    public static String loadWorkspaceInstructions(File workDir, File extraConfigDir) {
        return AissistantCoreNative.callString(
                "data-domain-rs", "workspaceLoadInstructions",
                workDir == null ? null : workDir.getAbsolutePath(),
                extraConfigDir == null ? null : extraConfigDir.getAbsolutePath());
    }

    public static List<CustomSkill> discoverCustomSkills(List<File> skillRootDirs) {
        List<CustomSkill> result = new ArrayList<>();
        if (skillRootDirs == null || skillRootDirs.isEmpty()) {
            return result;
        }
        JSONArray dirs = new JSONArray();
        for (File root : skillRootDirs) {
            if (root != null) dirs.put(root.getAbsolutePath());
        }
        try {
            JSONArray rows = new JSONArray(AissistantCoreNative.callString(
                    "data-domain-rs", "workspaceDiscoverCustomSkills", dirs.toString()));
            for (int i = 0; i < rows.length(); i++) {
                CustomSkill cs = fromJson(rows.optJSONObject(i));
                if (cs != null) result.add(cs);
            }
        } catch (Throwable ignored) { }
        return result;
    }

    static CustomSkill parseSkillFile(String folderName, File skillMd) {
        if (skillMd == null) return null;
        try {
            String raw = AissistantCoreNative.callString(
                    "data-domain-rs", "workspaceParseSkillFile",
                    folderName == null ? "" : folderName, skillMd.getAbsolutePath());
            if (raw == null || raw.isEmpty() || "null".equals(raw)) return null;
            return fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static CustomSkill fromJson(JSONObject o) {
        if (o == null || !o.has("id")) return null;
        return new CustomSkill(
                o.optString("id", ""),
                o.optString("description", ""),
                o.optString("keywords", ""),
                new File(o.optString("source_file", "")),
                o.optString("content", ""));
    }
}
