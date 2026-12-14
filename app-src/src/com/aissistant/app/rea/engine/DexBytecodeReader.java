package com.aissistant.app.rea.engine;

import com.aissistant.app.runtime.ApkInspector;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-Java, streaming in-process Dalvik DEX bytecode reader, caller cross-reference tracer,
 * and JNI native-binding mapper. Streams one {@code classes*.dex} blob at a time so multi-DEX
 * APKs (&gt;100 MB) inspect within tight mobile RAM budgets without external {@code java}/{@code jadx}.
 */
public final class DexBytecodeReader {

    private static final int ACC_NATIVE = 0x0100;
    private static final int MAX_METHOD_INSNS = 160;
    private static final int MAX_ELF_BYTES = 6 * 1024 * 1024;
    private static final int MAX_SO_SCAN = 12;

    /** Standard Dalvik instruction width table (in 16-bit code units) for opcodes 0x00..0xFF. */
    private static final int[] OP_WIDTH = buildWidthTable();

    private DexBytecodeReader() { }

    public interface DexVisitor {
        /** Return false to stop scanning further DEX files. */
        boolean visit(String dexEntry, byte[] dex);
    }

    /** Streams each DEX entry in an APK/ZIP (or a standalone .dex file) one at a time. */
    public static void forEachDex(File apkOrDexFile, DexVisitor visitor) {
        if (apkOrDexFile == null || !apkOrDexFile.exists() || visitor == null) return;
        String low = apkOrDexFile.getName().toLowerCase(Locale.ENGLISH);
        try {
            if (low.endsWith(".dex")) {
                byte[] dex = Files.readAllBytes(apkOrDexFile.toPath());
                visitor.visit(apkOrDexFile.getName(), dex);
            } else if (low.endsWith(".apk") || low.endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(apkOrDexFile)) {
                    List<String> dexNames = new ArrayList<>();
                    for (ZipEntry ze : Collections.list(zf.entries())) {
                        String n = ze.getName();
                        if (n.endsWith(".dex") && !n.contains("/")) dexNames.add(n);
                    }
                    Collections.sort(dexNames);
                    for (String name : dexNames) {
                        ZipEntry ze = zf.getEntry(name);
                        if (ze == null) continue;
                        try (InputStream is = zf.getInputStream(ze)) {
                            byte[] dex = readAll(is);
                            if (!visitor.visit(name, dex)) break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
    }

    public static int countDexEntries(File apkOrDexFile) {
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return 0;
        String low = apkOrDexFile.getName().toLowerCase(Locale.ENGLISH);
        if (low.endsWith(".dex")) return 1;
        if (!(low.endsWith(".apk") || low.endsWith(".zip"))) return 0;
        int count = 0;
        try (ZipFile zf = new ZipFile(apkOrDexFile)) {
            for (ZipEntry ze : Collections.list(zf.entries())) {
                String n = ze.getName();
                if (n.endsWith(".dex") && !n.contains("/")) count++;
            }
        } catch (Throwable ignored) { }
        return count;
    }

    /** Returns the ZIP entry name (e.g. "classes9.dex") holding {@code classDesc}, or empty string. */
    public static String findClassDexEntry(File apkOrDexFile, final String className) {
        final String desc = normalizeDescriptor(className);
        if (desc.isEmpty()) return "";
        final String[] found = new String[]{""};
        forEachDex(apkOrDexFile, new DexVisitor() {
            @Override public boolean visit(String entry, byte[] dex) {
                if (findClassDefOffset(dex, desc) >= 0) {
                    found[0] = entry;
                    return false;
                }
                return true;
            }
        });
        return found[0];
    }

    /** Disassembles one named method inside {@code className} completely in-process. */
    public static JSONObject disassembleMethod(File apkOrDexFile, final String className, final String methodName) {
        final JSONObject res = new JSONObject();
        final String desc = normalizeDescriptor(className);
        final String targetMethod = methodName == null ? "" : methodName.trim();
        if (apkOrDexFile == null || !apkOrDexFile.exists() || desc.isEmpty() || targetMethod.isEmpty()) {
            return res;
        }
        forEachDex(apkOrDexFile, new DexVisitor() {
            @Override public boolean visit(String entry, byte[] dex) {
                if (!isValidDex(dex)) return true;
                int defOff = findClassDefOffset(dex, desc);
                if (defOff < 0) return true;
                DexHeader h = DexHeader.parse(dex);
                int classDataOff = readInt(dex, defOff + 24);
                if (classDataOff <= 0 || classDataOff >= dex.length) return false;
                int[] pos = new int[]{classDataOff};
                int staticFields = uleb(dex, pos);
                int instanceFields = uleb(dex, pos);
                int directMethods = uleb(dex, pos);
                int virtualMethods = uleb(dex, pos);
                for (int f = 0; f < staticFields + instanceFields; f++) {
                    uleb(dex, pos);
                    uleb(dex, pos);
                }

                StringBuilder allBytecode = new StringBuilder();
                Set<String> callees = new LinkedHashSet<>();
                Set<String> fields = new LinkedHashSet<>();
                Set<String> strings = new LinkedHashSet<>();
                JSONArray matchedMethods = new JSONArray();
                boolean anyFound = false;
                boolean anyNative = false;
                int lastRegisters = 0;

                int methodIdx = 0;
                for (int m = 0; m < directMethods + virtualMethods; m++) {
                    methodIdx += uleb(dex, pos);
                    int flags = uleb(dex, pos);
                    int codeOff = uleb(dex, pos);
                    String mName = methodName(dex, h, methodIdx);
                    if (!targetMethod.equals(mName)) continue;

                    anyFound = true;
                    boolean isNative = (flags & ACC_NATIVE) != 0;
                    if (isNative) anyNative = true;
                    String sig = methodSignature(dex, h, methodIdx);

                    try {
                        JSONObject item = new JSONObject();
                        item.put("name", mName);
                        item.put("signature", sig);
                        item.put("access", "0x" + Integer.toHexString(flags));
                        item.put("is_native", isNative);
                        matchedMethods.put(item);
                    } catch (Throwable ignored) { }

                    allBytecode.append(".method 0x").append(Integer.toHexString(flags))
                            .append(" ").append(mName).append(sig).append("\n");
                    if (codeOff > 0 && codeOff + 16 <= dex.length) {
                        int regs = readU16(dex, codeOff);
                        lastRegisters = regs;
                        int ins = readU16(dex, codeOff + 2);
                        int insnsSize = readInt(dex, codeOff + 12);
                        allBytecode.append("    .registers ").append(regs)
                                .append(" (ins=").append(ins).append(", units=").append(insnsSize).append(")\n");
                        decodeCodeItem(dex, h, codeOff + 16, insnsSize,
                                allBytecode, callees, fields, strings, MAX_METHOD_INSNS);
                    } else if (isNative) {
                        allBytecode.append("    # ACC_NATIVE (implemented in JNI .so library)\n");
                    } else {
                        allBytecode.append("    # no code_item (abstract/interface)\n");
                    }
                    allBytecode.append(".end method\n\n");
                }

                if (anyFound) {
                    try {
                        res.put("found", true);
                        res.put("dex_entry", entry);
                        res.put("methods", matchedMethods);
                        res.put("registers", lastRegisters);
                        res.put("is_native", anyNative);
                        res.put("bytecode", allBytecode.toString().trim());
                        res.put("callees", new JSONArray(callees));
                        res.put("fields_used", new JSONArray(fields));
                        res.put("strings_used", new JSONArray(strings));
                    } catch (Throwable ignored) { }
                }
                return false;
            }
        });
        return res;
    }

    /**
     * Traces actual caller instructions across multidex referencing a class, method, field, or string.
     * Pre-filters each DEX table before scanning code_items so 100MB+ APKs run quickly.
     */
    public static JSONArray traceMethodOrClassReferences(File apkOrDexFile, String query, int limit) {
        final JSONArray callers = new JSONArray();
        final int max = limit <= 0 ? 40 : Math.min(limit, 120);
        if (apkOrDexFile == null || !apkOrDexFile.exists() || query == null || query.trim().isEmpty()) {
            return callers;
        }
        final String qLow = query.trim().toLowerCase(Locale.ENGLISH);
        final String qSlash = qLow.replace('.', '/');

        forEachDex(apkOrDexFile, new DexVisitor() {
            @Override public boolean visit(String entry, byte[] dex) {
                if (callers.length() >= max || !isValidDex(dex)) return callers.length() < max;
                DexHeader h = DexHeader.parse(dex);

                Map<Integer, String> hitMethods = new HashMap<>();
                for (int i = 0; i < h.methodIdsSize; i++) {
                    String mFull = formatMethodRef(dex, h, i);
                    String low = mFull.toLowerCase(Locale.ENGLISH);
                    if (low.contains(qLow) || low.contains(qSlash)) {
                        hitMethods.put(i, mFull);
                    }
                }
                Map<Integer, String> hitFields = new HashMap<>();
                for (int i = 0; i < h.fieldIdsSize; i++) {
                    String fFull = formatFieldRef(dex, h, i);
                    String low = fFull.toLowerCase(Locale.ENGLISH);
                    if (low.contains(qLow) || low.contains(qSlash)) {
                        hitFields.put(i, fFull);
                    }
                }
                Map<Integer, String> hitStrings = new HashMap<>();
                for (int i = 0; i < h.stringIdsSize; i++) {
                    String s = readStringById(dex, i, h.stringIdsOff, h.stringIdsSize);
                    String low = s.toLowerCase(Locale.ENGLISH);
                    if (low.contains(qLow) || (!qSlash.equals(qLow) && low.contains(qSlash))) {
                        hitStrings.put(i, s);
                    }
                }

                // Fast exit when this DEX has zero matching symbols or strings
                if (hitMethods.isEmpty() && hitFields.isEmpty() && hitStrings.isEmpty()) {
                    return true;
                }

                for (int c = 0; c < h.classDefsSize && callers.length() < max; c++) {
                    int defOff = h.classDefsOff + (c * 32);
                    if (defOff + 32 > dex.length) break;
                    int classDataOff = readInt(dex, defOff + 24);
                    if (classDataOff <= 0 || classDataOff >= dex.length) continue;
                    String callerClass = typeDescriptor(dex, h.typeIdsOff, readInt(dex, defOff), h.stringIdsOff, h.stringIdsSize);

                    int[] pos = new int[]{classDataOff};
                    int sf = uleb(dex, pos);
                    int inf = uleb(dex, pos);
                    int dm = uleb(dex, pos);
                    int vm = uleb(dex, pos);
                    for (int f = 0; f < sf + inf; f++) {
                        uleb(dex, pos);
                        uleb(dex, pos);
                    }
                    int methodIdx = 0;
                    for (int m = 0; m < dm + vm && callers.length() < max; m++) {
                        methodIdx += uleb(dex, pos);
                        uleb(dex, pos); // flags
                        int codeOff = uleb(dex, pos);
                        if (codeOff <= 0 || codeOff + 16 > dex.length) continue;
                        int insnsSize = readInt(dex, codeOff + 12);
                        String callerMethod = methodName(dex, h, methodIdx);
                        String callerSig = methodSignature(dex, h, methodIdx);
                        scanMethodForXrefs(dex, codeOff + 16, insnsSize, entry,
                                callerClass, callerMethod, callerSig,
                                hitMethods, hitFields, hitStrings, callers, max);
                    }
                }
                return callers.length() < max;
            }
        });
        return callers;
    }

    /** Discovers native JNI methods in DEX + exported {@code Java_*}/{@code JNI_OnLoad} symbols in APK/split .so libs. */
    public static JSONObject discoverJniBindings(File apkOrDexFile, int limit) {
        final JSONObject out = new JSONObject();
        final JSONArray nativeMethods = new JSONArray();
        final JSONArray jniSymbols = new JSONArray();
        final JSONArray nativeLibs = new JSONArray();
        final int max = limit <= 0 ? 30 : Math.min(limit, 100);
        if (apkOrDexFile == null || !apkOrDexFile.exists()) return out;

        forEachDex(apkOrDexFile, new DexVisitor() {
            @Override public boolean visit(String entry, byte[] dex) {
                if (nativeMethods.length() >= max || !isValidDex(dex)) return nativeMethods.length() < max;
                DexHeader h = DexHeader.parse(dex);
                for (int c = 0; c < h.classDefsSize && nativeMethods.length() < max; c++) {
                    int defOff = h.classDefsOff + (c * 32);
                    if (defOff + 32 > dex.length) break;
                    int classDataOff = readInt(dex, defOff + 24);
                    if (classDataOff <= 0 || classDataOff >= dex.length) continue;
                    String clsDesc = typeDescriptor(dex, h.typeIdsOff, readInt(dex, defOff), h.stringIdsOff, h.stringIdsSize);
                    int[] pos = new int[]{classDataOff};
                    int sf = uleb(dex, pos);
                    int inf = uleb(dex, pos);
                    int dm = uleb(dex, pos);
                    int vm = uleb(dex, pos);
                    for (int f = 0; f < sf + inf; f++) {
                        uleb(dex, pos);
                        uleb(dex, pos);
                    }
                    int methodIdx = 0;
                    for (int m = 0; m < dm + vm && nativeMethods.length() < max; m++) {
                        methodIdx += uleb(dex, pos);
                        int flags = uleb(dex, pos);
                        uleb(dex, pos);
                        if ((flags & ACC_NATIVE) == 0) continue;
                        String mName = methodName(dex, h, methodIdx);
                        String sig = methodSignature(dex, h, methodIdx);
                        try {
                            JSONObject item = new JSONObject();
                            item.put("class_name", descriptorToDot(clsDesc));
                            item.put("method_name", mName);
                            item.put("signature", sig);
                            item.put("expected_jni_symbol", toJniMangledName(clsDesc, mName));
                            item.put("dex_entry", entry);
                            nativeMethods.put(item);
                        } catch (Throwable ignored) { }
                    }
                }
                return nativeMethods.length() < max;
            }
        });

        List<File> containers = new ArrayList<>();
        String low = apkOrDexFile.getName().toLowerCase(Locale.ENGLISH);
        if (low.endsWith(".apk") || low.endsWith(".zip")) {
            containers.add(apkOrDexFile);
            containers.addAll(ApkInspector.findSiblingSplitApks(apkOrDexFile));
        }
        int soScanned = 0;
        for (File container : containers) {
            if (soScanned >= MAX_SO_SCAN) break;
            try (ZipFile zf = new ZipFile(container)) {
                for (ZipEntry ze : Collections.list(zf.entries())) {
                    if (soScanned >= MAX_SO_SCAN) break;
                    String name = ze.getName();
                    if (!(name.startsWith("lib/") && name.endsWith(".so"))) continue;
                    nativeLibs.put(container.getName() + ":" + name);
                    soScanned++;
                    try (InputStream is = zf.getInputStream(ze)) {
                        byte[] elf = readBounded(is, MAX_ELF_BYTES);
                        Set<String> exports = scanJniExportStrings(elf);
                        if (!exports.isEmpty()) {
                            JSONObject libObj = new JSONObject();
                            libObj.put("library", name);
                            libObj.put("container", container.getName());
                            JSONArray symArr = new JSONArray();
                            int sc = 0;
                            for (String s : exports) {
                                symArr.put(s);
                                if (++sc >= 25) break;
                            }
                            libObj.put("jni_symbols", symArr);
                            jniSymbols.put(libObj);
                        }
                    } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) { }
        }

        try {
            out.put("native_methods", nativeMethods);
            out.put("native_method_count", nativeMethods.length());
            out.put("native_libraries", nativeLibs);
            out.put("matched_so_exports", jniSymbols);
        } catch (Throwable ignored) { }
        return out;
    }

    private static void decodeCodeItem(byte[] dex, DexHeader h, int insnsStart, int insnsUnits,
                                       StringBuilder out, Set<String> callees, Set<String> fields,
                                       Set<String> strings, int maxInsns) {
        int endOff = Math.min(dex.length, insnsStart + insnsUnits * 2);
        int pc = 0;
        int decoded = 0;
        while (pc < insnsUnits && insnsStart + pc * 2 + 2 <= endOff && decoded < maxInsns) {
            int off = insnsStart + pc * 2;
            int unit0 = readU16(dex, off);
            int op = unit0 & 0xFF;
            int width = instructionWidth(dex, off, unit0, insnsUnits - pc);
            if (width <= 0 || pc + width > insnsUnits) break;

            int vA = (unit0 >> 8) & 0x0F;
            int vB = (unit0 >> 12) & 0x0F;
            int vAA = (unit0 >> 8) & 0xFF;

            String mnem = opcodeMnemonic(op);
            String detail;

            if (op == 0x12) {
                int lit = (vB << 28) >> 28;
                detail = "v" + vA + ", " + lit;
            } else if (op == 0x13 && width >= 2) {
                short lit = (short) readU16(dex, off + 2);
                detail = "v" + vAA + ", " + lit;
            } else if ((op == 0x14 || op == 0x15 || op == 0x16 || op == 0x19) && width >= 2) {
                int val = width >= 3 ? readInt(dex, off + 2) : (short) readU16(dex, off + 2);
                detail = "v" + vAA + ", 0x" + Integer.toHexString(val);
            } else if (op == 0x1a && width >= 2) {
                int strIdx = readU16(dex, off + 2);
                String s = readStringById(dex, strIdx, h.stringIdsOff, h.stringIdsSize);
                if (strings.size() < 30) strings.add(s);
                detail = "v" + vAA + ", \"" + truncate(s, 90) + "\"";
            } else if (op == 0x1b && width >= 3) {
                int strIdx = readInt(dex, off + 2);
                String s = readStringById(dex, strIdx, h.stringIdsOff, h.stringIdsSize);
                if (strings.size() < 30) strings.add(s);
                detail = "v" + vAA + ", \"" + truncate(s, 90) + "\"";
            } else if ((op == 0x1c || op == 0x1f || op == 0x22) && width >= 2) {
                int typeIdx = readU16(dex, off + 2);
                detail = "v" + vAA + ", " + typeDescriptor(dex, h.typeIdsOff, typeIdx, h.stringIdsOff, h.stringIdsSize);
            } else if (op >= 0x52 && op <= 0x6d && width >= 2) {
                int fldIdx = readU16(dex, off + 2);
                String ref = formatFieldRef(dex, h, fldIdx);
                if (fields.size() < 30) fields.add(ref);
                detail = (op >= 0x60 ? "v" + vAA : "v" + vA + ", v" + vB) + ", " + ref;
            } else if (((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) && width >= 3) {
                int mIdx = readU16(dex, off + 2);
                String ref = formatMethodRef(dex, h, mIdx);
                if (callees.size() < 40) callees.add(ref);
                detail = formatInvokeArgs(dex, off, op, unit0) + ", " + ref;
            } else if (op >= 0x32 && op <= 0x3d && width >= 2) {
                int rel = (short) readU16(dex, off + 2);
                detail = (op <= 0x37 ? "v" + vA + ", v" + vB : "v" + vAA) + ", -> +0x" + Integer.toHexString(pc + rel);
            } else if (op >= 0x28 && op <= 0x2a) {
                int rel = op == 0x28 ? (byte) vAA : (op == 0x29 ? (short) readU16(dex, off + 2) : readInt(dex, off + 2));
                detail = "-> +0x" + Integer.toHexString(pc + rel);
            } else if (op >= 0x0a && op <= 0x11 && op != 0x0e) {
                detail = "v" + vAA;
            } else {
                detail = "";
            }

            out.append(String.format(Locale.US, "    %04x: %-18s %s\n", pc, mnem, detail));
            pc += width;
            decoded++;
        }
        if (pc < insnsUnits) {
            out.append("    ... (truncated after ").append(decoded).append(" instructions of ").append(insnsUnits).append(" units)\n");
        }
    }

    private static void scanMethodForXrefs(byte[] dex, int insnsStart, int insnsUnits, String dexEntry,
                                           String callerClass, String callerMethod, String callerSig,
                                           Map<Integer, String> hitMethods, Map<Integer, String> hitFields,
                                           Map<Integer, String> hitStrings, JSONArray callers, int max) {
        int endOff = Math.min(dex.length, insnsStart + insnsUnits * 2);
        int pc = 0;
        while (pc < insnsUnits && insnsStart + pc * 2 + 2 <= endOff && callers.length() < max) {
            int off = insnsStart + pc * 2;
            int unit0 = readU16(dex, off);
            int op = unit0 & 0xFF;
            int width = instructionWidth(dex, off, unit0, insnsUnits - pc);
            if (width <= 0 || pc + width > insnsUnits) break;

            String matchedRef = null;
            if (((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) && width >= 3) {
                matchedRef = hitMethods.get(readU16(dex, off + 2));
            } else if (op >= 0x52 && op <= 0x6d && width >= 2) {
                matchedRef = hitFields.get(readU16(dex, off + 2));
            } else if (op == 0x1a && width >= 2) {
                matchedRef = hitStrings.get(readU16(dex, off + 2));
            } else if (op == 0x1b && width >= 3) {
                matchedRef = hitStrings.get(readInt(dex, off + 2));
            }

            if (matchedRef != null) {
                try {
                    JSONObject item = new JSONObject();
                    item.put("caller_class", descriptorToDot(callerClass));
                    item.put("caller_method", callerMethod);
                    item.put("caller_signature", callerSig);
                    item.put("dex_entry", dexEntry);
                    item.put("opcode", opcodeMnemonic(op));
                    item.put("target_ref", truncate(matchedRef, 140));
                    callers.put(item);
                } catch (Throwable ignored) { }
                return; // one hit per caller method keeps results dense and distinct
            }
            pc += width;
        }
    }

    private static int instructionWidth(byte[] dex, int off, int unit0, int remUnits) {
        if (unit0 == 0x0100 && remUnits >= 2) {
            int sz = readU16(dex, off + 2);
            return 4 + sz * 2;
        }
        if (unit0 == 0x0200 && remUnits >= 2) {
            int sz = readU16(dex, off + 2);
            return 2 + sz * 4;
        }
        if (unit0 == 0x0300 && remUnits >= 4) {
            int elemWidth = readU16(dex, off + 2);
            int count = readInt(dex, off + 4);
            return 4 + ((count * elemWidth + 1) / 2);
        }
        return OP_WIDTH[unit0 & 0xFF];
    }

    private static int[] buildWidthTable() {
        int[] w = new int[256];
        for (int i = 0; i < 256; i++) w[i] = 1;
        w[0x02] = 2; w[0x03] = 3;
        w[0x05] = 2; w[0x06] = 3;
        w[0x08] = 2; w[0x09] = 3;
        w[0x13] = 2; w[0x14] = 3; w[0x15] = 2; w[0x16] = 2; w[0x17] = 3; w[0x18] = 5; w[0x19] = 2;
        w[0x1a] = 2; w[0x1b] = 3; w[0x1c] = 2;
        w[0x1f] = 2; w[0x20] = 2; w[0x22] = 2; w[0x23] = 2;
        w[0x24] = 3; w[0x25] = 3; w[0x26] = 3;
        w[0x29] = 2; w[0x2a] = 3; w[0x2b] = 3; w[0x2c] = 3;
        for (int i = 0x2d; i <= 0x3d; i++) w[i] = 2;
        for (int i = 0x44; i <= 0x6d; i++) w[i] = 2;
        for (int i = 0x6e; i <= 0x72; i++) w[i] = 3;
        for (int i = 0x74; i <= 0x78; i++) w[i] = 3;
        for (int i = 0x90; i <= 0xaf; i++) w[i] = 2;
        for (int i = 0xd0; i <= 0xe2; i++) w[i] = 2;
        w[0xfa] = 4; w[0xfb] = 4; w[0xfc] = 3; w[0xfd] = 3; w[0xfe] = 2; w[0xff] = 2;
        return w;
    }

    private static String opcodeMnemonic(int op) {
        switch (op) {
            case 0x00: return "nop";
            case 0x01: case 0x02: case 0x03: return "move";
            case 0x04: case 0x05: case 0x06: return "move-wide";
            case 0x07: case 0x08: case 0x09: return "move-object";
            case 0x0a: return "move-result";
            case 0x0b: return "move-result-wide";
            case 0x0c: return "move-result-object";
            case 0x0d: return "move-exception";
            case 0x0e: return "return-void";
            case 0x0f: return "return";
            case 0x10: return "return-wide";
            case 0x11: return "return-object";
            case 0x12: return "const/4";
            case 0x13: return "const/16";
            case 0x14: return "const";
            case 0x15: return "const/high16";
            case 0x16: return "const-wide/16";
            case 0x17: return "const-wide/32";
            case 0x18: return "const-wide";
            case 0x19: return "const-wide/high16";
            case 0x1a: return "const-string";
            case 0x1b: return "const-string/jumbo";
            case 0x1c: return "const-class";
            case 0x1f: return "check-cast";
            case 0x20: return "instance-of";
            case 0x21: return "array-length";
            case 0x22: return "new-instance";
            case 0x23: return "new-array";
            case 0x27: return "throw";
            case 0x28: case 0x29: case 0x2a: return "goto";
            case 0x32: return "if-eq"; case 0x33: return "if-ne";
            case 0x34: return "if-lt"; case 0x35: return "if-ge";
            case 0x36: return "if-gt"; case 0x37: return "if-le";
            case 0x38: return "if-eqz"; case 0x39: return "if-nez";
            case 0x3a: return "if-ltz"; case 0x3b: return "if-gez";
            case 0x3c: return "if-gtz"; case 0x3d: return "if-lez";
            case 0x52: return "iget"; case 0x53: return "iget-wide"; case 0x54: return "iget-object";
            case 0x55: return "iget-boolean"; case 0x56: return "iget-byte"; case 0x57: return "iget-char";
            case 0x58: return "iget-short";
            case 0x59: return "iput"; case 0x5a: return "iput-wide"; case 0x5b: return "iput-object";
            case 0x5c: return "iput-boolean"; case 0x5d: return "iput-byte"; case 0x5e: return "iput-char";
            case 0x5f: return "iput-short";
            case 0x60: return "sget"; case 0x61: return "sget-wide"; case 0x62: return "sget-object";
            case 0x63: return "sget-boolean"; case 0x64: return "sget-byte"; case 0x65: return "sget-char";
            case 0x66: return "sget-short";
            case 0x67: return "sput"; case 0x68: return "sput-wide"; case 0x69: return "sput-object";
            case 0x6a: return "sput-boolean"; case 0x6b: return "sput-byte"; case 0x6c: return "sput-char";
            case 0x6d: return "sput-short";
            case 0x6e: return "invoke-virtual";
            case 0x6f: return "invoke-super";
            case 0x70: return "invoke-direct";
            case 0x71: return "invoke-static";
            case 0x72: return "invoke-interface";
            case 0x74: return "invoke-virtual/range";
            case 0x75: return "invoke-super/range";
            case 0x76: return "invoke-direct/range";
            case 0x77: return "invoke-static/range";
            case 0x78: return "invoke-interface/range";
            default: return String.format(Locale.US, "op_0x%02x", op);
        }
    }

    private static String formatInvokeArgs(byte[] dex, int off, int op, int unit0) {
        if (op >= 0x74) {
            int count = (unit0 >> 8) & 0xFF;
            int first = readU16(dex, off + 4);
            return count == 0 ? "{}" : "{v" + first + "..v" + (first + count - 1) + "}";
        }
        int count = (unit0 >> 12) & 0x0F;
        int regWord = readU16(dex, off + 4);
        int g = (unit0 >> 8) & 0x0F;
        StringBuilder sb = new StringBuilder("{");
        int[] regs = new int[]{
                regWord & 0x0F, (regWord >> 4) & 0x0F, (regWord >> 8) & 0x0F, (regWord >> 12) & 0x0F, g
        };
        for (int i = 0; i < Math.min(count, 5); i++) {
            if (i > 0) sb.append(", ");
            sb.append("v").append(regs[i]);
        }
        return sb.append("}").toString();
    }

    private static Set<String> scanJniExportStrings(byte[] elf) {
        Set<String> out = new LinkedHashSet<>();
        if (elf == null || elf.length < 64) return out;
        StringBuilder cur = new StringBuilder();
        for (byte b : elf) {
            if (b >= 33 && b <= 126) {
                cur.append((char) b);
            } else {
                if (cur.length() >= 8) {
                    String s = cur.toString();
                    if (s.startsWith("Java_") || "JNI_OnLoad".equals(s)) {
                        out.add(s);
                        if (out.size() >= 40) break;
                    }
                }
                cur.setLength(0);
            }
        }
        return out;
    }

    private static String toJniMangledName(String clsDesc, String methodName) {
        String dot = descriptorToDot(clsDesc);
        return "Java_" + dot.replace("_", "_1").replace('.', '_') + "_" + methodName.replace("_", "_1");
    }

    private static String descriptorToDot(String desc) {
        if (desc == null) return "";
        if (desc.startsWith("L") && desc.endsWith(";") && desc.length() > 2) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }

    private static String normalizeDescriptor(String className) {
        if (className == null) return "";
        String c = className.trim();
        if (c.isEmpty()) return "";
        return (c.startsWith("L") && c.endsWith(";")) ? c : ("L" + c.replace('.', '/') + ";");
    }

    private static boolean isValidDex(byte[] dex) {
        return dex != null && dex.length >= 112
                && dex[0] == 0x64 && dex[1] == 0x65 && dex[2] == 0x78 && dex[3] == 0x0a;
    }

    private static int findClassDefOffset(byte[] dex, String desc) {
        if (!isValidDex(dex)) return -1;
        DexHeader h = DexHeader.parse(dex);
        for (int i = 0; i < h.classDefsSize; i++) {
            int defPos = h.classDefsOff + (i * 32);
            if (defPos + 32 > dex.length) return -1;
            int classIdx = readInt(dex, defPos);
            if (classIdx < 0 || classIdx >= h.typeIdsSize) continue;
            if (desc.equals(typeDescriptor(dex, h.typeIdsOff, classIdx, h.stringIdsOff, h.stringIdsSize))) {
                return defPos;
            }
        }
        return -1;
    }

    private static String formatFieldRef(byte[] dex, DexHeader h, int fieldIdx) {
        int pos = h.fieldIdsOff + fieldIdx * 8;
        if (fieldIdx < 0 || pos + 8 > dex.length) return "";
        int clsIdx = readU16(dex, pos);
        int typeIdx = readU16(dex, pos + 2);
        int nameIdx = readInt(dex, pos + 4);
        return typeDescriptor(dex, h.typeIdsOff, clsIdx, h.stringIdsOff, h.stringIdsSize)
                + "->" + readStringById(dex, nameIdx, h.stringIdsOff, h.stringIdsSize)
                + ":" + typeDescriptor(dex, h.typeIdsOff, typeIdx, h.stringIdsOff, h.stringIdsSize);
    }

    private static String formatMethodRef(byte[] dex, DexHeader h, int methodIdx) {
        int pos = h.methodIdsOff + methodIdx * 8;
        if (methodIdx < 0 || pos + 8 > dex.length) return "";
        int clsIdx = readU16(dex, pos);
        int protoIdx = readU16(dex, pos + 2);
        int nameIdx = readInt(dex, pos + 4);
        return typeDescriptor(dex, h.typeIdsOff, clsIdx, h.stringIdsOff, h.stringIdsSize)
                + "->" + readStringById(dex, nameIdx, h.stringIdsOff, h.stringIdsSize)
                + protoSignature(dex, h.protoIdsOff, protoIdx, h.typeIdsOff, h.typeIdsSize, h.stringIdsOff, h.stringIdsSize);
    }

    private static String methodName(byte[] dex, DexHeader h, int methodIdx) {
        int pos = h.methodIdsOff + methodIdx * 8;
        if (methodIdx < 0 || pos + 8 > dex.length) return "";
        return readStringById(dex, readInt(dex, pos + 4), h.stringIdsOff, h.stringIdsSize);
    }

    private static String methodSignature(byte[] dex, DexHeader h, int methodIdx) {
        int pos = h.methodIdsOff + methodIdx * 8;
        if (methodIdx < 0 || pos + 8 > dex.length) return "";
        return protoSignature(dex, h.protoIdsOff, readU16(dex, pos + 2),
                h.typeIdsOff, h.typeIdsSize, h.stringIdsOff, h.stringIdsSize);
    }

    private static String protoSignature(byte[] dex, int protoIdsOff, int protoIdx, int typeIdsOff,
                                         int typeIdsSize, int stringIdsOff, int stringIdsSize) {
        int pos = protoIdsOff + protoIdx * 12;
        if (protoIdx < 0 || pos + 12 > dex.length) return "()";
        int returnTypeIdx = readInt(dex, pos + 4);
        int paramsOff = readInt(dex, pos + 8);
        StringBuilder sig = new StringBuilder("(");
        if (paramsOff > 0 && paramsOff + 4 <= dex.length) {
            int count = readInt(dex, paramsOff);
            for (int i = 0; i < count; i++) {
                int tPos = paramsOff + 4 + i * 2;
                if (tPos + 2 > dex.length) break;
                sig.append(typeDescriptor(dex, typeIdsOff, readU16(dex, tPos), stringIdsOff, stringIdsSize));
            }
        }
        return sig.append(")").append(typeDescriptor(dex, typeIdsOff, returnTypeIdx, stringIdsOff, stringIdsSize)).toString();
    }

    private static String typeDescriptor(byte[] dex, int typeIdsOff, int typeIdx, int stringIdsOff, int stringIdsSize) {
        int pos = typeIdsOff + typeIdx * 4;
        if (typeIdx < 0 || pos + 4 > dex.length) return "";
        return readStringById(dex, readInt(dex, pos), stringIdsOff, stringIdsSize);
    }

    private static String readStringById(byte[] dex, int idx, int stringIdsOff, int stringIdsSize) {
        if (idx < 0 || idx >= stringIdsSize) return "";
        int pos = stringIdsOff + idx * 4;
        if (pos + 4 > dex.length) return "";
        int dataOff = readInt(dex, pos);
        if (dataOff < 0 || dataOff >= dex.length) return "";
        int[] cursor = new int[]{dataOff};
        uleb(dex, cursor);
        int start = cursor[0];
        int end = start;
        while (end < dex.length && dex[end] != 0) end++;
        return new String(dex, start, end - start, StandardCharsets.UTF_8);
    }

    private static int uleb(byte[] dex, int[] pos) {
        int res = 0;
        int shift = 0;
        int p = pos[0];
        while (p < dex.length) {
            int b = dex[p++] & 0xFF;
            res |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) break;
        }
        pos[0] = p;
        return res;
    }

    private static int readU16(byte[] data, int off) {
        if (off < 0 || off + 2 > data.length) return 0;
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    private static int readInt(byte[] data, int off) {
        if (off < 0 || off + 4 > data.length) return 0;
        return (data[off] & 0xFF)
                | ((data[off + 1] & 0xFF) << 8)
                | ((data[off + 2] & 0xFF) << 16)
                | ((data[off + 3] & 0xFF) << 24);
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
        return bos.toByteArray();
    }

    private static byte[] readBounded(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int rem = maxBytes;
        int r;
        while (rem > 0 && (r = is.read(buf, 0, Math.min(buf.length, rem))) != -1) {
            bos.write(buf, 0, r);
            rem -= r;
        }
        return bos.toByteArray();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String clean = s.replace("\n", "\\n").replace("\r", "\\r");
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static final class DexHeader {
        final int stringIdsSize, stringIdsOff;
        final int typeIdsSize, typeIdsOff;
        final int protoIdsOff;
        final int fieldIdsSize, fieldIdsOff;
        final int methodIdsSize, methodIdsOff;
        final int classDefsSize, classDefsOff;

        DexHeader(int stringIdsSize, int stringIdsOff, int typeIdsSize, int typeIdsOff,
                  int protoIdsOff, int fieldIdsSize, int fieldIdsOff,
                  int methodIdsSize, int methodIdsOff, int classDefsSize, int classDefsOff) {
            this.stringIdsSize = stringIdsSize;
            this.stringIdsOff = stringIdsOff;
            this.typeIdsSize = typeIdsSize;
            this.typeIdsOff = typeIdsOff;
            this.protoIdsOff = protoIdsOff;
            this.fieldIdsSize = fieldIdsSize;
            this.fieldIdsOff = fieldIdsOff;
            this.methodIdsSize = methodIdsSize;
            this.methodIdsOff = methodIdsOff;
            this.classDefsSize = classDefsSize;
            this.classDefsOff = classDefsOff;
        }

        static DexHeader parse(byte[] dex) {
            return new DexHeader(
                    readInt(dex, 56), readInt(dex, 60),
                    readInt(dex, 64), readInt(dex, 68),
                    readInt(dex, 76),
                    readInt(dex, 80), readInt(dex, 84),
                    readInt(dex, 88), readInt(dex, 92),
                    readInt(dex, 96), readInt(dex, 100));
        }
    }
}
