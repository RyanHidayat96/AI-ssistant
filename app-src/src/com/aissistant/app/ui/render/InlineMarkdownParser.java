package com.aissistant.app.ui.render;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade over Rust {@code aissistant-ui} inline Markdown tokenizer.
 */
public final class InlineMarkdownParser {

    public enum Style {
        TEXT,
        BOLD,
        ITALIC,
        STRIKE,
        CODE,
        LINK,
        MATH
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
        String raw = NativeCore.callString("ui.inline_markdown", "parseInline", line);
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<Segment> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Style st;
                try {
                    st = Style.valueOf(o.optString("style", "TEXT"));
                } catch (IllegalArgumentException ignored) {
                    st = Style.TEXT;
                }
                out.add(new Segment(o.optString("text", ""), st, o.optString("url", "")));
            }
        } catch (Throwable ignored) { }
        return Collections.unmodifiableList(out);
    }
}
