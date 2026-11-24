package com.aissistant.app.rea.engine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Engine implementing REA's managed and cross-platform runtime reverse engineering:
 * Flutter & Dart AOT, Go binaries, Rust symbols, WebAssembly (WASM),
 * SQLite database inspection, and EVM contract bytecode interfaces.
 */
public final class ReaManagedEngine {

    private final ReaAndroidEngine.CommandExecutor executor;

    public ReaManagedEngine() {
        this(new ReaAndroidEngine.CommandExecutor() {
            @Override
            public String execute(String command) {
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
            }
        });
    }

    public ReaManagedEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : new ReaAndroidEngine.CommandExecutor() {
            @Override public String execute(String cmd) { return ""; }
        };
    }

    /**
     * Identifies if an APK or directory is a Flutter application and extracts engine metadata.
     */
    public JSONObject identifyFlutterBuild(File apkOrDir) {
        JSONObject res = new JSONObject();
        if (apkOrDir == null || !apkOrDir.exists()) return res;

        boolean isFlutter = false;
        boolean hasDartAot = false;
        Set<String> supportedAbis = new TreeSet<>();
        String engineVersion = "";

        try {
            if (apkOrDir.isFile() && (apkOrDir.getName().endsWith(".apk") || apkOrDir.getName().endsWith(".zip"))) {
                try (ZipFile zf = new ZipFile(apkOrDir)) {
                    Enumeration<? extends ZipEntry> entries = zf.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry ze = entries.nextElement();
                        String name = ze.getName();
                        if (name.contains("libflutter.so")) {
                            isFlutter = true;
                            extractAbiFromPath(name, supportedAbis);
                        }
                        if (name.contains("libapp.so")) {
                            hasDartAot = true;
                        }
                        if (name.contains("flutter_assets/")) {
                            isFlutter = true;
                        }
                    }
                }
            } else if (apkOrDir.isDirectory()) {
                File[] files = apkOrDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.getName().contains("flutter")) isFlutter = true;
                        if (f.getName().equals("libapp.so")) hasDartAot = true;
                    }
                }
            }

            res.put("is_flutter", isFlutter);
            res.put("has_dart_aot", hasDartAot);
            res.put("supported_abis", new JSONArray(supportedAbis));
            res.put("snapshot_type", hasDartAot ? "AOT_COMPILED" : (isFlutter ? "JIT_OR_UNKNOWN" : "NONE"));
        } catch (JSONException ignored) { } catch (Throwable ignored) { }
        return res;
    }

    /**
     * Inspects a Dart AOT snapshot file (typically libapp.so).
     */
    public JSONObject inspectDartAot(File libappFile) {
        JSONObject res = new JSONObject();
        if (libappFile == null || !libappFile.exists()) return res;

        try {
            byte[] header = readFileHeader(libappFile, 4096);
            boolean isElf = header.length >= 4 && header[0] == 0x7F && header[1] == 'E' && header[2] == 'L' && header[3] == 'F';

            // Look for standard Dart VM snapshot symbols
            String stringsOut = executor.execute("strings " + shellQuote(libappFile.getAbsolutePath()) + " | grep -E 'kDartVmSnapshot|snapshot_hash' | head -10");

            res.put("file_path", libappFile.getAbsolutePath());
            res.put("is_elf", isElf);
            res.put("file_size_bytes", libappFile.length());
            res.put("has_vm_snapshot_symbols", stringsOut.contains("kDartVmSnapshot") || stringsOut.contains("Snapshot"));

            JSONArray syms = new JSONArray();
            for (String line : stringsOut.split("\\r?\\n")) {
                String clean = line.trim();
                if (!clean.isEmpty()) syms.put(clean);
            }
            res.put("discovered_snapshot_symbols", syms);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Inspects a Go binary, recovering Go version and function symbols from runtime symbol table.
     */
    public JSONObject inspectGoBinary(File binaryFile) {
        JSONObject res = new JSONObject();
        if (binaryFile == null || !binaryFile.exists()) return res;

        try {
            res.put("path", binaryFile.getAbsolutePath());
            String goVerOut = executor.execute("strings " + shellQuote(binaryFile.getAbsolutePath()) + " | grep -E '^go[1-9]\\.[0-9]+' | head -5");
            String ver = "";
            for (String s : goVerOut.split("\\r?\\n")) {
                if (s.startsWith("go1.")) {
                    ver = s.trim();
                    break;
                }
            }

            String mainPkgOut = executor.execute("strings " + shellQuote(binaryFile.getAbsolutePath()) + " | grep -E '^main\\.' | head -15");
            JSONArray funcs = new JSONArray();
            for (String s : mainPkgOut.split("\\r?\\n")) {
                String clean = s.trim();
                if (!clean.isEmpty() && !funcs.toString().contains(clean)) funcs.put(clean);
            }

            boolean isGo = !ver.isEmpty() || funcs.length() > 0;
            res.put("is_go_binary", isGo);
            res.put("go_version", ver.isEmpty() ? "unknown" : ver);
            res.put("main_functions", funcs);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Inspects a Rust binary, recovering crate dependencies and compiler metadata.
     */
    public JSONObject inspectRustBinary(File binaryFile) {
        JSONObject res = new JSONObject();
        if (binaryFile == null || !binaryFile.exists()) return res;

        try {
            res.put("path", binaryFile.getAbsolutePath());
            String stringsOut = executor.execute("strings " + shellQuote(binaryFile.getAbsolutePath()) + " | grep -E 'rustc/|library/core|alloc::|rust_begin_unwind' | head -15");

            boolean isRust = stringsOut.contains("rust_begin_unwind") || stringsOut.contains("library/core") || stringsOut.contains("alloc::");
            res.put("is_rust_binary", isRust);

            JSONArray indicators = new JSONArray();
            for (String s : stringsOut.split("\\r?\\n")) {
                String clean = s.trim();
                if (!clean.isEmpty()) indicators.put(clean);
            }
            res.put("rust_artifacts", indicators);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Inspects a WebAssembly (.wasm) file, validating magic and extracting section summaries.
     */
    public JSONObject inspectWasmArtifact(File wasmFile) {
        JSONObject res = new JSONObject();
        if (wasmFile == null || !wasmFile.exists()) return res;

        try {
            byte[] bytes = readFileBytes(wasmFile, 65536);
            boolean isValidWasm = bytes.length >= 8 && bytes[0] == 0x00 && bytes[1] == 'a' && bytes[2] == 's' && bytes[3] == 'm';
            res.put("valid_wasm", isValidWasm);
            if (!isValidWasm) return res;

            int version = readIntLe(bytes, 4);
            res.put("version", version);

            int pos = 8;
            JSONArray sections = new JSONArray();
            JSONArray exports = new JSONArray();

            while (pos < bytes.length) {
                int secId = bytes[pos++] & 0xFF;
                if (pos >= bytes.length) break;
                int secLen = readVarUint32(bytes, pos);
                pos += varUintSize(bytes, pos);

                JSONObject sec = new JSONObject();
                sec.put("id", secId);
                sec.put("name", wasmSectionName(secId));
                sec.put("size_bytes", secLen);
                sections.put(sec);

                // Section 7 is Export section
                if (secId == 7 && pos + secLen <= bytes.length) {
                    parseWasmExports(bytes, pos, secLen, exports);
                }

                pos += secLen;
            }

            res.put("sections", sections);
            res.put("exported_functions", exports);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Inspects an SQLite database file header and extracts table schemas.
     */
    public JSONObject inspectSqliteDatabase(File dbFile, String query, int limit) {
        JSONObject res = new JSONObject();
        if (dbFile == null || !dbFile.exists()) return res;

        try {
            byte[] header = readFileHeader(dbFile, 100);
            boolean isSqlite = header.length >= 16 && "SQLite format 3\0".equals(new String(header, 0, 16, StandardCharsets.US_ASCII));
            res.put("valid_sqlite", isSqlite);
            if (!isSqlite) return res;

            int pageSize = ((header[16] & 0xFF) << 8) | (header[17] & 0xFF);
            if (pageSize == 1) pageSize = 65536;
            int writeVersion = header[18] & 0xFF; // 2 = WAL mode

            res.put("path", dbFile.getAbsolutePath());
            res.put("page_size", pageSize);
            res.put("is_wal_mode", writeVersion == 2);
            res.put("file_size_bytes", dbFile.length());

            // Query tables via sqlite3 CLI
            String tablesOut = executor.execute("sqlite3 " + shellQuote(dbFile.getAbsolutePath()) + " '.tables'").trim();
            JSONArray tables = new JSONArray();
            for (String t : tablesOut.split("\\s+")) {
                if (!t.isEmpty()) tables.put(t);
            }
            res.put("tables", tables);

            // Execute optional query
            if (query != null && !query.trim().isEmpty()) {
                int max = limit <= 0 ? 50 : Math.min(limit, 200);
                String safeQuery = query.trim();
                if (!safeQuery.toLowerCase(Locale.ENGLISH).contains("limit")) {
                    safeQuery += " LIMIT " + max;
                }
                String queryOut = executor.execute("sqlite3 -header -line " + shellQuote(dbFile.getAbsolutePath()) + " " + shellQuote(safeQuery));
                res.put("query_result", queryOut.trim());
            }
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Inspects EVM bytecode and extracts 4-byte function dispatch selectors.
     */
    public JSONObject inspectEvmInterface(String bytecodeHex) {
        JSONObject res = new JSONObject();
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return res;

        try {
            String hex = bytecodeHex.trim();
            if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
            byte[] code = hexToBytes(hex);

            JSONArray selectors = new JSONArray();
            for (String selHex : extractEvmSelectors(bytecodeHex)) {
                selectors.put(selHex);
            }

            res.put("bytecode_bytes", code.length);
            res.put("selectors_count", selectors.length());
            res.put("function_selectors", selectors);
        } catch (JSONException ignored) { }
        return res;
    }

    public static List<String> extractEvmSelectors(String bytecodeHex) {
        if (rustanything.AissistantCoreNative.canUseNative(bytecodeHex)) {
            return rustanything.AissistantCoreNative.callStringList(
                    "rea-engine-rs", "extractEvmSelectors", bytecodeHex);
        }
        List<String> selectors = new ArrayList<>();
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return selectors;
        String hex = bytecodeHex.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
        byte[] code = hexToBytes(hex);
        for (int i = 0; i < code.length - 6; i++) {
            if ((code[i] & 0xFF) == 0x63) {
                int sel = ((code[i + 1] & 0xFF) << 24)
                        | ((code[i + 2] & 0xFF) << 16)
                        | ((code[i + 3] & 0xFF) << 8)
                        | (code[i + 4] & 0xFF);
                if ((code[i + 5] & 0xFF) == 0x14 || (i + 6 < code.length && (code[i + 6] & 0xFF) == 0x14)) {
                    String selHex = String.format(Locale.ROOT, "0x%08x", sel);
                    if (!selectors.contains(selHex)) {
                        selectors.add(selHex);
                    }
                }
            }
        }
        return selectors;
    }

    public static String wasmSectionNameById(int id) {
        if (rustanything.AissistantCoreNative.isLoaded()) {
            return rustanything.AissistantCoreNative.callString(
                    "rea-engine-rs", "wasmSectionNameById", id);
        }
        return wasmSectionName(id);
    }

    // Helper routines
    private static void extractAbiFromPath(String path, Set<String> abis) {
        if (path.contains("arm64-v8a")) abis.add("arm64-v8a");
        else if (path.contains("armeabi-v7a")) abis.add("armeabi-v7a");
        else if (path.contains("x86_64")) abis.add("x86_64");
        else if (path.contains("x86")) abis.add("x86");
    }

    private static String wasmSectionName(int id) {
        switch (id) {
            case 0: return "custom";
            case 1: return "type";
            case 2: return "import";
            case 3: return "function";
            case 4: return "table";
            case 5: return "memory";
            case 6: return "global";
            case 7: return "export";
            case 8: return "start";
            case 9: return "element";
            case 10: return "code";
            case 11: return "data";
            default: return "unknown_" + id;
        }
    }

    private static void parseWasmExports(byte[] bytes, int offset, int length, JSONArray outExports) {
        try {
            int pos = offset;
            int count = readVarUint32(bytes, pos);
            pos += varUintSize(bytes, pos);

            for (int i = 0; i < count && pos < offset + length; i++) {
                int strLen = readVarUint32(bytes, pos);
                pos += varUintSize(bytes, pos);
                if (pos + strLen > offset + length) break;
                String name = new String(bytes, pos, strLen, StandardCharsets.UTF_8);
                pos += strLen;
                int kind = bytes[pos++] & 0xFF; // 0 = func
                int index = readVarUint32(bytes, pos);
                pos += varUintSize(bytes, pos);

                JSONObject exp = new JSONObject();
                exp.put("name", name);
                exp.put("kind", kind == 0 ? "function" : "kind_" + kind);
                exp.put("index", index);
                outExports.put(exp);
            }
        } catch (Throwable ignored) { }
    }

    private static int readIntLe(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static int readVarUint32(byte[] data, int offset) {
        int result = 0;
        int shift = 0;
        int pos = offset;
        while (pos < data.length) {
            byte b = data[pos++];
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        return result;
    }

    private static int varUintSize(byte[] data, int offset) {
        int size = 0;
        int pos = offset;
        while (pos < data.length) {
            size++;
            if ((data[pos++] & 0x80) == 0) break;
        }
        return size == 0 ? 1 : size;
    }

    private static byte[] readFileHeader(File f, int maxBytes) {
        byte[] buf = new byte[maxBytes];
        try (FileInputStream fis = new FileInputStream(f)) {
            int r = fis.read(buf);
            if (r > 0 && r < maxBytes) {
                byte[] res = new byte[r];
                System.arraycopy(buf, 0, res, 0, r);
                return res;
            }
            return buf;
        } catch (Throwable ignored) {
            return new byte[0];
        }
    }

    private static byte[] readFileBytes(File f, int maxBytes) {
        return readFileHeader(f, maxBytes);
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i + 1 < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
