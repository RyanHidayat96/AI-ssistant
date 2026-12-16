package com.aissistant.app.inspect.adapter;

import com.aissistant.app.inspect.InspectToolRegistry;
import com.aissistant.app.inspect.engine.AndroidInspectEngine;
import com.aissistant.app.inspect.engine.ArtifactInspectEngine;
import com.aissistant.app.inspect.engine.BinaryInspectEngine;
import com.aissistant.app.inspect.engine.FridaInspectEngine;
import com.aissistant.app.inspect.engine.LedgerInspectEngine;
import com.aissistant.app.inspect.engine.ManagedInspectEngine;
import com.aissistant.app.inspect.engine.NetworkInspectEngine;
import com.aissistant.app.runtime.adapter.DeviceCapabilities;
import com.aissistant.app.runtime.adapter.ToolAdapter;
import com.aissistant.core.NativeCore;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.Set;

/**
 * Thin JNI-backed {@link ToolAdapter} for on-device inspection dispatch.
 * Schema definition, argument lifting, alias normalization, and capability checks live in Rust {@code inspect.adapter}.
 */
public final class InspectToolAdapter implements ToolAdapter {

    private final LedgerInspectEngine ledgerEngine;
    private final AndroidInspectEngine androidEngine;
    private final BinaryInspectEngine binaryEngine;
    private final FridaInspectEngine fridaEngine;
    private final ManagedInspectEngine managedEngine;
    @SuppressWarnings("unused")
    private final ArtifactInspectEngine artifactEngine;
    private final NetworkInspectEngine networkEngine;

    public InspectToolAdapter() {
        this.ledgerEngine = new LedgerInspectEngine();
        this.androidEngine = new AndroidInspectEngine();
        this.binaryEngine = new BinaryInspectEngine();
        this.fridaEngine = new FridaInspectEngine();
        this.managedEngine = new ManagedInspectEngine();
        this.artifactEngine = new ArtifactInspectEngine();
        this.networkEngine = new NetworkInspectEngine();
    }

    public InspectToolAdapter(AndroidInspectEngine.CommandExecutor commandExecutor) {
        this(commandExecutor, null);
    }

    public InspectToolAdapter(AndroidInspectEngine.CommandExecutor commandExecutor,
                              AndroidInspectEngine.PublicAndroidBridge publicBridge) {
        this.ledgerEngine = new LedgerInspectEngine();
        this.androidEngine = new AndroidInspectEngine(commandExecutor, publicBridge);
        this.binaryEngine = new BinaryInspectEngine();
        this.fridaEngine = new FridaInspectEngine(commandExecutor);
        this.managedEngine = new ManagedInspectEngine();
        this.artifactEngine = new ArtifactInspectEngine();
        this.networkEngine = new NetworkInspectEngine(commandExecutor);
    }

    public InspectToolAdapter(LedgerInspectEngine ledgerEngine, AndroidInspectEngine androidEngine,
                          BinaryInspectEngine binaryEngine, FridaInspectEngine fridaEngine,
                          ManagedInspectEngine managedEngine, ArtifactInspectEngine artifactEngine,
                          NetworkInspectEngine networkEngine) {
        this.ledgerEngine = ledgerEngine != null ? ledgerEngine : new LedgerInspectEngine();
        this.androidEngine = androidEngine != null ? androidEngine : new AndroidInspectEngine();
        this.binaryEngine = binaryEngine != null ? binaryEngine : new BinaryInspectEngine();
        this.fridaEngine = fridaEngine != null ? fridaEngine : new FridaInspectEngine();
        this.managedEngine = managedEngine != null ? managedEngine : new ManagedInspectEngine();
        this.artifactEngine = artifactEngine != null ? artifactEngine : new ArtifactInspectEngine();
        this.networkEngine = networkEngine != null ? networkEngine : new NetworkInspectEngine();
    }

    @Override
    public String id() {
        return "inspect_dispatch";
    }

    @Override
    public String name() {
        return "inspect_dispatch";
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
        return NativeCore.callBoolean("inspect.adapter", "launchesTargetApp", rawTool);
    }

    @Override
    public JSONObject toolDefinition() throws Exception {
        return new JSONObject(NativeCore.callString("inspect.adapter", "adapterToolDefinition"));
    }

