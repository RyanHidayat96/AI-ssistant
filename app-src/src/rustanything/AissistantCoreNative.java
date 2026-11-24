package rustanything;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Unified JNI bridge to the compact Rust native core ({@code libaissistant_core.so}).
 * Combines all 28 ported units behind a single shared library load with zero-JSON fast paths
 * for hot predicates and reflection-safe JSON dispatch for the remaining functions.
 */
public final class AissistantCoreNative {
    private static final boolean LOADED;
    private static final boolean REQUIRE_NATIVE =
            "true".equalsIgnoreCase(System.getProperty("aissistant.rust.require"));
    private static final Type STRING_LIST_TYPE = new RustAnythingJson.TypeRef<List<String>>() {}.type();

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

    private AissistantCoreNative() {}

    public static boolean isLoaded() {
        return LOADED;
    }

    public static boolean canUseNative(Object... args) {
        if (!LOADED) {
            return false;
        }
        if (args != null) {
            for (Object arg : args) {
                if (containsLoneSurrogate(arg)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean containsLoneSurrogate(Object value) {
        if (value instanceof String) {
            return hasLoneSurrogate((String) value);
        }
        if (value instanceof String[]) {
            for (String item : (String[]) value) {
                if (item != null && hasLoneSurrogate(item)) {
                    return true;
                }
            }
            return false;
        }
        if (value instanceof Collection<?>) {
            for (Object item : (Collection<?>) value) {
                if (containsLoneSurrogate(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasLoneSurrogate(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    // ---- Native lifecycle & verification counters ----
    private static native String nativeCall(String crateName, String fnName, String argsJson);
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

    public static Object invoke(String crateName, String fnName, Type returnType, Object... args) {
        String argsJson = RustAnythingJson.write(Arrays.asList(args));
        String answer = nativeCall(crateName, fnName, argsJson);
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = (Map<String, Object>) RustAnythingJson.parse(answer);
        if (parsed.containsKey("ok")) {
            return returnType == void.class
                    ? null
                    : RustAnythingJson.convert(parsed.get("ok"), returnType);
        }
        String message = parsed.containsKey("error")
                ? String.valueOf(parsed.get("error"))
                : "Rust panic: " + parsed.get("panic");
        throw exception(message);
    }

    public static String callString(String crateName, String fnName, Object... args) {
        return (String) invoke(crateName, fnName, String.class, args);
    }

    public static boolean callBoolean(String crateName, String fnName, Object... args) {
        return (Boolean) invoke(crateName, fnName, boolean.class, args);
    }

    public static int callInt(String crateName, String fnName, Object... args) {
        return (Integer) invoke(crateName, fnName, int.class, args);
    }

    public static long callLong(String crateName, String fnName, Object... args) {
        return (Long) invoke(crateName, fnName, long.class, args);
    }

    public static double callDouble(String crateName, String fnName, Object... args) {
        return (Double) invoke(crateName, fnName, double.class, args);
    }

    @SuppressWarnings("unchecked")
    public static List<String> callStringList(String crateName, String fnName, Object... args) {
        return (List<String>) invoke(crateName, fnName, STRING_LIST_TYPE, args);
    }

    public static String[] callStringArray(String crateName, String fnName, Object... args) {
        return (String[]) invoke(crateName, fnName, String[].class, args);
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
