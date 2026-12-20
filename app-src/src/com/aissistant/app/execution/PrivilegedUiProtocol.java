package com.aissistant.app.execution;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-JDK single-line JSON protocol & snapshot formatter shared between {@code PrivilegedUiDaemon}
 * (running inside root {@code app_process}), {@code PrivilegedUiClient}, and desktop JVM tests.
 */
public final class PrivilegedUiProtocol {

    public static final class FormattedObservation {
        public final String rawObserveText;
        public final String structuredJson;
        public final int emittedCount;

        public FormattedObservation(String rawObserveText, String structuredJson, int emittedCount) {
            this.rawObserveText = rawObserveText == null ? "" : rawObserveText;
            this.structuredJson = structuredJson == null ? "{}" : structuredJson;
            this.emittedCount = emittedCount;
        }
    }

    private PrivilegedUiProtocol() { }

    private static String encode(JSONObject obj) {
        return obj.toString().replace('\n', ' ').replace('\r', ' ');
    }

    public static String pingRequest() {
        try {
            return encode(new JSONObject().put("op", "ping"));
        } catch (Throwable ignored) {
            return "{\"op\":\"ping\"}";
        }
    }

    public static String shutdownRequest() {
        try {
            return encode(new JSONObject().put("op", "shutdown"));
        } catch (Throwable ignored) {
            return "{\"op\":\"shutdown\"}";
        }
    }

    public static String tapRequest(int x, int y, int durationMs) {
        try {
            return encode(new JSONObject()
                    .put("op", "tap")
                    .put("x", x)
                    .put("y", y)
                    .put("durationMs", durationMs));
        } catch (Throwable ignored) {
            return "{\"op\":\"tap\",\"x\":" + x + ",\"y\":" + y + ",\"durationMs\":" + durationMs + "}";
        }
    }

    public static String doubleTapRequest(int x, int y) {
        try {
            return encode(new JSONObject()
                    .put("op", "double_tap")
                    .put("x", x)
                    .put("y", y));
        } catch (Throwable ignored) {
            return "{\"op\":\"double_tap\",\"x\":" + x + ",\"y\":" + y + "}";
        }
    }

    public static String longPressRequest(int x, int y, int durationMs) {
        try {
            return encode(new JSONObject()
                    .put("op", "long_press")
                    .put("x", x)
                    .put("y", y)
                    .put("durationMs", durationMs));
        } catch (Throwable ignored) {
            return "{\"op\":\"long_press\",\"x\":" + x + ",\"y\":" + y + ",\"durationMs\":" + durationMs + "}";
        }
    }

    public static String swipeRequest(int x, int y, int x2, int y2, int durationMs) {
        try {
            return encode(new JSONObject()
                    .put("op", "swipe")
                    .put("x", x)
                    .put("y", y)
                    .put("x2", x2)
                    .put("y2", y2)
                    .put("durationMs", durationMs));
        } catch (Throwable ignored) {
            return "{\"op\":\"swipe\",\"x\":" + x + ",\"y\":" + y
                    + ",\"x2\":" + x2 + ",\"y2\":" + y2 + ",\"durationMs\":" + durationMs + "}";
        }
    }

    public static String keyRequest(int keyCode) {
        try {
            return encode(new JSONObject()
                    .put("op", "key")
                    .put("keyCode", keyCode));
        } catch (Throwable ignored) {
            return "{\"op\":\"key\",\"keyCode\":" + keyCode + "}";
        }
    }

    public static String observeRequest(String packageName) {
        try {
            return encode(new JSONObject()
                    .put("op", "observe")
                    .put("package", packageName == null ? "" : packageName.trim()));
        } catch (Throwable ignored) {
            return "{\"op\":\"observe\",\"package\":\"\"}";
        }
    }

    public static String actRequest(String packageName, String path, String action, String text) {
        try {
            return encode(new JSONObject()
                    .put("op", "act")
                    .put("package", packageName == null ? "" : packageName.trim())
                    .put("path", path == null ? "" : path)
                    .put("action", action == null ? "" : action)
                    .put("text", text == null ? "" : text));
        } catch (Throwable ignored) {
            return "{\"op\":\"act\",\"package\":\"\",\"path\":\"\",\"action\":\"\",\"text\":\"\"}";
        }
    }

    public static JSONObject parseResponse(String line) {
        JSONObject fail = new JSONObject();
        try {
            if (line == null) {
                return fail.put("ok", false).put("error", "empty response");
            }
            String trimmed = line.trim();
            int idx = trimmed.indexOf('{');
            if (idx > 0) trimmed = trimmed.substring(idx);
            if (!trimmed.startsWith("{")) {
                return fail.put("ok", false).put("error", "malformed response");
            }
            return new JSONObject(trimmed);
        } catch (Throwable t) {
            try {
                return fail.put("ok", false).put("error", t.getMessage() == null ? "parse error" : t.getMessage());
            } catch (Throwable ignored) {
                return fail;
            }
        }
    }

