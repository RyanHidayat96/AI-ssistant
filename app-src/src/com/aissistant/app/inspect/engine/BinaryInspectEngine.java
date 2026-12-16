package com.aissistant.app.inspect.engine;

import com.aissistant.app.inspect.model.BinaryMetadata;
import com.aissistant.app.inspect.model.ProcedureInfo;
import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin JNI facade over Rust {@code inspect.extra} and {@code inspect.engine},
 * delegating ELF/string/hexdump/annotation/assembly parsing and CLI builders to Rust.
 */
public final class BinaryInspectEngine {

    private final AndroidInspectEngine.CommandExecutor executor;
    private final long handle = NativeCore.callLong("inspect.extra", "binaryStateNew");

    public BinaryInspectEngine() {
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

    public BinaryInspectEngine(AndroidInspectEngine.CommandExecutor executor) {
        this.executor = executor == null ? cmd -> "" : executor;
    }

    public BinaryMetadata openBinary(File file) {
        if (file == null || !file.exists()) {
            return new BinaryMetadata("", BinaryMetadata.FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
        }
        String raw = NativeCore.callString("inspect.extra", "binaryInspectHeader", file.getAbsolutePath());
        try {
            JSONObject info = new JSONObject(raw);
            if (!info.optBoolean("exists", false)) {
                return new BinaryMetadata("", BinaryMetadata.FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
            }
            String format = info.optString("format", BinaryMetadata.FORMAT_UNKNOWN);
            List<String> importedLibs = BinaryMetadata.FORMAT_ELF.equals(format)
                    ? extractElfNeededLibraries(file)
                    : new ArrayList<>();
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
                    0,
                    importedLibs
            );
        } catch (Throwable ignored) {
            return new BinaryMetadata(file.getAbsolutePath(), BinaryMetadata.FORMAT_UNKNOWN, "unknown",
                    0, true, 0, file.length(), "", 0, 0, null);
        }
    }

    public JSONArray listSections(File file) {
        if (file == null || !file.exists()) return new JSONArray();
        JSONArray arr = parseArray(NativeCore.callString(
                "inspect.extra", "binaryListElfSections", file.getAbsolutePath()));
        if (arr.length() == 0) {
            String out = executor.execute("readelf -S '" + file.getAbsolutePath().replace("'", "'\\''") + "'");
            return parseArray(NativeCore.callString("inspect.extra", "binaryParseReadelfSections", out));
        }
        return arr;
    }

    public JSONArray listSymbols(File file) {
        if (file == null || !file.exists()) return new JSONArray();
        String out = executor.execute("readelf -s --wide '" + file.getAbsolutePath().replace("'", "'\\''") + "'");
        return parseArray(NativeCore.callString("inspect.extra", "binaryParseReadelfSymbols", out));
    }

    public JSONArray listStrings(File file, int minLength, int limit) {
        if (file == null || !file.exists()) return new JSONArray();
        return parseArray(NativeCore.callString(
                "inspect.extra", "binaryListStrings", file.getAbsolutePath(), minLength, limit));
    }

    public JSONArray searchStrings(File file, String query, int limit) {
        if (file == null || !file.exists()) return new JSONArray();
        return parseArray(NativeCore.callString(
                "inspect.extra", "binarySearchStrings", file.getAbsolutePath(), query, limit));
    }

    public String readBytes(File file, long offset, int length) {
        if (file == null || !file.exists() || length <= 0) return "";
        return NativeCore.callString(
                "inspect.extra", "binaryReadBytesHexDump", file.getAbsolutePath(), offset, length);
    }

    public List<ProcedureInfo> listProcedures(File file) {
        List<ProcedureInfo> list = new ArrayList<>();
        JSONArray syms = listSymbols(file);
        JSONArray filtered = parseArray(NativeCore.callString(
                "inspect.extra", "binaryFilterProcedures", syms.toString()));
        for (int i = 0; i < filtered.length(); i++) {
            JSONObject p = filtered.optJSONObject(i);
            if (p != null) {
                list.add(new ProcedureInfo(
                        p.optString("name", ""),
                        p.optString("demangled", ""),
                        p.optLong("address", 0L),
                        p.optLong("size", 0L),
                        p.optString("section", ".text"),
                        null, "", null, null, null));
            }
        }
        return list;
    }

    public JSONObject procedureAssembly(File file, String procedureNameOrAddress) {
        String path = file != null ? file.getAbsolutePath() : "";
        String cmd = NativeCore.callString(
                "inspect.extra", "binaryProcedureAssemblyCmd", path, procedureNameOrAddress);
        String disasm = executor.execute(cmd);
        try {
            return new JSONObject(NativeCore.callString(
                    "inspect.extra", "binaryParseProcedureAssembly", disasm, procedureNameOrAddress));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    public String demangle(String symbol) {
        return demangleSymbol(symbol);
    }

    public static String demangleSymbol(String symbol) {
        if (symbol == null || symbol.isEmpty()) return "";
        return NativeCore.callString("inspect.engine", "demangleSymbol", symbol);
    }

    public static String decodeElfMachineName(int machine) {
        return NativeCore.callString("inspect.engine", "decodeElfMachineName", machine);
    }

    public void setComment(long address, String comment) {
        if (comment != null) {
            NativeCore.callString("inspect.extra", "binarySetComment", handle, address, comment);
        }
    }

    public String getComment(long address) {
        return NativeCore.callString("inspect.extra", "binaryGetComment", handle, address);
    }

    public void setBookmark(long address, String label) {
        if (label != null) {
            NativeCore.callString("inspect.extra", "binarySetBookmark", handle, address, label);
        }
    }

    public void unsetBookmark(long address) {
        NativeCore.callString("inspect.extra", "binaryUnsetBookmark", handle, address);
    }

    public Map<Long, String> listBookmarks() {
        Map<Long, String> out = new HashMap<>();
        try {
            JSONObject obj = new JSONObject(NativeCore.callString("inspect.extra", "binaryListBookmarks", handle));
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(Long.parseLong(k), obj.optString(k, ""));
            }
        } catch (Throwable ignored) { }
        return Collections.unmodifiableMap(out);
    }

    private List<String> extractElfNeededLibraries(File f) {
        List<String> libs = new ArrayList<>();
        String out = executor.execute("readelf -d '" + f.getAbsolutePath().replace("'", "'\\''") + "' | grep NEEDED");
        JSONArray arr = parseArray(NativeCore.callString("inspect.extra", "binaryParseElfNeeded", out));
        for (int i = 0; i < arr.length(); i++) {
            libs.add(arr.optString(i, ""));
        }
        return libs;
    }

    private static JSONArray parseArray(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }
}
