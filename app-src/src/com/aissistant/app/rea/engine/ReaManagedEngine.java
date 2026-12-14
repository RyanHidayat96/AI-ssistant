package com.aissistant.app.rea.engine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Thin JNI facade over Rust {@code rea-extra-engines-rs} (Flutter/WASM/SQLite/EVM/ELF)
 * and {@code rea-engine-rs} (EVM selectors & WASM section names), plus CLI strings/sqlite3 adapters.
 */
public final class ReaManagedEngine {

    private final ReaAndroidEngine.CommandExecutor executor;

    public ReaManagedEngine() {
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

    public ReaManagedEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : cmd -> "";
    }

    public JSONObject identifyFlutterBuild(File apkOrDir) {
        if (apkOrDir == null || !apkOrDir.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "managedIdentifyFlutter", apkOrDir.getAbsolutePath()));
    }

    public JSONObject inspectDartAot(File libappFile) {
        JSONObject res = new JSONObject();
        if (libappFile == null || !libappFile.exists()) return res;
        try {
            boolean isElf = AissistantCoreNative.callBoolean(
                    "rea-extra-engines-rs", "managedIsElf", libappFile.getAbsolutePath());
            String stringsOut = executor.execute("strings " + shellQuote(libappFile.getAbsolutePath())
                    + " | grep -E 'kDartVmSnapshot|snapshot_hash' | head -10");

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
            res.put("is_go_binary", !ver.isEmpty() || funcs.length() > 0);
            res.put("go_version", ver.isEmpty() ? "unknown" : ver);
            res.put("main_functions", funcs);
        } catch (JSONException ignored) { }
        return res;
    }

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

    public JSONObject inspectWasmArtifact(File wasmFile) {
        if (wasmFile == null || !wasmFile.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "managedInspectWasm", wasmFile.getAbsolutePath()));
    }

    public JSONObject inspectSqliteDatabase(File dbFile, String query, int limit) {
        if (dbFile == null || !dbFile.exists()) return new JSONObject();
        JSONObject res = parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "managedInspectSqliteHeader", dbFile.getAbsolutePath()));
        if (!res.optBoolean("valid_sqlite", false)) return res;

        try {
            String tablesOut = executor.execute("sqlite3 " + shellQuote(dbFile.getAbsolutePath()) + " '.tables'").trim();
            JSONArray tables = new JSONArray();
            for (String t : tablesOut.split("\\s+")) {
                if (!t.isEmpty()) tables.put(t);
            }
            res.put("tables", tables);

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

    public JSONObject inspectEvmInterface(String bytecodeHex) {
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "managedInspectEvm", bytecodeHex));
    }

    public static List<String> extractEvmSelectors(String bytecodeHex) {
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return new ArrayList<>();
        return AissistantCoreNative.callStringList(
                "rea-engine-rs", "extractEvmSelectors", bytecodeHex);
    }

    public static String wasmSectionNameById(int id) {
        return AissistantCoreNative.callString(
                "rea-engine-rs", "wasmSectionNameById", id);
    }

    private static JSONObject parseObject(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