    public static FormattedObservation formatObserveText(long token, String packageName,
                                                          int windowId, int screenWidth, int screenHeight,
                                                          JSONArray rawNodes) {
        String pkg = packageName == null ? "" : packageName.trim();
        int sw = screenWidth > 0 ? screenWidth : 1080;
        int sh = screenHeight > 0 ? screenHeight : 2400;

        StringBuilder raw = new StringBuilder();
        raw.append("TARGET WINDOW token=").append(token)
                .append(" package=").append(pkg)
                .append(" window=").append(windowId)
                .append('\n')
                .append("Privileged UiAutomation snapshot (AI-ssistant overlay excluded). Use act_app with node ids below.\n");

        JSONArray jsonNodes = new JSONArray();
        int count = 0;
        if (rawNodes != null) {
            for (int i = 0; i < rawNodes.length() && raw.length() <= 60000 && count < 180; i++) {
                JSONObject src = rawNodes.optJSONObject(i);
                if (src == null) continue;
                String id = src.optString("id", "").trim();
                if (id.isEmpty()) id = "n" + count;

                String cls = src.optString("class", "");
                String txt = src.optString("text", "");
                String desc = src.optString("desc", "");
                String viewId = src.optString("viewId", "");
                int l = src.optInt("left", 0);
                int t = src.optInt("top", 0);
                int r = src.optInt("right", 0);
                int b = src.optInt("bottom", 0);
                boolean click = src.optBoolean("click", false);
                boolean longClick = src.optBoolean("longClick", false);
                boolean edit = src.optBoolean("edit", false);
                boolean scroll = src.optBoolean("scroll", false);
                boolean focus = src.optBoolean("focus", false);
                boolean check = src.optBoolean("check", false);

                raw.append(id);
                if (!cls.isEmpty()) raw.append(" class=").append(cls);
                if (!txt.isEmpty()) raw.append(" text=\"").append(limitText(txt)).append('"');
                if (!desc.isEmpty() && !desc.equalsIgnoreCase(txt)) raw.append(" desc=\"").append(limitText(desc)).append('"');
                if (!viewId.isEmpty() && !viewId.toLowerCase(Locale.ENGLISH).contains("obfuscated")) {
                    raw.append(" id=").append(limitText(viewId));
                }
                raw.append(" bounds=").append(l).append(',').append(t).append('-').append(r).append(',').append(b);
                if (click) raw.append(" click");
                if (longClick) raw.append(" long");
                if (edit) raw.append(" edit");
                if (scroll) raw.append(" scroll");
                if (focus && !click && !edit) raw.append(" focus");
                if (check) raw.append(" check");
                raw.append('\n');

                try {
                    JSONObject no = new JSONObject();
                    no.put("id", id);
                    no.put("class", cls);
                    no.put("text", txt);
                    no.put("desc", desc);
                    no.put("viewId", viewId);
                    no.put("left", l);
                    no.put("top", t);
                    no.put("right", r);
                    no.put("bottom", b);
                    no.put("click", click);
                    no.put("longClick", longClick);
                    no.put("edit", edit);
                    no.put("scroll", scroll);
                    no.put("check", check);
                    if (check && src.has("checked")) no.put("checked", src.optBoolean("checked", false));
                    if (src.optBoolean("selected", false)) no.put("selected", true);
                    if (src.optBoolean("focused", false)) no.put("focused", true);
                    String cv = src.optString("currentValue", "");
                    if (!cv.isEmpty()) no.put("currentValue", cv);
                    jsonNodes.put(no);
                } catch (Throwable ignored) { }
                count++;
            }
        }
        if (count == 0) {
            raw.append("(no useful target nodes; use take_screenshot + gesture_app + type_text + scroll_app for Flutter/WebView/canvas/game UIs)\n");
        }
        String structJson = "{}";
        try {
            structJson = new JSONObject()
                    .put("package", pkg)
                    .put("screenWidth", sw)
                    .put("screenHeight", sh)
                    .put("nodes", jsonNodes)
                    .toString();
        } catch (Throwable ignored) { }
        return new FormattedObservation(raw.toString(), structJson, count);
    }

