package com.aissistant.app;

import com.aissistant.app.inspect.engine.AndroidInspectEngine;
import com.aissistant.app.inspect.engine.BinaryInspectEngine;
import com.aissistant.app.inspect.model.BinaryMetadata;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Unit test suite for Phase 3: Inspect Binary Analysis & Disassembly Engine.
 */
public final class BinaryInspectEngineTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testElfBinaryInspection();
        testDemangling();
        testByteReadingAndHexDump();
        testStringExtraction();
        testBookmarksAndComments();
        testProcedureAssembly();
        System.out.println("BinaryInspectEngineTest: PASS");
    }

    private static void testElfBinaryInspection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_binary_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File elfFile = new File(tmpDir, "libnative.so");

            // Construct a valid minimal ELF64 ARM64 header
            byte[] elfBytes = buildMinimalElf64Arm64();
            try (FileOutputStream fos = new FileOutputStream(elfFile)) {
                fos.write(elfBytes);
            }

            BinaryInspectEngine engine = new BinaryInspectEngine(new AndroidInspectEngine.CommandExecutor() {
                @Override
                public String execute(String cmd) {
                    if (cmd.contains("readelf -d")) return " 0x0000000000000001 (NEEDED)             Shared library: [libc.so]\n";
                    return "";
                }
            });

            BinaryMetadata meta = engine.openBinary(elfFile);
            check(BinaryMetadata.FORMAT_ELF.equals(meta.format()), "Format must be ELF");
            check("aarch64".equals(meta.architecture()), "Arch must be aarch64");
            check(meta.bits() == 64, "Bits must be 64");
            check(meta.isLittleEndian(), "Must be little endian");
            check(meta.importedLibraries().contains("libc.so"), "Imported library libc.so must be resolved");

            // Clean up
            elfFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("ELF inspection test failed", e);
        }
    }

    private static void testDemangling() {
        BinaryInspectEngine engine = new BinaryInspectEngine();

        String cpp1 = engine.demangle("_Z12checkLicensev");
        check("checkLicense()".equals(cpp1), "Expected checkLicense(), got: " + cpp1);

        String cpp2 = engine.demangle("_ZN3VIP7Manager12verifyStatusEv");
        check("VIP::Manager::verifyStatus()".equals(cpp2), "Expected VIP::Manager::verifyStatus(), got: " + cpp2);

        String swift1 = engine.demangle("$s5MyApp10VIPManagerC12checkLicenseSbyF");
        check(swift1.startsWith("swift::") && swift1.contains("VIPManager"), "Swift demangling expected, got: " + swift1);

        String normal = engine.demangle("Java_com_camera_MainActivity_checkStatus");
        check("Java_com_camera_MainActivity_checkStatus".equals(normal), "Non-mangled symbol unchanged");
    }

    private static void testByteReadingAndHexDump() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_bytes_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File binFile = new File(tmpDir, "data.bin");

            byte[] sample = "HELLO_REVERSE_ENGINEERING_ARM64_WORLD".getBytes(StandardCharsets.US_ASCII);
            try (FileOutputStream fos = new FileOutputStream(binFile)) {
                fos.write(sample);
            }

            BinaryInspectEngine engine = new BinaryInspectEngine();
            String hexDump = engine.readBytes(binFile, 0, sample.length);

            check(hexDump.contains("00000000"), "Hex dump must contain offset 00000000");
            check(hexDump.contains("48 45 4C 4C 4F"), "Hex dump must contain ASCII hex for HELLO (48 45 4C 4C 4F)");
            check(hexDump.contains("|HELLO_REVERSE_EN|"), "Hex dump gutter must contain ASCII text");

            binFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Byte reading test failed", e);
        }
    }

    private static void testStringExtraction() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_strings_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File binFile = new File(tmpDir, "strings.bin");

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bos.write(new byte[]{0, 0, 0});
            bos.write("license_token_key_secret_2026\0".getBytes(StandardCharsets.US_ASCII));
            bos.write(new byte[]{1, 2, 3});
            bos.write("https://api.endpoint.com/verify\0".getBytes(StandardCharsets.US_ASCII));

            try (FileOutputStream fos = new FileOutputStream(binFile)) {
                fos.write(bos.toByteArray());
            }

            BinaryInspectEngine engine = new BinaryInspectEngine();
            JSONArray strings = engine.listStrings(binFile, 5, 10);
            check(strings.length() == 2, "Expected 2 extracted strings, got: " + strings.length());

            JSONArray searched = engine.searchStrings(binFile, "license_token", 5);
            check(searched.length() == 1, "Expected 1 searched string, got: " + searched.length());
            check(searched.getJSONObject(0).optString("string").contains("license_token_key"), "Search string matched");

            binFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("String extraction test failed", e);
        }
    }

    private static void testBookmarksAndComments() {
        BinaryInspectEngine engine = new BinaryInspectEngine();
        engine.setComment(0x4000L, "License check verdict here");
        check("License check verdict here".equals(engine.getComment(0x4000L)), "Comment preserved");

        engine.setBookmark(0x4000L, "VIP_CHECK_ADDR");
        check("VIP_CHECK_ADDR".equals(engine.listBookmarks().get(0x4000L)), "Bookmark preserved");

        engine.unsetBookmark(0x4000L);
        check(engine.listBookmarks().isEmpty(), "Bookmark unset");
    }

    private static void testProcedureAssembly() {
        BinaryInspectEngine engine = new BinaryInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("objdump")) {
                    return "<checkLicense>:\n 1000: mov x0, #1\n 1004: ret\n";
                }
                return "";
            }
        });

        File dummy = new File(System.getProperty("java.io.tmpdir"), "dummy.so");
        JSONObject asm = engine.procedureAssembly(dummy, "checkLicense");
        check(asm.optString("assembly").contains("mov x0, #1"), "Assembly output preserved");
    }

    private static byte[] buildMinimalElf64Arm64() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // e_ident: 16 bytes
        bos.write(new byte[]{
                0x7F, 'E', 'L', 'F',
                0x02, // 64-bit
                0x01, // Little-endian
                0x01, // Version 1
                0x00, // System V
                0, 0, 0, 0, 0, 0, 0, 0 // Padding
        });

        // e_type = 3 (ET_DYN / shared object)
        bos.write(new byte[]{3, 0});
        // e_machine = 0xB7 (EM_AARCH64 = 183)
        bos.write(new byte[]{(byte) 0xB7, 0});
        // e_version = 1
        bos.write(new byte[]{1, 0, 0, 0});
        // e_entry = 0x2000
        bos.write(new byte[]{0x00, 0x20, 0, 0, 0, 0, 0, 0});
        // e_phoff = 64
        bos.write(new byte[]{64, 0, 0, 0, 0, 0, 0, 0});
        // e_shoff = 128
        bos.write(new byte[]{(byte) 128, 0, 0, 0, 0, 0, 0, 0});
        // e_flags = 0
        bos.write(new byte[]{0, 0, 0, 0});
        // e_ehsize = 64
        bos.write(new byte[]{64, 0});
        // e_phentsize = 56
        bos.write(new byte[]{56, 0});
        // e_phnum = 1
        bos.write(new byte[]{1, 0});
        // e_shentsize = 64
        bos.write(new byte[]{64, 0});
        // e_shnum = 2
        bos.write(new byte[]{2, 0});
        // e_shstrndx = 1
        bos.write(new byte[]{1, 0});

        // Pad to 256 bytes
        while (bos.size() < 256) bos.write(0);
        return bos.toByteArray();
    }
}
