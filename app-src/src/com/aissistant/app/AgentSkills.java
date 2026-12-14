package com.aissistant.app;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Discoverable, task-scoped operating guides loaded from APK Markdown assets. */
final class AgentSkills {
    private static final String CATALOG_PATH = "agent/skills/catalog.tsv";
    private static final String SKILL_PREFIX = "agent/skills/";
    private static final int SKILLS_PER_PAGE = 12;
    /* Full skill documents remain lazy through read_skill. Prompt gets one strongest procedure
       plus routing labels, avoiding repeated multi-guide payloads on every model turn. */
    private static final int MAX_CONTEXT_CHARS = 6000;
    // Labels are cheap and retain cross-domain routing; only full guide bodies are limited.
    private static final int MAX_ROUTING_SKILLS = 8;
    private static final int MAX_AUTO_GUIDES = 2;
    private static final int MAX_AUTO_GUIDE_CHARS = 1800;
    private static volatile List<Skill> cachedSkills;
    private static volatile List<java.io.File> customSkillsDirs = Collections.emptyList();

    private AgentSkills() { }

    static void setCustomSkillsDirs(List<java.io.File> dirs) {
        synchronized (AgentSkills.class) {
            customSkillsDirs = dirs == null
                    ? Collections.<java.io.File>emptyList()
                    : Collections.unmodifiableList(new ArrayList<java.io.File>(dirs));
            cachedSkills = null;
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

    /** Returns a mobile-sized page; callers can request another page without expanding one tool result. */
    static String list(int page) {
        List<Skill> catalog = skills();
        int pageCount = Math.max(1, (catalog.size() + SKILLS_PER_PAGE - 1) / SKILLS_PER_PAGE);
        if (page < 1 || page > pageCount) {
            throw new IllegalArgumentException("Skill page out of range; choose 1 through " + pageCount);
        }
        int start = (page - 1) * SKILLS_PER_PAGE;
        int end = Math.min(start + SKILLS_PER_PAGE, catalog.size());
        StringBuilder out = new StringBuilder("Skills ").append(start + 1).append('-').append(end)
                .append(" of ").append(catalog.size()).append(" (page ").append(page).append('/').append(pageCount)
                .append("):\n");
        for (int i = start; i < end; i++) {
            Skill skill = catalog.get(i);
            out.append("- ").append(skill.id).append(": ").append(skill.description).append('\n');
        }
        if (page < pageCount) out.append("\nNext page: call list_skills with {\"page\": ").append(page + 1).append("}.");
        else out.append("\nEnd of skill list. Name target/task; agent selects relevant guide and executes.");
        return out.toString();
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

    /** Selects a small, relevant slice of the catalog for the current task. */
    static String contextForTask(String task) {
        String text = normalize(task);
        ArrayList<ScoredSkill> ranked = new ArrayList<>();
        for (Skill skill : skills()) {
            int score = score(text, skill.keywords);
            if ("task-triage".equals(skill.id) || "karpathy-guide".equals(skill.id)) score += 3;
            if ("evidence-report".equals(skill.id) || "response-and-formatting".equals(skill.id)) score += 2;
            if (text.isEmpty() && "information-answering".equals(skill.id)) score += 3;
            ranked.add(new ScoredSkill(skill, score));
        }
        Collections.sort(ranked, new Comparator<ScoredSkill>() {
            @Override public int compare(ScoredSkill a, ScoredSkill b) {
                return Integer.compare(b.score, a.score);
            }
        });
        StringBuilder out = new StringBuilder("SELECTED TASK SKILLS (routing plus up to two relevant operating guides; facts still require fresh evidence)\n");
        int added = 0;
        for (ScoredSkill item : ranked) {
            // These are always represented by the stable operating contract. Do not let them
            // consume the small task-specific routing budget.
            if (isFoundationGuide(item.skill.id)) continue;
            if (added >= MAX_ROUTING_SKILLS || (added > 0 && item.score <= 0)) break;
            Skill skill = item.skill;
            String block = "- " + skill.id + ": " + skill.description + "\n";
            if (out.length() + block.length() > MAX_CONTEXT_CHARS) break;
            out.append(block);
            added++;
        }
        appendAutomaticGuides(out, ranked);
        return out.toString().trim();
    }

    /** The model receives concrete procedure for strongest task matches; it need not remember to ask first. */
    private static void appendAutomaticGuides(StringBuilder out, List<ScoredSkill> ranked) {
        int added = 0;
        for (ScoredSkill item : ranked) {
            if (added >= MAX_AUTO_GUIDES || item.score <= 0 || isFoundationGuide(item.skill.id)) continue;
            String guide = item.skill.customContent != null
                    ? item.skill.customContent
                    : AgentDocuments.require(SKILL_PREFIX + item.skill.id + ".md");
            if (guide.length() > MAX_AUTO_GUIDE_CHARS) {
                guide = guide.substring(0, MAX_AUTO_GUIDE_CHARS).trim()
                        + "\n[Guide truncated; call read_skill for complete detail.]";
            }
            String block = "\n\nOPERATING GUIDE: " + item.skill.id + "\n" + guide;
            if (out.length() + block.length() > MAX_CONTEXT_CHARS) break;
            out.append(block);
            added++;
        }
        if (added > 0) return;
        // Questions with no route still need one usable procedure, rather than an arbitrary catalog entry.
        String guide = AgentDocuments.require(SKILL_PREFIX + "information-answering.md");
        String block = "\n\nOPERATING GUIDE: information-answering\n" + guide;
        if (out.length() + block.length() <= MAX_CONTEXT_CHARS) out.append(block);
    }

    /** Stable foundations are already represented by the operating contract; reserve guide slots for specifics. */
    private static boolean isFoundationGuide(String id) {
        return "task-triage".equals(id) || "karpathy-guide".equals(id)
                || "evidence-report".equals(id) || "response-and-formatting".equals(id)
                || "operating-contract".equals(id);
    }

    static int skillCount() { return skills().size(); }

    /** Small immutable routing summary for a submitted turn; full guides stay lazy. */
    static JSONArray selectedSkillIdsForTask(String task) {
        String text = normalize(task);
        ArrayList<ScoredSkill> ranked = new ArrayList<>();
        for (Skill skill : skills()) ranked.add(new ScoredSkill(skill, score(text, skill.keywords)));
        Collections.sort(ranked, new Comparator<ScoredSkill>() {
            @Override public int compare(ScoredSkill a, ScoredSkill b) { return Integer.compare(b.score, a.score); }
        });
        org.json.JSONArray out = new org.json.JSONArray();
        for (ScoredSkill item : ranked) {
            if (out.length() >= 8 || isFoundationGuide(item.skill.id)) continue;
            if (out.length() > 0 && item.score <= 0) break;
            out.put(item.skill.id);
        }
        if (out.length() == 0) out.put("information-answering");
        return out;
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
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (String raw : catalog.split("\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] fields = raw.split("\\t", -1);
            String id = fields.length > 0 ? fields[0].trim() : "";
            String description = fields.length > 1 ? fields[1].trim() : "";
            String keywords = fields.length > 2 ? fields[2].trim() : "";
            if (fields.length != 3 || !id.matches("[a-z][a-z0-9-]*") || description.isEmpty()
                    || keywords.isEmpty()) {
                throw new IllegalStateException("Invalid agent skill catalog row: " + raw);
            }
            if (!ids.add(id)) throw new IllegalStateException("Duplicate agent skill id: " + id);
            parsed.add(new Skill(id, description, keywords));
        }
        if (parsed.isEmpty()) throw new IllegalStateException("Agent skill catalog is empty");
        for (DynamicWorkspaceLoader.CustomSkill cs : DynamicWorkspaceLoader.discoverCustomSkills(customSkillsDirs)) {
            if (cs != null && ids.add(cs.id)) {
                parsed.add(new Skill(cs.id, cs.description, cs.keywords, cs.content));
            }
        }
        return Collections.unmodifiableList(parsed);
    }

    private static Skill find(String name) {
        if (name == null) return null;
        String wanted = name.trim();
        for (Skill skill : skills()) if (skill.id.equals(wanted)) return skill;
        return null;
    }

    private static int score(String text, String keywords) {
        if (text.isEmpty() || keywords == null || keywords.isEmpty()) return 0;
        int total = 0;
        for (String raw : keywords.split("\\|")) {
            String word = normalizeForMatch(raw);
            if (word.isEmpty()) continue;
            if (matchesKeyword(text, word)) total += word.indexOf(' ') >= 0 ? 2 : 1;
        }
        return total;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.US).replace('\u2019', '\'').trim();
    }

    /** Match whole words (or an intentional stem) so short keywords do not hijack routing. */
    private static boolean matchesKeyword(String text, String keyword) {
        String haystack = normalizeForMatch(text);
        if (keyword.indexOf(' ') >= 0) return (" " + haystack + " ").contains(" " + keyword + " ");
        String[] tokens = haystack.split(" ");
        for (String token : tokens) {
            if (token.equals(keyword)) return true;
            if (keyword.length() >= 5 && token.startsWith(keyword)) return true;
        }
        return false;
    }

    private static String normalizeForMatch(String text) {
        String low = normalize(text);
        StringBuilder out = new StringBuilder(low.length());
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            out.append(Character.isLetterOrDigit(c) ? c : ' ');
        }
        return out.toString().replaceAll(" +", " ").trim();
    }

    private static final class Skill {
        final String id;
        final String description;
        final String keywords;
        final String customContent;

        Skill(String id, String description, String keywords) {
            this(id, description, keywords, null);
        }

        Skill(String id, String description, String keywords, String customContent) {
            this.id = id;
            this.description = description;
            this.keywords = keywords;
            this.customContent = customContent;
        }
    }

    private static final class ScoredSkill {
        final Skill skill;
        final int score;

        ScoredSkill(Skill skill, int score) {
            this.skill = skill;
            this.score = score;
        }
    }
}
