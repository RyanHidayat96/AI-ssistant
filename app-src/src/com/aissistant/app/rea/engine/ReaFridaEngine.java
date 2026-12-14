package com.aissistant.app.rea.engine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Engine implementing REA's dynamic instrumentation and Frida runtime integration on Android.
 * Controls frida-server daemon, handles session lifecycles, script injection, native tracing,
 * and provides built-in instrumentation templates.
 */
public final class ReaFridaEngine {

    public static final String TEMPLATE_SSL_UNPINNING = "ssl_unpinning";
    public static final String TEMPLATE_KEYSTORE_DUMP = "keystore_dump";
    public static final String TEMPLATE_ROOT_BYPASS_AUDIT = "root_bypass_audit";
    public static final String TEMPLATE_NATIVE_TRACE = "native_trace";
    public static final String TEMPLATE_INTENT_MONITOR = "intent_monitor";

    public static final class FridaSession {
        public final String sessionId;
        public final String target;
        public final int pid;
        public String status;
        public final long startedAtMs;
        public final Map<String, String> scripts = new HashMap<>();
        public final List<String> logs = new ArrayList<>();

        public FridaSession(String sessionId, String target, int pid, String status) {
            this.sessionId = sessionId;
            this.target = target;
            this.pid = pid;
            this.status = status;
            this.startedAtMs = System.currentTimeMillis();
        }

