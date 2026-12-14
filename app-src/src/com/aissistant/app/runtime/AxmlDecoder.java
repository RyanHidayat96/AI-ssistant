package com.aissistant.app.runtime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Zero-dependency in-process decoder for Android binary XML (AXML) manifests.
 * Safely extracts package identity, versioning, SDK bounds, permissions, and exported
 * components without invoking external {@code aapt}/{@code aapt2} or {@code apktool}.
 */
public final class AxmlDecoder {

    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
    private static final int RES_XML_END_ELEMENT_TYPE = 0x0103;
    private static final int UTF8_FLAG = 0x0100;

    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int TYPE_INT_HEX = 0x11;
    private static final int TYPE_INT_BOOLEAN = 0x12;

    private AxmlDecoder() { }

    public static boolean isBinaryXml(byte[] data) {
        return data != null && data.length >= 8 && readU16(data, 0) == RES_XML_TYPE;
    }

    public static final class ManifestInfo {
        public final String packageName;
        public final String versionName;
        public final int versionCode;
        public final int minSdkVersion;
        public final int targetSdkVersion;
        public final boolean debuggable;
        public final List<String> permissions;
        public final List<String> exportedComponents;
        public final List<String> allComponents;

        public ManifestInfo(String packageName, String versionName, int versionCode,
                            int minSdkVersion, int targetSdkVersion, boolean debuggable,
                            List<String> permissions, List<String> exportedComponents,
                            List<String> allComponents) {
            this.packageName = packageName == null || packageName.isEmpty() ? "unknown" : packageName;
            this.versionName = versionName == null || versionName.isEmpty() ? "1.0" : versionName;
            this.versionCode = versionCode;
            this.minSdkVersion = minSdkVersion;
            this.targetSdkVersion = targetSdkVersion;
            this.debuggable = debuggable;
            this.permissions = permissions != null ? Collections.unmodifiableList(permissions) : Collections.emptyList();
            this.exportedComponents = exportedComponents != null ? Collections.unmodifiableList(exportedComponents) : Collections.emptyList();
            this.allComponents = allComponents != null ? Collections.unmodifiableList(allComponents) : Collections.emptyList();
        }
    }

