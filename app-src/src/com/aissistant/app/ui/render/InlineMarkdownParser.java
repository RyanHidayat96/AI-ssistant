package com.aissistant.app.ui.render;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java inline Markdown tokenizer supporting **bold**, *italic*, _italic_
 * (identifier-safe so snake_case_names stay literal), ~~strikethrough~~,
 * `inline code`, and [label](url).
 */
public final class InlineMarkdownParser {

    public enum Style {
        TEXT,
        BOLD,
        ITALIC,
        STRIKE,
        CODE,
        LINK
    }

    public static final class Segment {
        public final String text;
        public final Style style;
        public final String url;

        public Segment(String text, Style style, String url) {
            this.text = text == null ? "" : text;
            this.style = style == null ? Style.TEXT : style;
            this.url = url == null ? "" : url;
        }
    }

    private InlineMarkdownParser() { }

    public static List<Segment> parse(String line) {
        if (line == null || line.isEmpty()) {
            return Collections.emptyList();
        }
        List<Segment> out = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        int n = line.length();
        int i = 0;

        while (i < n) {
            char c = line.charAt(i);

            // 1. Escaped delimiter \* \_ \` \~ \[
            if (c == '\\' && i + 1 < n && isMarkdownPunct(line.charAt(i + 1))) {
                plain.append(line.charAt(i + 1));
                i += 2;
                continue;
            }

            // 2. Inline code `...`
            if (c == '`') {
                int end = line.indexOf('`', i + 1);
                if (end > i + 1) {
                    flushPlain(out, plain);
                    out.add(new Segment(line.substring(i + 1, end), Style.CODE, ""));
                    i = end + 1;
                    continue;
                }
            }

            // 3. Link [label](url)
            if (c == '[') {
                int closeBracket = line.indexOf(']', i + 1);
                if (closeBracket > i + 1 && closeBracket + 1 < n && line.charAt(closeBracket + 1) == '(') {
                    int closeParen = findMatchingParen(line, closeBracket + 2);
                    if (closeParen > closeBracket + 2) {
                        String label = line.substring(i + 1, closeBracket);
                        String url = line.substring(closeBracket + 2, closeParen).trim();
                        if (!label.isEmpty() && !url.isEmpty() && !url.contains(" ")) {
                            flushPlain(out, plain);
                            out.add(new Segment(label, Style.LINK, url));
                            i = closeParen + 1;
                            continue;
                        }
                    }
                }
            }

            // 4. Bold **...**
            if (c == '*' && i + 1 < n && line.charAt(i + 1) == '*') {
                int end = line.indexOf("**", i + 2);
                if (end > i + 2) {
                    flushPlain(out, plain);
                    out.add(new Segment(stripInnerSimple(line.substring(i + 2, end)), Style.BOLD, ""));
                    i = end + 2;
                    continue;
                }
            }

            // 5. Strikethrough ~~...~~
            if (c == '~' && i + 1 < n && line.charAt(i + 1) == '~') {
                int end = line.indexOf("~~", i + 2);
                if (end > i + 2) {
                    flushPlain(out, plain);
                    out.add(new Segment(line.substring(i + 2, end), Style.STRIKE, ""));
                    i = end + 2;
                    continue;
                }
            }

            // 6. Italic *...* (single asterisk, non-space after opening)
            if (c == '*' && (i + 1 >= n || line.charAt(i + 1) != '*')
                    && i + 1 < n && !Character.isWhitespace(line.charAt(i + 1))) {
                int end = findClosingSingle(line, i + 1, '*');
                if (end > i + 1 && !Character.isWhitespace(line.charAt(end - 1))) {
                    flushPlain(out, plain);
                    out.add(new Segment(line.substring(i + 1, end), Style.ITALIC, ""));
                    i = end + 1;
                    continue;
                }
            }

            // 7. Italic _..._ ONLY at word boundary (never inside snake_case_identifiers)
            if (c == '_' && isWordBoundaryBefore(line, i)
                    && i + 1 < n && line.charAt(i + 1) != '_' && !Character.isWhitespace(line.charAt(i + 1))) {
                int end = findClosingSingleBoundary(line, i + 1, '_');
                if (end > i + 1 && !Character.isWhitespace(line.charAt(end - 1))) {
                    flushPlain(out, plain);
                    out.add(new Segment(line.substring(i + 1, end), Style.ITALIC, ""));
                    i = end + 1;
                    continue;
                }
            }

            plain.append(c);
            i++;
        }

        flushPlain(out, plain);
        return Collections.unmodifiableList(out);
    }

    private static int findMatchingParen(String line, int start) {
        int depth = 1;
        for (int idx = start; idx < line.length(); idx++) {
            char ch = line.charAt(idx);
            if (ch == '(') depth++;
            else if (ch == ')') {
                depth--;
                if (depth == 0) return idx;
            } else if (Character.isWhitespace(ch)) {
                return -1;
            }
        }
        return -1;
    }

    private static int findClosingSingle(String line, int start, char delim) {
        for (int idx = start; idx < line.length(); idx++) {
            if (line.charAt(idx) == delim && line.charAt(idx - 1) != '\\') {
                if (idx + 1 < line.length() && line.charAt(idx + 1) == delim) {
                    idx++;
                    continue;
                }
                return idx;
            }
        }
        return -1;
    }

    private static int findClosingSingleBoundary(String line, int start, char delim) {
        for (int idx = start; idx < line.length(); idx++) {
            if (line.charAt(idx) == delim && line.charAt(idx - 1) != '\\' && isWordBoundaryAfter(line, idx)) {
                return idx;
            }
        }
        return -1;
    }

    private static boolean isWordBoundaryBefore(String line, int idx) {
        if (idx == 0) return true;
        char prev = line.charAt(idx - 1);
        return !Character.isLetterOrDigit(prev) && prev != '_';
    }

    private static boolean isWordBoundaryAfter(String line, int idx) {
        if (idx + 1 >= line.length()) return true;
        char next = line.charAt(idx + 1);
        return !Character.isLetterOrDigit(next) && next != '_';
    }

    private static boolean isMarkdownPunct(char ch) {
        return ch == '*' || ch == '_' || ch == '`' || ch == '~' || ch == '[' || ch == ']';
    }

    private static String stripInnerSimple(String inner) {
        return inner == null ? "" : inner;
    }

    private static void flushPlain(List<Segment> out, StringBuilder plain) {
        if (plain.length() > 0) {
            out.add(new Segment(plain.toString(), Style.TEXT, ""));
            plain.setLength(0);
        }
    }
}
