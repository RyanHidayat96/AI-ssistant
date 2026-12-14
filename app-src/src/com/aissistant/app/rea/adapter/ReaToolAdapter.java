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
import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.Set;

/**
 * Thin JNI-backed {@link ToolAdapter} for REA reverse-engineering dispatch.
 * Schema definition, argument lifting, alias normalization, and capability checks live in Rust {@code rea.adapter}.
 */
public final class ReaToolAdapter implements ToolAdapter {

    private final ReaLedgerEngine ledgerEngine;
    private final ReaAndroidEngine androidEngine;
    private final ReaBinaryEngine binaryEngine;
    private final ReaFridaEngine fridaEngine;
    private final ReaManagedEngine managedEngine;
    @SuppressWarnings("unused")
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
        return "rea_dispatch";
    }

    @Override
    public String name() {
        return "rea_dispatch";
    }

    @Override
    public Set<String> requiredCapabilities() {
        return Collections.emptySet();
    }

    @Override
    public boolean isOperational() {
        return true;
    }

    public static boolean launchesTargetApp(String rawTool) {
        return NativeCore.callBoolean("rea.adapter", "launchesTargetApp", rawTool);
    }

    @Override
    public JSONObject toolDefinition() throws Exception {
        return new JSONObject(NativeCore.callString("rea.adapter", "adapterToolDefinition"));
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        String preTarget = arguments != null ? arguments.optString("target", "").trim() : "";
        boolean targetIsFile = !preTarget.isEmpty() && new File(preTarget).isFile();
        boolean hasRoot = capabilities != null && capabilities.has(DeviceCapabilities.CAP_ROOT_SHELL);
        boolean hasFrida = capabilities != null && capabilities.has(DeviceCapabilities.CAP_FRIDA_RUNTIME);

        JSONObject plan = new JSONObject(NativeCore.callString(
                "rea.adapter",
                "adapterPrepareExecution",
                arguments == null ? null : arguments.toString(),
                targetIsFile,
                hasRoot,
                hasFrida));

        String action = plan.optString("action", "");
        if ("return_text".equals(action)) {
            return plan.optString("text", "[REA ERROR]");
        }
        if ("return_json".equals(action)) {
            JSONObject obj = plan.optJSONObject("result");
            return (obj != null ? obj : new JSONObject()).toString(2);
        }

        String tool = plan.optString("tool", "");
        String cluster = plan.optString("cluster", "");
        String target = plan.optString("target", "");
        JSONObject options = plan.optJSONObject("options");
        if (options == null) options = new JSONObject();

        JSONObject result = executeCluster(tool, cluster, target, options, plan);
        if (result == null) {
            result = new JSONObject(NativeCore.callString(
                    "rea.adapter",
                    "adapterUnavailable",
                    tool,
                    cluster,
                    "No Android executor is bound for this REA operation"));
        }
        return result.toString(2);
    }

    public JSONObject executeDirect(String rawTool, String target, JSONObject options) {
        try {
            return new JSONObject(NativeCore.callString(
                    "rea.adapter", "adapterExecuteDirect", rawTool, target));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private File resolveTargetFile(String target, JSONObject options) {
        File targetFile = target.isEmpty() ? null : new File(target);
        if ((targetFile == null || !targetFile.exists()) && !target.isEmpty()) {
            String resolved = androidEngine.resolvePackageApkPath(target);
            if (!resolved.isEmpty()) targetFile = new File(resolved);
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
        return targetFile;
    }

    private JSONObject executeCluster(String tool, String cluster, String target,
                                      JSONObject options, JSONObject plan) {
        File targetFile = resolveTargetFile(target, options);

        if (ReaToolRegistry.CLUSTER_ANDROID_ADB.equals(cluster)) {
            if ("inspect_android_package".equals(tool) || "inspect_adb_package".equals(tool)) {
                if (targetFile != null && targetFile.exists()
                        && (targetFile.getName().endsWith(".apk") || targetFile.getName().endsWith(".zip"))) {
                    return androidEngine.inspectPackage(targetFile.getName(), targetFile);
                }
                return androidEngine.inspectPackage(target, targetFile);
            }
            if ("list_adb_packages".equals(tool)) {
                return wrap("packages", androidEngine.listPackages(options.optString("filter", null)));
            }
            if ("resolve_adb_packages".equals(tool)) {
                return wrap("matches", androidEngine.resolvePackages(target));
            }
            if ("search_android_classes".equals(tool)) {
                String q = plan.optString("search_query", "");
                return wrap("classes", androidEngine.searchClasses(targetFile, q, options.optInt("limit", 50)));
            }
            if ("inspect_android_class".equals(tool)) {
                JSONObject out = androidEngine.inspectClass(targetFile, plan.optString("class_name", ""));
                if (!out.optBoolean("found", false)) {
                    putSafe(out, "usage_hint", "Pass target=\"/path/to/base.apk\" and options={\"class\":\"pkg.ClassName\"}");
                }
                return out;
            }
            if ("inspect_android_method".equals(tool)) {
                JSONObject out = androidEngine.inspectMethod(
                        targetFile, plan.optString("class_name", ""), plan.optString("method_name", ""));
                if (!out.optBoolean("found", false)) {
                    putSafe(out, "usage_hint", "Pass target=\"/path/to/base.apk\" and options={\"class\":\"pkg.ClassName\",\"method\":\"methodName\"}");
                }
                return out;
            }
            if ("trace_android_references".equals(tool)) {
                String q = plan.optString("trace_query", "");
                JSONObject out = androidEngine.traceReferences(targetFile, q);
                if (q.isEmpty()) {
                    putSafe(out, "usage_hint",
                            "Pass target=\"/path/to/base.apk\" and options={\"query\":\"pkg.ClassName.method\"} or options={\"class\":\"pkg.ClassName\",\"method\":\"methodName\"}");
                }
                return out;
            }
            if ("project_android_application_graph".equals(tool)) return androidEngine.projectApplicationGraph(target, targetFile);
            if ("inspect_adb_device".equals(tool)) return androidEngine.inspectDevice();
            if ("inspect_adb_display".equals(tool)) return androidEngine.inspectDisplay();
            if ("inspect_adb_window".equals(tool)) return androidEngine.inspectWindow();
            if ("start_adb_activity".equals(tool)) return androidEngine.startActivity(target);
            if ("stop_adb_app".equals(tool)) return androidEngine.stopApp(target);
        } else if (ReaToolRegistry.CLUSTER_BINARY_NATIVE.equals(cluster)) {
            if ("open_binary".equals(tool) || "binary_overview".equals(tool)) return binaryEngine.openBinary(targetFile).toJson();
            if ("list_sections".equals(tool) || "list_segments".equals(tool)) return wrap("sections", binaryEngine.listSections(targetFile));
            if ("list_symbols".equals(tool) || "list_names".equals(tool)) return wrap("symbols", binaryEngine.listSymbols(targetFile));
            if ("list_strings".equals(tool)) return wrap("strings", binaryEngine.listStrings(targetFile, options.optInt("min_length", 4), options.optInt("limit", 100)));
            if ("search_strings".equals(tool)) return wrap("matches", binaryEngine.searchStrings(targetFile, options.optString("query", target), options.optInt("limit", 50)));
            if ("procedure_assembly".equals(tool) || "read_function_instructions".equals(tool)) return binaryEngine.procedureAssembly(targetFile, options.optString("symbol", target));
            if ("demangle_swift".equals(tool) || "demangle".equals(tool)) {
                JSONObject o = new JSONObject();
                putSafe(o, "symbol", target);
                putSafe(o, "demangled", binaryEngine.demangle(target));
                return o;
            }
            if ("read_bytes".equals(tool)) return wrap("dump", binaryEngine.readBytes(targetFile, options.optLong("offset", 0), options.optInt("length", 128)));
        } else if (ReaToolRegistry.CLUSTER_DYNAMIC_FRIDA.equals(cluster)) {
            if ("start_frida_session".equals(tool)) return fridaEngine.startSession(target, options);
            if ("close_frida_session".equals(tool)) return fridaEngine.closeSession(target);
            if ("resume_frida_session".equals(tool)) return fridaEngine.resumeSession(target);
            if ("frida_session_status".equals(tool)) return fridaEngine.sessionStatus(target);
            if ("list_frida_devices".equals(tool)) return wrap("devices", fridaEngine.listDevices());
            if ("list_frida_processes".equals(tool)) return wrap("processes", fridaEngine.listProcesses(options.optString("filter", target)));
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
            if ("inspect_packet_capture".equals(tool)) return wrap("packets", networkEngine.inspectPacketCapture(targetFile, options.optInt("limit", 50)));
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
                    return errorJson(e.getMessage());
                }
            }
            if ("import_evidence_bundle".equals(tool)) {
                try {
                    return ledgerEngine.importEvidenceBundle(target);
                } catch (Exception e) {
                    return errorJson(e.getMessage());
                }
            }
        }

        try {
            return new JSONObject(NativeCore.callString(
                    "rea.adapter",
                    "adapterUnavailable",
                    tool,
                    cluster,
                    "Tool is cataloged but not implemented on Android runtime"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static JSONObject wrap(String key, Object val) {
        JSONObject o = new JSONObject();
        try { o.put(key, val); } catch (JSONException ignored) { }
        return o;
    }

    private static void putSafe(JSONObject o, String k, String v) {
        try { o.put(k, v); } catch (JSONException ignored) { }
    }

    private static JSONObject errorJson(String msg) {
        JSONObject err = new JSONObject();
        try { err.put("error", msg); } catch (JSONException ignored) { }
        return err;
    }
}
