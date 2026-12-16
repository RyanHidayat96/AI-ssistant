package com.aissistant.app.inspect.engine;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Thin JNI facade over Rust {@code inspect.extra} and {@code inspect.engine} for Flutter/Dart AOT,
 * Go, Rust, WASM, SQLite, and EVM analysis.
 */
public final class ManagedInspectEngine {

    private final AndroidInspectEngine.CommandExecutor executor;

    public ManagedInspectEngine() {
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

    public ManagedInspectEngine(AndroidInspectEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : cmd -> "";
    }

    public JSONObject identifyFlutterBuild(File apkOrDir) {
        if (apkOrDir == null || !apkOrDir.exists()) return new JSONObject();
        return parseObject(NativeCore.callString(
                "inspect.extra", "managedIdentifyFlutter", apkOrDir.getAbsolutePath()));
    }

    public JSONObject inspectDartAot(File libappFile) {
        if (libappFile == null || !libappFile.exists()) return new JSONObject();
        boolean isElf = NativeCore.callBoolean("inspect.extra", "managedIsElf", libappFile.getAbsolutePath());
        String cmd = NativeCore.callString("inspect.extra", "managedDartAotCmd", libappFile.getAbsolutePath());
        String out = executor.execute(cmd);
        return parseObject(NativeCore.callString(
                "inspect.extra", "managedParseDartAot",
                libappFile.getAbsolutePath(), isElf, libappFile.length(), out));
    }

    public JSONObject inspectGoBinary(File binaryFile) {
        if (binaryFile == null || !binaryFile.exists()) return new JSONObject();
        String verOut = executor.execute(NativeCore.callString(
                "inspect.extra", "managedGoVerCmd", binaryFile.getAbsolutePath()));
        String mainOut = executor.execute(NativeCore.callString(
                "inspect.extra", "managedGoMainCmd", binaryFile.getAbsolutePath()));
        return parseObject(NativeCore.callString(
                "inspect.extra", "managedParseGoBinary", binaryFile.getAbsolutePath(), verOut, mainOut));
    }

    public JSONObject inspectRustBinary(File binaryFile) {
        if (binaryFile == null || !binaryFile.exists()) return new JSONObject();
        String out = executor.execute(NativeCore.callString(
                "inspect.extra", "managedRustCmd", binaryFile.getAbsolutePath()));
        return parseObject(NativeCore.callString(
                "inspect.extra", "managedParseRustBinary", binaryFile.getAbsolutePath(), out));
    }

    public JSONObject inspectWasmArtifact(File wasmFile) {
        if (wasmFile == null || !wasmFile.exists()) return new JSONObject();
        return parseObject(NativeCore.callString(
                "inspect.extra", "managedInspectWasm", wasmFile.getAbsolutePath()));
    }

    public JSONObject inspectSqliteDatabase(File dbFile, String query, int limit) {
        if (dbFile == null || !dbFile.exists()) return new JSONObject();
        JSONObject res = parseObject(NativeCore.callString(
                "inspect.extra", "managedInspectSqliteHeader", dbFile.getAbsolutePath()));
        if (!res.optBoolean("valid_sqlite", false)) return res;

        try {
            String tablesOut = executor.execute("sqlite3 '" + dbFile.getAbsolutePath().replace("'", "'\\''") + "' '.tables'").trim();
            JSONArray tables = new JSONArray(NativeCore.callString(
                    "inspect.extra", "managedParseSqliteTables", tablesOut));
            res.put("tables", tables);

            if (query != null && !query.trim().isEmpty()) {
                String qCmd = NativeCore.callString(
                        "inspect.extra", "managedBuildSqliteQueryCmd", dbFile.getAbsolutePath(), query, limit);
                res.put("query_result", executor.execute(qCmd).trim());
            }
        } catch (JSONException ignored) { }
        return res;
    }

    public JSONObject inspectEvmInterface(String bytecodeHex) {
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return new JSONObject();
        return parseObject(NativeCore.callString("inspect.extra", "managedInspectEvm", bytecodeHex));
    }

    public static List<String> extractEvmSelectors(String bytecodeHex) {
        if (bytecodeHex == null || bytecodeHex.trim().isEmpty()) return new ArrayList<>();
        String raw = NativeCore.callString("inspect.engine", "extractEvmSelectors", bytecodeHex);
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty()) out.add(v);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public static String wasmSectionNameById(int id) {
        return NativeCore.callString("inspect.engine", "wasmSectionNameById", id);
    }

    private static JSONObject parseObject(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }
}
