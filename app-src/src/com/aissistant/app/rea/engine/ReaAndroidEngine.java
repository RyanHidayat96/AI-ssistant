package com.aissistant.app.rea.engine;

import com.aissistant.app.runtime.ApkInspector;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Engine implementing REA's on-device Android & ADB reversing tools.
 * Interfaces directly with the device's package manager, activity manager,
 * DEX bytecode inspection, dumpsys, and root shell environment.
 */
public final class ReaAndroidEngine {

    private static final Pattern PACKAGE_NAME = Pattern.compile(
            "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern CLASS_NAME = Pattern.compile(
            "\\.?[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*");
    private static final Pattern SETTING_NAMESPACE = Pattern.compile("(?:system|secure|global)");
    private static final Pattern SETTING_KEY = Pattern.compile("[A-Za-z0-9_.-]+");

    public interface CommandExecutor {
        String execute(String command);
    }

    private final CommandExecutor executor;

    public ReaAndroidEngine() {
        this(new CommandExecutor() {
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

    public ReaAndroidEngine(CommandExecutor executor) {
        this.executor = executor == null ? new CommandExecutor() {
            @Override public String execute(String cmd) { return ""; }
        } : executor;
    }

    public static boolean isValidPackageName(String value) {
        return value != null && PACKAGE_NAME.matcher(value.trim()).matches();
    }

    public static boolean isValidProcessTarget(String value) {
        if (value == null) return false;
        String target = value.trim();
        return target.matches("[0-9]+") || isValidPackageName(target);
    }

    public static boolean isValidActivityComponent(String value) {
        if (value == null) return false;
        String component = value.trim();
        int slash = component.indexOf('/');
        if (slash <= 0 || slash != component.lastIndexOf('/') || slash >= component.length() - 1) return false;
        return isValidPackageName(component.substring(0, slash))
                && CLASS_NAME.matcher(component.substring(slash + 1)).matches();
    }

    /** RootShell appends these markers when command delivery or execution fails. */
    public static boolean commandFailed(String output) {
        String value = output == null ? "" : output.toLowerCase(Locale.US);
        return value.contains("[exit ") || value.contains("[timeout") || value.contains("[stopped")
                || value.contains("[uncertain delivery") || value.contains("root not granted")
                || value.contains("permission denied");
    }

    private static void invalid(JSONObject out, String field) {
        try {
            out.put("success", false);
            out.put("error", "INVALID_ARGUMENT: " + field);
        } catch (JSONException ignored) { }
    }

    /**
     * Inspects an Android package on the device or from an APK file.
     */
    public JSONObject inspectPackage(String packageName, File apkFile) {
        JSONObject res = new JSONObject();
        try {
            res.put("package_name", packageName == null ? "" : packageName);
            if ((apkFile == null || !apkFile.exists()) && packageName != null && !packageName.trim().isEmpty()
                    && !isValidPackageName(packageName)) {
                invalid(res, "package");
                return res;
            }
            if (apkFile != null && apkFile.exists()) {
                ApkInspector.ApkReport report = ApkInspector.inspect(apkFile);
                res.put("apk_path", apkFile.getAbsolutePath());
                res.put("version_name", report.versionName);
                res.put("version_code", report.versionCode);
                res.put("sha256", report.sha256);
                res.put("size_bytes", report.fileSizeBytes);
                res.put("debuggable", report.debuggable);

                JSONArray perms = new JSONArray();
                for (String p : report.declaredPermissions) perms.put(p);
                res.put("declared_permissions", perms);

                JSONArray comps = new JSONArray();
                for (String c : report.exportedComponents) comps.put(c);
                res.put("exported_components", comps);

                JSONArray abis = new JSONArray();
                for (String a : report.supportedAbis) abis.put(a);
                res.put("supported_abis", abis);
                res.put("native_libraries", new JSONArray(report.nativeLibraries));
            } else if (packageName != null && !packageName.isEmpty()) {
                String pathOut = executor.execute("pm path " + packageName).trim();
                String verOut = executor.execute("dumpsys package " + packageName + " | grep -E 'versionName|versionCode'").trim();
                res.put("pm_path_output", pathOut);
                res.put("dumpsys_version", verOut);
                if (commandFailed(pathOut) || commandFailed(verOut)) {
                    res.put("success", false);
                    res.put("error", "PACKAGE_INSPECTION_FAILED");
                } else {
                    res.put("success", true);
                }
            }
        } catch (Throwable ignored) { }
        return res;
    }

    /**
     * Lists packages installed on the device matching optional filter flag (-3, -s, or query).
     */
    public JSONArray listPackages(String filter) {
        JSONArray arr = new JSONArray();
        String cmd = "pm list packages";
        if (isSupportedPackageFlag(filter)) {
            cmd += " " + filter;
        }
        String out = executor.execute(cmd);
        String[] lines = out.split("\\r?\\n");
        String q = (filter != null && !isSupportedPackageFlag(filter)) ? filter.toLowerCase(Locale.ENGLISH) : "";
        for (String line : lines) {
            String clean = line.replace("package:", "").trim();
            if (clean.isEmpty()) continue;
            if (q.isEmpty() || clean.toLowerCase(Locale.ENGLISH).contains(q)) {
                arr.put(clean);
            }
        }
        return arr;
    }

    /**
     * Resolves packages matching an exact or partial name.
     */
    public JSONArray resolvePackages(String query) {
        return listPackages(query);
    }

    /**
     * Searches for classes matching a query inside an APK or DEX file.
     */
    public JSONArray searchClasses(File apkOrDexFile, String query, int limit) {
        JSONArray arr = new JSONArray();
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return arr;
        int max = limit <= 0 ? 50 : Math.min(limit, 200);

        try {
            Set<String> classNames = extractClassNames(apkOrDexFile);
            String q = query == null ? "" : query.toLowerCase(Locale.ENGLISH);
            for (String cn : classNames) {
                if (q.isEmpty() || cn.toLowerCase(Locale.ENGLISH).contains(q)) {
                    arr.put(cn);
                    if (arr.length() >= max) break;
                }
            }
        } catch (Throwable ignored) { }
        return arr;
    }

    /**
     * Inspects a specific class in an APK or DEX file.
     */
    public JSONObject inspectClass(File apkOrDexFile, String className) {
        JSONObject res = new JSONObject();
        try {
            String normClass = className == null ? "" : className.trim();
            res.put("class_name", normClass);
            boolean found = false;
            JSONArray methods = new JSONArray();
            JSONArray fields = new JSONArray();

            if (apkOrDexFile != null && apkOrDexFile.exists() && !normClass.isEmpty()) {
                String desc = normClass.startsWith("L") && normClass.endsWith(";")
                        ? normClass : "L" + normClass.replace('.', '/') + ";";

                Set<String> classes = extractClassNames(apkOrDexFile);
                found = classes.contains(normClass) || classes.contains(desc);

                String cmd = "D=$(which dexdump 2>/dev/null || [ -x /apex/com.android.art/bin/dexdump ] && echo /apex/com.android.art/bin/dexdump || echo dexdump);"
                        + " for F in " + shellQuote(apkOrDexFile.getAbsolutePath())
                        + " " + shellQuote(apkOrDexFile.getParent() + "/classes*.dex") + "; do"
                        + "   [ -f \"$F\" ] || continue;"
                        + "   OUT=$(\"$D\" -f \"$F\" 2>/dev/null);"
                        + "   if echo \"$OUT\" | grep -q \"Class descriptor  : '" + desc + "'\"; then"
                        + "     echo \"$OUT\" | awk '/Class descriptor  : '" + desc + "'/{p=1;print;next} /Class descriptor  : /{if(p) exit} p';"
                        + "     break;"
                        + "   fi;"
                        + " done";
                String dump = executor.execute(cmd);
                if (dump != null && !dump.isEmpty() && dump.contains("Class descriptor")) {
                    found = true;
                    boolean inMethods = false;
                    boolean inFields = false;
                    String curName = "";
                    String curType = "";
                    String curAccess = "";

                    for (String line : dump.split("\\r?\\n")) {
                        String t = line.trim();
                        if (t.startsWith("Superclass")) {
                            res.put("superclass", t.substring(t.indexOf(':') + 1).replace("'", "").trim());
                        } else if (t.startsWith("Access flags")) {
                            res.put("access_flags", t.substring(t.indexOf(':') + 1).trim());
                        } else if (t.startsWith("Direct methods") || t.startsWith("Virtual methods")) {
                            if (!curName.isEmpty()) {
                                JSONObject item = new JSONObject();
                                item.put("name", curName);
                                item.put("signature", curType);
                                if (!curAccess.isEmpty()) item.put("access", curAccess);
                                if (inMethods) methods.put(item);
                                else if (inFields) fields.put(item);
                                curName = ""; curType = ""; curAccess = "";
                            }
                            inMethods = true;
                            inFields = false;
                        } else if (t.startsWith("Static fields") || t.startsWith("Instance fields")) {
                            if (!curName.isEmpty()) {
                                JSONObject item = new JSONObject();
                                item.put("name", curName);
                                item.put("signature", curType);
                                if (!curAccess.isEmpty()) item.put("access", curAccess);
                                if (inMethods) methods.put(item);
                                else if (inFields) fields.put(item);
                                curName = ""; curType = ""; curAccess = "";
                            }
                            inFields = true;
                            inMethods = false;
                        } else if (t.startsWith("#") && (t.contains("(in ") || t.contains("#"))) {
                            if (!curName.isEmpty()) {
                                JSONObject item = new JSONObject();
                                item.put("name", curName);
                                item.put("signature", curType);
                                if (!curAccess.isEmpty()) item.put("access", curAccess);
                                if (inMethods) methods.put(item);
                                else if (inFields) fields.put(item);
                                curName = ""; curType = ""; curAccess = "";
                            }
                        } else if (t.startsWith("name")) {
                            curName = t.substring(t.indexOf(':') + 1).replace("'", "").trim();
                        } else if (t.startsWith("type")) {
                            curType = t.substring(t.indexOf(':') + 1).replace("'", "").trim();
                        } else if (t.startsWith("access")) {
                            curAccess = t.substring(t.indexOf(':') + 1).trim();
                        }
                    }
                    if (!curName.isEmpty()) {
                        JSONObject item = new JSONObject();
                        item.put("name", curName);
                        item.put("signature", curType);
                        if (!curAccess.isEmpty()) item.put("access", curAccess);
                        if (inMethods) methods.put(item);
                        else if (inFields) fields.put(item);
                    }
                }
            }
            res.put("found", found);
            res.put("methods", methods);
            res.put("fields", fields);
            res.put("source_artifact", apkOrDexFile == null ? "" : apkOrDexFile.getAbsolutePath());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Traces references and occurrences of a string or class across the APK/DEX.
     */
    public JSONObject traceReferences(File apkOrDexFile, String query) {
        JSONObject res = new JSONObject();
        try {
            res.put("query", query == null ? "" : query);
            JSONArray matches = new JSONArray();
            if (apkOrDexFile != null && apkOrDexFile.exists() && query != null && !query.isEmpty()) {
                ApkInspector.ApkReport report = ApkInspector.inspect(apkOrDexFile);
                String qLow = query.toLowerCase(Locale.ENGLISH);
                for (String s : report.discoveredStrings) {
                    if (s.toLowerCase(Locale.ENGLISH).contains(qLow)) {
                        matches.put(s);
                        if (matches.length() >= 50) break;
                    }
                }
            }
            res.put("matches", matches);
            res.put("total_matches", matches.length());
        } catch (Throwable ignored) { }
        return res;
    }

    /**
     * Extracts classes and high-level component graph from the APK.
     */
    public JSONObject projectApplicationGraph(String packageName, File apkFile) {
        JSONObject graph = new JSONObject();
        try {
            graph.put("package_name", packageName == null ? "" : packageName);
            if (apkFile != null && apkFile.exists()) {
                ApkInspector.ApkReport report = ApkInspector.inspect(apkFile);
                JSONArray comps = new JSONArray();
                for (String c : report.exportedComponents) comps.put(c);
                graph.put("components", comps);

                JSONArray perms = new JSONArray();
                for (String p : report.declaredPermissions) perms.put(p);
                graph.put("permissions", perms);
                graph.put("native_libraries", new JSONArray(report.nativeLibraries));
            }
        } catch (Throwable ignored) { }
        return graph;
    }

    /**
     * Reads logcat output with optional limit and filter.
     */
    public JSONArray readLogcat(int lineCount, String filter) {
        JSONArray arr = new JSONArray();
        int count = lineCount <= 0 ? 50 : Math.min(lineCount, 500);
        String cmd = "logcat -d -t " + count;
        if (filter != null && !filter.isEmpty()) {
            cmd += " | grep -E " + shellQuote(filter);
        }
        String out = executor.execute(cmd);
        for (String line : out.split("\\r?\\n")) {
            String clean = line.trim();
            if (!clean.isEmpty()) arr.put(clean);
        }
        return arr;
    }

    /**
     * Reads a system, global, or secure setting.
     */
    public String readSetting(String namespace, String key) {
        String ns = namespace == null || namespace.isEmpty() ? "system" : namespace.trim();
        if (!SETTING_NAMESPACE.matcher(ns).matches() || key == null || !SETTING_KEY.matcher(key).matches()) return "";
        return executor.execute("settings get " + ns + " " + key).trim();
    }

    /**
     * Lists active processes matching filter.
     */
    public JSONArray listProcesses(String filter) {
        JSONArray arr = new JSONArray();
        String cmd = "ps -A";
        String out = executor.execute(cmd);
        String q = filter == null ? "" : filter.toLowerCase(Locale.ENGLISH);
        for (String line : out.split("\\r?\\n")) {
            String clean = line.trim();
            if (clean.isEmpty()) continue;
            if (q.isEmpty() || clean.toLowerCase(Locale.ENGLISH).contains(q)) {
                arr.put(clean);
            }
        }
        return arr;
    }

    /**
     * Lists system services registered in ServiceManager.
     */
    public JSONArray listServices(String filter) {
        JSONArray arr = new JSONArray();
        String out = executor.execute("service list");
        String q = filter == null ? "" : filter.toLowerCase(Locale.ENGLISH);
        for (String line : out.split("\\r?\\n")) {
            String clean = line.trim();
            if (clean.isEmpty() || clean.startsWith("Found ")) continue;
            if (q.isEmpty() || clean.toLowerCase(Locale.ENGLISH).contains(q)) {
                arr.put(clean);
            }
        }
        return arr;
    }

    /**
     * Lists system features declared on device.
     */
    public JSONArray listFeatures() {
        JSONArray arr = new JSONArray();
        String out = executor.execute("pm list features");
        for (String line : out.split("\\r?\\n")) {
            String clean = line.replace("feature:", "").trim();
            if (!clean.isEmpty()) arr.put(clean);
        }
        return arr;
    }

    /**
     * Inspects device hardware and Android OS metadata.
     */
    public JSONObject inspectDevice() {
        JSONObject o = new JSONObject();
        try {
            o.put("model", executor.execute("getprop ro.product.model").trim());
            o.put("manufacturer", executor.execute("getprop ro.product.manufacturer").trim());
            o.put("android_version", executor.execute("getprop ro.build.version.release").trim());
            o.put("sdk_version", executor.execute("getprop ro.build.version.sdk").trim());
            o.put("abi", executor.execute("getprop ro.product.cpu.abi").trim());
            o.put("fingerprint", executor.execute("getprop ro.build.fingerprint").trim());
            o.put("is_root", "0".equals(executor.execute("id -u").trim()));
        } catch (JSONException ignored) { }
        return o;
    }

    /**
     * Inspects display dimensions and density.
     */
    public JSONObject inspectDisplay() {
        JSONObject o = new JSONObject();
        try {
            o.put("size", executor.execute("wm size").trim());
            o.put("density", executor.execute("wm density").trim());
        } catch (JSONException ignored) { }
        return o;
    }

    /**
     * Inspects currently focused top window and activity.
     */
    public JSONObject inspectWindow() {
        JSONObject o = new JSONObject();
        try {
            String top = executor.execute("dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp'").trim();
            o.put("focused_window", top);
        } catch (JSONException ignored) { }
        return o;
    }

    /**
     * Starts an activity using am start.
     */
    public JSONObject startActivity(String componentOrIntent) {
        JSONObject o = new JSONObject();
        try {
            if (!isValidActivityComponent(componentOrIntent)) {
                invalid(o, "component");
                return o;
            }
            String out = executor.execute("am start -n " + componentOrIntent);
            o.put("output", out.trim());
            o.put("success", !commandFailed(out) && !out.contains("Error") && !out.contains("Exception"));
        } catch (JSONException ignored) { }
        return o;
    }

    /**
     * Stops an application using am force-stop.
     */
    public JSONObject stopApp(String packageName) {
        JSONObject o = new JSONObject();
        try {
            if (!isValidPackageName(packageName)) {
                invalid(o, "package");
                return o;
            }
            String out = executor.execute("am force-stop " + packageName);
            o.put("output", out.trim());
            o.put("package", packageName);
            o.put("success", !commandFailed(out));
        } catch (JSONException ignored) { }
        return o;
    }

    /**
     * Pulls the base APK of a package to the workspace destination.
     */
    public JSONObject pullPackage(String packageName, File destDir) {
        JSONObject o = new JSONObject();
        try {
            if (!isValidPackageName(packageName) || destDir == null) {
                invalid(o, "package_or_destination");
                return o;
            }
            String pathLine = executor.execute("pm path " + packageName).trim();
            if (pathLine.startsWith("package:")) {
                String sourceApk = pathLine.substring(8).trim();
                File src = new File(sourceApk);
                File dst = new File(destDir, packageName + ".apk");
                String copyOut = executor.execute("cp " + shellQuote(src.getAbsolutePath()) + " " + shellQuote(dst.getAbsolutePath()));
                o.put("source", src.getAbsolutePath());
                o.put("destination", dst.getAbsolutePath());
                o.put("success", dst.exists() || copyOut.isEmpty());
            } else {
                o.put("success", false);
                o.put("error", "Package not found: " + packageName);
            }
        } catch (JSONException ignored) { }
        return o;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static boolean isSupportedPackageFlag(String filter) {
        if (filter == null) return false;
        String value = filter.trim();
        return "-3".equals(value) || "-s".equals(value) || "-d".equals(value)
                || "-e".equals(value) || "-f".equals(value) || "-i".equals(value)
                || "-u".equals(value);
    }

    /**
     * Resolves the base APK path on the device for an installed package name.
     */
    public String resolvePackageApkPath(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return "";
        String out = executor.execute("pm path " + packageName.trim());
        if (out != null) {
            for (String line : out.split("\\r?\\n")) {
                line = line.trim();
                if (line.startsWith("package:")) {
                    return line.substring("package:".length()).trim();
                }
            }
        }
        return "";
    }

    /**
     * Helper to extract class descriptors from DEX files inside an APK or a raw DEX.
     */
    private Set<String> extractClassNames(File file) {
        Set<String> classes = new TreeSet<>();
        if (file == null || !file.exists()) return classes;
        if (!file.canRead()) {
            try {
                executor.execute("chmod a+rx " + shellQuote(file.getAbsolutePath()));
                if (file.getParentFile() != null) {
                    executor.execute("chmod a+rx " + shellQuote(file.getParentFile().getAbsolutePath()));
                }
            } catch (Throwable ignored) { }
        }

        try {
            if (file.getName().endsWith(".apk") || file.getName().endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(file)) {
                    for (ZipEntry ze : Collections.list(zf.entries())) {
                        if (ze.getName().endsWith(".dex")) {
                            try (InputStream is = zf.getInputStream(ze)) {
                                scanDexClasses(is, classes);
                            }
                        }
                    }
                }
            } else if (file.getName().endsWith(".dex")) {
                try (InputStream is = new FileInputStream(file)) {
                    scanDexClasses(is, classes);
                }
            }
        } catch (Throwable ignored) { }
        return classes;
    }

    private void scanDexClasses(InputStream is, Set<String> outClasses) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
            byte[] bytes = bos.toByteArray();
            if (bytes.length < 112) return;

            // Check dex magic: 'dex\n'
            if (bytes[0] != 0x64 || bytes[1] != 0x65 || bytes[2] != 0x78 || bytes[3] != 0x0a) return;

            // Read string table offset and count
            int stringIdsSize = readInt(bytes, 56);
            int stringIdsOff = readInt(bytes, 60);

            // Read string offsets
            for (int i = 0; i < stringIdsSize; i++) {
                int offPos = stringIdsOff + (i * 4);
                if (offPos + 4 > bytes.length) break;
                int strDataOff = readInt(bytes, offPos);
                String s = readMutf8(bytes, strDataOff);
                if (s.startsWith("L") && s.endsWith(";") && s.contains("/")) {
                    // Convert Lcom/example/MyClass; -> com.example.MyClass
                    String normalized = s.substring(1, s.length() - 1).replace('/', '.');
                    outClasses.add(normalized);
                }
            }
        } catch (Throwable ignored) { }
    }

    private int readInt(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private String readMutf8(byte[] data, int offset) {
        if (offset >= data.length) return "";
        int pos = offset;
        // Skip ULEB128 utf16_size
        while (pos < data.length && (data[pos] & 0x80) != 0) pos++;
        pos++;
        int start = pos;
        while (pos < data.length && data[pos] != 0) pos++;
        if (pos <= start) return "";
        return new String(data, start, pos - start, StandardCharsets.UTF_8);
    }
}