    public static ManifestInfo decode(byte[] data) {
        if (!isBinaryXml(data)) {
            return new ManifestInfo("unknown", "1.0", 1, 0, 0, false, null, null, null);
        }

        String packageName = "unknown";
        String versionName = "1.0";
        int versionCode = 1;
        int minSdk = 0;
        int targetSdk = 0;
        boolean debuggable = false;
        Set<String> perms = new LinkedHashSet<>();
        Set<String> exported = new LinkedHashSet<>();
        Set<String> allComps = new LinkedHashSet<>();

        String[] pool = new String[0];
        String activeCompTag = "";
        String activeCompName = "";
        Boolean activeCompExported = null;
        boolean activeCompHasIntentFilter = false;

        int pos = readU16(data, 2);
        if (pos < 8) pos = 8;

        while (pos + 8 <= data.length) {
            int type = readU16(data, pos);
            int headerSize = readU16(data, pos + 2);
            int chunkSize = readInt(data, pos + 4);
            if (chunkSize < 8 || pos + chunkSize > data.length) break;

            if (type == RES_STRING_POOL_TYPE && pool.length == 0) {
                pool = decodeStringPool(data, pos, headerSize, chunkSize);
            } else if (type == RES_XML_START_ELEMENT_TYPE && headerSize >= 16) {
                int extOff = pos + headerSize;
                if (extOff + 20 <= pos + chunkSize) {
                    int nameIdx = readInt(data, extOff + 4);
                    String tag = poolStr(pool, nameIdx);
                    int attrStart = readU16(data, extOff + 8);
                    int attrSize = readU16(data, extOff + 10);
                    int attrCount = readU16(data, extOff + 12);

                    String attrNameVal = "";
                    String attrPkgVal = "";
                    String attrVerNameVal = "";
                    Integer attrVerCodeVal = null;
                    Integer attrMinSdkVal = null;
                    Integer attrTargetSdkVal = null;
                    Boolean attrDebuggableVal = null;
                    Boolean attrExportedVal = null;

                    if (attrSize >= 20) {
                        for (int i = 0; i < attrCount; i++) {
                            int aOff = extOff + attrStart + (i * attrSize);
                            if (aOff + 20 > pos + chunkSize) break;
                            int aNameIdx = readInt(data, aOff + 4);
                            int aRawIdx = readInt(data, aOff + 8);
                            int valType = data[aOff + 15] & 0xFF;
                            int valData = readInt(data, aOff + 16);
                            String aName = poolStr(pool, aNameIdx);

                            if ("package".equals(aName)) {
                                attrPkgVal = resolveAttrString(pool, aRawIdx, valType, valData);
                            } else if ("name".equals(aName)) {
                                attrNameVal = resolveAttrString(pool, aRawIdx, valType, valData);
                            } else if ("versionName".equals(aName)) {
                                attrVerNameVal = resolveAttrString(pool, aRawIdx, valType, valData);
                            } else if ("versionCode".equals(aName)) {
                                attrVerCodeVal = resolveAttrInt(pool, aRawIdx, valType, valData);
                            } else if ("minSdkVersion".equals(aName)) {
                                attrMinSdkVal = resolveAttrInt(pool, aRawIdx, valType, valData);
                            } else if ("targetSdkVersion".equals(aName)) {
                                attrTargetSdkVal = resolveAttrInt(pool, aRawIdx, valType, valData);
                            } else if ("debuggable".equals(aName)) {
                                attrDebuggableVal = resolveAttrBool(pool, aRawIdx, valType, valData);
                            } else if ("exported".equals(aName)) {
                                attrExportedVal = resolveAttrBool(pool, aRawIdx, valType, valData);
                            }
                        }
                    }

                    if ("manifest".equals(tag)) {
                        if (!attrPkgVal.isEmpty()) packageName = attrPkgVal;
                        if (!attrVerNameVal.isEmpty()) versionName = attrVerNameVal;
                        if (attrVerCodeVal != null && attrVerCodeVal > 0) versionCode = attrVerCodeVal;
                    } else if ("uses-sdk".equals(tag)) {
                        if (attrMinSdkVal != null && attrMinSdkVal > 0) minSdk = attrMinSdkVal;
                        if (attrTargetSdkVal != null && attrTargetSdkVal > 0) targetSdk = attrTargetSdkVal;
                    } else if ("application".equals(tag)) {
                        if (attrDebuggableVal != null) debuggable = attrDebuggableVal;
                    } else if ("uses-permission".equals(tag) || "uses-permission-sdk-23".equals(tag)) {
                        if (!attrNameVal.isEmpty()) perms.add(attrNameVal);
                    } else if (isComponentTag(tag)) {
                        activeCompTag = tag;
                        activeCompName = normalizeComponentName(packageName, attrNameVal);
                        activeCompExported = attrExportedVal;
                        activeCompHasIntentFilter = false;
                        if (!activeCompName.isEmpty()) {
                            allComps.add(activeCompName);
                            if (Boolean.TRUE.equals(activeCompExported)) {
                                exported.add(activeCompName);
                            }
                        }
                    } else if ("intent-filter".equals(tag) && !activeCompTag.isEmpty()) {
                        activeCompHasIntentFilter = true;
                    }
                }
            } else if (type == RES_XML_END_ELEMENT_TYPE && headerSize >= 16) {
                int extOff = pos + headerSize;
                if (extOff + 8 <= pos + chunkSize) {
                    String tag = poolStr(pool, readInt(data, extOff + 4));
                    if (!activeCompTag.isEmpty() && activeCompTag.equals(tag)) {
                        if (!activeCompName.isEmpty()) {
                            boolean isExp = Boolean.TRUE.equals(activeCompExported)
                                    || (activeCompExported == null && activeCompHasIntentFilter);
                            if (isExp) exported.add(activeCompName);
                        }
                        activeCompTag = "";
                        activeCompName = "";
                        activeCompExported = null;
                        activeCompHasIntentFilter = false;
                    }
                }
            }

            pos += chunkSize;
        }

        return new ManifestInfo(packageName, versionName, versionCode, minSdk, targetSdk, debuggable,
                new ArrayList<>(perms), new ArrayList<>(exported), new ArrayList<>(allComps));
    }

    private static boolean isComponentTag(String tag) {
        return "activity".equals(tag) || "activity-alias".equals(tag)
                || "service".equals(tag) || "receiver".equals(tag) || "provider".equals(tag);
    }

