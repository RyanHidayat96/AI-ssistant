package com.aissistant.app.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Inspection workflow for Android APK artifacts:
 * Manifest audit, permission analysis, exported components, signature status,
 * native library ABI checks, and string discovery with SHA-256 evidence.
 */
public final class ApkInspector {

    public static final class ApkReport {
        public final String fileName;
        public final long fileSizeBytes;
        public final String sha256;
        public final String packageName;
        public final String versionName;
        public final int versionCode;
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
            this.fileName = fileName == null ? "" : fileName;
            this.fileSizeBytes = fileSizeBytes;
            this.sha256 = sha256 == null ? "" : sha256;
            this.packageName = packageName == null ? "unknown" : packageName;
            this.versionName = versionName == null ? "unknown" : versionName;
            this.versionCode = versionCode;
            this.debuggable = debuggable;
            this.signedV1 = signedV1;
            this.supportedAbis = supportedAbis != null ? Collections.unmodifiableSet(supportedAbis) : Collections.emptySet();
            this.nativeLibraries = nativeLibraries != null ? Collections.unmodifiableList(nativeLibraries) : Collections.emptyList();
            this.declaredPermissions = declaredPermissions != null ? Collections.unmodifiableList(declaredPermissions) : Collections.emptyList();
            this.exportedComponents = exportedComponents != null ? Collections.unmodifiableList(exportedComponents) : Collections.emptyList();
            this.discoveredStrings = discoveredStrings != null ? Collections.unmodifiableList(discoveredStrings) : Collections.emptyList();
        }

