package com.aissistant.app.ui.render;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses and formats markdown tables for mobile rendering,
 * ensuring wide tabular data is aligned and horizontally scrollable
 * without breaking across lines or distorting narrow mobile screens.
 */
public final class TableScrollRenderer {

    private static final Pattern TABLE_ROW_PATTERN = Pattern.compile("^\\|(.+)\\|$");
    private static final Pattern DELIMITER_PATTERN = Pattern.compile("^\\|[ \\t]*:?[-]+:?[ \\t]*(?:\\|[ \\t]*:?[-]+:?[ \\t]*)*\\|[ \\t]*$");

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
            StringBuilder sb = new StringBuilder();

            // Header line
            sb.append("|");
            for (int i = 0; i < headers.size(); i++) {
                int width = i < columnWidths.size() ? columnWidths.get(i) : headers.get(i).length();
                sb.append(" ").append(padRight(headers.get(i), width)).append(" |");
            }
            sb.append("\n");

            // Separator line
            sb.append("|");
            for (int i = 0; i < headers.size(); i++) {
                int width = i < columnWidths.size() ? columnWidths.get(i) : headers.get(i).length();
                sb.append("-").append(repeatChar('-', width)).append("-|");
            }
            sb.append("\n");

            // Data rows
            for (List<String> row : rows) {
                sb.append("|");
                for (int i = 0; i < headers.size(); i++) {
                    String cell = i < row.size() ? row.get(i) : "";
                    int width = i < columnWidths.size() ? columnWidths.get(i) : cell.length();
                    sb.append(" ").append(padRight(cell, width)).append(" |");
                }
                sb.append("\n");
            }
            return sb.toString().trim();
        }
    }

    private TableScrollRenderer() { }

    /**
     * Checks whether a text block contains a markdown table.
     */
    public static boolean containsTable(String text) {
        if (text == null || text.isEmpty()) return false;
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length - 1; i++) {
            String l1 = lines[i].trim();
            String l2 = lines[i + 1].trim();
            if (l1.startsWith("|") && l1.endsWith("|") && DELIMITER_PATTERN.matcher(l2).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses the first markdown table discovered in the text lines.
     */
    public static TableModel parseTable(String tableMarkdown) {
        if (tableMarkdown == null || tableMarkdown.isEmpty()) {
            return new TableModel(null, null, null);
        }

        String[] lines = tableMarkdown.split("\\r?\\n");
        List<String> headers = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        int delimiterLine = -1;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (DELIMITER_PATTERN.matcher(line).matches() && i > 0 && lines[i - 1].trim().startsWith("|")) {
                delimiterLine = i;
                headers = splitRowCells(lines[i - 1].trim());
                break;
            }
        }

        if (delimiterLine == -1 || headers.isEmpty()) {
            return new TableModel(null, null, null);
        }

        for (int i = delimiterLine + 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("|") || !line.endsWith("|")) break;
            List<String> cells = splitRowCells(line);
            rows.add(cells);
        }

        // Calculate max column widths
        List<Integer> widths = new ArrayList<>();
        for (int c = 0; c < headers.size(); c++) {
            int max = headers.get(c).length();
            for (List<String> r : rows) {
                if (c < r.size()) {
                    max = Math.max(max, r.get(c).length());
                }
            }
            widths.add(Math.max(3, max));
        }

        return new TableModel(headers, rows, widths);
    }

    private static List<String> splitRowCells(String rowLine) {
        ArrayList<String> cells = new ArrayList<>();
        String inner = rowLine;
        if (inner.startsWith("|")) inner = inner.substring(1);
        if (inner.endsWith("|")) inner = inner.substring(0, inner.length() - 1);

        String[] parts = inner.split("\\|", -1);
        for (String p : parts) {
            cells.add(p.trim());
        }
        return cells;
    }

    private static String padRight(String s, int n) {
        if (s.length() >= n) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(' ');
        return sb.toString();
    }

    private static String repeatChar(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }
}
