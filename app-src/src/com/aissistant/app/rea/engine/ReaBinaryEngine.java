package com.aissistant.app.rea.engine;

import com.aissistant.app.rea.model.BinaryMetadata;
import com.aissistant.app.rea.model.ProcedureInfo;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thin JNI facade over Rust {@code rea-extra-engines-rs} (ELF/header/strings/hexdump) and
 * {@code rea-engine-rs} (demangling / ELF machine names), plus CLI readelf/objdump adapters.
 */
public final class ReaBinaryEngine {

    private final ReaAndroidEngine.CommandExecutor executor;
    private final Map<Long, String> comments = new ConcurrentHashMap<>();
    private final Map<Long, String> bookmarks = new ConcurrentHashMap<>();

    public ReaBinaryEngine() {
        this(command -> {
            try {
                Process process = Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int r;
                try (InputStream is = process.getInputStream()) {
                    while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
                }
                process.waitFor();
                return bos.toString(StandardCharsets.UTF_8.name());
            } catch (Throwable t) {
                return "";
            }
        });
    }

    public ReaBinaryEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor == null ? cmd -> "" : executor;
    }

    public BinaryMetadata openBinary(File file) {
        if (file == null || !file.exists()) {
            return new BinaryMetadata("", BinaryMetadata.FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
        }
        String raw = AissistantCoreNative.callString(
                "rea-extra-engines-rs", "binaryInspectHeader", file.getAbsolutePath());
        try {
            JSONObject info = new JSONObject(raw);
            if (!info.optBoolean("exists", false)) {
                return new BinaryMetadata("", BinaryMetadata.FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
            }
            String format = info.optString("format", BinaryMetadata.FORMAT_UNKNOWN);
            List<String> importedLibs = new ArrayList<>();
            int symbolCount = 0;
            if (BinaryMetadata.FORMAT_ELF.equals(format)) {
                importedLibs = extractElfNeededLibraries(file);
                symbolCount = extractElfSymbols(file).size();
            }
            return new BinaryMetadata(
                    file.getAbsolutePath(),
                    format,
                    info.optString("architecture", "unknown"),
                    info.optInt("bits", 0),
                    info.optBoolean("little_endian", true),
                    info.optLong("entry_point", 0L),
                    info.optLong("file_size", file.length()),
                    info.optString("sha256", ""),
                    info.optInt("section_count", 0),
                    symbolCount,
                    importedLibs
            );
        } catch (Throwable ignored) {
            return new BinaryMetadata(file.getAbsolutePath(), BinaryMetadata.FORMAT_UNKNOWN, "unknown",
                    0, true, 0, file.length(), "", 0, 0, null);
        }
    }

    public JSONArray listSections(File file) {
        if (file == null || !file.exists()) return new JSONArray();
        JSONArray arr = parseArray(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "binaryListElfSections", file.getAbsolutePath()));
        if (arr.length() == 0) {
            String out = executor.execute("readelf -S " + shellQuote(file.getAbsolutePath()));
            return parseArray(AissistantCoreNative.callString(
                    "rea-extra-engines-rs", "binaryParseReadelfSections", out));
        }
        return arr;
    }

    public JSONArray listSymbols(File file) {
        JSONArray arr = new JSONArray();
        if (file == null || !file.exists()) return arr;
        for (JSONObject s : extractElfSymbols(file)) arr.put(s);
        if (arr.length() == 0) {
            String out = executor.execute("readelf -s --wide " + shellQuote(file.getAbsolutePath()));
            arr = parseArray(AissistantCoreNative.callString(
                    "rea-extra-engines-rs", "binaryParseReadelfSymbols", out));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s != null) {
                    try {
                        s.put("demangled", demangle(s.optString("name", "")));
                    } catch (JSONException ignored) { }
                }
            }
        }
        return arr;
    }

    public JSONArray listStrings(File file, int minLength, int limit) {
        if (file == null || !file.exists()) return new JSONArray();
        return parseArray(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "binaryListStrings",
                file.getAbsolutePath(), minLength, limit));
    }

    public JSONArray searchStrings(File file, String query, int limit) {
        if (file == null || !file.exists()) return new JSONArray();
        return parseArray(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "binarySearchStrings",
                file.getAbsolutePath(), query, limit));
    }

    public String readBytes(File file, long offset, int length) {
        if (file == null || !file.exists() || length <= 0) return "";
        return AissistantCoreNative.callString(
                "rea-extra-engines-rs", "binaryReadBytesHexDump",
                file.getAbsolutePath(), offset, length);
    }

    public List<ProcedureInfo> listProcedures(File file) {
        List<ProcedureInfo> list = new ArrayList<>();
        JSONArray syms = listSymbols(file);
        for (int i = 0; i < syms.length(); i++) {
            JSONObject s = syms.optJSONObject(i);
            if (s != null) {
                String type = s.optString("type", "");
                String name = s.optString("name", "");
                if ("FUNC".equalsIgnoreCase(type) || name.startsWith("Java_") || name.startsWith("_Z")) {
                    long addr = 0;
                    try {
                        String v = s.optString("value", "0");
                        addr = v.startsWith("0x") ? Long.parseLong(v.substring(2), 16) : Long.parseLong(v);
                    } catch (NumberFormatException ignored) { }
                    long size = s.optLong("size", 0);
                    list.add(new ProcedureInfo(name, demangle(name), addr, size, ".text", null, "", null, null, null));
                }
            }
        }
        return list;
    }

    public JSONObject procedureAssembly(File file, String procedureNameOrAddress) {
        JSONObject res = new JSONObject();
        try {
            res.put("target", procedureNameOrAddress);
            String cmd = "objdump -d --no-show-raw-insn " + shellQuote(file.getAbsolutePath());
            if (procedureNameOrAddress != null && !procedureNameOrAddress.isEmpty()) {
                cmd += " | grep -A 25 -E " + shellQuote("<" + procedureNameOrAddress + ">:");
            }
            String disasm = executor.execute(cmd);
            res.put("assembly", disasm.trim().isEmpty() ? "No disassembly returned" : disasm.trim());
        } catch (JSONException ignored) { }
        return res;
    }

    public String demangle(String symbol) {
        return demangleSymbol(symbol);
    }

    public static String demangleSymbol(String symbol) {
        if (symbol == null || symbol.isEmpty()) return "";
        return AissistantCoreNative.callString("rea-engine-rs", "demangleSymbol", symbol);
    }

    public static String decodeElfMachineName(int machine) {
        return AissistantCoreNative.callString("rea-engine-rs", "decodeElfMachineName", machine);
    }

    public void setComment(long address, String comment) {
        if (comment != null) comments.put(address, comment);
    }

    public String getComment(long address) {
        return comments.get(address);
    }

    public void setBookmark(long address, String label) {
        if (label != null) bookmarks.put(address, label);
    }

    public void unsetBookmark(long address) {
        bookmarks.remove(address);
    }

    public Map<Long, String> listBookmarks() {
        return Collections.unmodifiableMap(new HashMap<>(bookmarks));
    }

    private List<String> extractElfNeededLibraries(File f) {
        List<String> libs = new ArrayList<>();
        String out = executor.execute("readelf -d " + shellQuote(f.getAbsolutePath()) + " | grep NEEDED");
        for (String line : out.split("\\r?\\n")) {
            int start = line.indexOf('[');
            int end = line.indexOf(']', start + 1);
            if (start != -1 && end != -1) {
                libs.add(line.substring(start + 1, end).trim());
            }
        }
        return libs;
    }

    private List<JSONObject> extractElfSymbols(File f) {
        return Collections.emptyList();
    }

    private static JSONArray parseArray(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
