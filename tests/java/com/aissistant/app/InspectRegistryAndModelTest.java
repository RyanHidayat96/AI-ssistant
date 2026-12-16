package com.aissistant.app;

import com.aissistant.app.inspect.InspectToolRegistry;
import com.aissistant.app.inspect.model.BinaryMetadata;
import com.aissistant.app.inspect.model.EvidenceBundle;
import com.aissistant.app.inspect.model.ProcedureInfo;
import com.aissistant.app.inspect.model.ReconstructionLedger;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Unit test suite for Phase 0: Inspection Tool Registry & Data Models.
 */
public final class InspectRegistryAndModelTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testToolRegistryInventory();
        testToolRegistryClustering();
        testToolRegistrySchema();
        testBinaryMetadataModel();
        testProcedureInfoModel();
        testReconstructionLedgerModel();
        testEvidenceBundleModel();
        System.out.println("InspectRegistryAndModelTest: PASS");
    }

    private static void testToolRegistryInventory() {
        check(InspectToolRegistry.totalToolCount() == 209,
                "Expected exactly 209 inspection tools in registry, found: " + InspectToolRegistry.totalToolCount());
        check(InspectToolRegistry.hasTool("open_binary"), "Should resolve bare tool name 'open_binary'");
        check(InspectToolRegistry.hasTool("mcp__inspect__open_binary"), "Should resolve MCP prefixed 'mcp__inspect__open_binary'");
        check(InspectToolRegistry.hasTool("  mcp__inspect__open_binary "), "Should resolve trimmed MCP prefixed name");
        check(InspectToolRegistry.hasTool("start_frida_session"), "Should resolve 'start_frida_session'");
        check(InspectToolRegistry.hasTool("inspect_android_package"), "Should resolve 'inspect_android_package'");
        check(InspectToolRegistry.hasTool("inspect_sqlite_database"), "Should resolve 'inspect_sqlite_database'");
        check(!InspectToolRegistry.hasTool("non_existent_tool_12345"), "Should not resolve unknown tool");
    }

    private static void testToolRegistryClustering() {
        List<String> clusters = Arrays.asList(
                InspectToolRegistry.CLUSTER_ANDROID_ADB,
                InspectToolRegistry.CLUSTER_BINARY_NATIVE,
                InspectToolRegistry.CLUSTER_DYNAMIC_FRIDA,
                InspectToolRegistry.CLUSTER_MANAGED_RUNTIME,
                InspectToolRegistry.CLUSTER_WEB_JAVASCRIPT,
                InspectToolRegistry.CLUSTER_NETWORK_PACKET,
                InspectToolRegistry.CLUSTER_RECONSTRUCTION_LEDGER,
                InspectToolRegistry.CLUSTER_DEBUGGER_BRIDGE
        );

        int sumTools = 0;
        for (String c : clusters) {
            List<String> tools = InspectToolRegistry.toolsForCluster(c);
            check(!tools.isEmpty(), "Cluster " + c + " should not be empty");
            sumTools += tools.size();
        }
        check(sumTools == 209, "Sum of all clustered tools must equal 209, got: " + sumTools);

        check(InspectToolRegistry.CLUSTER_ANDROID_ADB.equals(InspectToolRegistry.clusterFor("inspect_android_package")),
                "inspect_android_package belongs to CLUSTER_ANDROID_ADB");
        check(InspectToolRegistry.CLUSTER_BINARY_NATIVE.equals(InspectToolRegistry.clusterFor("procedure_assembly")),
                "procedure_assembly belongs to CLUSTER_BINARY_NATIVE");
        check(InspectToolRegistry.CLUSTER_DYNAMIC_FRIDA.equals(InspectToolRegistry.clusterFor("instrument_with_frida")),
                "instrument_with_frida belongs to CLUSTER_DYNAMIC_FRIDA");
    }

    private static void testToolRegistrySchema() {
        JSONObject schema = InspectToolRegistry.schemaFor("open_binary");
        check(schema != null, "Schema for open_binary should not be null");
        check("open_binary".equals(schema.optString("name")), "Generated schema name should be open_binary");
        JSONObject params = schema.optJSONObject("parameters");
        check(params != null, "Parameters schema required");
        check("object".equals(params.optString("type")), "Parameters schema type should be object");
    }

    private static void testBinaryMetadataModel() {
        BinaryMetadata meta = new BinaryMetadata(
                "/data/local/tmp/libtarget.so",
                BinaryMetadata.FORMAT_ELF,
                "aarch64",
                64,
                true,
                0x1000L,
                102400L,
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                28,
                150,
                Arrays.asList("libc.so", "libm.so", "liblog.so")
        );

        JSONObject json = meta.toJson();
        BinaryMetadata restored = BinaryMetadata.fromJson(json);

        check("/data/local/tmp/libtarget.so".equals(restored.path()), "Path restored");
        check(BinaryMetadata.FORMAT_ELF.equals(restored.format()), "Format restored");
        check("aarch64".equals(restored.architecture()), "Arch restored");
        check(restored.bits() == 64, "Bits restored");
        check(restored.isLittleEndian(), "Endian restored");
        check(restored.entryPoint() == 0x1000L, "Entry point restored");
        check(restored.fileSize() == 102400L, "File size restored");
        check(restored.sectionCount() == 28, "Section count restored");
        check(restored.symbolCount() == 150, "Symbol count restored");
        check(restored.importedLibraries().contains("liblog.so"), "Imported libs restored");
    }

    private static void testProcedureInfoModel() {
        Map<Long, String> comments = new HashMap<>();
        comments.put(0x2004L, "License check branch here");

        ProcedureInfo proc = new ProcedureInfo(
                "_Z12verifyVIPStatusP7Context",
                "verifyVIPStatus(Context*)",
                0x2000L,
                64L,
                ".text",
                Arrays.asList("sub sp, sp, #0x20", "mov x0, #1", "ret"),
                "bool verifyVIPStatus(Context* ctx) { return true; }",
                Arrays.asList("main", "initApp"),
                Arrays.asList("strcmp", "getenv"),
                comments
        );

        JSONObject json = proc.toJson();
        ProcedureInfo restored = ProcedureInfo.fromJson(json);

        check("_Z12verifyVIPStatusP7Context".equals(restored.name()), "Name restored");
        check("verifyVIPStatus(Context*)".equals(restored.demangledName()), "Demangled name restored");
        check(restored.address() == 0x2000L, "Address restored");
        check(restored.size() == 64L, "Size restored");
        check(restored.instructions().size() == 3, "Instructions restored");
        check(restored.callers().contains("main"), "Callers restored");
        check(restored.callees().contains("strcmp"), "Callees restored");
        check("License check branch here".equals(restored.comments().get(0x2004L)), "Comments restored");
    }

    private static void testReconstructionLedgerModel() {
        ReconstructionLedger ledger = new ReconstructionLedger("com.target.app");
        ledger.addObligation("obl_license", "Decompile license validation routine");
        ledger.addObligation("obl_ui", "Locate VIP feature unlock button");
        ledger.recordUnknown("unk_crypto", "Cipher algorithm used for token verification", "AES-GCM or Chacha20");

        check(ledger.coveragePercentage() == 0.0, "Initial coverage should be 0.0%");

        ledger.resolveObligation("obl_license");
        // 1 of 3 resolved = 33.3%
        check(Math.abs(ledger.coveragePercentage() - 33.3) < 0.2, "Coverage after 1 obligation resolved");

        ledger.resolveUnknown("unk_crypto", "Confirmed AES-256-CBC via OpenSSL symbols");
        // 2 of 3 resolved = 66.7%
        check(Math.abs(ledger.coveragePercentage() - 66.7) < 0.2, "Coverage after 1 unknown resolved");

        JSONObject json = ledger.toJson();
        ReconstructionLedger restored = ReconstructionLedger.fromJson(json);

        check("com.target.app".equals(restored.target()), "Target restored");
        check(restored.resolvedObligations().contains("obl_license"), "Resolved obligations restored");
        check(restored.unknownsList().size() == 1, "Unknowns list restored");
    }

    private static void testEvidenceBundleModel() {
        EvidenceBundle bundle = new EvidenceBundle("bundle_101", "com.example.targetapp", 1700000000L, "AI-ssistant Inspect");
        bundle.addObservation("pm path com.example.targetapp", "package:/data/app/~~.../base.apk", "");
        bundle.addArtifact("/data/local/tmp/base.apk", "abcdef123456", "apk");

        JSONObject json = bundle.toJson();
        EvidenceBundle restored = EvidenceBundle.fromJson(json);

        check("bundle_101".equals(restored.bundleId()), "Bundle ID restored");
        check("com.example.targetapp".equals(restored.target()), "Target restored");
        check(restored.observations().size() == 1, "Observations restored");
        check(restored.artifacts().size() == 1, "Artifacts restored");
        check("abcdef123456".equals(restored.artifacts().get(0).optString("sha256")), "Artifact hash restored");
    }
}
