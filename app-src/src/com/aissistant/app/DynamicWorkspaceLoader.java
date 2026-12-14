package com.aissistant.app;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Loads dynamic workspace instruction files (AGENTS.md / CLAUDE.md) and custom
 * user-dropped skills (<dir>/<skill-id>/SKILL.md) with hard mobile byte caps.
 */
public final class DynamicWorkspaceLoader {

    public static final int MAX_INSTRUCTIONS_CHARS = 2500;
    private static final int MAX_SKILL_FILES = 32;
    private static final int MAX_SINGLE_SKILL_BYTES = 16384;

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
        Set<File> dirsToCheck = new LinkedHashSet<File>();
        collectCandidateDirs(workDir, 2, dirsToCheck);
        if (extraConfigDir != null && extraConfigDir.isDirectory()) {
            dirsToCheck.add(extraConfigDir);
        }

        StringBuilder out = new StringBuilder();
        for (File dir : dirsToCheck) {
            if (out.length() >= MAX_INSTRUCTIONS_CHARS) {
                break;
            }
            File chosen = new File(dir, "AGENTS.md");
            if (!chosen.isFile() || !chosen.canRead()) {
                chosen = new File(dir, "CLAUDE.md");
            }
            if (!chosen.isFile() || !chosen.canRead()) {
                continue;
            }
            String text = readBoundedUtf8(chosen, MAX_INSTRUCTIONS_CHARS);
            if (text.trim().isEmpty()) {
                continue;
            }
            String header = (out.length() > 0 ? "\n\n" : "")
                    + "[WORKSPACE INSTRUCTIONS: " + chosen.getAbsolutePath() + "]\n";
            int remaining = MAX_INSTRUCTIONS_CHARS - out.length();
            if (remaining <= header.length() + 32) {
                break;
            }
            out.append(header);
            int bodyCap = remaining - header.length();
            if (text.length() > bodyCap) {
                out.append(text, 0, Math.max(0, bodyCap - 34)).append("\n... [instructions truncated]");
                break;
            }
            out.append(text.trim());
        }
        return out.toString();
    }

    public static List<CustomSkill> discoverCustomSkills(List<File> skillRootDirs) {
        List<CustomSkill> result = new ArrayList<CustomSkill>();
        if (skillRootDirs == null || skillRootDirs.isEmpty()) {
            return result;
        }
        Set<String> seenIds = new LinkedHashSet<String>();
        for (File root : skillRootDirs) {
            if (root == null || !root.isDirectory()) {
                continue;
            }
            File[] children = root.listFiles();
            if (children == null) {
                continue;
            }
            Arrays.sort(children);
            for (File sub : children) {
                if (result.size() >= MAX_SKILL_FILES) {
                    return result;
                }
                if (!sub.isDirectory()) {
                    continue;
                }
                File skillMd = new File(sub, "SKILL.md");
                if (!skillMd.isFile() || !skillMd.canRead()) {
                    continue;
                }
                CustomSkill parsed = parseSkillFile(sub.getName(), skillMd);
                if (parsed != null && seenIds.add(parsed.id)) {
                    result.add(parsed);
                }
            }
        }
        return result;
    }

    static CustomSkill parseSkillFile(String folderName, File skillMd) {
        String raw = readBoundedUtf8(skillMd, MAX_SINGLE_SKILL_BYTES);
        if (raw.trim().isEmpty()) {
            return null;
        }
        String norm = raw.replace("\r\n", "\n");
        String id = sanitizeSkillId(folderName);
        String description = "";
        String keywords = "";
        String body = norm;

        if (norm.startsWith("---\n")) {
            int endFence = norm.indexOf("\n---", 4);
            if (endFence > 4) {
                String fm = norm.substring(4, endFence);
                body = norm.substring(endFence + 4).trim();
                for (String line : fm.split("\n")) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String val = stripQuotes(line.substring(colon + 1).trim());
                    if ("name".equals(key) && !val.isEmpty()) {
                        String candidate = sanitizeSkillId(val);
                        if (!candidate.isEmpty()) id = candidate;
                    } else if ("description".equals(key)) {
                        description = val;
                    } else if ("keywords".equals(key)) {
                        keywords = val.replace(',', '|');
                    }
                }
            }
        }
        if (id.isEmpty()) {
            return null;
        }
        if (description.isEmpty()) {
            description = firstNonEmptyLine(body);
        }
        if (description.isEmpty()) {
            description = "Custom skill: " + id;
        }
        if (keywords.isEmpty()) {
            keywords = deriveKeywords(id, description);
        }
        return new CustomSkill(id, description, keywords, skillMd, norm);
    }

    private static void collectCandidateDirs(File startDir, int upLevels, Set<File> out) {
        File cur = startDir;
        for (int i = 0; i <= upLevels && cur != null; i++) {
            if (cur.isDirectory()) {
                String abs = cur.getAbsolutePath();
                if ("/".equals(abs) || "/storage".equals(abs) || "/storage/emulated".equals(abs)) {
                    break;
                }
                out.add(cur);
            }
            cur = cur.getParentFile();
        }
    }

    private static String readBoundedUtf8(File file, int maxChars) {
        try {
            long len = file.length();
            if (len <= 0) return "";
            byte[] all = Files.readAllBytes(file.toPath());
            int safeLen = Math.min(all.length, maxChars * 4);
            String s = new String(all, 0, safeLen, StandardCharsets.UTF_8);
            return s.length() > maxChars ? s.substring(0, maxChars) : s;
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String sanitizeSkillId(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.US).replace('_', '-').replace(' ', '-');
        s = s.replaceAll("[^a-z0-9-]", "");
        while (s.startsWith("-")) s = s.substring(1);
        return s.matches("[a-z][a-z0-9-]*") ? s : "";
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String firstNonEmptyLine(String body) {
        for (String line : body.split("\n")) {
            String t = line.replaceFirst("^#+\\s*", "").trim();
            if (!t.isEmpty()) {
                return t.length() > 140 ? t.substring(0, 140) : t;
            }
        }
        return "";
    }

    private static String deriveKeywords(String id, String desc) {
        LinkedHashSet<String> tokens = new LinkedHashSet<String>();
        for (String part : id.split("-")) {
            if (part.length() >= 3) tokens.add(part);
        }
        for (String word : desc.toLowerCase(Locale.US).split("[^a-z0-9]+")) {
            if (word.length() >= 4 && tokens.size() < 10) {
                tokens.add(word);
            }
        }
        if (tokens.isEmpty()) {
            return id;
        }
        StringBuilder sb = new StringBuilder();
        for (String tok : tokens) {
            if (sb.length() > 0) sb.append('|');
            sb.append(tok);
        }
        return sb.toString();
    }
}
