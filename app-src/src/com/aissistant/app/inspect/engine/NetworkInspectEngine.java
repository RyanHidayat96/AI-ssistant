package com.aissistant.app.inspect.engine;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Thin JNI facade over Rust {@code inspect.extra} PCAP inspection and packet dissection,
 * with live tcpdump execution via {@link AndroidInspectEngine.CommandExecutor}.
 */
public final class NetworkInspectEngine {

    public static final int LINKTYPE_ETHERNET = 1;
    public static final int LINKTYPE_LINUX_SLL = 113;

    private final AndroidInspectEngine.CommandExecutor executor;

    public NetworkInspectEngine() {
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

    public NetworkInspectEngine(AndroidInspectEngine.CommandExecutor executor) {
        this.executor = executor != null ? executor : cmd -> "";
    }

    public JSONObject inspectPcapCapture(File pcapFile) {
        if (pcapFile == null || !pcapFile.exists()) return new JSONObject();
        return parseObject(NativeCore.callString(
                "inspect.extra", "inspectPcapCapture", pcapFile.getAbsolutePath()));
    }

    public JSONArray inspectPacketCapture(File pcapFile, int limit) {
        if (pcapFile == null || !pcapFile.exists()) return new JSONArray();
        return parseArray(NativeCore.callString(
                "inspect.extra", "inspectPacketCapture", pcapFile.getAbsolutePath(), limit));
    }

    public JSONObject inspectPacketFields(File pcapFile, int packetIndex) {
        if (pcapFile == null || !pcapFile.exists() || packetIndex < 0) return new JSONObject();
        return parseObject(NativeCore.callString(
                "inspect.extra", "inspectPacketFields", pcapFile.getAbsolutePath(), packetIndex));
    }

    public JSONObject startLiveCapture(String iface, String filter, int maxPackets, File outFile) {
        JSONObject plan = parseObject(NativeCore.callString(
                "inspect.extra", "networkBuildCapturePlan",
                iface, filter, maxPackets, outFile != null ? outFile.getAbsolutePath() : null));
        String pidOut = executor.execute(plan.optString("cmd", "")).trim();
        JSONObject res = new JSONObject();
        try {
            res.put("status", "STARTED");
            res.put("interface", plan.optString("interface", "any"));
            res.put("max_packets", plan.optInt("max_packets", 100));
            res.put("out_file", plan.optString("out_file", "/data/local/tmp/capture.pcap"));
            res.put("pid", pidOut);
        } catch (JSONException ignored) { }
        return res;
    }

    public JSONObject stopLiveCapture() {
        JSONObject res = new JSONObject();
        executor.execute("killall -9 tcpdump");
        try { res.put("status", "STOPPED"); } catch (JSONException ignored) { }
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
}
