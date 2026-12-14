package com.aissistant.app.data;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Durable per-session log, backed by Rust {@code data.session_log} with single-threaded async writes.
 */
public final class SessionLog {

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private final File dir;
    private final File bak;
    private final Map<String, Integer> rows = new HashMap<String, Integer>();

    public SessionLog(File filesDir) {
        File d = new File(filesDir, "sessions");
        try { if (!d.exists()) d.mkdirs(); } catch (Throwable ignored) { }
        this.dir = d;
        this.bak = new File(filesDir, "sessions.bak.json");
    }

    public static String safe(String id) {
        if (id == null || id.isEmpty()) return "default";
        return NativeCore.callString("data.session_log", "safe", id);
    }

    /** append one bubble; flushed right away so a process kill cannot lose it */
    public void append(String sid, JSONObject row) {
        if (row == null) return;
        final String id = sid == null ? "" : sid;
        final String rowRaw = row.toString();
        synchronized (rows) { Integer n = rows.get(id); rows.put(id, n == null ? 1 : n + 1); }
        IO.execute(new Runnable() {
            @Override public void run() {
                NativeCore.callBoolean("data.session_log", "append", dir.getAbsolutePath(), id, rowRaw);
            }
        });
    }

    /** bubbles read back from this session's log, in append order */
    public JSONArray read(String sid) {
        try {
            String raw = NativeCore.callString(
                    "data.session_log", "read", dir.getAbsolutePath(), sid == null ? "" : sid);
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    /** session ids that have a non-empty log */
    public List<String> ids() {
        List<String> out = new ArrayList<String>();
        try {
            String raw = NativeCore.callString("data.session_log", "ids", dir.getAbsolutePath());
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String id = arr.optString(i, "");
                if (!id.isEmpty()) out.add(id);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** make the log mirror the session exactly (after a session was saved / cleared / deleted) */
    public void sync(String sid, JSONArray bubbles, String title) {
        if (sid == null || sid.isEmpty()) return;
        final String id = sid;
        final String bubblesRaw = bubbles == null ? "[]" : bubbles.toString();
        final int mem = bubbles == null ? 0 : bubbles.length();
        synchronized (rows) { rows.put(id, mem); }
        IO.execute(new Runnable() {
            @Override public void run() {
                NativeCore.callBoolean("data.session_log", "sync", dir.getAbsolutePath(), id, bubblesRaw);
            }
        });
    }

    public void delete(final String sid) {
        if (sid == null || sid.isEmpty()) return;
        synchronized (rows) { rows.remove(sid); }
        IO.execute(new Runnable() {
            @Override public void run() {
                NativeCore.callBoolean("data.session_log", "delete", dir.getAbsolutePath(), sid);
            }
        });
    }

    /** rolling copy of the last good session blob, used when the prefs blob will not parse */
    public void backup(String raw) {
        if (raw == null || raw.isEmpty()) return;
        final String s = raw;
        IO.execute(new Runnable() {
            @Override public void run() {
                NativeCore.callBoolean("data.session_log", "backup", bak.getAbsolutePath(), s);
            }
        });
    }

    public String readBackup() {
        return NativeCore.callString("data.session_log", "readBackup", bak.getAbsolutePath());
    }
}
