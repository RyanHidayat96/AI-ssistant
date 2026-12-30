package com.aissistant.app.inspect.engine;

import com.aissistant.app.runtime.ApkInspector;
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
import java.util.Locale;

/**
 * Thin JNI facade over Rust {@code inspect.dex} and {@code inspect.engine}, keeping only
 * shell command execution and filesystem access on the JVM side.
 */
public final class AndroidInspectEngine {

    public interface CommandExecutor {
        String execute(String command);
    }

    public interface PublicAndroidBridge {
        List<String> listPackages(String filter);
        String resolvePackageApkPath(String packageName);
        JSONObject inspectDevice();
        JSONObject inspectDisplay();
        JSONObject inspectWindow();
        JSONObject startActivity(String componentOrIntent);
    }

    private final CommandExecutor executor;
    private final PublicAndroidBridge publicBridge;

    public AndroidInspectEngine() {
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
        }, null);
    }

    public AndroidInspectEngine(CommandExecutor executor) {
        this(executor, null);
    }

    public AndroidInspectEngine(CommandExecutor executor, PublicAndroidBridge publicBridge) {
        this.executor = executor == null ? cmd -> "" : executor;
        this.publicBridge = publicBridge;
    }

    public boolean hasPublicBridge() {
        return publicBridge != null;
    }

    public static boolean isValidPackageName(String value) {
        return value != null && NativeCore.callBoolean("inspect.engine", "isValidPackageName", value);
    }

    public static boolean isValidProcessTarget(String value) {
        return value != null && NativeCore.callBoolean("inspect.engine", "isValidProcessTarget", value);
    }

    public static boolean isValidActivityComponent(String value) {
        return value != null && NativeCore.callBoolean("inspect.engine", "isValidActivityComponent", value);
    }

    public static boolean commandFailed(String output) {
        return output != null && !output.isEmpty()
                && NativeCore.callBoolean("inspect.engine", "commandFailed", output);
    }

    public JSONObject inspectPackage(String packageName, File apkFile) {
        return inspectPackage(packageName, apkFile, false);
    }

    public JSONObject inspectPackage(String packageName, File apkFile, boolean preferPublicBridge) {
        JSONObject res = new JSONObject();
        try {
            res.put("package_name", packageName == null ? "" : packageName);
            if ((apkFile == null || !apkFile.exists()) && packageName != null && !packageName.trim().isEmpty()
                    && !isValidPackageName(packageName)) {
                res.put("success", false);
                res.put("error", "INVALID_ARGUMENT: package");
                return res;
            }
            if ((apkFile == null || !apkFile.exists()) && preferPublicBridge && publicBridge != null
                    && packageName != null && !packageName.trim().isEmpty()) {
                String resolved = resolvePackageApkPath(packageName.trim());
                if (!resolved.isEmpty()) {
                    File cand = new File(resolved);
                    if (cand.exists()) apkFile = cand;
                }
            }
            if (apkFile != null && apkFile.exists()) {
                ApkInspector.ApkReport report = ApkInspector.inspect(apkFile);
                if (!"unknown".equals(report.packageName)) {
                    res.put("package_name", report.packageName);
                }
                res.put("apk_path", apkFile.getAbsolutePath());
                res.put("version_name", report.versionName);
                res.put("version_code", report.versionCode);
                res.put("min_sdk", report.minSdk);
                res.put("target_sdk", report.targetSdk);
                res.put("dex_count", NativeCore.callInt(
                        "inspect.dex", "countDexEntries", apkFile.getAbsolutePath()));
                res.put("sha256", report.sha256);
                res.put("size_bytes", report.fileSizeBytes);
                res.put("debuggable", report.debuggable);
                res.put("declared_permissions", new JSONArray(report.declaredPermissions));
                res.put("exported_components", new JSONArray(report.exportedComponents));
                res.put("supported_abis", new JSONArray(report.supportedAbis));
                res.put("native_libraries", new JSONArray(report.nativeLibraries));
                res.put("success", true);
            } else if (packageName != null && !packageName.isEmpty()) {
                String pathOut = executor.execute("pm path " + packageName).trim();
                String verOut = executor.execute("dumpsys package " + packageName + " | grep -E 'versionName|versionCode'").trim();
                res.put("pm_path_output", pathOut);
                res.put("dumpsys_version", verOut);
                boolean ok = !commandFailed(pathOut) && !commandFailed(verOut);
                res.put("success", ok);
                if (!ok) {
                    res.put("error", "PACKAGE_INSPECTION_FAILED");
                    res.put("hint", "Package not found or case mismatch. Call inspect_dispatch with operation='list_packages' and a short keyword filter to get the exact case-sensitive package name, then retry with the verified package_name or apk_path.");
                }
            }
        } catch (Throwable ignored) { }
        return res;
    }

    public JSONArray listPackages(String filter) {
        return listPackages(filter, false);
    }

    public JSONArray listPackages(String filter, boolean preferPublicBridge) {
        if (preferPublicBridge && publicBridge != null) {
            List<String> pkgs = publicBridge.listPackages(filter);
            return pkgs == null ? new JSONArray() : new JSONArray(pkgs);
        }
        String cmd = NativeCore.callString("inspect.engine", "androidListPackagesCmd", filter);
        String out = executor.execute(cmd);
        boolean isFlag = NativeCore.callBoolean("inspect.engine", "androidIsSupportedPackageFlag", filter);
        JSONArray arr = parseArray(NativeCore.callString(
                "inspect.engine", "androidParseLines", out, "package:", "", isFlag ? "" : filter, 0));
        if (arr.length() == 0 && publicBridge != null) {
            List<String> pkgs = publicBridge.listPackages(filter);
            if (pkgs != null && !pkgs.isEmpty()) return new JSONArray(pkgs);
        }
        return arr;
    }

    public JSONArray resolvePackages(String query) {
        return listPackages(query);
    }

    public JSONArray resolvePackages(String query, boolean preferPublicBridge) {
        return listPackages(query, preferPublicBridge);
    }

    public JSONArray searchClasses(File apkOrDexFile, String query, int limit) {
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return new JSONArray();
        ensureReadable(apkOrDexFile);
        return parseArray(NativeCore.callString(
                "inspect.dex", "searchClasses", apkOrDexFile.getAbsolutePath(), query, limit));
    }

    public JSONObject inspectClass(File apkOrDexFile, String className) {
        JSONObject res = new JSONObject();
        try {
            String normClass = className == null ? "" : className.trim();
            res.put("class_name", normClass);
            boolean found = false;
            JSONArray methods = new JSONArray();
            JSONArray fields = new JSONArray();

            if (apkOrDexFile != null && apkOrDexFile.exists() && !normClass.isEmpty()) {
                ensureReadable(apkOrDexFile);
                JSONObject probe = parseObject(NativeCore.callString(
                        "inspect.dex", "inspectClassWithFallback", apkOrDexFile.getAbsolutePath(), normClass));
                found = probe.optBoolean("found", false);
                if (probe.has("dex_entry")) res.put("dex_entry", probe.optString("dex_entry"));
                if (probe.has("superclass")) res.put("superclass", probe.optString("superclass"));
                if (probe.has("access_flags")) res.put("access_flags", probe.optString("access_flags"));
                if (probe.optJSONArray("methods") != null) methods = probe.optJSONArray("methods");
                if (probe.optJSONArray("fields") != null) fields = probe.optJSONArray("fields");

                boolean classesNonEmpty = probe.optBoolean("classes_non_empty", false);
                if (!found && !classesNonEmpty && methods.length() == 0 && fields.length() == 0) {
                    String desc = normClass.startsWith("L") && normClass.endsWith(";")
                            ? normClass : "L" + normClass.replace('.', '/') + ";";
                    for (File dex : materializeDex(apkOrDexFile)) {
                        String cmd = "D=$(command -v dexdump 2>/dev/null); "
                                + "[ -n \"$D\" ] || { [ -x /apex/com.android.art/bin/dexdump ] && D=/apex/com.android.art/bin/dexdump; }; "
                                + "[ -n \"$D\" ] || exit 0; "
                                + "OUT=$(\"$D\" -f " + shellQuote(dex.getAbsolutePath()) + " 2>/dev/null); "
                                + "echo \"$OUT\" | grep -q \"Class descriptor  : '" + desc + "'\" || exit 0; "
                                + "echo \"$OUT\" | awk '/Class descriptor  : '" + desc + "'/{p=1;print;next} "
                                + "/Class descriptor  : /{if(p) exit} p'";
                        String part = executor.execute(cmd);
                        JSONObject parsed = parseObject(NativeCore.callString(
                                "inspect.engine", "androidParseDexdumpClass", part));
                        if (parsed.optBoolean("found", false)) {
                            found = true;
                            if (!parsed.optString("superclass").isEmpty()) res.put("superclass", parsed.optString("superclass"));
                            if (!parsed.optString("access_flags").isEmpty()) res.put("access_flags", parsed.optString("access_flags"));
                            if (parsed.optJSONArray("methods") != null) methods = parsed.optJSONArray("methods");
                            if (parsed.optJSONArray("fields") != null) fields = parsed.optJSONArray("fields");
                            break;
                        }
                    }
                }
            }
            if (found && !res.has("dex_entry") && apkOrDexFile != null) {
                String dexEntry = NativeCore.callString(
                        "inspect.dex", "findClassDexEntry", apkOrDexFile.getAbsolutePath(), normClass);
                if (!dexEntry.isEmpty()) res.put("dex_entry", dexEntry);
            }
            res.put("found", found);
            res.put("methods", methods);
            res.put("fields", fields);
            res.put("source_artifact", apkOrDexFile == null ? "" : apkOrDexFile.getAbsolutePath());
        } catch (JSONException ignored) { }
        return res;
    }

    public JSONObject inspectMethod(File apkOrDexFile, String className, String methodName) {
        JSONObject res = new JSONObject();
        try {
            String normClass = className == null ? "" : className.trim();
            String normMethod = methodName == null ? "" : methodName.trim();
            res.put("class_name", normClass);
            res.put("method_name", normMethod);

            if (apkOrDexFile != null && apkOrDexFile.exists() && !normClass.isEmpty() && !normMethod.isEmpty()) {
                JSONObject inProc = parseObject(NativeCore.callString(
                        "inspect.dex", "disassembleMethod", apkOrDexFile.getAbsolutePath(), normClass, normMethod));
                if (inProc.optBoolean("found", false)) {
                    res.put("found", true);
                    res.put("dex_entry", inProc.optString("dex_entry", ""));
                    res.put("methods", inProc.optJSONArray("methods"));
                    res.put("registers", inProc.optInt("registers", 0));
                    res.put("is_native", inProc.optBoolean("is_native", false));
                    res.put("bytecode", inProc.optString("bytecode", ""));
                    res.put("callees", inProc.optJSONArray("callees"));
                    res.put("fields_used", inProc.optJSONArray("fields_used"));
                    res.put("strings_used", inProc.optJSONArray("strings_used"));
                    return res;
                }
            }

            JSONObject cls = inspectClass(apkOrDexFile, normClass);
            JSONArray all = cls.optJSONArray("methods");
            JSONArray matched = new JSONArray();
            if (all != null && !normMethod.isEmpty()) {
                for (int i = 0; i < all.length(); i++) {
                    JSONObject m = all.optJSONObject(i);
                    if (m != null && normMethod.equals(m.optString("name"))) matched.put(m);
                }
            }
            res.put("found", cls.optBoolean("found") && matched.length() > 0);
            res.put("methods", matched);

            if (matched.length() > 0 && apkOrDexFile != null && apkOrDexFile.exists()) {
                String desc = normClass.startsWith("L") && normClass.endsWith(";")
                        ? normClass : "L" + normClass.replace('.', '/') + ";";
                for (File dex : materializeDex(apkOrDexFile)) {
                    String cmd = "D=$(command -v dexdump 2>/dev/null); "
                            + "[ -n \"$D\" ] || { [ -x /apex/com.android.art/bin/dexdump ] && D=/apex/com.android.art/bin/dexdump; }; "
                            + "[ -n \"$D\" ] || exit 0; "
                            + "\"$D\" -d " + shellQuote(dex.getAbsolutePath()) + " 2>/dev/null "
                            + "| awk -v d=\"'" + desc + "'\" -v m=\"'" + normMethod + "'\" "
                            + "'index($0,\"Class descriptor\") && index($0,d){p=1} p && index($0,\"name\") && index($0,m){q=1} q{print; if(++n>=80) exit}'";
                    String body = executor.execute(cmd);
                    if (body != null && !body.trim().isEmpty()) {
                        res.put("bytecode", body.trim());
                        break;
                    }
                }
            }
        } catch (JSONException ignored) { }
        return res;
    }

    public JSONObject traceReferences(File apkOrDexFile, String query) {
        JSONObject res = new JSONObject();
        try {
            res.put("query", query == null ? "" : query);
            JSONArray callers = (apkOrDexFile != null && apkOrDexFile.exists() && query != null && !query.trim().isEmpty())
                    ? new JSONArray(NativeCore.callString(
                            "inspect.dex", "traceMethodOrClassReferences", apkOrDexFile.getAbsolutePath(), query, 40))
                    : new JSONArray();
            res.put("callers", callers);
            res.put("caller_count", callers.length());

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

    public JSONObject projectApplicationGraph(String packageName, File apkFile) {
        JSONObject graph = new JSONObject();
        try {
            graph.put("package_name", packageName == null ? "" : packageName);
            if (apkFile != null && apkFile.exists()) {
                ApkInspector.ApkReport report = ApkInspector.inspect(apkFile);
                graph.put("version_name", report.versionName);
                graph.put("version_code", report.versionCode);
                graph.put("min_sdk", report.minSdk);
                graph.put("target_sdk", report.targetSdk);
                graph.put("components", new JSONArray(report.exportedComponents));
                graph.put("permissions", new JSONArray(report.declaredPermissions));
                graph.put("native_libraries", new JSONArray(report.nativeLibraries));
                graph.put("jni_bindings", new JSONObject(NativeCore.callString(
                        "inspect.dex", "discoverJniBindings", apkFile.getAbsolutePath(), 30)));
            }
        } catch (Throwable ignored) { }
        return graph;
    }

    public JSONArray readLogcat(int lineCount, String filter) {
        String cmd = NativeCore.callString("inspect.engine", "androidBuildLogcatCmd", lineCount, filter);
        String out = executor.execute(cmd);
        return parseArray(NativeCore.callString("inspect.engine", "androidParseLines", out, "", "", "", 0));
    }

    public String readSetting(String namespace, String key) {
        String cmd = NativeCore.callString("inspect.engine", "androidBuildSettingCmd", namespace, key);
        return cmd.isEmpty() ? "" : executor.execute(cmd).trim();
    }

    public JSONArray listProcesses(String filter) {
        String out = executor.execute("ps -A");
        return parseArray(NativeCore.callString("inspect.engine", "androidParseLines", out, "", "", filter, 0));
    }

    public JSONArray listServices(String filter) {
        String out = executor.execute("service list");
        return parseArray(NativeCore.callString("inspect.engine", "androidParseLines", out, "", "Found ", filter, 0));
    }

    public JSONArray listFeatures() {
        String out = executor.execute("pm list features");
        return parseArray(NativeCore.callString("inspect.engine", "androidParseLines", out, "feature:", "", "", 0));
    }

    public JSONObject inspectDevice() {
        return inspectDevice(false);
    }

    public JSONObject inspectDevice(boolean preferPublicBridge) {
        if (preferPublicBridge && publicBridge != null) {
            JSONObject pub = publicBridge.inspectDevice();
            if (pub != null) return pub;
        }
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

    public JSONObject inspectDisplay() {
        return inspectDisplay(false);
    }

    public JSONObject inspectDisplay(boolean preferPublicBridge) {
        if (preferPublicBridge && publicBridge != null) {
            JSONObject pub = publicBridge.inspectDisplay();
            if (pub != null) return pub;
        }
        JSONObject o = new JSONObject();
        try {
            o.put("size", executor.execute("wm size").trim());
            o.put("density", executor.execute("wm density").trim());
        } catch (JSONException ignored) { }
        return o;
    }

    public JSONObject inspectWindow() {
        return inspectWindow(false);
    }

    public JSONObject inspectWindow(boolean preferPublicBridge) {
        if (preferPublicBridge && publicBridge != null) {
            JSONObject pub = publicBridge.inspectWindow();
            if (pub != null) return pub;
        }
        JSONObject o = new JSONObject();
        try {
            o.put("focused_window", executor.execute("dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp'").trim());
        } catch (JSONException ignored) { }
        return o;
    }

    public JSONObject startActivity(String componentOrIntent) {
        return startActivity(componentOrIntent, false);
    }

    public JSONObject startActivity(String componentOrIntent, boolean preferPublicBridge) {
        if (preferPublicBridge && publicBridge != null) {
            JSONObject pub = publicBridge.startActivity(componentOrIntent);
            if (pub != null) return pub;
        }
        try {
            String cmd = NativeCore.callString("inspect.engine", "androidStartActivityCmd", componentOrIntent);
            String out = executor.execute(cmd);
            return parseObject(NativeCore.callString("inspect.engine", "androidParseStartActivity", out));
        } catch (Throwable err) {
            return invalidResult("component");
        }
    }

    public JSONObject stopApp(String packageName) {
        try {
            String cmd = NativeCore.callString("inspect.engine", "androidStopAppCmd", packageName);
            String out = executor.execute(cmd);
            return parseObject(NativeCore.callString("inspect.engine", "androidParseStopApp", packageName, out));
        } catch (Throwable err) {
            return invalidResult("package");
        }
    }

    public JSONObject pullPackage(String packageName, File destDir) {
        JSONObject o = new JSONObject();
        try {
            if (!isValidPackageName(packageName) || destDir == null) {
                return invalidResult("package_or_destination");
            }
            String pathLine = executor.execute("pm path " + packageName).trim();
            String sourceApk = NativeCore.callString("inspect.engine", "androidParseResolveApkPath", pathLine);
            if (!sourceApk.isEmpty()) {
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

    public String resolvePackageApkPath(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return "";
        String pkg = packageName.trim();
        if (publicBridge != null) {
            try {
                String pub = publicBridge.resolvePackageApkPath(pkg);
                if (pub != null && !pub.trim().isEmpty()) return pub.trim();
            } catch (Throwable ignored) { }
        }
        String out = executor.execute("pm path " + pkg);
        return NativeCore.callString("inspect.engine", "androidParseResolveApkPath", out);
    }

    private void ensureReadable(File file) {
        if (file != null && file.exists() && !file.canRead()) {
            try {
                executor.execute("chmod a+rx " + shellQuote(file.getAbsolutePath()));
                if (file.getParentFile() != null) {
                    executor.execute("chmod a+rx " + shellQuote(file.getParentFile().getAbsolutePath()));
                }
            } catch (Throwable ignored) { }
        }
    }

    private List<File> materializeDex(File apkOrDexFile) {
        List<File> result = new ArrayList<>();
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return result;
        if (apkOrDexFile.getName().toLowerCase(Locale.ENGLISH).endsWith(".dex")) {
            result.add(apkOrDexFile);
            return result;
        }
        String suffix = ".dexdump_" + Math.abs(apkOrDexFile.getName().hashCode());
        File[] dirs = {
                new File(apkOrDexFile.getAbsoluteFile().getParentFile(), suffix),
                new File(System.getProperty("java.io.tmpdir", "/data/local/tmp"), suffix)
        };
        for (File dir : dirs) {
            try {
                JSONArray paths = parseArray(NativeCore.callString(
                        "inspect.dex", "materializeDexEntries", apkOrDexFile.getAbsolutePath(), dir.getAbsolutePath()));
                for (int i = 0; i < paths.length(); i++) {
                    result.add(new File(paths.getString(i)));
                }
                if (!result.isEmpty()) return result;
            } catch (Throwable ignored) { }
        }
        return result;
    }

    private static JSONObject invalidResult(String field) {
        JSONObject out = new JSONObject();
        try {
            out.put("success", false);
            out.put("error", "INVALID_ARGUMENT: " + field);
        } catch (JSONException ignored) { }
        return out;
    }

    private static JSONObject parseObject(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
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
