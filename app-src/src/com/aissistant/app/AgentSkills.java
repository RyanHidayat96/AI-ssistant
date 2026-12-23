package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Thin JNI facade over Rust {@code aissistant-agent} skill catalog parsing, ranking, and paging. */
final class AgentSkills {
    private static final String CATALOG_PATH = "agent/skills/catalog.tsv";
    private static final String SKILL_PREFIX = "agent/skills/";
    private static volatile List<Skill> cachedSkills;
    private static volatile JSONArray cachedCatalogJson;
    private static volatile List<java.io.File> customSkillsDirs = Collections.emptyList();

    private AgentSkills() { }

    static void setCustomSkillsDirs(List<java.io.File> dirs) {
        synchronized (AgentSkills.class) {
            customSkillsDirs = dirs == null
                    ? Collections.<java.io.File>emptyList()
                    : Collections.unmodifiableList(new ArrayList<java.io.File>(dirs));
            cachedSkills = null;
            cachedCatalogJson = null;
        }
    }

    static void validateDocuments() {
        for (Skill skill : skills()) {
            if (skill.customContent != null) continue;
            if ("operating-contract".equals(skill.id)) AgentDocuments.require("agent/AGENTS.md");
            else AgentDocuments.require(SKILL_PREFIX + skill.id + ".md");
        }
    }

    static String list() { return list(1); }

    static String list(int page) {
        skills();
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "agent.domain", "skillsListPage", cachedCatalogJson.toString(), page));
            if (!res.optBoolean("ok", false)) {
                throw new IllegalArgumentException(res.optString("iae", "Skill page out of range"));
            }
            return res.optString("text", "");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String read(String name) {
        Skill skill = find(name);
        if (skill == null) throw new IllegalArgumentException("Unknown skill; call list_skills for available names");
        if (skill.customContent != null) {
            return skill.id + "\n" + skill.customContent;
        }
        if ("operating-contract".equals(skill.id)) {
            return skill.id + "\n" + AgentDocuments.require("agent/AGENTS.md");
        }
        return skill.id + "\n" + AgentDocuments.require(SKILL_PREFIX + skill.id + ".md");
    }

    static String contextForTask(String task) {
        return contextForTask(task, "");
    }

    static String contextForTask(String task, String intent) {
        skills();
        String rankedJson = NativeCore.callString(
                "agent.domain", "skillsRankForTaskWithIntent",
                cachedCatalogJson.toString(),
                task == null ? "" : task,
                true,
                intent == null ? "" : intent);
        JSONObject guides = new JSONObject();
        try {
            JSONArray ranked = new JSONArray(rankedJson);
            int picked = 0;
            for (int i = 0; i < ranked.length() && picked < 2; i++) {
                JSONObject item = ranked.optJSONObject(i);
                if (item == null || item.optBoolean("is_foundation", false)
                        || item.optInt("score", 0) <= 0) continue;
                String id = item.optString("id", "");
                Skill skill = find(id);
                if (skill == null) continue;
                String body = skill.customContent != null
                        ? skill.customContent
                        : AgentDocuments.require(SKILL_PREFIX + id + ".md");
                guides.put(id, body);
                picked++;
            }
        } catch (Throwable ignored) { }
        String fallback = AgentDocuments.require(SKILL_PREFIX + "information-answering.md");
        return NativeCore.callString(
                "agent.domain", "skillsFormatContext",
                rankedJson, guides.toString(), fallback);
    }

    static int skillCount() { return skills().size(); }

    static JSONArray selectedSkillIdsForTask(String task) {
        return selectedSkillIdsForTask(task, "");
    }

    static JSONArray selectedSkillIdsForTask(String task, String intent) {
        skills();
        try {
            return new JSONArray(NativeCore.callString(
                    "agent.domain", "skillsSelectedIdsForIntent",
                    cachedCatalogJson.toString(),
                    task == null ? "" : task,
                    intent == null ? "" : intent));
        } catch (Throwable ignored) {
            return new JSONArray().put("information-answering");
        }
    }

    private static List<Skill> skills() {
        List<Skill> local = cachedSkills;
        if (local != null) return local;
        synchronized (AgentSkills.class) {
            local = cachedSkills;
            if (local == null) {
                local = parseCatalog(AgentDocuments.require(CATALOG_PATH));
                cachedSkills = local;
            }
            return local;
        }
    }

    private static List<Skill> parseCatalog(String catalog) {
        ArrayList<Skill> parsed = new ArrayList<>();
        HashSet<String> ids = new HashSet<>();
        JSONArray catalogArr = new JSONArray();
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "agent.domain", "skillsParseCatalog", catalog == null ? "" : catalog));
            if (!res.optBoolean("ok", false)) {
                throw new IllegalStateException(res.optString("error", "Invalid skill catalog"));
            }
            JSONArray rows = res.getJSONArray("skills");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String id = row.getString("id");
                String desc = row.getString("description");
                String kw = row.getString("keywords");
                ids.add(id);
                parsed.add(new Skill(id, desc, kw, null));
                catalogArr.put(row);
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to parse agent skill catalog", e);
        }
        for (DynamicWorkspaceLoader.CustomSkill cs : DynamicWorkspaceLoader.discoverCustomSkills(customSkillsDirs)) {
            if (cs != null && ids.add(cs.id)) {
                parsed.add(new Skill(cs.id, cs.description, cs.keywords, cs.content));
                try {
                    catalogArr.put(new JSONObject().put("id", cs.id)
                            .put("description", cs.description).put("keywords", cs.keywords));
                } catch (Throwable ignored) { }
            }
        }
        cachedCatalogJson = catalogArr;
        return Collections.unmodifiableList(parsed);
    }

    private static Skill find(String name) {
        if (name == null) return null;
        String wanted = name.trim();
        for (Skill skill : skills()) if (skill.id.equals(wanted)) return skill;
        return null;
    }

    private static final class Skill {
        final String id;
        final String description;
        final String keywords;
        final String customContent;

        Skill(String id, String description, String keywords, String customContent) {
            this.id = id;
            this.description = description;
            this.keywords = keywords;
            this.customContent = customContent;
        }
    }
}
