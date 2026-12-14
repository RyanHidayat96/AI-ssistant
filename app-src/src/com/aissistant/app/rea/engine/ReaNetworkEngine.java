package com.aissistant.app.rea.engine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Thin JNI facade over Rust {@code rea-extra-engines-rs} PCAP inspection and packet dissection,
 * with live tcpdump execution via {@link ReaAndroidEngine.CommandExecutor}.
 */
public final class ReaNetworkEngine {

    public static final int LINKTYPE_ETHERNET = 1;
    public static final int LINKTYPE_LINUX_SLL = 113;

    private final ReaAndroidEngine.CommandExecutor executor;

    public ReaNetworkEngine() {
        this(command -> {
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
        });
    }

    public ReaNetworkEngine(ReaAndroidEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : cmd -> "";
    }

    public JSONObject inspectPcapCapture(File pcapFile) {
        if (pcapFile == null || !pcapFile.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectPcapCapture", pcapFile.getAbsolutePath()));
    }

    public JSONArray inspectPacketCapture(File pcapFile, int limit) {
        if (pcapFile == null || !pcapFile.exists()) return new JSONArray();
        return parseArray(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectPacketCapture", pcapFile.getAbsolutePath(), limit));
    }

    public JSONObject inspectPacketFields(File pcapFile, int packetIndex) {
        if (pcapFile == null || !pcapFile.exists() || packetIndex < 0) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectPacketFields", pcapFile.getAbsolutePath(), packetIndex));
    }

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

    public JSONObject stopLiveCapture() {
        JSONObject res = new JSONObject();
        executor.execute("killall -9 tcpdump");
        try {
            res.put("status", "STOPPED");
        } catch (JSONException ignored) { }
        return res;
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

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
