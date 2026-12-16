package com.aissistant.core;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Unified JNI bridge to the compact Rust native workspace ({@code libaissistant_core.so}).
 * Exposes typed zero-JSON fast paths for hot predicates and reflection-safe JSON dispatch
 * across the 7 Rust domain crates ({@code platform}, {@code execution}, {@code ui}, {@code data},
 * {@code inspect}, {@code runtime}, {@code agent}).
 */
public final class NativeCore {
    private static final boolean LOADED;
    private static final boolean REQUIRE_NATIVE =
            "true".equalsIgnoreCase(System.getProperty("aissistant.rust.require"));
    private static final Type STRING_LIST_TYPE = new NativeCodec.TypeRef<List<String>>() {}.type();

    static {
        boolean ok = false;
        String disableProp = System.getProperty("aissistant.rust.disable");
        String disableEnv = System.getenv("AISSISTANT_RUST_DISABLE");
        boolean disabled = "1".equals(disableProp)
                || "true".equalsIgnoreCase(disableProp)
                || "1".equals(disableEnv)
                || "true".equalsIgnoreCase(disableEnv);
        if (!disabled) {
            try {
                String explicit = System.getProperty("aissistant.rust.lib");
                if (explicit != null && !explicit.isEmpty()) {
                    System.load(explicit);
                } else {
                    System.loadLibrary("aissistant_core");
                }
                ok = true;
            } catch (UnsatisfiedLinkError e) {
                if (REQUIRE_NATIVE) {
                    throw new ExceptionInInitializerError(e);
                }
            }
        } else if (REQUIRE_NATIVE) {
            throw new IllegalStateException("aissistant.rust.require=true conflicts with rust disable");
        }
        LOADED = ok;
    }

    private NativeCore() {}

    public static boolean isLoaded() {
        return LOADED;
    }

    // ---- Native lifecycle & verification counters ----
    private static native String nativeCall(String module, String fnName, String argsJson);
    private static native int nativeCrateCount();
    private static native long nativeCallCount();
    private static native void nativeResetCallCount();

    // ---- Typed zero-JSON fast paths ----
    private static native boolean n_looksLikeRefusal(String text);
    private static native String n_hideSelfOverlays(String raw, String selfPkg);
    private static native String n_providerKey(String baseUrl, String apiKey);
    private static native double n_relativeLuminance(int color);
    private static native double n_contrastRatio(int fg, int bg);
    private static native boolean n_isWcagAaCompliant(int fg, int bg);
    private static native String n_parseMarkdownBlocks(String markdown);
    private static native String n_highlightCode(String lang, String code);
    private static native String n_formatThinkingDuration(long durationMs, boolean active);

    public static int crateCount() {
        return LOADED ? nativeCrateCount() : 0;
    }

    public static long callCount() {
        return LOADED ? nativeCallCount() : 0L;
    }

    public static void resetCallCount() {
        if (LOADED) {
            nativeResetCallCount();
        }
    }

    public static boolean looksLikeRefusal(String text) {
        return n_looksLikeRefusal(text);
    }

    public static String hideSelfOverlays(String raw, String selfPkg) {
        return n_hideSelfOverlays(raw, selfPkg);
    }

    public static String providerKey(String baseUrl, String apiKey) {
        return n_providerKey(baseUrl, apiKey);
    }

    public static double relativeLuminance(int color) {
        return n_relativeLuminance(color);
    }

    public static double contrastRatio(int fg, int bg) {
        return n_contrastRatio(fg, bg);
    }

    public static boolean isWcagAaCompliant(int fg, int bg) {
        return n_isWcagAaCompliant(fg, bg);
    }

    public static String parseMarkdownBlocks(String markdown) {
        return n_parseMarkdownBlocks(markdown);
    }

    public static String highlightCode(String lang, String code) {
        return n_highlightCode(lang, code);
    }

    public static String formatThinkingDuration(long durationMs, boolean active) {
        return n_formatThinkingDuration(durationMs, active);
    }

    public static Object invoke(String module, String fnName, Type returnType, Object... args) {
        String argsJson = NativeCodec.write(Arrays.asList(args));
        String answer = nativeCall(module, fnName, argsJson);
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = (Map<String, Object>) NativeCodec.parse(answer);
        if (parsed.containsKey("ok")) {
            return returnType == void.class
                    ? null
                    : NativeCodec.convert(parsed.get("ok"), returnType);
        }
        String message = parsed.containsKey("error")
                ? String.valueOf(parsed.get("error"))
                : "Rust panic: " + parsed.get("panic");
        throw exception(message);
    }

    public static String callString(String module, String fnName, Object... args) {
        return (String) invoke(module, fnName, String.class, args);
    }

    public static boolean callBoolean(String module, String fnName, Object... args) {
        return (Boolean) invoke(module, fnName, boolean.class, args);
    }

    public static int callInt(String module, String fnName, Object... args) {
        return (Integer) invoke(module, fnName, int.class, args);
    }

    public static long callLong(String module, String fnName, Object... args) {
        return (Long) invoke(module, fnName, long.class, args);
    }

    public static double callDouble(String module, String fnName, Object... args) {
        return (Double) invoke(module, fnName, double.class, args);
    }

    @SuppressWarnings("unchecked")
    public static List<String> callStringList(String module, String fnName, Object... args) {
        return (List<String>) invoke(module, fnName, STRING_LIST_TYPE, args);
    }

    public static String[] callStringArray(String module, String fnName, Object... args) {
        return (String[]) invoke(module, fnName, String[].class, args);
    }

    private static RuntimeException exception(String message) {
        int colon = message.indexOf(": ");
        if (colon > 0) {
            String type = message.substring(0, colon);
            String rest = message.substring(colon + 2);
            for (String prefix : new String[] {"", "java.lang.", "java.util.", "java.io.", "java.time."}) {
                try {
                    Class<?> c = Class.forName(prefix + type);
                    if (RuntimeException.class.isAssignableFrom(c)) {
                        return (RuntimeException) c.getConstructor(String.class).newInstance(rest);
                    }
                } catch (ReflectiveOperationException ignored) {
                    // try next package prefix
                }
            }
        }
        return new RuntimeException(message);
    }
}
