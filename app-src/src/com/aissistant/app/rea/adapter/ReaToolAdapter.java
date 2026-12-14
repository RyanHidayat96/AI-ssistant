package com.aissistant.app.rea.adapter;

import com.aissistant.app.rea.ReaToolRegistry;
import com.aissistant.app.rea.engine.ReaAndroidEngine;
import com.aissistant.app.rea.engine.ReaArtifactEngine;
import com.aissistant.app.rea.engine.ReaBinaryEngine;
import com.aissistant.app.rea.engine.ReaFridaEngine;
import com.aissistant.app.rea.engine.ReaLedgerEngine;
import com.aissistant.app.rea.engine.ReaManagedEngine;
import com.aissistant.app.rea.engine.ReaNetworkEngine;
import com.aissistant.app.runtime.adapter.DeviceCapabilities;
import com.aissistant.app.runtime.adapter.ToolAdapter;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.util.Collections;
import java.util.Set;

/**
 * Bridges the REA catalog into Android execution.
 *
 * The catalog is intentionally broader than the Android implementation.  A catalog entry must
 * never be reported as executed unless this adapter has a concrete executor for it.
 */
public final class ReaToolAdapter implements ToolAdapter {

    private final ReaLedgerEngine ledgerEngine;
    private final ReaAndroidEngine androidEngine;
    private final ReaBinaryEngine binaryEngine;
    private final ReaFridaEngine fridaEngine;
    private final ReaManagedEngine managedEngine;
    private final ReaArtifactEngine artifactEngine;
    private final ReaNetworkEngine networkEngine;

    public ReaToolAdapter() {
        this.ledgerEngine = new ReaLedgerEngine();
        this.androidEngine = new ReaAndroidEngine();
        this.binaryEngine = new ReaBinaryEngine();
        this.fridaEngine = new ReaFridaEngine();
        this.managedEngine = new ReaManagedEngine();
        this.artifactEngine = new ReaArtifactEngine();
        this.networkEngine = new ReaNetworkEngine();
    }

    /**
     * Binds shell-backed engines to the application's verified command door.  The caller still
     * supplies runtime capabilities on every invocation; constructing this adapter never grants
     * root by itself.
     */
    public ReaToolAdapter(ReaAndroidEngine.CommandExecutor commandExecutor) {
        this.ledgerEngine = new ReaLedgerEngine();
        this.androidEngine = new ReaAndroidEngine(commandExecutor);
        this.binaryEngine = new ReaBinaryEngine();
        this.fridaEngine = new ReaFridaEngine(commandExecutor);
        this.managedEngine = new ReaManagedEngine();
        this.artifactEngine = new ReaArtifactEngine();
        this.networkEngine = new ReaNetworkEngine(commandExecutor);
    }

    public ReaToolAdapter(ReaLedgerEngine ledgerEngine, ReaAndroidEngine androidEngine,
                          ReaBinaryEngine binaryEngine, ReaFridaEngine fridaEngine,
                          ReaManagedEngine managedEngine, ReaArtifactEngine artifactEngine,
                          ReaNetworkEngine networkEngine) {
        this.ledgerEngine = ledgerEngine != null ? ledgerEngine : new ReaLedgerEngine();
        this.androidEngine = androidEngine != null ? androidEngine : new ReaAndroidEngine();
        this.binaryEngine = binaryEngine != null ? binaryEngine : new ReaBinaryEngine();
        this.fridaEngine = fridaEngine != null ? fridaEngine : new ReaFridaEngine();
        this.managedEngine = managedEngine != null ? managedEngine : new ReaManagedEngine();
        this.artifactEngine = artifactEngine != null ? artifactEngine : new ReaArtifactEngine();
        this.networkEngine = networkEngine != null ? networkEngine : new ReaNetworkEngine();
    }

    @Override
    public String id() {
        return "rea_reversing";
    }

    @Override
    public String name() {
        return "rea_dispatch";
    }

    @Override
    public Set<String> requiredCapabilities() {
        return Collections.singleton(DeviceCapabilities.CAP_STORAGE);
    }

    @Override
    public boolean isOperational() {
        return true;
    }

    /**
     * True only for the REA operation that moves Android to a target activity.  UI ownership is
     * handled by the host; keeping this classification here lets headless callers share it.
     */
    public static boolean launchesTargetApp(String rawTool) {
        if (AissistantCoreNative.canUseNative(rawTool)) {
            return AissistantCoreNative.callBoolean("rea-adapter-rs", "launchesTargetApp", rawTool);
        }
        return "start_adb_activity".equals(ReaToolRegistry.normalizeToolName(rawTool));
    }

