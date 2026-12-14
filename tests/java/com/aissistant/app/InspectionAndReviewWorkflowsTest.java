package com.aissistant.app;

import com.aissistant.app.runtime.ApkInspector;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Deterministic tests verifying Android APK inspection output format.
 */
public final class InspectionAndReviewWorkflowsTest {

    public static void run() throws Exception {
        testAndroidApkInspection();
        testBinaryAxmlAndSplitApkInspection();
        System.out.println("InspectionAndReviewWorkflowsTest: PASS");
    }

    /** Android APK inspection workflow */
    private static void testAndroidApkInspection() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-apk-inspect-test");
        try {
            File apkFile = new File(tempDir.toFile(), "test-app.apk");

            // Build synthetic test APK ZIP
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkFile))) {
                // 1. AndroidManifest.xml (contains package, permissions, activity)
                zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                String manifestContent = "android:debuggable=\"true\"\0"
                        + "package=\"com.example.testinspect\"\0"
                        + "com.example.testinspect\0"
                        + "android.permission.INTERNET\0"
                        + "android.permission.WRITE_EXTERNAL_STORAGE\0"
                        + "com.example.testinspect.MainActivity\0";
                zos.write(manifestContent.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                // 2. classes.dex (contains discovered URLs)
                zos.putNextEntry(new ZipEntry("classes.dex"));
                String dexContent = "DEX_HEADER_MOCK\0https://api.endpoint.example.com/v1/telemetry\0http://insecure.test.org\0";
                zos.write(dexContent.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                // 3. Signature entry
                zos.putNextEntry(new ZipEntry("META-INF/CERT.RSA"));
                zos.write(new byte[]{0x30, (byte) 0x82, 0x01});
                zos.closeEntry();

                // 4. Native library
                zos.putNextEntry(new ZipEntry("lib/arm64-v8a/libnative-core.so"));
                zos.write(new byte[]{0x7f, 'E', 'L', 'F'});
                zos.closeEntry();
            }

            ApkInspector.ApkReport report = ApkInspector.inspect(apkFile);

            check("test-app.apk".equals(report.fileName), "Report contains correct file name");
            check(report.sha256 != null && report.sha256.length() == 64, "Calculated 64-character SHA-256");
            check("com.example.testinspect".equals(report.packageName), "Parsed package name correctly");
            check(report.debuggable, "Identified debuggable flag");
            check(report.signedV1, "Identified v1 signature");
            check(report.supportedAbis.contains("arm64-v8a"), "Identified arm64-v8a ABI");
            check(report.nativeLibraries.contains("lib/arm64-v8a/libnative-core.so"), "Identified native library path");
            check(report.declaredPermissions.contains("android.permission.INTERNET"), "Parsed INTERNET permission");
            check(report.declaredPermissions.contains("android.permission.WRITE_EXTERNAL_STORAGE"), "Parsed WRITE_EXTERNAL_STORAGE permission");
            check(report.discoveredStrings.contains("https://api.endpoint.example.com/v1/telemetry"), "Discovered telemetry URL in DEX");

            // Format markdown
            String md = report.formatMarkdown();
            check(md.contains("# APK Inspection Report: test-app.apk"), "Report title present");
            check(md.contains("**Package Name:** `com.example.testinspect`"), "Package name present");
            check(md.contains("**SHA-256:** `" + report.sha256 + "`"), "SHA-256 evidence present");
            check(md.contains("Supported ABIs: arm64-v8a"), "Supported ABIs present");
            check(md.contains("lib/arm64-v8a/libnative-core.so"), "Native library listed");
            check(md.contains("`android.permission.INTERNET`"), "Permission listed");
            check(md.contains("`https://api.endpoint.example.com/v1/telemetry`"), "URL listed");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    private static void testBinaryAxmlAndSplitApkInspection() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-axml-test");
        try {
            byte[] axml = buildTestBinaryManifest();
            File baseApk = new File(tempDir.toFile(), "base.apk");
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(baseApk))) {
                zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                zos.write(axml);
                zos.closeEntry();
            }
            File splitApk = new File(tempDir.toFile(), "split_config.arm64_v8a.apk");
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(splitApk))) {
                zos.putNextEntry(new ZipEntry("lib/arm64-v8a/libsplitcore.so"));
                zos.write(new byte[]{0x7f, 'E', 'L', 'F'});
                zos.closeEntry();
            }
            ApkInspector.ApkReport report = ApkInspector.inspect(baseApk);
            check("com.example.axmlapp".equals(report.packageName), "AXML packageName: " + report.packageName);
            check("2.5.1".equals(report.versionName), "AXML versionName: " + report.versionName);
            check(report.versionCode == 42, "AXML versionCode: " + report.versionCode);
            check(report.minSdk == 26 && report.targetSdk == 35, "AXML min/target SDK parsed");
            check(report.debuggable, "AXML debuggable boolean parsed");
            check(report.declaredPermissions.contains("android.permission.CAMERA"), "AXML uses-permission parsed");
            check(report.exportedComponents.contains("com.example.axmlapp.MainActivity"), "AXML exported component parsed");
            check(report.supportedAbis.contains("arm64-v8a"), "Sibling split ABI discovered");
            check(report.nativeLibraries.contains("split_config.arm64_v8a.apk:lib/arm64-v8a/libsplitcore.so"),
                    "Sibling split native lib discovered");
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    private static byte[] buildTestBinaryManifest() throws Exception {
        String[] strings = {
                "manifest", "package", "versionName", "versionCode",
                "uses-sdk", "minSdkVersion", "targetSdkVersion",
                "application", "debuggable",
                "uses-permission", "name",
                "activity", "exported",
                "com.example.axmlapp", "2.5.1", "android.permission.CAMERA", ".MainActivity"
        };
        ByteArrayOutputStream strData = new ByteArrayOutputStream();
        int[] strOffsets = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            strOffsets[i] = strData.size();
            byte[] utf8 = strings[i].getBytes(StandardCharsets.UTF_8);
            strData.write(utf8.length);
            strData.write(utf8.length);
            strData.write(utf8);
            strData.write(0);
        }
        while (strData.size() % 4 != 0) strData.write(0);

        ByteArrayOutputStream poolChunk = new ByteArrayOutputStream();
        int poolHeaderSize = 28;
        int stringsStart = poolHeaderSize + strings.length * 4;
        int poolChunkSize = stringsStart + strData.size();
        writeU16(poolChunk, 0x0001);
        writeU16(poolChunk, poolHeaderSize);
        writeU32(poolChunk, poolChunkSize);
        writeU32(poolChunk, strings.length);
        writeU32(poolChunk, 0);
        writeU32(poolChunk, 0x0100);
        writeU32(poolChunk, stringsStart);
        writeU32(poolChunk, 0);
        for (int off : strOffsets) writeU32(poolChunk, off);
        poolChunk.write(strData.toByteArray());

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(poolChunk.toByteArray());
        writeAxmlStart(body, 0, new int[][]{{1, 13, 0x03, 13}, {2, 14, 0x03, 14}, {3, -1, 0x10, 42}});
        writeAxmlStart(body, 4, new int[][]{{5, -1, 0x10, 26}, {6, -1, 0x10, 35}});
        writeAxmlEnd(body, 4);
        writeAxmlStart(body, 7, new int[][]{{8, -1, 0x12, 1}});
        writeAxmlStart(body, 11, new int[][]{{10, 16, 0x03, 16}, {12, -1, 0x12, 1}});
        writeAxmlEnd(body, 11);
        writeAxmlEnd(body, 7);
        writeAxmlStart(body, 9, new int[][]{{10, 15, 0x03, 15}});
        writeAxmlEnd(body, 9);
        writeAxmlEnd(body, 0);

        ByteArrayOutputStream doc = new ByteArrayOutputStream();
        writeU16(doc, 0x0003);
        writeU16(doc, 8);
        writeU32(doc, 8 + body.size());
        doc.write(body.toByteArray());
        return doc.toByteArray();
    }

    private static void writeAxmlStart(ByteArrayOutputStream out, int nameIdx, int[][] attrs) throws Exception {
        int attrCount = attrs.length;
        int chunkSize = 16 + 20 + attrCount * 20;
        writeU16(out, 0x0102);
        writeU16(out, 16);
        writeU32(out, chunkSize);
        writeU32(out, 1);
        writeU32(out, -1);
        writeU32(out, -1);
        writeU32(out, nameIdx);
        writeU16(out, 20);
        writeU16(out, 20);
        writeU16(out, attrCount);
        writeU16(out, 0); writeU16(out, 0); writeU16(out, 0);
        for (int[] a : attrs) {
            writeU32(out, -1);
            writeU32(out, a[0]);
            writeU32(out, a[1]);
            writeU16(out, 8);
            out.write(0);
            out.write(a[2]);
            writeU32(out, a[3]);
        }
    }

    private static void writeAxmlEnd(ByteArrayOutputStream out, int nameIdx) throws Exception {
        writeU16(out, 0x0103);
        writeU16(out, 16);
        writeU32(out, 24);
        writeU32(out, 1);
        writeU32(out, -1);
        writeU32(out, -1);
        writeU32(out, nameIdx);
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        file.delete();
    }
}
