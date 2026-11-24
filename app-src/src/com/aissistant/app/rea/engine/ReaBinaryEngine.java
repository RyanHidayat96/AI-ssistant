package com.aissistant.app.rea.engine;

import com.aissistant.app.rea.model.BinaryMetadata;
import com.aissistant.app.rea.model.ProcedureInfo;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Engine implementing REA's binary analysis, disassembler bridging,
 * procedure inspection, symbol extraction, and C++/Swift demangling.
 */
public final class ReaBinaryEngine {

    private final ReaAndroidEngine.CommandExecutor executor;
    private final Map<Long, String> comments = new ConcurrentHashMap<>();
    private final Map<Long, String> bookmarks = new ConcurrentHashMap<>();

    public ReaBinaryEngine() {
        this(new ReaAndroidEngine.CommandExecutor() {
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

    public ReaBinaryEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor == null ? new ReaAndroidEngine.CommandExecutor() {
            @Override public String execute(String cmd) { return ""; }
        } : executor;
    }

    /**
     * Inspects binary headers and extracts metadata (ELF, DEX, PE, Mach-O, WASM).
     */
    public BinaryMetadata openBinary(File file) {
        if (file == null || !file.exists()) {
            return new BinaryMetadata("", BinaryMetadata.FORMAT_UNKNOWN, "unknown", 0, false, 0, 0, "", 0, 0, null);
        }

        byte[] header = readFileHeader(file, 256);
        String format = detectFormat(header);
        String arch = "unknown";
        int bits = 0;
        boolean littleEndian = true;
        long entryPoint = 0;
        int sectionCount = 0;
        int symbolCount = 0;
        List<String> importedLibs = new ArrayList<>();

        if (BinaryMetadata.FORMAT_ELF.equals(format) && header.length >= 52) {
            bits = (header[4] == 2) ? 64 : 32;
            littleEndian = (header[5] == 1);
            int e_machine = readShort(header, 18, littleEndian);
            arch = decodeElfMachine(e_machine);
            entryPoint = bits == 64 ? readLong(header, 24, littleEndian) : readInt(header, 24, littleEndian);
            sectionCount = readShort(header, bits == 64 ? 60 : 48, littleEndian);

            // Extract dynamic imported libraries from .so
            importedLibs = extractElfNeededLibraries(file);
            symbolCount = extractElfSymbols(file).size();
        } else if (BinaryMetadata.FORMAT_DEX.equals(format)) {
            arch = "dalvik";
            bits = 32;
            littleEndian = true;
            if (header.length >= 60) {
                sectionCount = readInt(header, 56, true); // string_ids_size
            }
        } else if (BinaryMetadata.FORMAT_PE.equals(format)) {
            arch = "x86_windows";
            bits = 64;
        } else if (BinaryMetadata.FORMAT_WASM.equals(format)) {
            arch = "wasm";
            bits = 32;
        }

        String sha256 = computeSha256(file);
        return new BinaryMetadata(
                file.getAbsolutePath(),
                format,
                arch,
                bits,
                littleEndian,
                entryPoint,
                file.length(),
                sha256,
                sectionCount,
                symbolCount,
                importedLibs
        );
    }

    /**
     * Lists sections found in an ELF binary.
     */
    public JSONArray listSections(File file) {
        JSONArray arr = new JSONArray();
        if (file == null || !file.exists()) return arr;

        byte[] bytes = readFileBytes(file, 65536);
        if (bytes.length < 52 || !isElf(bytes)) return arr;

        boolean is64 = (bytes[4] == 2);
        boolean le = (bytes[5] == 1);
        long shoff = is64 ? readLong(bytes, 40, le) : readInt(bytes, 32, le);
        int shentsize = readShort(bytes, is64 ? 58 : 46, le);
        int shnum = readShort(bytes, is64 ? 60 : 48, le);
        int shstrndx = readShort(bytes, is64 ? 62 : 50, le);

        if (shoff <= 0 || shnum <= 0 || shentsize <= 0) {
            // Fallback to cli readelf / objdump
            String out = executor.execute("readelf -S " + shellQuote(file.getAbsolutePath()));
            return parseReadelfSections(out);
        }

        // Read shstrtab to resolve section names
        long shstrHeaderOff = shoff + (shstrndx * shentsize);
        long shstrtabOff = is64 ? readLong(bytes, (int) shstrHeaderOff + 24, le) : readInt(bytes, (int) shstrHeaderOff + 16, le);
        long shstrtabSize = is64 ? readLong(bytes, (int) shstrHeaderOff + 32, le) : readInt(bytes, (int) shstrHeaderOff + 20, le);
        byte[] shstrtab = readSectionBytes(file, shstrtabOff, (int) shstrtabSize);

        for (int i = 0; i < shnum; i++) {
            long off = shoff + (i * shentsize);
            if (off + shentsize > bytes.length && file.length() < off + shentsize) break;
            byte[] sHdr = readSectionBytes(file, off, shentsize);
            if (sHdr.length < (is64 ? 64 : 40)) continue;

            int nameOff = readInt(sHdr, 0, le);
            int type = readInt(sHdr, 4, le);
            long addr = is64 ? readLong(sHdr, 16, le) : readInt(sHdr, 12, le);
            long secOff = is64 ? readLong(sHdr, 24, le) : readInt(sHdr, 16, le);
            long size = is64 ? readLong(sHdr, 32, le) : readInt(sHdr, 20, le);
            String name = readCString(shstrtab, nameOff);

            if (!name.isEmpty()) {
                JSONObject sec = new JSONObject();
                try {
                    sec.put("name", name);
                    sec.put("type", type);
                    sec.put("address", addr);
                    sec.put("offset", secOff);
                    sec.put("size", size);
                    arr.put(sec);
                } catch (JSONException ignored) { }
            }
        }

        if (arr.length() == 0) {
            String out = executor.execute("readelf -S " + shellQuote(file.getAbsolutePath()));
            return parseReadelfSections(out);
        }
        return arr;
    }

    /**
     * Lists exported, local, and imported symbols from the binary.
     */
    public JSONArray listSymbols(File file) {
        JSONArray arr = new JSONArray();
        if (file == null || !file.exists()) return arr;

        List<JSONObject> syms = extractElfSymbols(file);
        for (JSONObject s : syms) arr.put(s);

        if (arr.length() == 0) {
            // CLI fallback to nm / readelf
            String out = executor.execute("readelf -s --wide " + shellQuote(file.getAbsolutePath()));
            for (String line : out.split("\\r?\\n")) {
                line = line.trim();
                String[] parts = line.split("\\s+");
                if (parts.length >= 8 && !line.startsWith("Symbol") && !line.startsWith("Num")) {
                    JSONObject s = new JSONObject();
                    try {
                        String name = parts[7];
                        s.put("name", name);
                        s.put("demangled", demangle(name));
                        s.put("value", parts[1]);
                        s.put("size", parts[2]);
                        s.put("type", parts[3]);
                        arr.put(s);
                    } catch (JSONException ignored) { }
                }
            }
        }
        return arr;
    }

    /**
     * Extracts printable ASCII and UTF-8 strings from binary file.
     */
    public JSONArray listStrings(File file, int minLength, int limit) {
        JSONArray arr = new JSONArray();
        if (file == null || !file.exists()) return arr;
        int min = Math.max(3, minLength);
        int max = limit <= 0 ? 100 : Math.min(limit, 500);

        try (InputStream is = new FileInputStream(file)) {
            byte[] buf = new byte[32768];
            ByteArrayOutputStream cur = new ByteArrayOutputStream();
            long offset = 0;
            int r;
            while ((r = is.read(buf)) != -1 && arr.length() < max) {
                for (int i = 0; i < r; i++) {
                    byte b = buf[i];
                    if (b >= 32 && b <= 126) {
                        cur.write(b);
                    } else {
                        if (cur.size() >= min) {
                            String str = cur.toString(StandardCharsets.US_ASCII.name());
                            JSONObject o = new JSONObject();
                            o.put("offset", offset + i - cur.size());
                            o.put("string", str);
                            arr.put(o);
                            if (arr.length() >= max) break;
                        }
                        cur.reset();
                    }
                }
                offset += r;
            }
        } catch (Throwable ignored) { }
        return arr;
    }

    /**
     * Searches strings matching a query in the binary.
     */
    public JSONArray searchStrings(File file, String query, int limit) {
        JSONArray all = listStrings(file, 4, 1000);
        JSONArray matched = new JSONArray();
        String q = query == null ? "" : query.toLowerCase(Locale.ENGLISH);
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && o.optString("string", "").toLowerCase(Locale.ENGLISH).contains(q)) {
                matched.put(o);
                if (limit > 0 && matched.length() >= limit) break;
            }
        }
        return matched;
    }

