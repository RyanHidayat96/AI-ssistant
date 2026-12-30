package com.aissistant.app;

import com.aissistant.app.inspect.engine.AndroidInspectEngine;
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
 * Unit test suite for Phase 2: Inspect Android App & Package Deep Inspection Engine.
 */
public final class AndroidInspectEngineTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testPackageListing();
        testDeviceInspection();
        testDisplayAndWindow();
        testLogcatAndSettings();
        testActivityAndProcessControl();
        testUnsafeDeviceInputRejected();
        testDexClassExtraction();
        testDexBytecodeXrefsAndJniDiscovery();
        System.out.println("AndroidInspectEngineTest: PASS");
    }

    private static void testPackageListing() {
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("pm list packages")) {
                    return "package:com.android.settings\npackage:com.example.targetapp\npackage:com.google.android.gms\n";
                }
                return "";
            }
        });

        JSONArray allPkgs = engine.listPackages(null);
        check(allPkgs.length() == 3, "Expected 3 packages, got: " + allPkgs.length());
        check("com.example.targetapp".equals(allPkgs.optString(1)), "Package name preserved");

        JSONArray filtered = engine.resolvePackages("targetapp");
        check(filtered.length() == 1, "Expected 1 filtered package, got: " + filtered.length());
        check("com.example.targetapp".equals(filtered.optString(0)), "Filtered result must match");
    }

    private static void testDeviceInspection() {
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("ro.product.model")) return "Xiaomi 14\n";
                if (cmd.contains("ro.product.manufacturer")) return "Xiaomi\n";
                if (cmd.contains("ro.build.version.release")) return "15\n";
                if (cmd.contains("ro.build.version.sdk")) return "35\n";
                if (cmd.contains("ro.product.cpu.abi")) return "arm64-v8a\n";
                if (cmd.contains("id -u")) return "0\n";
                return "";
            }
        });

        JSONObject dev = engine.inspectDevice();
        check("Xiaomi 14".equals(dev.optString("model")), "Model must match");
        check("Xiaomi".equals(dev.optString("manufacturer")), "Manufacturer must match");
        check("15".equals(dev.optString("android_version")), "Android version must match");
        check("arm64-v8a".equals(dev.optString("abi")), "ABI must match");
        check(dev.optBoolean("is_root"), "Root status must be true when id -u is 0");
    }

    private static void testDisplayAndWindow() {
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("wm size")) return "Physical size: 1200x2670\n";
                if (cmd.contains("wm density")) return "Physical density: 480\n";
                if (cmd.contains("dumpsys window displays")) {
                    return "  mCurrentFocus=Window{7b1899e u0 com.example.targetapp/com.example.targetapp.MainActivity}\n";
                }
                return "";
            }
        });

        JSONObject disp = engine.inspectDisplay();
        check(disp.optString("size").contains("1200x2670"), "Display size must match");
        check(disp.optString("density").contains("480"), "Display density must match");

        JSONObject win = engine.inspectWindow();
        check(win.optString("focused_window").contains("targetapp"), "Focused window must contain targetapp");
    }

    private static void testLogcatAndSettings() {
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("logcat")) {
                    return "10-24 12:00:00.000  1000  1000 I ActivityManager: Start proc\n10-24 12:00:01.000  1000  1000 D FeatureManager: License check passed\n";
                }
                if (cmd.contains("settings get global adb_enabled")) return "1\n";
                return "";
            }
        });

        JSONArray logs = engine.readLogcat(10, "FeatureManager");
        check(logs.length() == 2, "Logcat lines must be captured");

        String setting = engine.readSetting("global", "adb_enabled");
        check("1".equals(setting), "Setting value must be 1");
    }

    private static void testActivityAndProcessControl() {
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("am start")) return "Starting: Intent { cmp=com.test/.MainActivity }\n";
                if (cmd.contains("am force-stop")) return "";
                if (cmd.contains("ps -A")) return "u0_a100 1234 567 123456 12345 S com.target.app\n";
                return "";
            }
        });

        JSONObject start = engine.startActivity("com.test/.MainActivity");
        check(start.optBoolean("success"), "Start activity must succeed");

        JSONObject stop = engine.stopApp("com.target.app");
        check(stop.optBoolean("success"), "Stop app must succeed");

        JSONArray procs = engine.listProcesses("target");
        check(procs.length() == 1, "Processes count must be 1");
        check(procs.optString(0).contains("com.target.app"), "Process output preserved");
    }

    private static void testUnsafeDeviceInputRejected() {
        final int[] calls = new int[]{0};
        AndroidInspectEngine engine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override public String execute(String cmd) {
                calls[0]++;
                return "";
            }
        });

        JSONObject inspect = engine.inspectPackage("com.target.app; id", null);
        check("INVALID_ARGUMENT: package".equals(inspect.optString("error")),
                "Package input must be validated before shell execution");

        JSONObject start = engine.startActivity("com.target/.MainActivity; id");
        check("INVALID_ARGUMENT: component".equals(start.optString("error")),
                "Activity component must be validated before shell execution");

        JSONObject stop = engine.stopApp("com.target.app && id");
        check("INVALID_ARGUMENT: package".equals(stop.optString("error")),
                "Stop target must be validated before shell execution");
        check(calls[0] == 0, "Rejected input must never reach command executor");
    }

    private static void testDexClassExtraction() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_android_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File apkFile = new File(tmpDir, "sample.apk");

            // Construct a valid minimal mock DEX file inside an APK zip
            byte[] dexBytes = buildMinimalDexWithClass("Lcom/example/targetapp/FeatureManager;");

            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkFile))) {
                ZipEntry ze = new ZipEntry("classes.dex");
                zos.putNextEntry(ze);
                zos.write(dexBytes);
                zos.closeEntry();
            }

            AndroidInspectEngine engine = new AndroidInspectEngine();
            JSONArray foundClasses = engine.searchClasses(apkFile, "FeatureManager", 10);
            check(foundClasses.length() == 1, "Expected 1 found class, got: " + foundClasses.length());
            check("com.example.targetapp.FeatureManager".equals(foundClasses.optString(0)),
                    "Expected com.example.targetapp.FeatureManager, got: " + foundClasses.optString(0));
            JSONArray altClasses = engine.searchClasses(apkFile, "missing|FeatureManager|other", 10);
            check(altClasses.length() == 1
                            && "com.example.targetapp.FeatureManager".equals(altClasses.optString(0)),
                    "Expected alternation query to match FeatureManager, got: " + altClasses);
            JSONArray regexClasses = engine.searchClasses(apkFile, "targetapp\\.feature.*$", 10);
            check(regexClasses.length() == 1
                            && "com.example.targetapp.FeatureManager".equals(regexClasses.optString(0)),
                    "Expected regex query to match FeatureManager, got: " + regexClasses);

            JSONObject inspectCls = engine.inspectClass(apkFile, "com.example.targetapp.FeatureManager");
            check(inspectCls.optBoolean("found"), "Class must report found");

            // Clean up
            apkFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("DEX class extraction test failed", e);
        }
    }

    /**
     * Builds minimal DEX byte array containing a single class descriptor string.
     */
    private static byte[] buildMinimalDexWithClass(String classDescriptor) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // Magic 'dex\n035\0'
        bos.write(new byte[]{0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00});
        // Checksum & signature padding (32 bytes)
        for (int i = 0; i < 32; i++) bos.write(0);
        // file_size placeholder (will fix later)
        int headerSize = 112;

        byte[] strBytes = classDescriptor.getBytes(StandardCharsets.UTF_8);
        int stringDataOff = headerSize + 4; // string_ids is 4 bytes
        int totalSize = stringDataOff + 1 + strBytes.length + 1; // uleb128 len + bytes + null

        // write fileSize at offset 32
        byte[] totalSizeBytes = new byte[]{
                (byte) (totalSize & 0xFF),
                (byte) ((totalSize >> 8) & 0xFF),
                (byte) ((totalSize >> 16) & 0xFF),
                (byte) ((totalSize >> 24) & 0xFF)
        };

        // Header size (112) at offset 36
        byte[] hdrSizeBytes = new byte[]{112, 0, 0, 0};
        // Endian tag at offset 40 (0x12345678)
        byte[] endianBytes = new byte[]{0x78, 0x56, 0x34, 0x12};

        // Pad up to offset 56 (string_ids_size)
        while (bos.size() < 32) bos.write(0);
        bos.write(totalSizeBytes);
        bos.write(hdrSizeBytes);
        bos.write(endianBytes);
        while (bos.size() < 56) bos.write(0);

        // string_ids_size = 1 at offset 56
        bos.write(new byte[]{1, 0, 0, 0});
        // string_ids_off = 112 at offset 60
        bos.write(new byte[]{112, 0, 0, 0});

        // Fill rest of header up to 112
        while (bos.size() < 112) bos.write(0);

        // String ID table at offset 112: 1 entry pointing to stringDataOff
        bos.write(new byte[]{
                (byte) (stringDataOff & 0xFF),
                (byte) ((stringDataOff >> 8) & 0xFF),
                (byte) ((stringDataOff >> 16) & 0xFF),
                (byte) ((stringDataOff >> 24) & 0xFF)
        });

        // String data: uleb128 utf16_size (strBytes.length) + utf8 bytes + null terminator
        bos.write((byte) strBytes.length);
        bos.write(strBytes);
        bos.write(0);

        return bos.toByteArray();
    }

    private static void testDexBytecodeXrefsAndJniDiscovery() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_dex_bc_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File apkFile = new File(tmpDir, "bytecode.apk");
            byte[] dexBytes = buildMultiMethodTestDex();
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkFile))) {
                zos.putNextEntry(new ZipEntry("classes.dex"));
                zos.write(dexBytes);
                zos.closeEntry();
            }

            AndroidInspectEngine engine = new AndroidInspectEngine();
            final int[] execCount = new int[]{0};
            AndroidInspectEngine spyEngine = new AndroidInspectEngine(new AndroidInspectEngine.CommandExecutor() {
                @Override public String execute(String cmd) {
                    execCount[0]++;
                    return "";
                }
            });
            JSONObject missingCls = spyEngine.inspectClass(apkFile, "com.example.DoesNotExist");
            check(!missingCls.optBoolean("found") && execCount[0] == 0,
                    "Missing class on valid DEX must not fall back to slow shell dexdump");

            JSONObject cls = engine.inspectClass(apkFile, "com.example.Paywall");
            check(cls.optBoolean("found"), "Paywall class must be found");
            check("classes.dex".equals(cls.optString("dex_entry")), "Paywall reports dex_entry classes.dex");

            JSONObject methodRes = engine.inspectMethod(apkFile, "com.example.Paywall", "checkVip");
            check(methodRes.optBoolean("found"), "inspectMethod finds Paywall.checkVip in-process");
            String bc = methodRes.optString("bytecode");
            check(bc.contains("const-string") && bc.contains("vip_token") && bc.contains("return"),
                    "Disassembled bytecode includes resolved const-string and return: " + bc);
            check(methodRes.optJSONArray("strings_used").toString().contains("vip_token"),
                    "strings_used extracts literal vip_token");

            JSONObject xrefRes = engine.traceReferences(apkFile, "checkVip");
            check(xrefRes.optInt("caller_count") >= 1, "traceReferences locates real caller in Caller.callPaywall");
            String callerCls = xrefRes.optJSONArray("callers").getJSONObject(0).optString("caller_class");
            check("com.example.Caller".equals(callerCls), "Caller class matched: " + callerCls);

            JSONObject graph = engine.projectApplicationGraph("com.example.app", apkFile);
            JSONObject jni = graph.optJSONObject("jni_bindings");
            check(jni != null && jni.optInt("native_method_count") == 1,
                    "JNI discovery locates ACC_NATIVE nativeInit method");
            check("Java_com_example_Paywall_nativeInit".equals(
                    jni.optJSONArray("native_methods").getJSONObject(0).optString("expected_jni_symbol")),
                    "Mangled JNI symbol computed");

            apkFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("DEX bytecode/xref/JNI test failed", e);
        }
    }

    private static byte[] buildMultiMethodTestDex() {
        String[] strs = {
                "()Z", "Lcom/example/Caller;", "Lcom/example/Paywall;", "Ljava/lang/Object;",
                "Z", "callPaywall", "checkVip", "nativeInit", "vip_token"
        };
        int[] typeStrIdx = {2, 1, 3, 4}; // 0:Paywall, 1:Caller, 2:Object, 3:Z
        int hdrSize = 112;
        int strIdsOff = hdrSize;
        int typeIdsOff = strIdsOff + strs.length * 4;
        int protoIdsOff = typeIdsOff + typeStrIdx.length * 4;
        int fieldIdsOff = protoIdsOff + 12;
        int methodIdsOff = fieldIdsOff;
        int classDefsOff = methodIdsOff + 3 * 8;
        int dataOff = classDefsOff + 2 * 32;

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] strDataOffs = new int[strs.length];
        for (int i = 0; i < strs.length; i++) {
            strDataOffs[i] = dataOff + data.size();
            byte[] b = strs[i].getBytes(StandardCharsets.UTF_8);
            data.write(b.length);
            data.write(b, 0, b.length);
            data.write(0);
        }
        while ((dataOff + data.size()) % 4 != 0) data.write(0);

        int codeVipOff = dataOff + data.size();
        writeLe16(data, 1); writeLe16(data, 0); writeLe16(data, 0); writeLe16(data, 0); writeLe32(data, 0); writeLe32(data, 4);
        writeLe16(data, 0x001a); writeLe16(data, 8);
        writeLe16(data, 0x1012);
        writeLe16(data, 0x000f);

        int codeCallerOff = dataOff + data.size();
        writeLe16(data, 1); writeLe16(data, 0); writeLe16(data, 0); writeLe16(data, 0); writeLe32(data, 0); writeLe32(data, 5);
        writeLe16(data, 0x0071); writeLe16(data, 0); writeLe16(data, 0);
        writeLe16(data, 0x000a);
        writeLe16(data, 0x000f);

        int classDataPaywallOff = dataOff + data.size();
        data.write(0); data.write(0); data.write(2); data.write(0);
        writeUleb(data, 0); writeUleb(data, 0x1); writeUleb(data, codeVipOff);
        writeUleb(data, 1); writeUleb(data, 0x0101); writeUleb(data, 0);

        int classDataCallerOff = dataOff + data.size();
        data.write(0); data.write(0); data.write(1); data.write(0);
        writeUleb(data, 2); writeUleb(data, 0x1); writeUleb(data, codeCallerOff);

        int totalSize = dataOff + data.size();
        ByteArrayOutputStream dex = new ByteArrayOutputStream();
        byte[] magic = new byte[]{0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00};
        dex.write(magic, 0, magic.length);
        for (int i = 0; i < 24; i++) dex.write(0);
        writeLe32(dex, totalSize);
        writeLe32(dex, hdrSize);
        writeLe32(dex, 0x12345678);
        writeLe32(dex, 0); writeLe32(dex, 0);
        writeLe32(dex, 0);
        writeLe32(dex, strs.length); writeLe32(dex, strIdsOff);
        writeLe32(dex, typeStrIdx.length); writeLe32(dex, typeIdsOff);
        writeLe32(dex, 1); writeLe32(dex, protoIdsOff);
        writeLe32(dex, 0); writeLe32(dex, fieldIdsOff);
        writeLe32(dex, 3); writeLe32(dex, methodIdsOff);
        writeLe32(dex, 2); writeLe32(dex, classDefsOff);
        writeLe32(dex, data.size()); writeLe32(dex, dataOff);

        for (int off : strDataOffs) writeLe32(dex, off);
        for (int idx : typeStrIdx) writeLe32(dex, idx);
        writeLe32(dex, 0); writeLe32(dex, 3); writeLe32(dex, 0);
        writeLe16(dex, 0); writeLe16(dex, 0); writeLe32(dex, 6);
        writeLe16(dex, 0); writeLe16(dex, 0); writeLe32(dex, 7);
        writeLe16(dex, 1); writeLe16(dex, 0); writeLe32(dex, 5);
        writeLe32(dex, 0); writeLe32(dex, 0x1); writeLe32(dex, 2); writeLe32(dex, 0);
        writeLe32(dex, -1); writeLe32(dex, 0); writeLe32(dex, classDataPaywallOff); writeLe32(dex, 0);
        writeLe32(dex, 1); writeLe32(dex, 0x1); writeLe32(dex, 2); writeLe32(dex, 0);
        writeLe32(dex, -1); writeLe32(dex, 0); writeLe32(dex, classDataCallerOff); writeLe32(dex, 0);

        byte[] dBytes = data.toByteArray();
        dex.write(dBytes, 0, dBytes.length);
        return dex.toByteArray();
    }

    private static void writeLe16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF); out.write((v >> 16) & 0xFF); out.write((v >> 24) & 0xFF);
    }

    private static void writeUleb(ByteArrayOutputStream out, int v) {
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v & 0x7F);
    }
}