    @Override
    public JSONObject toolDefinition() throws Exception {
        JSONObject props = new JSONObject();
        props.put("tool", new JSONObject().put("type", "string")
                .put("description", "REA tool name (e.g. inspect_android_package, open_binary, start_frida_session, inspect_wasm_artifact, inspect_pcap_capture, build_reconstruction_obligation_ledger)"));
        props.put("target", new JSONObject().put("type", "string")
                .put("description", "Target path, package name, symbol, or identifier"));
        props.put("options", new JSONObject().put("type", "object")
                .put("description", "Structured parameters for the tool"));

        JSONArray req = new JSONArray();
        req.put("tool");

        JSONObject params = new JSONObject().put("type", "object").put("properties", props)
                .put("required", req).put("additionalProperties", false);

        return new JSONObject().put("type", "function").put("function", new JSONObject()
                .put("name", name())
                .put("description", "Execute on-device REA reverse engineering tools: Android package audit, ELF/DEX disassembly, Frida dynamic hooks, Flutter/Go/WASM analysis, PCAP packet dissection, and reconstruction ledger.")
                .put("parameters", params));
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        if (arguments == null) return "[REA ERROR: Missing arguments]";
        String rawTool = arguments.optString("tool", arguments.optString("name", ""));
        String tool = ReaToolRegistry.normalizeToolName(rawTool);
        if (tool.isEmpty()) {
            return "[REA ERROR: Tool name not specified]";
        }
        if (!ReaToolRegistry.hasTool(tool)) {
            return "[REA ERROR: Tool '" + tool + "' is not recognized in REA catalog]";
        }

        String target = arguments.optString("target", "").trim();
        JSONObject options = normalizeOptions(arguments);

        String cluster = ReaToolRegistry.clusterFor(tool);
        JSONObject prerequisite = prerequisiteFailure(tool, cluster, target, capabilities);
        if (prerequisite != null) return prerequisite.toString(2);
        JSONObject result = executeCluster(tool, cluster, target, options);
        return result != null ? result.toString(2) : unavailable(tool, cluster,
                "No Android executor is bound for this REA operation").toString(2);
    }