    /**
     * Reads bytes at an offset and returns hex dump formatting with ASCII gutter.
     */
    public String readBytes(File file, long offset, int length) {
        if (file == null || !file.exists() || length <= 0) return "";
        int len = Math.min(length, 1024);
        byte[] bytes = new byte[len];
        try (FileInputStream fis = new FileInputStream(file)) {
            if (offset > 0) fis.skip(offset);
            int read = fis.read(bytes);
            if (read <= 0) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < read; i += 16) {
                sb.append(String.format(Locale.US, "%08X  ", offset + i));
                StringBuilder ascii = new StringBuilder();
                for (int j = 0; j < 16; j++) {
                    if (i + j < read) {
                        byte b = bytes[i + j];
                        sb.append(String.format(Locale.US, "%02X ", b));
                        ascii.append(b >= 32 && b <= 126 ? (char) b : '.');
                    } else {
                        sb.append("   ");
                    }
                }
                sb.append(" |").append(ascii).append("|\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "Error reading bytes: " + t.getMessage();
        }
    }

    /**
     * Lists procedures (functions) from symbols and exports.
     */
    public List<ProcedureInfo> listProcedures(File file) {
        List<ProcedureInfo> list = new ArrayList<>();
        JSONArray syms = listSymbols(file);
        for (int i = 0; i < syms.length(); i++) {
            JSONObject s = syms.optJSONObject(i);
            if (s != null) {
                String type = s.optString("type", "");
                String name = s.optString("name", "");
                if ("FUNC".equalsIgnoreCase(type) || name.startsWith("Java_") || name.startsWith("_Z")) {
                    long addr = 0;
                    try {
                        String v = s.optString("value", "0");
                        addr = v.startsWith("0x") ? Long.parseLong(v.substring(2), 16) : Long.parseLong(v);
                    } catch (NumberFormatException ignored) { }
                    long size = s.optLong("size", 0);
                    String demangled = demangle(name);
                    list.add(new ProcedureInfo(name, demangled, addr, size, ".text", null, "", null, null, null));
                }
            }
        }
        return list;
    }

    /**
     * Gets assembly instructions for a procedure.
     */
    public JSONObject procedureAssembly(File file, String procedureNameOrAddress) {
        JSONObject res = new JSONObject();
        try {
            res.put("target", procedureNameOrAddress);
            String cmd = "objdump -d --no-show-raw-insn " + shellQuote(file.getAbsolutePath());
            if (procedureNameOrAddress != null && !procedureNameOrAddress.isEmpty()) {
                cmd += " | grep -A 25 -E " + shellQuote("<" + procedureNameOrAddress + ">:");
            }
            String disasm = executor.execute(cmd);
            res.put("assembly", disasm.trim().isEmpty() ? "No disassembly returned" : disasm.trim());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Demangles C++ (_Z...) and Swift ($s..., _T...) symbols into human-readable signatures.
     */
    public String demangle(String symbol) {
        return demangleSymbol(symbol);
    }

    public static String demangleSymbol(String symbol) {
        if (rustanything.AissistantCoreNative.canUseNative(symbol)) {
            return rustanything.AissistantCoreNative.callString(
                    "rea-engine-rs", "demangleSymbol", symbol);
        }
        if (symbol == null || symbol.isEmpty()) return "";
        if (symbol.startsWith("_Z")) {
            return demangleCpp(symbol);
        } else if (symbol.startsWith("$s") || symbol.startsWith("_T")) {
            return demangleSwift(symbol);
        }
        return symbol;
    }

    private static String demangleCpp(String s) {
        try {
            int pos = 2;
            StringBuilder sb = new StringBuilder();
            boolean isConst = false;

            if (s.startsWith("_ZN") || s.startsWith("_NK")) {
                pos = s.startsWith("_NK") ? 3 : 3;
                List<String> parts = new ArrayList<>();
                while (pos < s.length()) {
                    char c = s.charAt(pos);
                    if (Character.isDigit(c)) {
                        int len = 0;
                        while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                            len = len * 10 + (s.charAt(pos) - '0');
                            pos++;
                        }
                        if (pos + len <= s.length()) {
                            parts.add(s.substring(pos, pos + len));
                            pos += len;
                        } else break;
                    } else if (c == 'E') {
                        pos++;
                        break;
                    } else {
                        pos++;
                    }
                }
                for (int i = 0; i < parts.size(); i++) {
                    if (i > 0) sb.append("::");
                    sb.append(parts.get(i));
                }
                sb.append("()");
                return sb.toString();
            }

            // Simple _Z<len><name>
            int len = 0;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                len = len * 10 + (s.charAt(pos) - '0');
                pos++;
            }
            if (len > 0 && pos + len <= s.length()) {
                String fnName = s.substring(pos, pos + len);
                return fnName + "()";
            }
        } catch (Throwable ignored) { }
        return s;
    }

    private static String demangleSwift(String s) {
        String clean = s.startsWith("$s") ? s.substring(2) : (s.startsWith("_T") ? s.substring(2) : s);
        StringBuilder sb = new StringBuilder("swift::");
        int pos = 0;
        while (pos < clean.length()) {
            char c = clean.charAt(pos);
            if (Character.isDigit(c)) {
                int len = 0;
                while (pos < clean.length() && Character.isDigit(clean.charAt(pos))) {
                    len = len * 10 + (clean.charAt(pos) - '0');
                    pos++;
                }
                if (pos + len <= clean.length()) {
                    if (sb.length() > 7) sb.append(".");
                    sb.append(clean, pos, pos + len);
                    pos += len;
                } else break;
            } else {
                pos++;
            }
        }
        return sb.length() > 7 ? sb.toString() : s;
    }

    public void setComment(long address, String comment) {
        if (comment != null) comments.put(address, comment);
    }

    public String getComment(long address) {
        return comments.get(address);
    }

    public void setBookmark(long address, String label) {
        if (label != null) bookmarks.put(address, label);
    }

    public void unsetBookmark(long address) {
        bookmarks.remove(address);
    }

    public Map<Long, String> listBookmarks() {
        return Collections.unmodifiableMap(new HashMap<>(bookmarks));
    }

    // Helper methods for binary reading
    private static boolean isElf(byte[] data) {
        return data.length >= 4 && data[0] == 0x7F && data[1] == 'E' && data[2] == 'L' && data[3] == 'F';
    }

    private static String detectFormat(byte[] data) {
        if (isElf(data)) return BinaryMetadata.FORMAT_ELF;
        if (data.length >= 4 && data[0] == 'd' && data[1] == 'e' && data[2] == 'x' && data[3] == '\n') return BinaryMetadata.FORMAT_DEX;
        if (data.length >= 2 && data[0] == 'M' && data[1] == 'Z') return BinaryMetadata.FORMAT_PE;
        if (data.length >= 4 && ((data[0] == (byte) 0xFE && data[1] == (byte) 0xED && data[2] == (byte) 0xFA && data[3] == (byte) 0xCE)
                || (data[0] == (byte) 0xCF && data[1] == (byte) 0xFA && data[2] == (byte) 0xED && data[3] == (byte) 0xFE))) {
            return BinaryMetadata.FORMAT_MACH_O;
        }
        if (data.length >= 4 && data[0] == 0x00 && data[1] == 'a' && data[2] == 's' && data[3] == 'm') return BinaryMetadata.FORMAT_WASM;
        return BinaryMetadata.FORMAT_UNKNOWN;
    }

    public static String decodeElfMachineName(int machine) {
        if (rustanything.AissistantCoreNative.isLoaded()) {
            return rustanything.AissistantCoreNative.callString(
                    "rea-engine-rs", "decodeElfMachineName", machine);
        }
        switch (machine) {
            case 0x03: return "x86";
            case 0x28: return "arm";
            case 0x3E: return "x86_64";
            case 0xB7: return "aarch64";
            default: return "unknown_0x" + Integer.toHexString(machine);
        }
    }

    private static String decodeElfMachine(int machine) {
        return decodeElfMachineName(machine);
    }

    private static int readShort(byte[] data, int offset, boolean littleEndian) {
        if (offset + 2 > data.length) return 0;
        int b0 = data[offset] & 0xFF;
        int b1 = data[offset + 1] & 0xFF;
        return littleEndian ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    private static int readInt(byte[] data, int offset, boolean littleEndian) {
        if (offset + 4 > data.length) return 0;
        int b0 = data[offset] & 0xFF;
        int b1 = data[offset + 1] & 0xFF;
        int b2 = data[offset + 2] & 0xFF;
        int b3 = data[offset + 3] & 0xFF;
        return littleEndian ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24)) : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
    }