    @Override
    public String execute(JSONObject arguments, DeviceCapabilities capabilities) throws Exception {
        String preTarget = arguments != null ? arguments.optString("target", "").trim() : "";
        boolean targetIsFile = !preTarget.isEmpty() && new File(preTarget).isFile();
        boolean hasRoot = capabilities != null && capabilities.has(DeviceCapabilities.CAP_ROOT_SHELL);
        boolean hasFrida = capabilities != null && capabilities.has(DeviceCapabilities.CAP_FRIDA_RUNTIME);
        boolean hasPublicApi = androidEngine.hasPublicBridge();

        JSONObject plan = new JSONObject(NativeCore.callString(
                "inspect.adapter",
                "adapterPrepareExecution",
                arguments == null ? null : arguments.toString(),
                targetIsFile,
                hasRoot,
                hasFrida,
                hasPublicApi));

        String action = plan.optString("action", "");
        if ("return_text".equals(action)) {
            return plan.optString("text", "[INSPECT ERROR]");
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

        boolean preferPublicApi = !hasRoot && hasPublicApi;
        JSONObject result = executeCluster(tool, cluster, target, options, plan, preferPublicApi);
        if (result == null) {
            result = new JSONObject(NativeCore.callString(
                    "inspect.adapter",
                    "adapterUnavailable",
                    tool,
                    cluster,
                    "No Android executor is bound for this inspection operation"));
        }
        return result.toString(2);
    }

    public JSONObject executeDirect(String rawTool, String target, JSONObject options) {
        try {
            return new JSONObject(NativeCore.callString(
                    "inspect.adapter", "adapterExecuteDirect", rawTool, target));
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
                                      JSONObject options, JSONObject plan, boolean preferPublicApi) {
        File targetFile = resolveTargetFile(target, options);

        if (InspectToolRegistry.CLUSTER_ANDROID_ADB.equals(cluster)) {
            if ("inspect_android_package".equals(tool) || "inspect_adb_package".equals(tool)) {
                if (targetFile != null && targetFile.exists()
                        && (targetFile.getName().endsWith(".apk") || targetFile.getName().endsWith(".zip"))) {
                    return androidEngine.inspectPackage(targetFile.getName(), targetFile, preferPublicApi);
                }
                return androidEngine.inspectPackage(target, targetFile, preferPublicApi);
            }
            if ("list_adb_packages".equals(tool)) {
                return wrap("packages", androidEngine.listPackages(options.optString("filter", null), preferPublicApi));
            }
            if ("resolve_adb_packages".equals(tool)) {
                return wrap("matches", androidEngine.resolvePackages(target, preferPublicApi));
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
            if ("inspect_adb_device".equals(tool)) return androidEngine.inspectDevice(preferPublicApi);
            if ("inspect_adb_display".equals(tool)) return androidEngine.inspectDisplay(preferPublicApi);
            if ("inspect_adb_window".equals(tool)) return androidEngine.inspectWindow(preferPublicApi);
            if ("start_adb_activity".equals(tool)) return androidEngine.startActivity(target, preferPublicApi);
            if ("stop_adb_app".equals(tool)) return androidEngine.stopApp(target);
        } else if (InspectToolRegistry.CLUSTER_BINARY_NATIVE.equals(cluster)) {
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
        } else if (InspectToolRegistry.CLUSTER_DYNAMIC_FRIDA.equals(cluster)) {
            if ("start_frida_session".equals(tool)) return fridaEngine.startSession(target, options);
            if ("close_frida_session".equals(tool)) return fridaEngine.closeSession(target);
            if ("resume_frida_session".equals(tool)) return fridaEngine.resumeSession(target);
            if ("frida_session_status".equals(tool)) return fridaEngine.sessionStatus(target);
            if ("list_frida_devices".equals(tool)) return wrap("devices", fridaEngine.listDevices());
            if ("list_frida_processes".equals(tool)) return wrap("processes", fridaEngine.listProcesses(options.optString("filter", target)));
            if ("instrument_with_frida".equals(tool)) {
                return fridaEngine.instrumentBounded(
                        target,
                        options.optString("template", FridaInspectEngine.TEMPLATE_SSL_UNPINNING),
                        options.optString("script", null),
                        options.optInt("duration_sec", 8),
                        options.optBoolean("spawn", false));
            }
            if ("trace_dylib_resolution".equals(tool)) return fridaEngine.traceDylibResolution(target);
            if ("trace_application_feature".equals(tool)) return fridaEngine.traceApplicationFeature(target, options.optString("feature", "feature"));
        } else if (InspectToolRegistry.CLUSTER_MANAGED_RUNTIME.equals(cluster)) {
            if ("identify_flutter_build".equals(tool)) return managedEngine.identifyFlutterBuild(targetFile);
            if ("inspect_dart_aot".equals(tool)) return managedEngine.inspectDartAot(targetFile);
            if ("inspect_go_binary".equals(tool)) return managedEngine.inspectGoBinary(targetFile);
            if ("inspect_rust_binary".equals(tool)) return managedEngine.inspectRustBinary(targetFile);
            if ("inspect_wasm_artifact".equals(tool)) return managedEngine.inspectWasmArtifact(targetFile);
            if ("inspect_sqlite_database".equals(tool)) return managedEngine.inspectSqliteDatabase(targetFile, options.optString("query", null), options.optInt("limit", 50));
            if ("inspect_evm_interface".equals(tool)) return managedEngine.inspectEvmInterface(options.optString("bytecode", target));
        } else if (InspectToolRegistry.CLUSTER_NETWORK_PACKET.equals(cluster)) {
            if ("inspect_pcap_capture".equals(tool)) return networkEngine.inspectPcapCapture(targetFile);
            if ("inspect_packet_capture".equals(tool)) return wrap("packets", networkEngine.inspectPacketCapture(targetFile, options.optInt("limit", 50)));
            if ("inspect_packet_fields".equals(tool)) return networkEngine.inspectPacketFields(targetFile, options.optInt("index", 0));
        } else if (InspectToolRegistry.CLUSTER_RECONSTRUCTION_LEDGER.equals(cluster)) {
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
                    "inspect.adapter",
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
