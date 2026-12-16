package com.aissistant.app;

import com.aissistant.app.inspect.engine.AndroidInspectEngine;
import com.aissistant.app.inspect.engine.FridaInspectEngine;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Arrays;

/**
 * Unit test suite for Phase 4: Inspect Dynamic Instrumentation & Frida Runtime Engine.
 */
public final class FridaInspectEngineTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testServerLifecycle();
        testProcessAndDeviceListing();
        testSessionLifecycle();
        testScriptLoadingAndUnloading();
        testBuiltInTemplates();
        testInstrumentationAndTracing();
        System.out.println("FridaInspectEngineTest: PASS");
    }

    private static void testServerLifecycle() {
        FridaInspectEngine engine = new FridaInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            private boolean running = false;
            @Override
            public String execute(String cmd) {
                if (cmd.contains("pidof frida-server")) {
                    return running ? "4567\n" : "";
                }
                if (cmd.contains("-l 127.0.0.1")) {
                    running = true;
                    return "4567\n";
                }
                if (cmd.contains("killall")) {
                    running = false;
                    return "";
                }
                return "";
            }
        });

        JSONObject start = engine.startServer("/data/local/tmp/frida-server", 27042);
        check(start.optInt("pid") == 4567, "Expected PID 4567, got: " + start.optInt("pid"));

        JSONObject status = engine.serverStatus();
        check(status.optBoolean("running"), "Server should report running");

        JSONObject stop = engine.stopServer();
        check("STOPPED".equals(stop.optString("status")), "Status should be STOPPED");
    }

    private static void testProcessAndDeviceListing() {
        FridaInspectEngine engine = new FridaInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                return "1001 com.target.app\n1002 com.example.targetapp\n1003 system_server\n";
            }
        });

        JSONArray procs = engine.listProcesses("targetapp");
        check(procs.length() == 1, "Expected 1 filtered process, got: " + procs.length());
        check("com.example.targetapp".equals(procs.getJSONObject(0).optString("name")), "Process name matches");

        JSONArray devs = engine.listDevices();
        check(devs.length() >= 1, "At least 1 device listed");
        check("local".equals(devs.getJSONObject(0).optString("id")), "Device id matches local");
    }

    private static void testSessionLifecycle() {
        FridaInspectEngine engine = new FridaInspectEngine(new AndroidInspectEngine.CommandExecutor() {
            @Override
            public String execute(String cmd) {
                if (cmd.contains("pidof")) return "8899\n";
                return "";
            }
        });

        JSONObject session = engine.startSession("com.target.app", null);
        String sid = session.optString("session_id");
        check(sid.startsWith("frida_sess_"), "Session ID starts with prefix");
        check(session.optInt("pid") == 8899, "Expected PID 8899");
        check("ATTACHED".equals(session.optString("status")), "Initial status ATTACHED");

        JSONObject resume = engine.resumeSession(sid);
        check(resume.optBoolean("resumed"), "Resume must succeed");

        JSONObject status = engine.sessionStatus(sid);
        check("RUNNING".equals(status.optString("status")), "Status must be RUNNING");

        JSONObject close = engine.closeSession(sid);
        check(close.optBoolean("closed"), "Close must succeed");
    }

    private static void testScriptLoadingAndUnloading() {
        FridaInspectEngine engine = new FridaInspectEngine();
        JSONObject session = engine.startSession("1234", null);
        String sid = session.optString("session_id");

        String hookJs = "Java.perform(function() { console.log('Hooked!'); });";
        JSONObject load = engine.loadScript(sid, "test_hook.js", hookJs);
        check(load.optBoolean("loaded"), "Load script must report true");
        check(load.optInt("script_bytes") == hookJs.length(), "Script length matches");

        JSONObject status = engine.sessionStatus(sid);
        check(status.optInt("scripts_count") == 1, "Scripts count must be 1");

        JSONObject unload = engine.unloadScript(sid, "test_hook.js");
        check(unload.optBoolean("unloaded"), "Unload script must report true");
    }

    private static void testBuiltInTemplates() {
        FridaInspectEngine engine = new FridaInspectEngine();

        String ssl = engine.getTemplate(FridaInspectEngine.TEMPLATE_SSL_UNPINNING);
        check(ssl.contains("X509TrustManager"), "SSL unpinning must reference X509TrustManager");

        String keystore = engine.getTemplate(FridaInspectEngine.TEMPLATE_KEYSTORE_DUMP);
        check(keystore.contains("javax.crypto.Cipher"), "Keystore dump must reference javax.crypto.Cipher");

        String rootBypass = engine.getTemplate(FridaInspectEngine.TEMPLATE_ROOT_BYPASS_AUDIT);
        check(rootBypass.contains("ROOT_CHECK_DETECTED") && rootBypass.contains("magisk"), "Root audit references detection signatures");
    }

    private static void testInstrumentationAndTracing() {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_frida_test_" + System.currentTimeMillis());
        tmpDir.mkdirs();

        FridaInspectEngine engine = new FridaInspectEngine();
        JSONObject inst = engine.instrument("com.example.targetapp", FridaInspectEngine.TEMPLATE_SSL_UNPINNING, null, tmpDir);

        check(inst.optBoolean("instrumented"), "Instrument must report true");
        check(inst.optString("execution_command").contains("frida -U -f com.example.targetapp"), "Execution command generated");
        File scriptFile = new File(inst.optString("script_path"));
        check(scriptFile.exists() && scriptFile.length() > 0, "Script file must exist on disk");

        JSONObject trace = engine.traceNativeCalls("com.example.targetapp", "Java_com_example_targetapp_MainActivity_checkStatus", 10);
        check(trace.optString("hook_script").contains("Java_com_example_targetapp_MainActivity_checkStatus"), "Hook script matches symbol");

        JSONObject dylib = engine.traceDylibResolution("com.example.targetapp");
        check(dylib.optString("script").contains("dlopen"), "Dylib script monitors dlopen");

        // Clean up
        scriptFile.delete();
        tmpDir.delete();
    }
}
