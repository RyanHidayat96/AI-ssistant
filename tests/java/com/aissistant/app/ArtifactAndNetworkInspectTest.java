package com.aissistant.app;

import com.aissistant.app.inspect.engine.ArtifactInspectEngine;
import com.aissistant.app.inspect.engine.NetworkInspectEngine;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Unit test suite for Phase 6: Inspect Artifacts, ASAR Bundles & Network PCAP Engine.
 */
public final class ArtifactAndNetworkInspectTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testArtifactInspection();
        testAsarInspection();
        testBundleComparison();
        testArchiveTraversalRejected();
        testFirmwareRegionScan();
        testPcapInspectionAndDissection();
        System.out.println("ArtifactAndNetworkInspectTest: PASS");
    }

    private static void testArtifactInspection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_art_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File testFile = new File(tmpDir, "test.elf");

            byte[] elfBytes = new byte[]{0x7F, 'E', 'L', 'F', 2, 1, 1, 0};
            try (FileOutputStream fos = new FileOutputStream(testFile)) {
                fos.write(elfBytes);
            }

            ArtifactInspectEngine engine = new ArtifactInspectEngine();
            JSONObject info = engine.inspectArtifact(testFile);

            check("ELF".equals(info.optString("detected_type")), "Type must be ELF");
            check(info.optLong("size_bytes") == 8, "Size must be 8");
            check(!info.optString("sha256").isEmpty(), "SHA-256 must be computed");
            check(info.has("entropy"), "Entropy must be present");

            testFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Artifact inspection test failed", e);
        }
    }

    private static void testAsarInspection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_asar_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File asarFile = new File(tmpDir, "app.asar");

            // Build minimal valid ASAR archive
            String jsonManifest = "{\"files\":{\"main.js\":{\"size\":42,\"offset\":\"0\"},\"package.json\":{\"size\":20,\"offset\":\"42\"}}}";
            byte[] jsonBytes = jsonManifest.getBytes(StandardCharsets.UTF_8);
            int jsonLen = jsonBytes.length;

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            // pickleSize = 4
            writeIntLe(bos, 4);
            // headerSize = jsonLen + 8
            writeIntLe(bos, jsonLen + 8);
            // headerStringSize = jsonLen + 4
            writeIntLe(bos, jsonLen + 4);
            // jsonStringLen = jsonLen
            writeIntLe(bos, jsonLen);
            bos.write(jsonBytes);

            try (FileOutputStream fos = new FileOutputStream(asarFile)) {
                fos.write(bos.toByteArray());
            }

            ArtifactInspectEngine engine = new ArtifactInspectEngine();
            JSONObject asarRes = engine.inspectAsar(asarFile);

            check(asarRes.optBoolean("valid_asar"), "Must be valid ASAR");
            check(asarRes.optInt("total_files_count") == 2, "Expected 2 files in ASAR");
            check(asarRes.optJSONArray("files").toString().contains("main.js"), "Must contain main.js");

            asarFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("ASAR inspection test failed", e);
        }
    }

    private static void testBundleComparison() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_bundle_diff_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File zipA = new File(tmpDir, "bundleA.zip");
            File zipB = new File(tmpDir, "bundleB.zip");

            try (ZipOutputStream zA = new ZipOutputStream(new FileOutputStream(zipA))) {
                zA.putNextEntry(new ZipEntry("file1.txt"));
                zA.write("original".getBytes(StandardCharsets.UTF_8));
                zA.closeEntry();
                zA.putNextEntry(new ZipEntry("removed.txt"));
                zA.write("to_be_removed".getBytes(StandardCharsets.UTF_8));
                zA.closeEntry();
            }

            try (ZipOutputStream zB = new ZipOutputStream(new FileOutputStream(zipB))) {
                zB.putNextEntry(new ZipEntry("file1.txt"));
                zB.write("modified_version".getBytes(StandardCharsets.UTF_8));
                zB.closeEntry();
                zB.putNextEntry(new ZipEntry("added.txt"));
                zB.write("new_file".getBytes(StandardCharsets.UTF_8));
                zB.closeEntry();
            }

            ArtifactInspectEngine engine = new ArtifactInspectEngine();
            JSONObject diff = engine.compareBundles(zipA, zipB);

            check(diff.optJSONArray("added_files").length() == 1, "Expected 1 added file");
            check(diff.optJSONArray("removed_files").length() == 1, "Expected 1 removed file");
            check(diff.optJSONArray("modified_files").length() == 1, "Expected 1 modified file");
            check(diff.optInt("total_changes") == 3, "Total changes must be 3");

            zipA.delete();
            zipB.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Bundle comparison test failed", e);
        }
    }

    private static void testArchiveTraversalRejected() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_zip_slip_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File zipFile = new File(tmpDir, "unsafe.zip");
            File output = new File(tmpDir, "output");
            File escaped = new File(tmpDir, "escaped.txt");

            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
                zos.putNextEntry(new ZipEntry("../escaped.txt"));
                zos.write("must not escape".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }

            JSONObject result = new ArtifactInspectEngine().extractArtifact(zipFile, output);
            check(!result.optBoolean("success"), "Traversal archive must fail extraction");
            check(result.optString("error").contains("escapes destination"), "Traversal failure must be explicit");
            check(!escaped.exists(), "Traversal archive must not write outside destination");

            zipFile.delete();
            output.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Archive traversal test failed", e);
        }
    }

    private static void testFirmwareRegionScan() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_fw_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File fwFile = new File(tmpDir, "firmware.bin");

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            // Pad 100 bytes
            for (int i = 0; i < 100; i++) bos.write(0);
            // Squashfs signature: 'hsqs'
            bos.write(new byte[]{'h', 's', 'q', 's', 0, 0, 0, 0});
            // Gzip signature: 0x1F, 0x8B
            bos.write(new byte[]{(byte) 0x1F, (byte) 0x8B, 8, 0});

            try (FileOutputStream fos = new FileOutputStream(fwFile)) {
                fos.write(bos.toByteArray());
            }

            ArtifactInspectEngine engine = new ArtifactInspectEngine();
            JSONObject fw = engine.inspectFirmwareRegions(fwFile);

            JSONArray sigs = fw.optJSONArray("discovered_signatures");
            check(sigs != null && sigs.length() >= 2, "Expected at least 2 discovered signatures");
            check(sigs.toString().contains("squashfs"), "Must discover squashfs");
            check(sigs.toString().contains("gzip"), "Must discover gzip");

            fwFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Firmware region scan test failed", e);
        }
    }

    private static void testPcapInspectionAndDissection() {
        try {
            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_pcap_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File pcapFile = new File(tmpDir, "capture.pcap");

            byte[] pcapBytes = buildMinimalPcapWithIpv4Tcp();
            try (FileOutputStream fos = new FileOutputStream(pcapFile)) {
                fos.write(pcapBytes);
            }

            NetworkInspectEngine engine = new NetworkInspectEngine();
            JSONObject capture = engine.inspectPcapCapture(pcapFile);

            check(capture.optBoolean("valid_pcap"), "Must be valid PCAP");
            check("ETHERNET".equals(capture.optString("link_type")), "Link type must be ETHERNET");
            check(capture.optInt("total_packets") == 1, "Total packets must be 1");

            JSONArray packets = engine.inspectPacketCapture(pcapFile, 10);
            check(packets.length() == 1, "Packet count must be 1");
            JSONObject p0 = packets.getJSONObject(0);
            check("TCP".equals(p0.optString("protocol")), "Protocol must be TCP");
            check("192.168.1.100".equals(p0.optString("src_ip")), "Src IP must be 192.168.1.100");
            check("8.8.8.8".equals(p0.optString("dst_ip")), "Dst IP must be 8.8.8.8");
            check(p0.optInt("dst_port") == 443, "Dst port must be 443");

            JSONObject fields = engine.inspectPacketFields(pcapFile, 0);
            check(fields.has("ethernet_header"), "Fields must have ethernet header");

            pcapFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("PCAP inspection test failed", e);
        }
    }

    private static byte[] buildMinimalPcapWithIpv4Tcp() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // Global header (24 bytes): magic=0xa1b2c3d4, v2.4, thiszone=0, sigfigs=0, snaplen=65535, linktype=1 (Ethernet)
        writeIntLe(bos, 0xa1b2c3d4);
        writeShortLe(bos, 2);
        writeShortLe(bos, 4);
        writeIntLe(bos, 0);
        writeIntLe(bos, 0);
        writeIntLe(bos, 65535);
        writeIntLe(bos, 1);

        // Packet payload: Ethernet (14) + IPv4 (20) + TCP (20) + data (4) = 58 bytes
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        // Ethernet: Dst MAC (6), Src MAC (6), EtherType = 0x0800 (IPv4)
        pkt.write(new byte[]{0, 1, 2, 3, 4, 5,  6, 7, 8, 9, 10, 11,  0x08, 0x00});
        // IPv4: Version/IHL=0x45, TOS=0, TotalLen=44 (20 ip + 24 tcp/data), ID=1, Flags=0, TTL=64, Proto=6 (TCP), Checksum=0
        pkt.write(new byte[]{0x45, 0x00, 0x00, 44,  0x00, 0x01, 0x00, 0x00,  64, 6, 0x00, 0x00});
        // Src IP: 192.168.1.100
        pkt.write(new byte[]{(byte) 192, (byte) 168, 1, 100});
        // Dst IP: 8.8.8.8
        pkt.write(new byte[]{8, 8, 8, 8});
        // TCP: SrcPort=54321 (0xd431), DstPort=443 (0x01bb), Seq=1, Ack=0, DataOff=0x50, Flags=0x02 (SYN), Win=65535, Chk=0, Urg=0
        pkt.write(new byte[]{(byte) 0xd4, 0x31,  0x01, (byte) 0xbb,  0, 0, 0, 1,  0, 0, 0, 0,  0x50, 0x02, (byte) 0xff, (byte) 0xff,  0, 0, 0, 0});
        // 4 bytes payload
        pkt.write(new byte[]{'H', 'T', 'T', 'P'});

        byte[] pktBytes = pkt.toByteArray();

        // Packet header (16 bytes): ts_sec=1700000000, ts_usec=0, incl_len=pktBytes.length, orig_len=pktBytes.length
        writeIntLe(bos, 1700000000);
        writeIntLe(bos, 0);
        writeIntLe(bos, pktBytes.length);
        writeIntLe(bos, pktBytes.length);
        bos.write(pktBytes);

        return bos.toByteArray();
    }

    private static void writeIntLe(ByteArrayOutputStream bos, int v) {
        bos.write(v & 0xFF);
        bos.write((v >> 8) & 0xFF);
        bos.write((v >> 16) & 0xFF);
        bos.write((v >> 24) & 0xFF);
    }

    private static void writeShortLe(ByteArrayOutputStream bos, int v) {
        bos.write(v & 0xFF);
        bos.write((v >> 8) & 0xFF);
    }
}
