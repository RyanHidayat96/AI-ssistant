package com.aissistant.app.ui.render;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI facade backed by `pure-domain-rs` for markdown table detection, parsing,
 * and aligned mobile rendering.
 */
public final class TableScrollRenderer {

    public static final class TableModel {
        private final List<String> headers;
        private final List<List<String>> rows;
        private final List<Integer> columnWidths;

        public TableModel(List<String> headers, List<List<String>> rows, List<Integer> columnWidths) {
            this.headers = headers == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<>(headers));
            this.rows = rows == null ? Collections.<List<String>>emptyList() : Collections.unmodifiableList(new ArrayList<>(rows));
            this.columnWidths = columnWidths == null ? Collections.<Integer>emptyList() : Collections.unmodifiableList(new ArrayList<>(columnWidths));
        }

        public List<String> headers() { return headers; }
        public List<List<String>> rows() { return rows; }
        public List<Integer> columnWidths() { return columnWidths; }
        public int columnCount() { return headers.size(); }
        public int rowCount() { return rows.size(); }

        /** Formats the table with equalized column widths and clean box borders. */
        public String formatAligned() {
            if (headers.isEmpty()) return "";
            JSONArray hArr = new JSONArray(headers);
            JSONArray rArr = new JSONArray();
            for (List<String> row : rows) {
                rArr.put(new JSONArray(row));
            }
            JSONArray wArr = new JSONArray(columnWidths);
            return AissistantCoreNative.callString(
                    "pure-domain-rs", "formatAligned",
                    hArr.toString(), rArr.toString(), wArr.toString());
        }
    }

    private TableScrollRenderer() { }

    public static boolean containsTable(String text) {
        if (text == null || text.isEmpty()) return false;
        return AissistantCoreNative.callBoolean("pure-domain-rs", "containsTable", text);
    }

    public static TableModel parseTable(String tableMarkdown) {
        if (tableMarkdown == null || tableMarkdown.isEmpty()) {
            return new TableModel(null, null, null);
        }
        try {
            String json = AissistantCoreNative.callString("pure-domain-rs", "parseTable", tableMarkdown);
            JSONObject obj = new JSONObject(json);
            JSONArray hArr = obj.optJSONArray("headers");
            JSONArray rArr = obj.optJSONArray("rows");
            JSONArray wArr = obj.optJSONArray("columnWidths");
            List<String> headers = new ArrayList<>();
            if (hArr != null) {
                for (int i = 0; i < hArr.length(); i++) headers.add(hArr.optString(i, ""));
            }
            List<List<String>> rows = new ArrayList<>();
            if (rArr != null) {
                for (int i = 0; i < rArr.length(); i++) {
                    JSONArray rowArr = rArr.optJSONArray(i);
                    List<String> row = new ArrayList<>();
                    if (rowArr != null) {
                        for (int j = 0; j < rowArr.length(); j++) row.add(rowArr.optString(j, ""));
                    }
                    rows.add(Collections.unmodifiableList(row));
                }
            }
            List<Integer> widths = new ArrayList<>();
            if (wArr != null) {
                for (int i = 0; i < wArr.length(); i++) widths.add(wArr.optInt(i, 3));
            }
            return new TableModel(headers, rows, widths);
        } catch (Throwable ignored) {
            return new TableModel(null, null, null);
        }
    }
}