    private static JSONObject normalizeOptions(JSONObject arguments) {
        JSONObject src = arguments.optJSONObject("options");
        JSONObject merged = new JSONObject();
        if (src != null) {
            java.util.Iterator<String> keys = src.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try { merged.put(k, src.get(k)); } catch (JSONException ignored) { }
            }
        }
        String[] liftKeys = {
                "class", "class_name", "className", "method", "method_name", "methodName",
                "query", "keyword", "keywords", "q", "symbol", "apk", "path", "package",
                "script", "template", "duration_sec", "spawn", "limit", "filter"
        };
        for (String key : liftKeys) {
            if (!merged.has(key) && arguments.has(key)) {
                try { merged.put(key, arguments.get(key)); } catch (JSONException ignored) { }
            }
        }
        return merged;
    }

    private static boolean looksLikeFileOrPackageTarget(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        String v = value.trim();
        return v.startsWith("/") || v.endsWith(".apk") || v.endsWith(".dex")
                || v.endsWith(".zip") || v.endsWith(".so");
    }

    private static String optClassName(JSONObject options, String targetFallback) {
        String cls = options.optString("class",
                options.optString("class_name", options.optString("className", ""))).trim();
        if (!cls.isEmpty()) return cls;
        if (!looksLikeFileOrPackageTarget(targetFallback)) return targetFallback == null ? "" : targetFallback.trim();
        return "";
    }

    private static String optMethodName(JSONObject options) {
        return options.optString("method",
                options.optString("method_name",
                        options.optString("methodName", options.optString("name", "")))).trim();
    }

    /**
     * Legacy entry point retained for binary compatibility.  It deliberately never bypasses the
     * per-invocation capability check in {@link #execute(JSONObject, DeviceCapabilities)}.
     */
    public JSONObject executeDirect(String rawTool, String target, JSONObject options) {
        String tool = ReaToolRegistry.normalizeToolName(rawTool);
        if (tool.isEmpty() || !ReaToolRegistry.hasTool(tool)) {
            return unavailable(tool, "", "Tool is not recognized in REA catalog");
        }
        String cluster = ReaToolRegistry.clusterFor(tool);
        return unavailable(tool, cluster, "Use capability-checked REA dispatch");
    }

    private static JSONObject prerequisiteFailure(String tool, String cluster, String target,
                                                   DeviceCapabilities capabilities) {
        if (ReaToolRegistry.CLUSTER_DYNAMIC_FRIDA.equals(cluster)) {
            if (capabilities == null
                    || !capabilities.has(DeviceCapabilities.CAP_ROOT_SHELL)
                    || !capabilities.has(DeviceCapabilities.CAP_FRIDA_RUNTIME)) {
                return unavailable(tool, cluster,
                        "Dynamic Frida runtime unavailable: requires root and frida-inject native binary (install via agent_tool_setup)");
            }
            return null;
        }
        if (requiresRootShell(tool, target)
                && (capabilities == null || !capabilities.has(DeviceCapabilities.CAP_ROOT_SHELL))) {
            return unavailable(tool, cluster, "Required capability missing: root_shell");
        }
        return null;
    }

    /** Device-manager commands need a verified root command door. Static file analysis does not. */
    private static boolean requiresRootShell(String tool, String target) {
        if ("inspect_android_package".equals(tool) || "inspect_adb_package".equals(tool)) {
            return target == null || target.trim().isEmpty() || !new File(target).isFile();
        }
        return "list_adb_packages".equals(tool)
                || "resolve_adb_packages".equals(tool)
                || "inspect_adb_device".equals(tool)
                || "inspect_adb_display".equals(tool)
                || "inspect_adb_window".equals(tool)
                || "start_adb_activity".equals(tool)
                || "stop_adb_app".equals(tool);
    }

    private static JSONObject unavailable(String tool, String cluster, String reason) {
        JSONObject out = new JSONObject();
        try {
            out.put("status", "UNAVAILABLE");
            out.put("tool", tool == null ? "" : tool);
            out.put("cluster", cluster == null ? "" : cluster);
            out.put("reason", reason == null ? "" : reason);
        } catch (JSONException ignored) { }
        return out;
    }

    private JSONObject executeCluster(String tool, String cluster, String target, JSONObject options) {
        File targetFile = target.isEmpty() ? null : new File(target);
        if ((targetFile == null || !targetFile.exists()) && !target.isEmpty()) {
            String resolved = androidEngine.resolvePackageApkPath(target);
            if (!resolved.isEmpty()) {
                targetFile = new File(resolved);
            }
        }
        if (targetFile == null || !targetFile.exists()) {
            String optTarget = options.optString("apk",
                    options.optString("path", options.optString("package", ""))).trim();
            if (!optTarget.isEmpty()) {
                File candidate = new File(optTarget);
                if (candidate.exists()) {
                    targetFile = candidate;
                } else {
                    String resolvedOpt = androidEngine.resolvePackageApkPath(optTarget);
                    if (!resolvedOpt.isEmpty()) targetFile = new File(resolvedOpt);
                }
            }
        }

        if (ReaToolRegistry.CLUSTER_ANDROID_ADB.equals(cluster)) {
            if ("inspect_android_package".equals(tool) || "inspect_adb_package".equals(tool)) {
                if (targetFile != null && targetFile.exists() && (targetFile.getName().endsWith(".apk") || targetFile.getName().endsWith(".zip"))) {
                    return androidEngine.inspectPackage(targetFile.getName(), targetFile);
                }
                return androidEngine.inspectPackage(target, targetFile);
            }
            if ("list_adb_packages".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("packages", androidEngine.listPackages(options.optString("filter", null))); } catch (JSONException ignored) { }
                return o;
            }
            if ("resolve_adb_packages".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("matches", androidEngine.resolvePackages(target)); } catch (JSONException ignored) { }
                return o;
            }
            if ("search_android_classes".equals(tool)) {
                JSONObject o = new JSONObject();
                String q = options.optString("query", "");
                if (q.isEmpty()) q = options.optString("keyword", "");
                if (q.isEmpty()) q = options.optString("q", "");
                if (q.isEmpty() && options.has("keywords")) {
                    JSONArray kw = options.optJSONArray("keywords");
                    if (kw != null && kw.length() > 0) {
                        q = kw.optString(0, "");
                    }
                }
                if (q.isEmpty() && !target.endsWith(".apk") && !target.contains("/")) {
                    q = target;
                }
                try { o.put("classes", androidEngine.searchClasses(targetFile, q, options.optInt("limit", 50))); } catch (JSONException ignored) { }
                return o;
            }
            if ("inspect_android_class".equals(tool)) {
                String cls = optClassName(options, target);
                JSONObject out = androidEngine.inspectClass(targetFile, cls);
                if (!out.optBoolean("found", false)) {
                    try { out.put("usage_hint", "Pass target=\"/path/to/base.apk\" and options={\"class\":\"pkg.ClassName\"}"); } catch (JSONException ignored) { }
                }
                return out;
            }
            if ("inspect_android_method".equals(tool)) {
                String cls = optClassName(options, target);
                String method = optMethodName(options);
                JSONObject out = androidEngine.inspectMethod(targetFile, cls, method);
                if (!out.optBoolean("found", false)) {
                    try { out.put("usage_hint", "Pass target=\"/path/to/base.apk\" and options={\"class\":\"pkg.ClassName\",\"method\":\"methodName\"}"); } catch (JSONException ignored) { }
                }
                return out;
            }
            if ("trace_android_references".equals(tool)) {
                String q = options.optString("query",
                        options.optString("symbol",
                                options.optString("keyword", options.optString("q", "")))).trim();
                if (q.isEmpty()) {
                    String cls = optClassName(options, "");
                    String method = optMethodName(options);
                    if (!cls.isEmpty() && !method.isEmpty()) q = cls + "." + method;
                    else if (!cls.isEmpty()) q = cls;
                    else if (!method.isEmpty()) q = method;
                    else if (!looksLikeFileOrPackageTarget(target)) q = target;
                }
                JSONObject out = androidEngine.traceReferences(targetFile, q);
                if (q.isEmpty()) {
                    try {
                        out.put("usage_hint",
                                "Pass target=\"/path/to/base.apk\" and options={\"query\":\"pkg.ClassName.method\"} or options={\"class\":\"pkg.ClassName\",\"method\":\"methodName\"}");
                    } catch (JSONException ignored) { }
                }
                return out;
            }
            if ("project_android_application_graph".equals(tool)) {
                return androidEngine.projectApplicationGraph(target, targetFile);
            }
            if ("inspect_adb_device".equals(tool)) return androidEngine.inspectDevice();
            if ("inspect_adb_display".equals(tool)) return androidEngine.inspectDisplay();
            if ("inspect_adb_window".equals(tool)) return androidEngine.inspectWindow();
            if ("start_adb_activity".equals(tool)) return androidEngine.startActivity(target);
            if ("stop_adb_app".equals(tool)) return androidEngine.stopApp(target);
        } else if (ReaToolRegistry.CLUSTER_BINARY_NATIVE.equals(cluster)) {
            if ("open_binary".equals(tool) || "binary_overview".equals(tool)) {
                return binaryEngine.openBinary(targetFile).toJson();
            }
            if ("list_sections".equals(tool) || "list_segments".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("sections", binaryEngine.listSections(targetFile)); } catch (JSONException ignored) { }
                return o;
            }
            if ("list_symbols".equals(tool) || "list_names".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("symbols", binaryEngine.listSymbols(targetFile)); } catch (JSONException ignored) { }
                return o;
            }
            if ("list_strings".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("strings", binaryEngine.listStrings(targetFile, options.optInt("min_length", 4), options.optInt("limit", 100))); } catch (JSONException ignored) { }
                return o;
            }
            if ("search_strings".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("matches", binaryEngine.searchStrings(targetFile, options.optString("query", target), options.optInt("limit", 50))); } catch (JSONException ignored) { }
                return o;
            }
            if ("procedure_assembly".equals(tool) || "read_function_instructions".equals(tool)) {
                return binaryEngine.procedureAssembly(targetFile, options.optString("symbol", target));
            }
            if ("demangle_swift".equals(tool) || "demangle".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("symbol", target); o.put("demangled", binaryEngine.demangle(target)); } catch (JSONException ignored) { }
                return o;
            }
            if ("read_bytes".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("dump", binaryEngine.readBytes(targetFile, options.optLong("offset", 0), options.optInt("length", 128))); } catch (JSONException ignored) { }
                return o;
            }
        } else if (ReaToolRegistry.CLUSTER_DYNAMIC_FRIDA.equals(cluster)) {
            if ("start_frida_session".equals(tool)) return fridaEngine.startSession(target, options);
            if ("close_frida_session".equals(tool)) return fridaEngine.closeSession(target);
            if ("resume_frida_session".equals(tool)) return fridaEngine.resumeSession(target);
            if ("frida_session_status".equals(tool)) return fridaEngine.sessionStatus(target);
            if ("list_frida_devices".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("devices", fridaEngine.listDevices()); } catch (JSONException ignored) { }
                return o;
            }
            if ("list_frida_processes".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("processes", fridaEngine.listProcesses(options.optString("filter", target))); } catch (JSONException ignored) { }
                return o;
            }
            if ("instrument_with_frida".equals(tool)) {
                return fridaEngine.instrumentBounded(
                        target,
                        options.optString("template", ReaFridaEngine.TEMPLATE_SSL_UNPINNING),
                        options.optString("script", null),
                        options.optInt("duration_sec", 8),
                        options.optBoolean("spawn", false));
            }
            if ("trace_dylib_resolution".equals(tool)) return fridaEngine.traceDylibResolution(target);
            if ("trace_application_feature".equals(tool)) return fridaEngine.traceApplicationFeature(target, options.optString("feature", "feature"));
        } else if (ReaToolRegistry.CLUSTER_MANAGED_RUNTIME.equals(cluster)) {
            if ("identify_flutter_build".equals(tool)) return managedEngine.identifyFlutterBuild(targetFile);
            if ("inspect_dart_aot".equals(tool)) return managedEngine.inspectDartAot(targetFile);
            if ("inspect_go_binary".equals(tool)) return managedEngine.inspectGoBinary(targetFile);
            if ("inspect_rust_binary".equals(tool)) return managedEngine.inspectRustBinary(targetFile);
            if ("inspect_wasm_artifact".equals(tool)) return managedEngine.inspectWasmArtifact(targetFile);
            if ("inspect_sqlite_database".equals(tool)) return managedEngine.inspectSqliteDatabase(targetFile, options.optString("query", null), options.optInt("limit", 50));
            if ("inspect_evm_interface".equals(tool)) return managedEngine.inspectEvmInterface(options.optString("bytecode", target));
        } else if (ReaToolRegistry.CLUSTER_NETWORK_PACKET.equals(cluster)) {
            if ("inspect_pcap_capture".equals(tool)) return networkEngine.inspectPcapCapture(targetFile);
            if ("inspect_packet_capture".equals(tool)) {
                JSONObject o = new JSONObject();
                try { o.put("packets", networkEngine.inspectPacketCapture(targetFile, options.optInt("limit", 50))); } catch (JSONException ignored) { }
                return o;
            }
            if ("inspect_packet_fields".equals(tool)) return networkEngine.inspectPacketFields(targetFile, options.optInt("index", 0));
        } else if (ReaToolRegistry.CLUSTER_RECONSTRUCTION_LEDGER.equals(cluster)) {
            if ("build_reconstruction_obligation_ledger".equals(tool)) return ledgerEngine.buildReconstructionObligationLedger(target, options);
            if ("evaluate_reconstruction_coverage".equals(tool)) return ledgerEngine.evaluateReconstructionCoverage(target);
            if ("record_unknown".equals(tool)) return ledgerEngine.recordUnknown(target, options.optString("id", "unk_1"), options.optString("description", ""), options.optString("hypothesis", ""));
            if ("update_unknown".equals(tool)) return ledgerEngine.updateUnknown(target, options.optString("id", "unk_1"), options.optString("status", "RESOLVED"), options.optString("evidence", ""));
            if ("verify_unknown_resolution".equals(tool)) return ledgerEngine.verifyUnknownResolution(target, options.optString("id", "unk_1"));
            if ("build_call_path".equals(tool)) return ledgerEngine.buildCallPath(target, options.optString("from", ""), options.optString("to", ""), options.optJSONArray("intermediates"));
            if ("get_call_graph".equals(tool)) return ledgerEngine.getCallGraph(target);
            if ("export_evidence_bundle".equals(tool)) {
                try {
                    return ledgerEngine.exportEvidenceBundle(target, options.optString("export_path", null), null);
                } catch (Exception e) {
                    JSONObject err = new JSONObject();
                    try { err.put("error", e.getMessage()); } catch (JSONException ignored) { }
                    return err;
                }
            }
            if ("import_evidence_bundle".equals(tool)) {
                try {
                    return ledgerEngine.importEvidenceBundle(target);
                } catch (Exception e) {
                    JSONObject err = new JSONObject();
                    try { err.put("error", e.getMessage()); } catch (JSONException ignored) { }
                    return err;
                }
            }
        }

        return unavailable(tool, cluster, "Tool is cataloged but not implemented on Android runtime");
    }
}
