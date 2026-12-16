package com.aissistant.app;

import com.aissistant.app.inspect.engine.AndroidInspectEngine;
import com.aissistant.app.inspect.engine.ManagedInspectEngine;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Unit test suite for Phase 5: Inspect Managed Runtimes Engine (Flutter, Go, Rust, WASM, SQLite).
 */
public final class ManagedInspectEngineTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testFlutterBuildIdentification();
        testGoBinaryInspection();
        testRustBinaryInspection();
        testWasmArtifactInspection();
        testSqliteDatabaseInspection();
        testEvmInterfaceInspection();
        System.out.println("ManagedInspectEngineTest: PASS");
    }

    private static void testFlutterBuildIdentification() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_flutter_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File apkFile = new File(tmpDir, "flutter_sample.apk");

            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkFile))) {
                zos.putNextEntry(new ZipEntry("lib/arm64-v8a/libflutter.so"));
                zos.write(new byte[]{0x7F, 'E', 'L', 'F'});
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("lib/arm64-v8a/libapp.so"));
                zos.write(new byte[]{0x7F, 'E', 'L', 'F'});
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("assets/flutter_assets/kernel_blob.bin"));
                zos.write(new byte[]{1, 2, 3});
                zos.closeEntry();
            }

            ManagedInspectEngine engine = new ManagedInspectEngine();
            JSONObject flutterRes = engine.identifyFlutterBuild(apkFile);

            check(flutterRes.optBoolean("is_flutter"), "Must be identified as Flutter");
            check(flutterRes.optBoolean("has_dart_aot"), "Must detect Dart AOT");
            check("AOT_COMPILED".equals(flutterRes.optString("snapshot_type")), "Snapshot type must be AOT_COMPILED");

            apkFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Flutter build identification test failed", e);
        }
    }

    private static void testGoBinaryInspection() {
        ManagedInspectEngine engine = new ManagedInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("go[1-9]")) return "go1.22.4\n";
                if (cmd.contains("main\\.")) return "main.main\nmain.verifyLicense\n";
                return "";
            }
        });

        File dummy = new File(System.getProperty("java.io.tmpdir"), "dummy_go_binary");
        try {
            dummy.createNewFile();
            JSONObject goRes = engine.inspectGoBinary(dummy);
            check(goRes.optBoolean("is_go_binary"), "Must be identified as Go binary");
            check("go1.22.4".equals(goRes.optString("go_version")), "Go version must match go1.22.4");
            check(goRes.optJSONArray("main_functions").length() == 2, "Discovered main functions must be 2");
        } catch (IOException ignored) {
        } finally {
            dummy.delete();
        }
    }

    private static void testRustBinaryInspection() {
        ManagedInspectEngine engine = new ManagedInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                return "rust_begin_unwind\nlibrary/core/src/panicking.rs\nalloc::string::String\n";
            }
        });

        File dummy = new File(System.getProperty("java.io.tmpdir"), "dummy_rust_binary");
        try {
            dummy.createNewFile();
            JSONObject rustRes = engine.inspectRustBinary(dummy);
            check(rustRes.optBoolean("is_rust_binary"), "Must be identified as Rust binary");
            check(rustRes.optJSONArray("rust_artifacts").length() == 3, "Expected 3 rust artifacts");
        } catch (IOException ignored) {
        } finally {
            dummy.delete();
        }
    }

    private static void testWasmArtifactInspection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_wasm_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File wasmFile = new File(tmpDir, "module.wasm");

            byte[] wasmBytes = buildMinimalWasmWithExport("checkLicense");
            try (FileOutputStream fos = new FileOutputStream(wasmFile)) {
                fos.write(wasmBytes);
            }

            ManagedInspectEngine engine = new ManagedInspectEngine();
            JSONObject wasmRes = engine.inspectWasmArtifact(wasmFile);

            check(wasmRes.optBoolean("valid_wasm"), "Must be valid WASM");
            check(wasmRes.optInt("version") == 1, "WASM version must be 1");
            JSONArray exports = wasmRes.optJSONArray("exported_functions");
            check(exports != null && exports.length() == 1, "Expected 1 export");
            check("checkLicense".equals(exports.getJSONObject(0).optString("name")), "Exported function name matches");

            wasmFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("WASM inspection test failed", e);
        }
    }

    private static void testSqliteDatabaseInspection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_sqlite_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File dbFile = new File(tmpDir, "app.db");

            // Build minimal valid 100-byte SQLite header
            byte[] hdr = new byte[100];
            byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(magic, 0, hdr, 0, magic.length);
            hdr[16] = 0x10; hdr[17] = 0x00; // Page size = 4096 (0x1000)
            hdr[18] = 2; // Write format 2 (WAL mode)
            hdr[19] = 2; // Read format 2 (WAL mode)

            try (FileOutputStream fos = new FileOutputStream(dbFile)) {
                fos.write(hdr);
            }

            ManagedInspectEngine engine = new ManagedInspectEngine(new AndroidInspectEngine.CommandExecutor() {
                @Override
                public String execute(String cmd) {
                    if (cmd.contains(".tables")) return "users entitlements sessions\n";
                    return "";
                }
            });

            JSONObject dbRes = engine.inspectSqliteDatabase(dbFile, null, 10);
            check(dbRes.optBoolean("valid_sqlite"), "Must be valid SQLite database");
            check(dbRes.optInt("page_size") == 4096, "Page size must be 4096");
            check(dbRes.optBoolean("is_wal_mode"), "Must detect WAL mode");
            check(dbRes.optJSONArray("tables").length() == 3, "Expected 3 tables");

            dbFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("SQLite inspection test failed", e);
        }
    }

    private static void testEvmInterfaceInspection() {
        ManagedInspectEngine engine = new ManagedInspectEngine();
        // Bytecode with standard EVM dispatch:
        // PUSH4 0xa9059cbb (transfer) EQ JUMPI
        // PUSH4 0x70a08231 (balanceOf) EQ JUMPI
        String hex = "608060405234801561001057600080fd5b50600436106100365760003560e01c8063a9059cbb1461003b57806370a082311461006957";

        JSONObject evmRes = engine.inspectEvmInterface(hex);
        check(evmRes.optInt("selectors_count") == 2, "Expected 2 extracted selectors");
        JSONArray sels = evmRes.optJSONArray("function_selectors");
        check(sels.toString().contains("0xa9059cbb"), "Must contain transfer selector 0xa9059cbb");
        check(sels.toString().contains("0x70a08231"), "Must contain balanceOf selector 0x70a08231");
    }

    /**
     * Builds minimal WASM binary containing Section 7 (Export section).
     */
    private static byte[] buildMinimalWasmWithExport(String exportName) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // Magic '\0asm'
        bos.write(new byte[]{0x00, 0x61, 0x73, 0x6D});
        // Version 1
        bos.write(new byte[]{0x01, 0x00, 0x00, 0x00});

        byte[] nameBytes = exportName.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream expSec = new ByteArrayOutputStream();
        // 1 export entry
        expSec.write(1);
        // length of name
        expSec.write(nameBytes.length);
        expSec.write(nameBytes);
        // kind = 0 (function)
        expSec.write(0);
        // func index = 0
        expSec.write(0);

        byte[] expSecBytes = expSec.toByteArray();

        // Section ID 7 (Export)
        bos.write(7);
        // Section length
        bos.write(expSecBytes.length);
        bos.write(expSecBytes);

        return bos.toByteArray();
    }
}