    private static long readLong(byte[] data, int offset, boolean littleEndian) {
        if (offset + 8 > data.length) return 0;
        long low = readInt(data, offset, littleEndian) & 0xFFFFFFFFL;
        long high = readInt(data, offset + 4, littleEndian) & 0xFFFFFFFFL;
        return littleEndian ? (low | (high << 32)) : ((low << 32) | high);
    }

    private static String readCString(byte[] data, int offset) {
        if (data == null || offset >= data.length || offset < 0) return "";
        int end = offset;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static byte[] readFileHeader(File f, int maxBytes) {
        byte[] buf = new byte[maxBytes];
        try (FileInputStream fis = new FileInputStream(f)) {
            int r = fis.read(buf);
            if (r < maxBytes && r > 0) {
                byte[] res = new byte[r];
                System.arraycopy(buf, 0, res, 0, r);
                return res;
            }
            return buf;
        } catch (Throwable ignored) {
            return new byte[0];
        }
    }

    private static byte[] readFileBytes(File f, int maxBytes) {
        return readFileHeader(f, maxBytes);
    }

    private static byte[] readSectionBytes(File f, long offset, int length) {
        if (length <= 0 || length > 1048576) return new byte[0];
        byte[] buf = new byte[length];
        try (FileInputStream fis = new FileInputStream(f)) {
            if (offset > 0) fis.skip(offset);
            int r = fis.read(buf);
            if (r < length && r > 0) {
                byte[] res = new byte[r];
                System.arraycopy(buf, 0, res, 0, r);
                return res;
            }
            return buf;
        } catch (Throwable ignored) {
            return new byte[0];
        }
    }

    private List<String> extractElfNeededLibraries(File f) {
        List<String> libs = new ArrayList<>();
        String out = executor.execute("readelf -d " + shellQuote(f.getAbsolutePath()) + " | grep NEEDED");
        for (String line : out.split("\\r?\\n")) {
            int start = line.indexOf('[');
            int end = line.indexOf(']', start + 1);
            if (start != -1 && end != -1) {
                libs.add(line.substring(start + 1, end).trim());
            }
        }
        return libs;
    }

    private List<JSONObject> extractElfSymbols(File f) {
        return Collections.emptyList();
    }

    private JSONArray parseReadelfSections(String readelfOut) {
        JSONArray arr = new JSONArray();
        if (readelfOut == null || readelfOut.isEmpty()) return arr;
        for (String line : readelfOut.split("\\r?\\n")) {
            line = line.trim();
            if (line.startsWith("[") && line.contains("]")) {
                int endBracket = line.indexOf(']');
                String rest = line.substring(endBracket + 1).trim();
                String[] parts = rest.split("\\s+");
                if (parts.length >= 2) {
                    JSONObject s = new JSONObject();
                    try {
                        s.put("name", parts[0]);
                        s.put("type", parts[1]);
                        arr.put(s);
                    } catch (JSONException ignored) { }
                }
            }
        }
        return arr;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String computeSha256(File f) {
        try (InputStream is = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) != -1) md.update(buf, 0, r);
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
