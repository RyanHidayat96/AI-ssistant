package com.aissistant.app.rea.engine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Engine implementing REA's network packet inspection, PCAP dissection,
 * and live on-device tcpdump capture.
 */
public final class ReaNetworkEngine {

    public static final int LINKTYPE_ETHERNET = 1;
    public static final int LINKTYPE_LINUX_SLL = 113;

    private final ReaAndroidEngine.CommandExecutor executor;

    public ReaNetworkEngine() {
        this(new ReaAndroidEngine.CommandExecutor() {
            @Override
            public String execute(String command) {
                try {
                    Process process = Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int r;
                    try (InputStream is = process.getInputStream()) {
                        while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
                    }
                    process.waitFor();
                    return bos.toString(StandardCharsets.UTF_8.name());
                } catch (Throwable t) {
                    return "";
                }
            }
        });
    }

    public ReaNetworkEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : new ReaAndroidEngine.CommandExecutor() {
            @Override public String execute(String cmd) { return ""; }
        };
    }

    /**
     * Inspects a PCAP file header and summarizes packet capture metrics.
     */
    public JSONObject inspectPcapCapture(File pcapFile) {
        JSONObject res = new JSONObject();
        if (pcapFile == null || !pcapFile.exists()) return res;

        try {
            byte[] hdr = readFileBytes(pcapFile, 24);
            if (hdr.length < 24) return res;

            int magic = readIntLe(hdr, 0);
            boolean isPcap = (magic == 0xa1b2c3d4 || magic == 0xd4c3b2a1 || magic == 0xa1b23c4d);
            boolean isPcapNg = (magic == 0x0a0d0d0a);
            res.put("valid_pcap", isPcap || isPcapNg);
            if (!isPcap && !isPcapNg) return res;

            int major = readShortLe(hdr, 4);
            int minor = readShortLe(hdr, 6);
            int snaplen = readIntLe(hdr, 16);
            int linkType = readIntLe(hdr, 20);

            res.put("format", isPcapNg ? "pcapng" : "pcap");
            res.put("version", major + "." + minor);
            res.put("snaplen", snaplen);
            res.put("link_type", linkType == LINKTYPE_ETHERNET ? "ETHERNET" : (linkType == LINKTYPE_LINUX_SLL ? "LINUX_COOKED" : "LINKTYPE_" + linkType));
            res.put("file_size_bytes", pcapFile.length());

            // Scan packet count
            int packetCount = countPcapPackets(pcapFile, isPcapNg);
            res.put("total_packets", packetCount);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Parses packet summaries from the capture file.
     */
    public JSONArray inspectPacketCapture(File pcapFile, int limit) {
        JSONArray arr = new JSONArray();
        if (pcapFile == null || !pcapFile.exists()) return arr;
        int max = limit <= 0 ? 50 : Math.min(limit, 500);

        try (FileInputStream fis = new FileInputStream(pcapFile)) {
            byte[] gh = new byte[24];
            if (fis.read(gh) < 24) return arr;
            int magic = readIntLe(gh, 0);
            if (magic != 0xa1b2c3d4 && magic != 0xd4c3b2a1 && magic != 0xa1b23c4d) return arr;

            byte[] ph = new byte[16];
            int idx = 0;
            while (fis.read(ph) == 16 && idx < max) {
                int sec = readIntLe(ph, 0);
                int usec = readIntLe(ph, 4);
                int caplen = readIntLe(ph, 8);
                int origlen = readIntLe(ph, 12);

                if (caplen <= 0 || caplen > 65535) break;
                byte[] pktData = new byte[caplen];
                int read = fis.read(pktData);
                if (read < caplen) break;

                JSONObject p = new JSONObject();
                p.put("index", idx++);
                p.put("timestamp_sec", sec);
                p.put("captured_len", caplen);
                p.put("original_len", origlen);

                // Dissect IP/TCP/UDP
                dissectPacketBrief(pktData, p);
                arr.put(p);
            }
        } catch (Throwable ignored) { }
        return arr;
    }

    /**
     * Deeply inspects and dissects headers and payload fields of a specific packet.
     */
    public JSONObject inspectPacketFields(File pcapFile, int packetIndex) {
        JSONObject res = new JSONObject();
        if (pcapFile == null || !pcapFile.exists() || packetIndex < 0) return res;

        try (FileInputStream fis = new FileInputStream(pcapFile)) {
            byte[] gh = new byte[24];
            if (fis.read(gh) < 24) return res;

            byte[] ph = new byte[16];
            int current = 0;
            while (fis.read(ph) == 16) {
                int caplen = readIntLe(ph, 8);
                if (caplen <= 0 || caplen > 65535) break;
                byte[] pktData = new byte[caplen];
                fis.read(pktData);

                if (current == packetIndex) {
                    res.put("packet_index", packetIndex);
                    res.put("length_bytes", caplen);
                    dissectPacketFull(pktData, res);
                    break;
                }
                current++;
            }
        } catch (Throwable ignored) { }
        return res;
    }

    /**
     * Starts live packet capture via root tcpdump in the background.
     */
    public JSONObject startLiveCapture(String iface, String filter, int maxPackets, File outFile) {
        JSONObject res = new JSONObject();
        String i = (iface == null || iface.isEmpty()) ? "any" : iface;
        int count = maxPackets <= 0 ? 100 : Math.min(maxPackets, 1000);
        String path = outFile != null ? outFile.getAbsolutePath() : "/data/local/tmp/capture.pcap";

        String cmd = "tcpdump -i " + shellQuote(i) + " -c " + count + " -w " + shellQuote(path);
        if (filter != null && !filter.trim().isEmpty()) {
            cmd += " " + shellQuote(filter.trim());
        }
        cmd += " >/dev/null 2>&1 & echo $!";

        String pidOut = executor.execute(cmd).trim();
        try {
            res.put("status", "STARTED");
            res.put("interface", i);
            res.put("max_packets", count);
            res.put("out_file", path);
            res.put("pid", pidOut);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Stops any running live capture.
     */
    public JSONObject stopLiveCapture() {
        JSONObject res = new JSONObject();
        executor.execute("killall -9 tcpdump");
        try {
            res.put("status", "STOPPED");
        } catch (JSONException ignored) { }
        return res;
    }

    // Packet Dissection Helpers
    private static void dissectPacketBrief(byte[] data, JSONObject out) throws JSONException {
        if (data.length < 14) return;
        int etherType = ((data[12] & 0xFF) << 8) | (data[13] & 0xFF);
        int ipOffset = 14;

        if (etherType == 0x0800 && data.length >= ipOffset + 20) { // IPv4
            int proto = data[ipOffset + 9] & 0xFF;
            String srcIp = formatIp(data, ipOffset + 12);
            String dstIp = formatIp(data, ipOffset + 16);
            out.put("protocol", proto == 6 ? "TCP" : (proto == 17 ? "UDP" : "IP_" + proto));
            out.put("src_ip", srcIp);
            out.put("dst_ip", dstIp);

            int ihl = (data[ipOffset] & 0x0F) * 4;
            int transOffset = ipOffset + ihl;
            if (data.length >= transOffset + 4) {
                int srcPort = ((data[transOffset] & 0xFF) << 8) | (data[transOffset + 1] & 0xFF);
                int dstPort = ((data[transOffset + 2] & 0xFF) << 8) | (data[transOffset + 3] & 0xFF);
                out.put("src_port", srcPort);
                out.put("dst_port", dstPort);
            }
        }
    }

    private static void dissectPacketFull(byte[] data, JSONObject out) throws JSONException {
        dissectPacketBrief(data, out);
        JSONObject eth = new JSONObject();
        if (data.length >= 14) {
            eth.put("dst_mac", formatMac(data, 0));
            eth.put("src_mac", formatMac(data, 6));
            eth.put("ethertype", String.format("0x%04x", ((data[12] & 0xFF) << 8) | (data[13] & 0xFF)));
            out.put("ethernet_header", eth);
        }

        // Add payload preview
        if (data.length > 54) {
            int payloadLen = data.length - 54;
            out.put("payload_bytes", payloadLen);
            String ascii = new String(data, 54, Math.min(payloadLen, 128), StandardCharsets.US_ASCII);
            out.put("payload_preview", ascii.replaceAll("[^\\x20-\\x7e]", "."));
        }
    }

    private static String formatIp(byte[] d, int off) {
        return (d[off] & 0xFF) + "." + (d[off + 1] & 0xFF) + "." + (d[off + 2] & 0xFF) + "." + (d[off + 3] & 0xFF);
    }

    private static String formatMac(byte[] d, int off) {
        return String.format("%02x:%02x:%02x:%02x:%02x:%02x", d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4], d[off + 5]);
    }

    private static int countPcapPackets(File f, boolean isPcapNg) {
        if (isPcapNg) return 1;
        int count = 0;
        try (FileInputStream fis = new FileInputStream(f)) {
            fis.skip(24);
            byte[] ph = new byte[16];
            while (fis.read(ph) == 16) {
                int caplen = readIntLe(ph, 8);
                if (caplen <= 0 || caplen > 65535) break;
                fis.skip(caplen);
                count++;
            }
        } catch (Throwable ignored) { }
        return count;
    }

    private static byte[] readFileBytes(File f, int len) {
        byte[] b = new byte[len];
        try (FileInputStream fis = new FileInputStream(f)) {
            int r = fis.read(b);
            if (r > 0 && r < len) {
                byte[] res = new byte[r];
                System.arraycopy(b, 0, res, 0, r);
                return res;
            }
            return b;
        } catch (Throwable ignored) {
            return new byte[0];
        }
    }

    private static int readIntLe(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static int readShortLe(byte[] data, int offset) {
        if (offset + 2 > data.length) return 0;
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