    /**
     * Extracts merged Tesseract TSV word rows (level 5) sorted top-to-bottom then left-to-right.
     * Each entry is {@code [left, top, right, bottom, text]}.
     */
    private static List<String[]> extractOcrEntries(String tsvOutput, int screenWidth, int screenHeight) {
        if (tsvOutput == null || tsvOutput.trim().isEmpty()) return Collections.emptyList();
        Map<String, int[]> boundsByLine = new LinkedHashMap<String, int[]>();
        Map<String, StringBuilder> textByLine = new LinkedHashMap<String, StringBuilder>();
        String[] rows = tsvOutput.split("\\r?\\n");
        for (String row : rows) {
            if (row == null || row.isEmpty()) continue;
            String[] cols = row.split("\t", -1);
            if (cols.length < 12) continue;
            if (!"5".equals(cols[0].trim())) continue;
            String word = cols[11] == null ? "" : cols[11].trim();
            if (word.isEmpty()) continue;
            double conf;
            int left;
            int top;
            int width;
            int height;
            try {
                conf = Double.parseDouble(cols[10].trim());
                left = Integer.parseInt(cols[6].trim());
                top = Integer.parseInt(cols[7].trim());
                width = Integer.parseInt(cols[8].trim());
                height = Integer.parseInt(cols[9].trim());
            } catch (Throwable ignored) {
                continue;
            }
            if (conf < 35.0 || width <= 0 || height <= 0) continue;
            String key = cols[1].trim() + ":" + cols[2].trim() + ":" + cols[3].trim() + ":" + cols[4].trim();
            int right = left + width;
            int bottom = top + height;
            int[] box = boundsByLine.get(key);
            if (box == null) {
                boundsByLine.put(key, new int[] { left, top, right, bottom });
                StringBuilder sb = new StringBuilder();
                sb.append(word);
                textByLine.put(key, sb);
            } else {
                if (left < box[0]) box[0] = left;
                if (top < box[1]) box[1] = top;
                if (right > box[2]) box[2] = right;
                if (bottom > box[3]) box[3] = bottom;
                textByLine.get(key).append(' ').append(word);
            }
        }
        if (boundsByLine.isEmpty()) return Collections.emptyList();
        final List<String[]> entries = new ArrayList<String[]>();
        for (Map.Entry<String, int[]> e : boundsByLine.entrySet()) {
            int[] b = e.getValue();
            if (screenHeight >= 1000 && b[3] < 80) continue;
            String text = limitText(textByLine.get(e.getKey()).toString()).replace('"', '\'');
            if (text.isEmpty()) continue;
            if (text.length() == 1 && !Character.isLetterOrDigit(text.charAt(0))) continue;
            entries.add(new String[] {
                    String.valueOf(b[0]), String.valueOf(b[1]),
                    String.valueOf(b[2]), String.valueOf(b[3]),
                    text
            });
        }
        if (entries.isEmpty()) return Collections.emptyList();
        Collections.sort(entries, new Comparator<String[]>() {
            @Override public int compare(String[] a, String[] d) {
                int topCmp = Integer.compare(Integer.parseInt(a[1]), Integer.parseInt(d[1]));
                if (topCmp != 0) return topCmp;
                return Integer.compare(Integer.parseInt(a[0]), Integer.parseInt(d[0]));
            }
        });
        return entries;
    }