    private static String normalizeComponentName(String pkg, String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.startsWith(".") && pkg != null && !pkg.isEmpty() && !"unknown".equals(pkg)) {
            return pkg + raw;
        }
        return raw;
    }

    private static String[] decodeStringPool(byte[] data, int chunkOff, int headerSize, int chunkSize) {
        if (headerSize < 28 || chunkOff + 28 > chunkOff + chunkSize) return new String[0];
        int stringCount = readInt(data, chunkOff + 8);
        int flags = readInt(data, chunkOff + 16);
        int stringsStart = readInt(data, chunkOff + 20);
        if (stringCount <= 0 || stringCount > 100_000) return new String[0];

        boolean utf8 = (flags & UTF8_FLAG) != 0;
        int offsetsBase = chunkOff + headerSize;
        int poolDataBase = chunkOff + stringsStart;
        int chunkEnd = chunkOff + chunkSize;
        if (poolDataBase > chunkEnd || offsetsBase + (long) stringCount * 4L > chunkEnd) {
            return new String[0];
        }

        String[] pool = new String[stringCount];
        for (int i = 0; i < stringCount; i++) {
            int strOff = readInt(data, offsetsBase + i * 4);
            int p = poolDataBase + strOff;
            if (p < poolDataBase || p >= chunkEnd) {
                pool[i] = "";
                continue;
            }
            if (utf8) {
                // First length is UTF-16 char count (1 or 2 bytes), skipped cleanly
                int c0 = data[p++] & 0xFF;
                if ((c0 & 0x80) != 0 && p < chunkEnd) p++;
                if (p >= chunkEnd) { pool[i] = ""; continue; }
                int byteLen = data[p++] & 0xFF;
                if ((byteLen & 0x80) != 0 && p < chunkEnd) {
                    byteLen = ((byteLen & 0x7F) << 8) | (data[p++] & 0xFF);
                }
                int avail = Math.min(byteLen, chunkEnd - p);
                pool[i] = avail > 0 ? new String(data, p, avail, StandardCharsets.UTF_8) : "";
            } else {
                int charLen = readU16(data, p);
                p += 2;
                if ((charLen & 0x8000) != 0 && p + 2 <= chunkEnd) {
                    charLen = ((charLen & 0x7FFF) << 16) | readU16(data, p);
                    p += 2;
                }
                int byteLen = Math.min(charLen * 2, chunkEnd - p);
                pool[i] = byteLen > 0 ? new String(data, p, byteLen, StandardCharsets.UTF_16LE) : "";
            }
        }
        return pool;
    }

    private static String poolStr(String[] pool, int idx) {
        if (idx < 0 || idx >= pool.length || pool[idx] == null) return "";
        return pool[idx];
    }

    private static String resolveAttrString(String[] pool, int rawIdx, int valType, int valData) {
        if (valType == TYPE_STRING) {
            String s = poolStr(pool, valData);
            if (!s.isEmpty()) return s;
        }
        return rawIdx >= 0 ? poolStr(pool, rawIdx) : "";
    }

    private static Integer resolveAttrInt(String[] pool, int rawIdx, int valType, int valData) {
        if (valType == TYPE_INT_DEC || valType == TYPE_INT_HEX) {
            return valData;
        }
        String raw = rawIdx >= 0 ? poolStr(pool, rawIdx) : "";
        if (!raw.isEmpty()) {
            try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException ignored) { }
        }
        return null;
    }

    private static Boolean resolveAttrBool(String[] pool, int rawIdx, int valType, int valData) {
        if (valType == TYPE_INT_BOOLEAN) {
            return valData != 0;
        }
        String raw = rawIdx >= 0 ? poolStr(pool, rawIdx).trim().toLowerCase(Locale.ROOT) : "";
        if ("true".equals(raw)) return Boolean.TRUE;
        if ("false".equals(raw)) return Boolean.FALSE;
        return null;
    }

    private static int readU16(byte[] data, int off) {
        if (off + 2 > data.length) return 0;
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    private static int readInt(byte[] data, int off) {
        if (off + 4 > data.length) return 0;
        return (data[off] & 0xFF)
                | ((data[off + 1] & 0xFF) << 8)
                | ((data[off + 2] & 0xFF) << 16)
                | ((data[off + 3] & 0xFF) << 24);
    }
}