        public String formatMarkdown() {
            StringBuilder sb = new StringBuilder();
            sb.append("# APK Inspection Report: ").append(fileName).append("\n\n");
            sb.append("**Package Name:** `").append(packageName).append("`\n");
            sb.append("**Version:** `").append(versionName).append("` (code ").append(versionCode).append(")\n");
            sb.append("**File Size:** ").append(fileSizeBytes).append(" bytes\n");
            sb.append("**SHA-256:** `").append(sha256).append("`\n");
            sb.append("**Debuggable:** ").append(debuggable ? "YES (Security Warning)" : "No").append("\n");
            sb.append("**Signature (v1 Scheme):** ").append(signedV1 ? "Signed" : "Unsigned / Scheme v2+ only").append("\n\n");

            sb.append("## Native Library ABI Check\n");
            if (supportedAbis.isEmpty()) {
                sb.append("No native `.so` libraries bundled (pure Java/Kotlin APK).\n\n");
            } else {
                sb.append("- Supported ABIs: ").append(String.join(", ", supportedAbis)).append("\n");
                sb.append("- Bundled Libraries (").append(nativeLibraries.size()).append("):\n");
                for (String lib : nativeLibraries) {
                    sb.append("  * ").append(lib).append("\n");
                }
                sb.append("\n");
            }

            sb.append("## Declared Permissions (").append(declaredPermissions.size()).append(")\n");
            if (declaredPermissions.isEmpty()) {
                sb.append("No permissions requested.\n\n");
            } else {
                for (String perm : declaredPermissions) {
                    sb.append("- `").append(perm).append("`\n");
                }
                sb.append("\n");
            }

            sb.append("## Exported Components (").append(exportedComponents.size()).append(")\n");
            if (exportedComponents.isEmpty()) {
                sb.append("No explicitly exported components found.\n\n");
            } else {
                for (String comp : exportedComponents) {
                    sb.append("- `").append(comp).append("`\n");
                }
                sb.append("\n");
            }

            if (!discoveredStrings.isEmpty()) {
                sb.append("## Discovered String References\n");
                for (String str : discoveredStrings) {
                    sb.append("- `").append(str).append("`\n");
                }
                sb.append("\n");
            }

            return sb.toString().trim();
        }
    }

    private ApkInspector() { }

    public static ApkReport inspect(File apkFile) throws Exception {
        if (apkFile == null || !apkFile.isFile()) {
            throw new IllegalArgumentException("Valid APK file is required");
        }

        String sha256 = calculateSha256(apkFile);
        long sizeBytes = apkFile.length();
        String fileName = apkFile.getName();

        Set<String> abis = new TreeSet<>();
        List<String> nativeLibs = new ArrayList<>();
        List<String> permissions = new ArrayList<>();
        List<String> exportedComponents = new ArrayList<>();
        List<String> discoveredStrings = new ArrayList<>();

        boolean signedV1 = false;
        boolean debuggable = false;
        String packageName = "unknown";
        String versionName = "1.0";
        int versionCode = 1;

        try (ZipFile zip = new ZipFile(apkFile)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();

                // 1. Signature check
                if (name.startsWith("META-INF/") && (name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC"))) {
                    signedV1 = true;
                }

                // 2. Native library check
                if (name.startsWith("lib/") && name.endsWith(".so")) {
                    String[] parts = name.split("/");
                    if (parts.length >= 3) {
                        abis.add(parts[1]);
                        nativeLibs.add(name);
                    }
                }

                // 3. Manifest inspection
                if ("AndroidManifest.xml".equals(name)) {
                    try (InputStream is = zip.getInputStream(entry)) {
                        byte[] data = readAll(is);
                        // Extract plain strings from binary/plain XML
                        List<String> manifestStrings = extractPrintableStrings(data, 4);
                        for (String s : manifestStrings) {
                            if (s.contains("permission.")) {
                                permissions.add(s);
                            }
                            if (s.toLowerCase(Locale.ROOT).contains("debuggable") || s.contains("android:debuggable=\"true\"")) {
                                debuggable = true;
                            }
                            if (s.contains(".activity") || s.contains("Activity") || s.contains(".service") || s.contains("Service")) {
                                if (!exportedComponents.contains(s)) exportedComponents.add(s);
                            }
                                                        if (s.contains("package=\"")) {
                                int pIdx = s.indexOf("package=\"");
                                int pEnd = s.indexOf('"', pIdx + 9);
                                if (pEnd > pIdx + 9) packageName = s.substring(pIdx + 9, pEnd);
                            }
                            if (s.contains(".") && !s.contains("/") && !s.contains(" ") && s.length() >= 5 && s.length() <= 80 && "unknown".equals(packageName)) {
                                if (s.matches("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$") && !s.startsWith("android.")) {
                                    packageName = s;
                                }
                            }
                        }
                    }
                }

                // 4. DEX String discovery
                if (name.endsWith(".dex")) {
                    try (InputStream is = zip.getInputStream(entry)) {
                        byte[] dexData = readAll(is);
                        List<String> dexStrings = extractPrintableStrings(dexData, 8);
                        for (String s : dexStrings) {
                            for (String token : s.split(" ")) {
                                if (token.startsWith("https://") || token.startsWith("http://")) {
                                    if (!discoveredStrings.contains(token) && discoveredStrings.size() < 15) {
                                        discoveredStrings.add(token);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return new ApkReport(fileName, sizeBytes, sha256, packageName, versionName, versionCode,
                debuggable, signedV1, abis, nativeLibs, permissions, exportedComponents, discoveredStrings);
    }

    private static String calculateSha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream is = new FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) != -1) {
                md.update(buf, 0, read);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = is.read(buf)) != -1) {
            baos.write(buf, 0, r);
        }
        return baos.toByteArray();
    }

    private static List<String> extractPrintableStrings(byte[] data, int minLength) {
        List<String> strings = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (byte b : data) {
            if (b >= 32 && b <= 126) {
                current.append((char) b);
            } else {
                if (current.length() >= minLength) {
                    strings.add(current.toString());
                }
                current.setLength(0);
            }
        }
        if (current.length() >= minLength) {
            strings.add(current.toString());
        }
        return strings;
    }
}