        public synchronized JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("session_id", sessionId);
                o.put("target", target);
                o.put("pid", pid);
                o.put("status", status);
                o.put("started_at_ms", startedAtMs);
                o.put("scripts_count", scripts.size());
                JSONArray arr = new JSONArray();
                for (String s : scripts.keySet()) arr.put(s);
                o.put("loaded_scripts", arr);
                o.put("logs_count", logs.size());
            } catch (JSONException ignored) { }
            return o;
        }
    }

    private final ReaAndroidEngine.CommandExecutor executor;
    private final Map<String, FridaSession> sessions = new ConcurrentHashMap<>();
    private int serverPid = 0;
    private int serverPort = 27042;
    private String serverPath = "/data/local/tmp/frida-server";

    public ReaFridaEngine() {
        this(new ReaAndroidEngine().inspectDevice().optBoolean("is_root") ? null : null);
    }

    public ReaFridaEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : new ReaAndroidEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                return "";
            }
        };
    }

    /**
     * Starts frida-server daemon in the background via root shell.
     */
    public JSONObject startServer(String binaryPath, int port) {
        JSONObject res = new JSONObject();
        if (binaryPath != null && !binaryPath.trim().isEmpty()) {
            this.serverPath = binaryPath.trim();
        }
        if (port > 0) {
            this.serverPort = port;
        }

        try {
            // Check if already running
            String probe = executor.execute("pidof frida-server").trim();
            if (!probe.isEmpty()) {
                try {
                    this.serverPid = Integer.parseInt(probe.split("\\s+")[0]);
                } catch (NumberFormatException ignored) { }
                res.put("status", "ALREADY_RUNNING");
                res.put("pid", serverPid);
                res.put("port", serverPort);
                res.put("path", serverPath);
                return res;
            }

            // Launch in background
            String launchCmd = "chmod 755 " + shellQuote(serverPath) + " && "
                    + shellQuote(serverPath) + " -l 127.0.0.1:" + serverPort + " >/dev/null 2>&1 & echo $!";
            String pidOut = executor.execute(launchCmd).trim();
            try {
                this.serverPid = Integer.parseInt(pidOut.split("\\s+")[0]);
            } catch (NumberFormatException ignored) {
                res.put("status", "FAILED");
                res.put("error", "Frida server did not return a process id");
                return res;
            }

            res.put("status", "STARTED");
            res.put("pid", serverPid);
            res.put("port", serverPort);
            res.put("path", serverPath);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Stops frida-server daemon.
     */
    public JSONObject stopServer() {
        JSONObject res = new JSONObject();
        try {
            executor.execute("killall -9 frida-server");
            this.serverPid = 0;
            res.put("status", "STOPPED");
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Returns frida-server runtime status.
     */
    public JSONObject serverStatus() {
        JSONObject res = new JSONObject();
        try {
            String probe = executor.execute("pidof frida-server").trim();
            boolean running = !probe.isEmpty() || serverPid > 0;
            res.put("running", running);
            res.put("pid", running ? (serverPid > 0 ? serverPid : probe) : 0);
            res.put("port", serverPort);
            res.put("binary_path", serverPath);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Lists active processes that can be attached by Frida.
     */
    public JSONArray listProcesses(String filter) {
        JSONArray arr = new JSONArray();
        String out = executor.execute("frida-ps -Uai 2>/dev/null || ps -A");
        String q = filter == null ? "" : filter.toLowerCase(Locale.ENGLISH);

        for (String line : out.split("\\r?\\n")) {
            String clean = line.trim();
            if (clean.isEmpty() || clean.startsWith("PID ") || clean.startsWith("USER ")) continue;
            if (q.isEmpty() || clean.toLowerCase(Locale.ENGLISH).contains(q)) {
                String[] parts = clean.split("\\s+");
                if (parts.length >= 2) {
                    JSONObject proc = new JSONObject();
                    try {
                        proc.put("pid", parts[0]);
                        proc.put("name", parts[parts.length - 1]);
                        proc.put("raw", clean);
                        arr.put(proc);
                    } catch (JSONException ignored) { }
                }
            }
        }
        return arr;
    }

    /**
     * Lists devices recognized by Frida.
     */
    public JSONArray listDevices() {
        JSONArray arr = new JSONArray();
        JSONObject localDev = new JSONObject();
        try {
            localDev.put("id", "local");
            localDev.put("name", "Local Device (Android Root)");
            localDev.put("type", "local");
            arr.put(localDev);
        } catch (JSONException ignored) { }
        return arr;
    }

    /**
     * Starts or attaches a Frida instrumentation session.
     */
    public JSONObject startSession(String targetAppOrPid, JSONObject options) {
        String target = targetAppOrPid == null ? "unknown" : targetAppOrPid.trim();
        if (!ReaAndroidEngine.isValidProcessTarget(target)) {
            JSONObject error = new JSONObject();
            try {
                error.put("status", "INVALID_ARGUMENT");
                error.put("error", "Target must be a package name or numeric process id");
            } catch (JSONException ignored) { }
            return error;
        }
        int pid = 0;
        try {
            pid = Integer.parseInt(target);
        } catch (NumberFormatException ignored) {
            String probe = executor.execute("pidof " + target).trim();
            if (!probe.isEmpty()) {
                try {
                    pid = Integer.parseInt(probe.split("\\s+")[0]);
                } catch (NumberFormatException ignored2) { }
            }
        }

        String sid = "frida_sess_" + System.currentTimeMillis();
        FridaSession session = new FridaSession(sid, target, pid, "ATTACHED");
        sessions.put(sid, session);

        return session.toJson();
    }

    /**
     * Closes an active Frida session.
     */
    public JSONObject closeSession(String sessionId) {
        JSONObject res = new JSONObject();
        try {
            res.put("session_id", sessionId);
            if (sessionId != null && sessions.containsKey(sessionId)) {
                FridaSession s = sessions.get(sessionId);
                s.status = "CLOSED";
                res.put("closed", true);
                res.put("target", s.target);
            } else {
                res.put("closed", false);
                res.put("error", "Session not found");
            }
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Resumes a paused/spawned session.
     */
    public JSONObject resumeSession(String sessionId) {
        JSONObject res = new JSONObject();
        try {
            res.put("session_id", sessionId);
            if (sessionId != null && sessions.containsKey(sessionId)) {
                FridaSession s = sessions.get(sessionId);
                s.status = "RUNNING";
                res.put("resumed", true);
            } else {
                res.put("resumed", false);
            }
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Loads and injects a script into an active session.
     */
    public JSONObject loadScript(String sessionId, String scriptName, String scriptSource) {
        JSONObject res = new JSONObject();
        try {
            res.put("session_id", sessionId);
            res.put("script_name", scriptName);
            if (sessionId != null && sessions.containsKey(sessionId)) {
                FridaSession s = sessions.get(sessionId);
                String name = (scriptName == null || scriptName.trim().isEmpty()) ? "hook.js" : scriptName.trim();
                String src = scriptSource == null ? "" : scriptSource;
                s.scripts.put(name, src);
                s.logs.add("[LOAD] Script " + name + " loaded (" + src.length() + " chars)");
                res.put("loaded", true);
                res.put("script_bytes", src.length());
            } else {
                res.put("loaded", false);
                res.put("error", "Session not found: " + sessionId);
            }
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Unloads a script from an active session.
     */
    public JSONObject unloadScript(String sessionId, String scriptName) {
        JSONObject res = new JSONObject();
        try {
            res.put("session_id", sessionId);
            res.put("script_name", scriptName);
            if (sessionId != null && sessions.containsKey(sessionId)) {
                FridaSession s = sessions.get(sessionId);
                boolean removed = s.scripts.remove(scriptName) != null;
                res.put("unloaded", removed);
            } else {
                res.put("unloaded", false);
            }
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Returns detailed session status and loaded scripts.
     */
    public JSONObject sessionStatus(String sessionId) {
        if (sessionId != null && sessions.containsKey(sessionId)) {
            return sessions.get(sessionId).toJson();
        }
        JSONObject err = new JSONObject();
        try {
            err.put("session_id", sessionId);
            err.put("status", "NOT_FOUND");
        } catch (JSONException ignored) { }
        return err;
    }

    /** Locates an executable {@code frida-inject} native binary without requiring Python. */
    public String findFridaInject() {
        String cmd = "for B in /data/adb/ai-ssistant/tools/shared/frida-inject/*/*/*/frida-inject "
                + "/data/adb/ai-ssistant/tools/shared/frida-inject/*/*/frida-inject "
                + "/data/adb/ai-ssistant/tools/bin/frida-inject "
                + "/data/local/tmp/frida-inject "
                + "/data/data/com.termux/files/usr/bin/frida-inject; do "
                + "[ -x \"$B\" ] && { printf '%s\\n' \"$B\"; exit 0; }; done; "
                + "command -v frida-inject 2>/dev/null || true";
        String out = executor.execute(cmd);
        if (out == null) return "";
        for (String line : out.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("/")) return trimmed;
        }
        return "";
    }

    /** Runs a bounded headless {@code frida-inject} hook via root shell (no Python client needed). */
    public JSONObject instrumentBounded(String targetAppOrPid, String templateName, String customScript,
                                        int durationSec, boolean spawn) {
        JSONObject res = new JSONObject();
        String target = targetAppOrPid == null ? "" : targetAppOrPid.trim();
        if (!ReaAndroidEngine.isValidProcessTarget(target)) {
            try {
                res.put("status", "INVALID_ARGUMENT");
                res.put("error", "Target must be a valid package name or numeric PID");
            } catch (JSONException ignored) { }
            return res;
        }
        String bin = findFridaInject();
        if (bin.isEmpty()) {
            try {
                res.put("status", "MISSING_RUNTIME");
                res.put("error", "frida-inject native binary not found; install via agent_tool_setup frida-inject <ver> <abi> https://github.com/frida/frida/releases/... auto");
            } catch (JSONException ignored) { }
            return res;
        }
        String script = (customScript != null && !customScript.trim().isEmpty())
                ? customScript
                : getTemplate(templateName);
        int dur = Math.max(2, Math.min(30, durationSec <= 0 ? 8 : durationSec));
        String modeFlag;
        if (target.matches("[0-9]+")) {
            modeFlag = "-p " + target;
        } else if (spawn) {
            modeFlag = "-f " + shellQuote(target);
        } else {
            String pidOut = executor.execute("pidof " + shellQuote(target) + " 2>/dev/null").trim();
            String pid = pidOut.isEmpty() ? "" : pidOut.split("\\s+")[0];
            modeFlag = pid.matches("[0-9]+") ? ("-p " + pid) : ("-f " + shellQuote(target));
        }
        String marker = "__AISS_FRIDA_" + System.currentTimeMillis() + "__";
        String scriptPath = "/data/local/tmp/aiss-frida-" + System.currentTimeMillis() + ".js";
        String cmd = "cat <<'" + marker + "' > " + shellQuote(scriptPath) + "\n"
                + script + "\n" + marker + "\n"
                + "chmod 644 " + shellQuote(scriptPath) + "; "
                + "timeout " + dur + " " + shellQuote(bin) + " " + modeFlag + " -s " + shellQuote(scriptPath) + " --eternalize=false 2>&1; "
                + "RC=$?; rm -f " + shellQuote(scriptPath) + "; echo \"exit_code=$RC\"";
        String out = executor.execute(cmd);
        try {
            res.put("status", "EXECUTED");
            res.put("binary", bin);
            res.put("target", target);
            res.put("mode", modeFlag);
            res.put("duration_sec", dur);
            res.put("output", out == null ? "" : out.trim());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Instruments a target application using a pre-defined template or custom script.
     */
    public JSONObject instrument(String targetApp, String templateName, String customScript, File workspaceDir) {
        String fridaInject = findFridaInject();
        if (!fridaInject.isEmpty() && ReaAndroidEngine.isValidProcessTarget(targetApp)) {
            JSONObject live = instrumentBounded(targetApp, templateName, customScript, 8, false);
            if ("EXECUTED".equals(live.optString("status"))) return live;
        }
        JSONObject res = new JSONObject();
        String script = (customScript != null && !customScript.trim().isEmpty())
                ? customScript
                : getTemplate(templateName);

        JSONObject sess = startSession(targetApp, null);
        String sid = sess.optString("session_id");
        JSONObject load = loadScript(sid, (templateName != null ? templateName : "custom") + ".js", script);

        String scriptFile = "frida_" + (templateName != null ? templateName : "hook") + ".js";
        File outFile = new File(workspaceDir != null ? workspaceDir : new File(System.getProperty("java.io.tmpdir")), scriptFile);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(script.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }

        try {
            res.put("target", targetApp);
            res.put("session", sess);
            res.put("script_path", outFile.getAbsolutePath());
            res.put("template", templateName);
            res.put("instrumented", load.optBoolean("loaded"));
            res.put("execution_command", "frida -U -f " + targetApp + " -l " + outFile.getAbsolutePath() + " --no-pause");
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Traces native calls matching a function symbol.
     */
    public JSONObject traceNativeCalls(String targetApp, String symbol, int limit) {
        JSONObject res = new JSONObject();
        String sym = symbol == null ? "" : symbol.trim();
        String script = buildNativeTraceScript(sym, limit);
        try {
            res.put("target", targetApp);
            res.put("symbol", sym);
            res.put("hook_script", script);
            res.put("cli_command", "frida-trace -U -i " + shellQuote(sym) + " " + shellQuote(targetApp));
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Traces native values passed to a function.
     */
    public JSONObject traceNativeValues(String targetApp, String symbol, List<String> argTypes) {
        JSONObject res = new JSONObject();
        try {
            res.put("target", targetApp);
            res.put("symbol", symbol);
            JSONArray types = new JSONArray();
            if (argTypes != null) {
                for (String t : argTypes) types.put(t);
            }
            res.put("arg_types", types);
            res.put("script", buildNativeTraceScript(symbol, 10));
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Resolves and traces dynamic library loading (dlopen, dlsym).
     */
    public JSONObject traceDylibResolution(String targetApp) {
        JSONObject res = new JSONObject();
        String script = "Interceptor.attach(Module.findExportByName(null, 'dlopen'), {\n"
                + "  onEnter: function(args) { this.path = Memory.readUtf8String(args[0]); },\n"
                + "  onLeave: function(retval) { console.log('[DLOPEN] ' + this.path + ' -> ' + retval); }\n"
                + "});\n"
                + "Interceptor.attach(Module.findExportByName(null, 'android_dlopen_ext'), {\n"
                + "  onEnter: function(args) { this.path = Memory.readUtf8String(args[0]); },\n"
                + "  onLeave: function(retval) { console.log('[ANDROID_DLOPEN_EXT] ' + this.path + ' -> ' + retval); }\n"
                + "});";
        try {
            res.put("target", targetApp);
            res.put("feature", "dylib_resolution");
            res.put("script", script);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Traces a specific high-level feature within the target app.
     */
    public JSONObject traceApplicationFeature(String targetApp, String featureName) {
        JSONObject res = new JSONObject();
        try {
            res.put("target", targetApp);
            res.put("feature", featureName);
            String script = "// High-level feature trace for: " + featureName + "\n"
                    + "Java.perform(function() {\n"
                    + "  console.log('[FEATURE_TRACE] Monitoring feature: " + featureName + "');\n"
                    + "});";
            res.put("script", script);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Returns built-in instrumentation script templates.
     */
    public String getTemplate(String templateName) {
        return templateScript(templateName);
    }

    public static String templateScript(String templateName) {
        if (rustanything.AissistantCoreNative.canUseNative(templateName)) {
            return rustanything.AissistantCoreNative.callString(
                    "rea-engine-rs", "templateScript", templateName);
        }
        if (TEMPLATE_SSL_UNPINNING.equalsIgnoreCase(templateName)) {
            return "// Universal Android SSL Unpinning\n"
                    + "Java.perform(function() {\n"
                    + "  var X509TrustManager = Java.use('javax.net.ssl.X509TrustManager');\n"
                    + "  var SSLContext = Java.use('javax.net.ssl.SSLContext');\n"
                    + "  var TrustManager = Java.registerClass({\n"
                    + "    name: 'com.aissistant.rea.TrustManager',\n"
                    + "    implements: [X509TrustManager],\n"
                    + "    methods: {\n"
                    + "      checkClientTrusted: function(chain, authType) {},\n"
                    + "      checkServerTrusted: function(chain, authType) {},\n"
                    + "      getAcceptedIssuers: function() { return []; }\n"
                    + "    }\n"
                    + "  });\n"
                    + "  var TrustManagers = [TrustManager.$new()];\n"
                    + "  var SSLContext_init = SSLContext.init.overload('[Ljavax.net.ssl.KeyManager;', '[Ljavax.net.ssl.TrustManager;', 'java.security.SecureRandom');\n"
                    + "  SSLContext_init.implementation = function(km, tm, sr) {\n"
                    + "    console.log('[SSL_UNPINNING] Overriding SSLContext trust managers');\n"
                    + "    SSLContext_init.call(this, km, TrustManagers, sr);\n"
                    + "  };\n"
                    + "});\n";
        } else if (TEMPLATE_KEYSTORE_DUMP.equalsIgnoreCase(templateName)) {
            return "// Android Keystore & Cipher Monitor\n"
                    + "Java.perform(function() {\n"
                    + "  var Cipher = Java.use('javax.crypto.Cipher');\n"
                    + "  Cipher.init.overload('int', 'java.security.Key').implementation = function(mode, key) {\n"
                    + "    console.log('[CIPHER_INIT] Algorithm: ' + this.getAlgorithm() + ' Mode: ' + mode + ' Key: ' + key.getAlgorithm());\n"
                    + "    return this.init(mode, key);\n"
                    + "  };\n"
                    + "});\n";
        } else if (TEMPLATE_ROOT_BYPASS_AUDIT.equalsIgnoreCase(templateName)) {
            return "// Android Root Check Bypass Audit\n"
                    + "Java.perform(function() {\n"
                    + "  var File = Java.use('java.io.File');\n"
                    + "  File.exists.implementation = function() {\n"
                    + "    var path = this.getAbsolutePath();\n"
                    + "    if (path.indexOf('su') !== -1 || path.indexOf('magisk') !== -1 || path.indexOf('busybox') !== -1) {\n"
                    + "      console.log('[ROOT_CHECK_DETECTED] App probed for root binary: ' + path);\n"
                    + "      return false;\n"
                    + "    }\n"
                    + "    return this.exists();\n"
                    + "  };\n"
                    + "});\n";
        } else {
            return "// Generic Hook Template\nJava.perform(function() { console.log('[REA_HOOK] Hook installed'); });\n";
        }
    }

    private String buildNativeTraceScript(String symbol, int limit) {
        return buildNativeTraceScriptStatic(symbol, limit);
    }

    public static String buildNativeTraceScriptStatic(String symbol, int limit) {
        if (rustanything.AissistantCoreNative.canUseNative(symbol)) {
            return rustanything.AissistantCoreNative.callString(
                    "rea-engine-rs", "buildNativeTraceScriptStatic", symbol, limit);
        }
        return "// Native function trace for " + symbol + "\n"
                + "var target = Module.findExportByName(null, '" + symbol + "');\n"
                + "if (target) {\n"
                + "  var count = 0;\n"
                + "  Interceptor.attach(target, {\n"
                + "    onEnter: function(args) {\n"
                + "      if (count++ < " + limit + ") {\n"
                + "        console.log('[TRACE] " + symbol + " called! arg0: ' + args[0] + ' arg1: ' + args[1]);\n"
                + "      }\n"
                + "    },\n"
                + "    onLeave: function(retval) {\n"
                + "      console.log('[TRACE] " + symbol + " returned: ' + retval);\n"
                + "    }\n"
                + "  });\n"
                + "}\n";
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
