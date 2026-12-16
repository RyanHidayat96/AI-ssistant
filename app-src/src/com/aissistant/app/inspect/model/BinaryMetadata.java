package com.aissistant.app.inspect.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Metadata for analyzed binaries (ELF, DEX, PE, Mach-O, WASM).
 */
public final class BinaryMetadata {

    public static final String FORMAT_ELF = "ELF";
    public static final String FORMAT_DEX = "DEX";
    public static final String FORMAT_PE = "PE";
    public static final String FORMAT_MACH_O = "MACH_O";
    public static final String FORMAT_WASM = "WASM";
    public static final String FORMAT_UNKNOWN = "UNKNOWN";

    private final String path;
    private final String format;
    private final String architecture;
    private final int bits;
    private final boolean isLittleEndian;
    private final long entryPoint;
    private final long fileSize;
    private final String sha256;
    private final int sectionCount;
    private final int symbolCount;
    private final List<String> importedLibraries;

    public BinaryMetadata(String path, String format, String architecture, int bits,
                          boolean isLittleEndian, long entryPoint, long fileSize,
                          String sha256, int sectionCount, int symbolCount,
                          List<String> importedLibraries) {
        this.path = path == null ? "" : path;
        this.format = format == null ? FORMAT_UNKNOWN : format;
        this.architecture = architecture == null ? "unknown" : architecture;
        this.bits = bits;
        this.isLittleEndian = isLittleEndian;
        this.entryPoint = entryPoint;
        this.fileSize = fileSize;
        this.sha256 = sha256 == null ? "" : sha256;
        this.sectionCount = Math.max(0, sectionCount);
        this.symbolCount = Math.max(0, symbolCount);
        this.importedLibraries = importedLibraries == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(importedLibraries));
    }

    public String path() { return path; }
    public String format() { return format; }
    public String architecture() { return architecture; }
    public int bits() { return bits; }
    public boolean isLittleEndian() { return isLittleEndian; }
    public long entryPoint() { return entryPoint; }
    public long fileSize() { return fileSize; }
    public String sha256() { return sha256; }
    public int sectionCount() { return sectionCount; }
    public int symbolCount() { return symbolCount; }
    public List<String> importedLibraries() { return importedLibraries; }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("path", path);
            o.put("format", format);
            o.put("architecture", architecture);
            o.put("bits", bits);
            o.put("little_endian", isLittleEndian);
            o.put("entry_point", entryPoint);
            o.put("file_size", fileSize);
            o.put("sha256", sha256);
            o.put("section_count", sectionCount);
            o.put("symbol_count", symbolCount);
            JSONArray libs = new JSONArray();
            for (String lib : importedLibraries) libs.put(lib);
            o.put("imported_libraries", libs);
        } catch (JSONException ignored) { }
        return o;
    }

    public static BinaryMetadata fromJson(JSONObject o) {
        if (o == null) return new BinaryMetadata("", FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
        ArrayList<String> libs = new ArrayList<>();
        JSONArray arr = o.optJSONArray("imported_libraries");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) libs.add(s);
            }
        }
        return new BinaryMetadata(
                o.optString("path", ""),
                o.optString("format", FORMAT_UNKNOWN),
                o.optString("architecture", "unknown"),
                o.optInt("bits", 0),
                o.optBoolean("little_endian", false),
                o.optLong("entry_point", 0),
                o.optLong("file_size", 0),
                o.optString("sha256", ""),
                o.optInt("section_count", 0),
                o.optInt("symbol_count", 0),
                libs
        );
    }
}
