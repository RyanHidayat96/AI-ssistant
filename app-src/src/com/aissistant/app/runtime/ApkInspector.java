package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Thin JNI facade delegating APK/AXML inspection, split-APK discovery, and Markdown
 * report formatting to native Rust crate {@code runtime-apk-rs}.
 */
public final class ApkInspector {

    public static final class ApkReport {
        public final String fileName;
        public final long fileSizeBytes;
        public final String sha256;
        public final String packageName;
        public final String versionName;
        public final int versionCode;
        public final int minSdk;
        public final int targetSdk;
        public final boolean debuggable;
        public final boolean signedV1;
        public final Set<String> supportedAbis;
        public final List<String> nativeLibraries;
        public final List<String> declaredPermissions;
        public final List<String> exportedComponents;
        public final List<String> discoveredStrings;

        public ApkReport(String fileName, long fileSizeBytes, String sha256,
                         String packageName, String versionName, int versionCode,
                         boolean debuggable, boolean signedV1,
                         Set<String> supportedAbis, List<String> nativeLibraries,
                         List<String> declaredPermissions, List<String> exportedComponents,
                         List<String> discoveredStrings) {
            this(fileName, fileSizeBytes, sha256, packageName, versionName, versionCode,
                    0, 0, debuggable, signedV1, supportedAbis, nativeLibraries,
                    declaredPermissions, exportedComponents, discoveredStrings);
        }

        public ApkReport(String fileName, long fileSizeBytes, String sha256,
                         String packageName, String versionName, int versionCode,
                         int minSdk, int targetSdk,
                         boolean debuggable, boolean signedV1,
                         Set<String> supportedAbis, List<String> nativeLibraries,
                         List<String> declaredPermissions, List<String> exportedComponents,
                         List<String> discoveredStrings) {
            this.fileName = fileName == null ? "" : fileName;
            this.fileSizeBytes = fileSizeBytes;
            this.sha256 = sha256 == null ? "" : sha256;
            this.packageName = packageName == null ? "unknown" : packageName;
            this.versionName = versionName == null ? "unknown" : versionName;
            this.versionCode = versionCode;
            this.minSdk = minSdk;
            this.targetSdk = targetSdk;
            this.debuggable = debuggable;
            this.signedV1 = signedV1;
            this.supportedAbis = supportedAbis != null ? Collections.unmodifiableSet(supportedAbis) : Collections.emptySet();
            this.nativeLibraries = nativeLibraries != null ? Collections.unmodifiableList(nativeLibraries) : Collections.emptyList();
            this.declaredPermissions = declaredPermissions != null ? Collections.unmodifiableList(declaredPermissions) : Collections.emptyList();
            this.exportedComponents = exportedComponents != null ? Collections.unmodifiableList(exportedComponents) : Collections.emptyList();
            this.discoveredStrings = discoveredStrings != null ? Collections.unmodifiableList(discoveredStrings) : Collections.emptyList();
        }

        public String formatMarkdown() {
            try {
                JSONObject payload = new JSONObject();
                payload.put("file_name", fileName);
                payload.put("file_size_bytes", fileSizeBytes);
                payload.put("sha256", sha256);
                payload.put("package_name", packageName);
                payload.put("version_name", versionName);
                payload.put("version_code", versionCode);
                payload.put("min_sdk", minSdk);
                payload.put("target_sdk", targetSdk);
                payload.put("debuggable", debuggable);
                payload.put("signed_v1", signedV1);
                payload.put("supported_abis", new JSONArray(supportedAbis));
                payload.put("native_libraries", new JSONArray(nativeLibraries));
                payload.put("declared_permissions", new JSONArray(declaredPermissions));
                payload.put("exported_components", new JSONArray(exportedComponents));
                payload.put("discovered_strings", new JSONArray(discoveredStrings));
                return AissistantCoreNative.callString("runtime-apk-rs", "formatMarkdown", payload.toString());
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    private ApkInspector() { }

    public static ApkReport inspect(File apkFile) throws Exception {
        if (apkFile == null || !apkFile.isFile()) {
            throw new IllegalArgumentException("Valid APK file is required");
        }
        String raw = AissistantCoreNative.callString("runtime-apk-rs", "inspectApk", apkFile.getAbsolutePath());
        JSONObject obj = new JSONObject(raw);
        Set<String> abis = new TreeSet<>(jsonArrayToList(obj.optJSONArray("supported_abis")));
        return new ApkReport(
                obj.optString("file_name", apkFile.getName()),
                obj.optLong("file_size_bytes", apkFile.length()),
                obj.optString("sha256", ""),
                obj.optString("package_name", "unknown"),
                obj.optString("version_name", "1.0"),
                obj.optInt("version_code", 1),
                obj.optInt("min_sdk", 0),
                obj.optInt("target_sdk", 0),
                obj.optBoolean("debuggable", false),
                obj.optBoolean("signed_v1", false),
                abis,
                jsonArrayToList(obj.optJSONArray("native_libraries")),
                jsonArrayToList(obj.optJSONArray("declared_permissions")),
                jsonArrayToList(obj.optJSONArray("exported_components")),
                jsonArrayToList(obj.optJSONArray("discovered_strings")));
    }

    /** Discovers sibling split APK paths via native Rust implementation. */
    public static List<File> findSiblingSplitApks(File baseApk) {
        if (baseApk == null) return Collections.emptyList();
        List<String> paths = AissistantCoreNative.callStringList(
                "runtime-apk-rs", "findSiblingSplitApks", baseApk.getAbsolutePath());
        List<File> out = new ArrayList<>(paths.size());
        for (String p : paths) {
            if (p != null && !p.isEmpty()) out.add(new File(p));
        }
        return out;
    }

    private static List<String> jsonArrayToList(JSONArray arr) {
        if (arr == null) return Collections.emptyList();
        List<String> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String item = arr.optString(i, "");
            if (!item.isEmpty()) list.add(item);
        }
        return list;
    }
}
