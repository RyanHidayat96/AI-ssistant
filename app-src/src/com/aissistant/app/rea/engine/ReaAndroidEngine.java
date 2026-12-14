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
import java.nio.file.Files;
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
        if (rustanything.AissistantCoreNative.canUseNative(value)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "rea-engine-rs", "isValidPackageName", value);
        }
        return value != null && PACKAGE_NAME.matcher(value.trim()).matches();
    }

    public static boolean isValidProcessTarget(String value) {
        if (rustanything.AissistantCoreNative.canUseNative(value)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "rea-engine-rs", "isValidProcessTarget", value);
        }
        if (value == null) return false;
        String target = value.trim();
        return target.matches("[0-9]+") || isValidPackageName(target);
    }

    public static boolean isValidActivityComponent(String value) {
        if (rustanything.AissistantCoreNative.canUseNative(value)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "rea-engine-rs", "isValidActivityComponent", value);
        }
        if (value == null) return false;
        String component = value.trim();
        int slash = component.indexOf('/');
        if (slash <= 0 || slash != component.lastIndexOf('/') || slash >= component.length() - 1) return false;
        return isValidPackageName(component.substring(0, slash))
                && CLASS_NAME.matcher(component.substring(slash + 1)).matches();
    }

    /** RootShell appends these markers when command delivery or execution fails. */
    public static boolean commandFailed(String output) {
        if (rustanything.AissistantCoreNative.canUseNative(output)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "rea-engine-rs", "commandFailed", output);
        }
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
                if (!"unknown".equals(report.packageName)) {
                    res.put("package_name", report.packageName);
                }
                res.put("apk_path", apkFile.getAbsolutePath());
                res.put("version_name", report.versionName);
                res.put("version_code", report.versionCode);
                res.put("min_sdk", report.minSdk);
                res.put("target_sdk", report.targetSdk);
                res.put("dex_count", DexBytecodeReader.countDexEntries(apkFile));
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

                // Primary path: parse the DEX class_data table in-process. No external binary,
                // no decompiler, works for any APK/multidex layout and any class name.
                JSONObject members = parseClassMembers(apkOrDexFile, desc);
                if (members != null) {
                    found = true;
                    if (members.has("dex_entry")) res.put("dex_entry", members.optString("dex_entry"));
                    if (members.has("superclass")) res.put("superclass", members.optString("superclass"));
                    if (members.has("access_flags")) res.put("access_flags", members.optString("access_flags"));
                    JSONArray m = members.optJSONArray("methods");
                    JSONArray f = members.optJSONArray("fields");
                    if (m != null) methods = m;
                    if (f != null) fields = f;
                }

                // Fallback path: only when in-process DEX inspection could not read classes at all.
                if (members == null && classes.isEmpty() && methods.length() == 0 && fields.length() == 0) {
                    // dexdump cannot read a ZIP/APK directly, so materialize the DEX entries first.
                    File dexDir = new File(apkOrDexFile.getAbsoluteFile().getParentFile(),
                            ".dexdump_" + Math.abs(apkOrDexFile.getName().hashCode()));
                    List<File> dexFiles = materializeDex(apkOrDexFile, dexDir);
                    String dump = "";
                    for (File dex : dexFiles) {
                        String cmd = "D=$(command -v dexdump 2>/dev/null); "
                                + "[ -n \"$D\" ] || { [ -x /apex/com.android.art/bin/dexdump ] && D=/apex/com.android.art/bin/dexdump; }; "
                                + "[ -n \"$D\" ] || exit 0; "
                                + "OUT=$(\"$D\" -f " + shellQuote(dex.getAbsolutePath()) + " 2>/dev/null); "
                                + "echo \"$OUT\" | grep -q \"Class descriptor  : '\" + desc + \"'\" || exit 0; "
                                + "echo \"$OUT\" | awk '/Class descriptor  : '" + desc + "'/{p=1;print;next} "
                                + "/Class descriptor  : /{if(p) exit} p'";
                        String part = executor.execute(cmd);
                        if (part != null && part.contains("Class descriptor")) { dump = part; break; }
                    }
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
            }
            if (found && !res.has("dex_entry")) {
                String dexEntry = DexBytecodeReader.findClassDexEntry(apkOrDexFile, normClass);
                if (!dexEntry.isEmpty()) res.put("dex_entry", dexEntry);
            }
            res.put("found", found);
            res.put("methods", methods);
            res.put("fields", fields);
            res.put("source_artifact", apkOrDexFile == null ? "" : apkOrDexFile.getAbsolutePath());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Parses a class's fields and methods directly from the DEX class_data table, in-process.
     * Streams one DEX entry at a time via {@link DexBytecodeReader}.
     */
    private JSONObject parseClassMembers(File apkOrDexFile, final String desc) {
        if (apkOrDexFile == null || !apkOrDexFile.exists() || desc == null || desc.isEmpty()) return null;
        final JSONObject[] holder = new JSONObject[1];
        DexBytecodeReader.forEachDex(apkOrDexFile, new DexBytecodeReader.DexVisitor() {
            @Override public boolean visit(String entry, byte[] dex) {
                JSONObject parsed = parseClassMembersInDex(dex, desc);
                if (parsed != null) {
                    try { parsed.put("dex_entry", entry); } catch (JSONException ignored) { }
                    holder[0] = parsed;
                    return false;
                }
                return true;
            }
        });
        return holder[0];
    }

    /** One DEX blob: locate {@code desc} in the class_defs table and decode its class_data. */
    private JSONObject parseClassMembersInDex(byte[] dex, String desc) {
        if (dex == null || dex.length < 112) return null;
        if (dex[0] != 0x64 || dex[1] != 0x65 || dex[2] != 0x78 || dex[3] != 0x0a) return null;

        int stringIdsSize = readInt(dex, 56);
        int stringIdsOff = readInt(dex, 60);
        int typeIdsSize = readInt(dex, 64);
        int typeIdsOff = readInt(dex, 68);
        int protoIdsOff = readInt(dex, 76);
        int fieldIdsOff = readInt(dex, 84);
        int methodIdsOff = readInt(dex, 92);
        int classDefsSize = readInt(dex, 96);
        int classDefsOff = readInt(dex, 100);

        for (int i = 0; i < classDefsSize; i++) {
            int defPos = classDefsOff + (i * 32);
            if (defPos + 32 > dex.length) return null;
            int classIdx = readInt(dex, defPos);
            if (classIdx < 0 || classIdx >= typeIdsSize) continue;
            String className = typeDescriptor(dex, typeIdsOff, classIdx, stringIdsOff, stringIdsSize);
            if (!desc.equals(className)) continue;

            JSONObject out = new JSONObject();
            try {
                out.put("class_name", desc);
                int accessFlags = readInt(dex, defPos + 4);
                int superIdx = readInt(dex, defPos + 8);
                out.put("access_flags", "0x" + Integer.toHexString(accessFlags));
                if (superIdx >= 0 && superIdx < typeIdsSize) {
                    out.put("superclass", typeDescriptor(dex, typeIdsOff, superIdx, stringIdsOff, stringIdsSize));
                }
                int classDataOff = readInt(dex, defPos + 24);
                JSONArray methods = new JSONArray();
                JSONArray fields = new JSONArray();
                if (classDataOff > 0 && classDataOff < dex.length) {
                    int[] pos = new int[]{classDataOff};
                    int staticFields = uleb(dex, pos);
                    int instanceFields = uleb(dex, pos);
                    int directMethods = uleb(dex, pos);
                    int virtualMethods = uleb(dex, pos);

                    int fieldIdx = 0;
                    for (int f = 0; f < staticFields + instanceFields; f++) {
                        fieldIdx += uleb(dex, pos);
                        int flags = uleb(dex, pos);
                        JSONObject item = fieldEntry(dex, fieldIdsOff, fieldIdx, stringIdsOff,
                                stringIdsSize, typeIdsOff, typeIdsSize);
                        if (item != null) {
                            item.put("access", "0x" + Integer.toHexString(flags));
                            fields.put(item);
                        }
                    }

                    int methodIdx = 0;
                    for (int m = 0; m < directMethods + virtualMethods; m++) {
                        methodIdx += uleb(dex, pos);
                        int flags = uleb(dex, pos);
                        uleb(dex, pos);   // code_off
                        JSONObject item = methodEntry(dex, methodIdsOff, methodIdx, stringIdsOff,
                                stringIdsSize, typeIdsOff, typeIdsSize, protoIdsOff);
                        if (item != null) {
                            item.put("access", "0x" + Integer.toHexString(flags));
                            item.put("is_native", (flags & 0x0100) != 0);
                            methods.put(item);
                        }
                    }
                }
                out.put("methods", methods);
                out.put("fields", fields);
            } catch (Throwable error) {
                return null;
            }
            return out;
        }
        return null;
    }

    private String typeDescriptor(byte[] dex, int typeIdsOff, int typeIdx,
                                  int stringIdsOff, int stringIdsSize) {
        int pos = typeIdsOff + (typeIdx * 4);
        if (pos + 4 > dex.length) return "";
        return readStringById(dex, readInt(dex, pos), stringIdsOff, stringIdsSize);
    }

    /** field_ids_item: class_idx u16, type_idx u16, name_idx u32. */
    private JSONObject fieldEntry(byte[] dex, int fieldIdsOff, int fieldIdx,
                                  int stringIdsOff, int stringIdsSize,
                                  int typeIdsOff, int typeIdsSize) {
        int pos = fieldIdsOff + (fieldIdx * 8);
        if (pos + 8 > dex.length) return null;
        int typeIdx = ((dex[pos + 2] & 0xFF) | ((dex[pos + 3] & 0xFF) << 8));
        int nameIdx = readInt(dex, pos + 4);
        try {
            JSONObject item = new JSONObject();
            item.put("name", readStringById(dex, nameIdx, stringIdsOff, stringIdsSize));
            item.put("type", typeDescriptor(dex, typeIdsOff, typeIdx, stringIdsOff, stringIdsSize));
            return item;
        } catch (JSONException error) {
            return null;
        }
    }

    /** method_ids_item: class_idx u16, proto_idx u16, name_idx u32. */
    private JSONObject methodEntry(byte[] dex, int methodIdsOff, int methodIdx,
                                   int stringIdsOff, int stringIdsSize,
                                   int typeIdsOff, int typeIdsSize, int protoIdsOff) {
        int pos = methodIdsOff + (methodIdx * 8);
        if (pos + 8 > dex.length) return null;
        int protoIdx = ((dex[pos + 2] & 0xFF) | ((dex[pos + 3] & 0xFF) << 8));
        int nameIdx = readInt(dex, pos + 4);
        try {
            JSONObject item = new JSONObject();
            item.put("name", readStringById(dex, nameIdx, stringIdsOff, stringIdsSize));
            item.put("signature", protoSignature(dex, protoIdsOff, protoIdx, typeIdsOff,
                    typeIdsSize, stringIdsOff, stringIdsSize));
            return item;
        } catch (JSONException error) {
            return null;
        }
    }

    /** proto_ids_item: shorty_idx u32, return_type_idx u32, parameters_off u32. */
    private String protoSignature(byte[] dex, int protoIdsOff, int protoIdx, int typeIdsOff,
                                  int typeIdsSize, int stringIdsOff, int stringIdsSize) {
        int pos = protoIdsOff + (protoIdx * 12);
        if (pos + 12 > dex.length) return "";
        int returnTypeIdx = readInt(dex, pos + 4);
        int paramsOff = readInt(dex, pos + 8);
        StringBuilder sig = new StringBuilder("(");
        if (paramsOff > 0 && paramsOff + 4 <= dex.length) {
            int count = readInt(dex, paramsOff);
            for (int i = 0; i < count; i++) {
                int tPos = paramsOff + 4 + (i * 2);
                if (tPos + 2 > dex.length) break;
                int typeIdx = ((dex[tPos] & 0xFF) | ((dex[tPos + 1] & 0xFF) << 8));
                sig.append(typeDescriptor(dex, typeIdsOff, typeIdx, stringIdsOff, stringIdsSize));
            }
        }
        sig.append(")");
        sig.append(typeDescriptor(dex, typeIdsOff, returnTypeIdx, stringIdsOff, stringIdsSize));
        return sig.toString();
    }

    /** ULEB128 at {@code pos[0]}, advancing it past the value. */
    private static int uleb(byte[] dex, int[] pos) {
        int result = 0;
        int shift = 0;
        int p = pos[0];
        while (p < dex.length) {
            int b = dex[p++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) break;
        }
        pos[0] = p;
        return result;
    }

    /**
     * Inspects one method body of a class in-process via {@link DexBytecodeReader}, returning
     * decoded Dalvik instructions, callees, referenced fields, and string literals without
     * requiring an external JVM/JADX binary (falls back to ART {@code dexdump -d} only if empty).
     */
    public JSONObject inspectMethod(File apkOrDexFile, String className, String methodName) {
        JSONObject res = new JSONObject();
        try {
            String normClass = className == null ? "" : className.trim();
            String normMethod = methodName == null ? "" : methodName.trim();
            res.put("class_name", normClass);
            res.put("method_name", normMethod);

            JSONObject inProc = DexBytecodeReader.disassembleMethod(apkOrDexFile, normClass, normMethod);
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
                File dexDir = new File(apkOrDexFile.getAbsoluteFile().getParentFile(),
                        ".dexdump_" + Math.abs(apkOrDexFile.getName().hashCode()));
                List<File> dexFiles = materializeDex(apkOrDexFile, dexDir);
                for (File dex : dexFiles) {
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

    /**
     * Traces bytecode caller xrefs and string occurrences across the APK/DEX.
     */
    public JSONObject traceReferences(File apkOrDexFile, String query) {
        JSONObject res = new JSONObject();
        try {
            res.put("query", query == null ? "" : query);
            JSONArray callers = DexBytecodeReader.traceMethodOrClassReferences(apkOrDexFile, query, 40);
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

    /**
     * Extracts classes, high-level component graph, and native JNI bindings from the APK.
     */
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
                JSONArray comps = new JSONArray();
                for (String c : report.exportedComponents) comps.put(c);
                graph.put("components", comps);

                JSONArray perms = new JSONArray();
                for (String p : report.declaredPermissions) perms.put(p);
                graph.put("permissions", perms);
                graph.put("native_libraries", new JSONArray(report.nativeLibraries));
                graph.put("jni_bindings", DexBytecodeReader.discoverJniBindings(apkFile, 30));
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
     * Extracts every {@code classes*.dex} entry from an APK into a cache directory so that
     * {@code dexdump} (which cannot read a ZIP archive) can inspect them. Generic for any APK
     * layout: the entry names come from the archive itself, never from a hardcoded list.
     */
    private List<File> materializeDex(File apkOrDexFile, File dexDir) {
        List<File> result = new ArrayList<>();
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return result;
        String name = apkOrDexFile.getName().toLowerCase(Locale.ENGLISH);
        if (name.endsWith(".dex")) { result.add(apkOrDexFile); return result; }
        if (!name.endsWith(".apk") && !name.endsWith(".zip")) return result;

        // The workspace is often root-owned, so a write there can fail. Try the sibling cache
        // first, then the process temp dir (always writable by this app).
        List<File> candidates = new ArrayList<>();
        candidates.add(dexDir);
        String tmp = System.getProperty("java.io.tmpdir");
        if (tmp != null && !tmp.isEmpty()) candidates.add(new File(tmp, dexDir.getName()));

        for (File dir : candidates) {
            try {
                if (!dir.exists() && !dir.mkdirs()) continue;
                if (!dir.canWrite()) continue;
                List<File> extracted = new ArrayList<>();
                try (ZipFile zf = new ZipFile(apkOrDexFile)) {
                    for (ZipEntry ze : Collections.list(zf.entries())) {
                        String entry = ze.getName();
                        if (!entry.endsWith(".dex") || entry.contains("/")) continue;
                        File out = new File(dir, entry);
                        if (!out.exists() || out.length() != ze.getSize()) {
                            try (InputStream is = zf.getInputStream(ze);
                                 FileOutputStream os = new FileOutputStream(out)) {
                                byte[] buf = new byte[8192];
                                int r;
                                while ((r = is.read(buf)) != -1) os.write(buf, 0, r);
                            }
                        }
                        extracted.add(out);
                    }
                }
                if (!extracted.isEmpty()) return extracted;
            } catch (Throwable ignored) { }
        }
        return result;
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

            // ---- 1. Every type descriptor in the type table (covers all classes, nested or not) ----
            int typeIdsSize = readInt(bytes, 64);      // type_ids_size
            int typeIdsOff = readInt(bytes, 68);       // type_ids_off
            for (int i = 0; i < typeIdsSize; i++) {
                int idPos = typeIdsOff + (i * 4);
                if (idPos + 4 > bytes.length) break;
                int strIdx = readInt(bytes, idPos);
                String s = readStringById(bytes, strIdx);
                if (s.startsWith("L") && s.endsWith(";") && s.contains("/")) {
                    outClasses.add(s.substring(1, s.length() - 1).replace('/', '.'));
                }
            }

            // ---- 2. Class definition table (also yields descriptors not referenced as types) ----
            int classDefsSize = readInt(bytes, 96);    // class_defs_size
            int classDefsOff = readInt(bytes, 100);    // class_defs_off
            for (int i = 0; i < classDefsSize; i++) {
                int defPos = classDefsOff + (i * 32);
                if (defPos + 4 > bytes.length) break;
                int classIdx = readInt(bytes, defPos);
                int idPos = typeIdsOff + (classIdx * 4);
                if (idPos + 4 > bytes.length) continue;
                int strIdx = readInt(bytes, idPos);
                String s = readStringById(bytes, strIdx);
                if (s.startsWith("L") && s.endsWith(";")) {
                    outClasses.add(s.substring(1, s.length() - 1).replace('/', '.'));
                }
            }

            // ---- 3. Fallback for malformed/short tables: literal descriptors in the string pool ----
            if (outClasses.isEmpty()) {
                int stringIdsSize = readInt(bytes, 56);
                int stringIdsOff = readInt(bytes, 60);
                for (int i = 0; i < stringIdsSize; i++) {
                    int offPos = stringIdsOff + (i * 4);
                    if (offPos + 4 > bytes.length) break;
                    int strDataOff = readInt(bytes, offPos);
                    String s = readMutf8(bytes, strDataOff);
                    if (s.startsWith("L") && s.endsWith(";") && s.contains("/")) {
                        outClasses.add(s.substring(1, s.length() - 1).replace('/', '.'));
                    }
                }
            }
        } catch (Throwable ignored) { }
    }

    /** Resolves a string_data_item index through string_ids without scanning the whole pool. */
    private String readStringById(byte[] data, int stringIdx) {
        return readStringById(data, stringIdx, readInt(data, 60), readInt(data, 56));
    }

    private String readStringById(byte[] data, int stringIdx, int stringIdsOff, int stringIdsSize) {
        if (stringIdx < 0 || stringIdx >= stringIdsSize) return "";
        int offPos = stringIdsOff + (stringIdx * 4);
        if (offPos + 4 > data.length) return "";
        return readMutf8(data, readInt(data, offPos));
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
