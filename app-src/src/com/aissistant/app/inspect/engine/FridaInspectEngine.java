package com.aissistant.app.inspect.engine;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin JNI facade over Rust {@code inspect.engine} for Frida server lifecycle,
 * session management, bounded {@code frida-inject} instrumentation, and trace templates.
 */
public final class FridaInspectEngine {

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

    private final AndroidInspectEngine.CommandExecutor executor;
    private final long handle = NativeCore.callLong("inspect.engine", "fridaNew");

    public FridaInspectEngine() {
        this(null);
    }

    public FridaInspectEngine(AndroidInspectEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : cmd -> "";
    }

    public JSONObject startServer(String binaryPath, int port) {
        String probe = executor.execute("pidof frida-server").trim();
        JSONObject plan = parseObject(NativeCore.callString(
                "inspect.engine", "fridaServerLaunchPlan", handle, binaryPath, port, probe));
        if (plan.optBoolean("already_running", false)) {
            JSONObject res = plan.optJSONObject("result");
            return res != null ? res : new JSONObject();
        }
        String pidOut = executor.execute(plan.optString("launch_cmd", "")).trim();
        return parseObject(NativeCore.callString("inspect.engine", "fridaServerApplyStart", handle, pidOut));
    }

    public JSONObject stopServer() {
        executor.execute("killall -9 frida-server");
        return parseObject(NativeCore.callString("inspect.engine", "fridaServerStop", handle));
    }

    public JSONObject serverStatus() {
        String probe = executor.execute("pidof frida-server").trim();
        return parseObject(NativeCore.callString("inspect.engine", "fridaServerStatus", handle, probe));
    }

    public JSONArray listProcesses(String filter) {
        String out = executor.execute("frida-ps -Uai 2>/dev/null || ps -A");
        return parseArray(NativeCore.callString("inspect.engine", "fridaParseProcesses", out, filter));
    }

    public JSONArray listDevices() {
        return parseArray(NativeCore.callString("inspect.engine", "fridaListDevices"));
    }

    public JSONObject startSession(String targetAppOrPid, JSONObject options) {
        int resolvedPid = 0;
        if (targetAppOrPid != null && AndroidInspectEngine.isValidProcessTarget(targetAppOrPid.trim())) {
            String t = targetAppOrPid.trim();
            if (!t.matches("[0-9]+")) {
                String pidStr = NativeCore.callString(
                        "inspect.engine", "fridaParseFirstPid", executor.execute("pidof " + t));
                if (!pidStr.isEmpty()) {
                    try { resolvedPid = Integer.parseInt(pidStr); } catch (NumberFormatException ignored) { }
                }
            }
        }
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaStartSession", handle, targetAppOrPid, resolvedPid));
    }

    public JSONObject closeSession(String sessionId) {
        return parseObject(NativeCore.callString("inspect.engine", "fridaCloseSession", handle, sessionId));
    }

    public JSONObject resumeSession(String sessionId) {
        return parseObject(NativeCore.callString("inspect.engine", "fridaResumeSession", handle, sessionId));
    }

    public JSONObject loadScript(String sessionId, String scriptName, String scriptSource) {
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaLoadScript", handle, sessionId, scriptName, scriptSource));
    }

    public JSONObject unloadScript(String sessionId, String scriptName) {
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaUnloadScript", handle, sessionId, scriptName));
    }

    public JSONObject sessionStatus(String sessionId) {
        return parseObject(NativeCore.callString("inspect.engine", "fridaSessionStatus", handle, sessionId));
    }

    public String findFridaInject() {
        String out = executor.execute(NativeCore.callString("inspect.engine", "fridaFindInjectCmd"));
        return NativeCore.callString("inspect.engine", "fridaParseFindInjectPath", out);
    }

    public JSONObject instrumentBounded(String targetAppOrPid, String templateName, String customScript,
                                        int durationSec, boolean spawn) {
        String target = targetAppOrPid == null ? "" : targetAppOrPid.trim();
        String bin = AndroidInspectEngine.isValidProcessTarget(target) ? findFridaInject() : "";
        String pidOut = (!target.isEmpty() && !bin.isEmpty() && !spawn && !target.matches("[0-9]+"))
                ? executor.execute("pidof '" + target.replace("'", "'\\''") + "' 2>/dev/null")
                : "";
        JSONObject plan = parseObject(NativeCore.callString(
                "inspect.engine", "fridaBuildInstrumentBounded",
                target, bin, templateName, customScript, durationSec, spawn, pidOut));
        if (plan.optBoolean("error", false)) {
            JSONObject errRes = plan.optJSONObject("result");
            return errRes != null ? errRes : new JSONObject();
        }
        String out = executor.execute(plan.optString("cmd", ""));
        JSONObject res = new JSONObject();
        try {
            res.put("status", "EXECUTED");
            res.put("binary", plan.optString("binary"));
            res.put("target", plan.optString("target"));
            res.put("mode", plan.optString("mode"));
            res.put("duration_sec", plan.optInt("duration_sec"));
            res.put("output", out == null ? "" : out.trim());
        } catch (JSONException ignored) { }
        return res;
    }

    public JSONObject instrument(String targetApp, String templateName, String customScript, File workspaceDir) {
        String fridaInject = findFridaInject();
        if (!fridaInject.isEmpty() && AndroidInspectEngine.isValidProcessTarget(targetApp)) {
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

    public JSONObject traceNativeCalls(String targetApp, String symbol, int limit) {
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaTraceNativeCalls", targetApp, symbol, limit));
    }

    public JSONObject traceNativeValues(String targetApp, String symbol, List<String> argTypes) {
        String[] types = argTypes == null ? new String[0] : argTypes.toArray(new String[0]);
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaTraceNativeValues", targetApp, symbol, (Object) types));
    }

    public JSONObject traceDylibResolution(String targetApp) {
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaTraceDylibResolution", targetApp));
    }

    public JSONObject traceApplicationFeature(String targetApp, String featureName) {
        return parseObject(NativeCore.callString(
                "inspect.engine", "fridaTraceApplicationFeature", targetApp, featureName));
    }

    public String getTemplate(String templateName) {
        return templateScript(templateName);
    }

    public static String templateScript(String templateName) {
        return NativeCore.callString(
                "inspect.engine", "templateScript", templateName == null ? "" : templateName);
    }

    public static String buildNativeTraceScriptStatic(String symbol, int limit) {
        return NativeCore.callString(
                "inspect.engine", "buildNativeTraceScriptStatic", symbol == null ? "" : symbol, limit);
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
}