    private static String formatTapLines(List<String[]> entries, int screenWidth, int screenHeight) {
        if (entries == null || entries.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        out.append("OCR_TEXT_COORDS (screen ").append(screenWidth).append('x').append(screenHeight)
                .append(", tap exact x,y with gesture_app):");
        int count = Math.min(entries.size(), 45);
        for (int i = 0; i < count; i++) {
            String[] e = entries.get(i);
            int l = Integer.parseInt(e[0]);
            int t = Integer.parseInt(e[1]);
            int r = Integer.parseInt(e[2]);
            int b = Integer.parseInt(e[3]);
            int cx = (l + r) / 2;
            int cy = (t + b) / 2;
            out.append("\n- \"").append(e[4]).append("\" -> tap(").append(cx).append(", ").append(cy)
                    .append(") [bounds ").append(l).append(',').append(t).append('-').append(r).append(',').append(b).append(']');
        }
        return out.toString();
    }

    /**
     * Groups Tesseract TSV word rows (level 5) into merged text lines with exact pixel tap centers.
     * Pure JDK so it runs identically on Android and desktop JVM tests.
     */
    public static String parseTsvToTapLines(String tsvOutput, int screenWidth, int screenHeight) {
        List<String[]> entries = extractOcrEntries(tsvOutput, screenWidth, screenHeight);
        return formatTapLines(entries, screenWidth, screenHeight);
    }

    /**
     * Builds a synthetic Fast UI observation from Tesseract TSV OCR output for restricted apps
     * that hide their Accessibility tree. Skips soft-keyboard rows when {@code keyboardVisible}
     * is true and exposes a synthetic focused textbox ({@code o_input}) plus scroll container
     * ({@code o_scroll}).
     */
    public static FormattedObservation parseTsvToFastUiObservation(
            String packageName, String tsvOutput, int screenWidth, int screenHeight,
            boolean keyboardVisible, String lastTypedText) {
        String pkg = packageName == null ? "" : packageName.trim();
        int sw = screenWidth > 0 ? screenWidth : 1080;
        int sh = screenHeight > 0 ? screenHeight : 2400;
        List<String[]> entries = extractOcrEntries(tsvOutput, sw, sh);
        if (entries.isEmpty() && !keyboardVisible) {
            return new FormattedObservation("", "{}", 0);
        }

        JSONArray jsonNodes = new JSONArray();
        int ocrCount = 0;
        int maxLines = Math.min(entries.size(), 45);
        for (int i = 0; i < maxLines; i++) {
            String[] e = entries.get(i);
            int l = Integer.parseInt(e[0]);
            int t = Integer.parseInt(e[1]);
            int r = Integer.parseInt(e[2]);
            int b = Integer.parseInt(e[3]);
            if (keyboardVisible && sh >= 800 && ((t + b) / 2) > (sh * 61) / 100) {
                continue;
            }
            try {
                JSONObject no = new JSONObject();
                no.put("id", "o" + ocrCount);
                no.put("class", "Button");
                no.put("text", e[4]);
                no.put("desc", "");
                no.put("viewId", "");
                no.put("left", l);
                no.put("top", t);
                no.put("right", r);
                no.put("bottom", b);
                no.put("click", true);
                no.put("longClick", false);
                no.put("edit", false);
                no.put("scroll", false);
                no.put("check", false);
                jsonNodes.put(no);
                ocrCount++;
            } catch (Throwable ignored) { }
        }

        if (keyboardVisible) {
            try {
                JSONObject inputNode = new JSONObject();
                inputNode.put("id", "o_input");
                inputNode.put("class", "EditText");
                inputNode.put("text", "Focused text input");
                inputNode.put("desc", "");
                inputNode.put("viewId", "");
                inputNode.put("left", sw / 8);
                inputNode.put("top", (sh * 50) / 100);
                inputNode.put("right", (sw * 7) / 8);
                inputNode.put("bottom", (sh * 58) / 100);
                inputNode.put("click", true);
                inputNode.put("longClick", false);
                inputNode.put("edit", true);
                inputNode.put("focused", true);
                inputNode.put("scroll", false);
                inputNode.put("check", false);
                if (lastTypedText != null && !lastTypedText.trim().isEmpty()) {
                    inputNode.put("currentValue", lastTypedText.trim());
                }
                jsonNodes.put(inputNode);
                ocrCount++;
            } catch (Throwable ignored) { }
        }

        if (ocrCount == 0) {
            return new FormattedObservation("", "{}", 0);
        }

        try {
            JSONObject scrollNode = new JSONObject();
            scrollNode.put("id", "o_scroll");
            scrollNode.put("class", "ScrollView");
            scrollNode.put("text", "");
            scrollNode.put("desc", "");
            scrollNode.put("viewId", "");
            scrollNode.put("left", 0);
            scrollNode.put("top", sh / 8);
            scrollNode.put("right", sw);
            scrollNode.put("bottom", (sh * 7) / 8);
            scrollNode.put("click", false);
            scrollNode.put("longClick", false);
            scrollNode.put("edit", false);
            scrollNode.put("scroll", true);
            scrollNode.put("check", false);
            jsonNodes.put(scrollNode);
        } catch (Throwable ignored) { }

        StringBuilder raw = new StringBuilder();
        raw.append("TARGET WINDOW foreground_confirmed=true package=").append(pkg)
                .append(" accessibility_tree=restricted (ocr_fast_ui=").append(ocrCount)
                .append(" lines, kb=").append(keyboardVisible).append(")\n");
        String tapLines = formatTapLines(entries, sw, sh);
        if (!tapLines.isEmpty()) {
            raw.append(tapLines);
        }

        String structJson = "{}";
        try {
            structJson = new JSONObject()
                    .put("package", pkg)
                    .put("screenWidth", sw)
                    .put("screenHeight", sh)
                    .put("nodes", jsonNodes)
                    .toString();
        } catch (Throwable ignored) { }
        return new FormattedObservation(raw.toString(), structJson, ocrCount);
    }

    private static String limitText(String s) {
        if (s == null) return "";
        String clean = s.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.length() <= 90 ? clean : clean.substring(0, 90) + "...";
    }
}
