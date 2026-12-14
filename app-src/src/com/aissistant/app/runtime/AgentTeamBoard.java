package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI handle facade + DTOs over Rust {@code runtime-teamwork-rs} durable shared task board.
 */
public final class AgentTeamBoard {

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_BLOCKED = "BLOCKED";
    public static final String STATUS_DELETED = "DELETED";
    public static final int MAX_TASKS = 64;
    public static final int MAX_MESSAGES = 64;

    public static final class TeamTask {
        public final String id;
        public final String title;
        public final String description;
        public final String status;
        public final String owner;
        public final List<String> dependsOn;
        public final List<String> writeScopes;
        public final String result;
        public final int version;
        public final long updatedAtMs;

        TeamTask(String id, String title, String description, String status, String owner,
                 List<String> dependsOn, String result, int version, long updatedAtMs) {
            this(id, title, description, status, owner, dependsOn, null, result, version, updatedAtMs);
        }

        TeamTask(String id, String title, String description, String status, String owner,
                 List<String> dependsOn, List<String> writeScopes, String result,
                 int version, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.status = status;
            this.owner = owner;
            this.dependsOn = dependsOn == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(dependsOn));
            this.writeScopes = writeScopes == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(writeScopes));
            this.result = result;
            this.version = version;
            this.updatedAtMs = updatedAtMs;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("title", title);
                obj.put("description", description);
                obj.put("status", status);
                obj.put("owner", owner);
                obj.put("depends_on", new JSONArray(dependsOn));
                obj.put("write_scopes", new JSONArray(writeScopes));
                obj.put("result", result);
                obj.put("version", version);
                obj.put("updated_at_ms", updatedAtMs);
            } catch (Exception ignored) { }
            return obj;
        }

        static TeamTask fromJson(JSONObject obj) {
            if (obj == null) return null;
            return new TeamTask(
                    obj.optString("id", ""),
                    obj.optString("title", ""),
                    obj.optString("description", ""),
                    obj.optString("status", STATUS_OPEN),
                    obj.optString("owner", ""),
                    jsonToList(obj.optJSONArray("depends_on")),
                    jsonToList(obj.optJSONArray("write_scopes")),
                    obj.optString("result", ""),
                    Math.max(1, obj.optInt("version", 1)),
                    obj.optLong("updated_at_ms", 0L));
        }
    }

    public static final class TeamMessage {
        public final String id;
        public final String from;
        public final String to;
        public final String body;
        public final long timestampMs;

        TeamMessage(String id, String from, String to, String body, long timestampMs) {
            this.id = id;
            this.from = from;
            this.to = to;
            this.body = body;
            this.timestampMs = timestampMs;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("from", from);
                obj.put("to", to);
                obj.put("body", body);
                obj.put("timestamp_ms", timestampMs);
            } catch (Exception ignored) { }
            return obj;
        }

        static TeamMessage fromJson(JSONObject obj) {
            if (obj == null) return null;
            return new TeamMessage(
                    obj.optString("id", ""),
                    obj.optString("from", "coordinator"),
                    obj.optString("to", "all"),
                    obj.optString("body", ""),
                    obj.optLong("timestamp_ms", 0L));
        }
    }

    public static final class BoardOpResult {
        public final boolean ok;
        public final String message;
        public final TeamTask task;

        BoardOpResult(boolean ok, String message, TeamTask task) {
            this.ok = ok;
            this.message = message == null ? "" : message;
            this.task = task;
        }
    }

    private final long nativeHandle;

    public AgentTeamBoard(File workDir) {
        String base = workDir != null ? workDir.getAbsolutePath() : null;
        this.nativeHandle = AissistantCoreNative.callLong(
                "runtime-teamwork-rs", "boardNew", base);
    }

    public BoardOpResult createTask(String title, String description, List<String> dependsOn) {
        return createTask(title, description, dependsOn, null);
    }

    public BoardOpResult createTask(String title, String description,
                                    List<String> dependsOn, List<String> writeScopes) {
        String depsJson = dependsOn == null ? null : new JSONArray(dependsOn).toString();
        String scopesJson = writeScopes == null ? null : new JSONArray(writeScopes).toString();
        return parseOpResult(AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardCreateTask",
                nativeHandle, title, description, depsJson, scopesJson));
    }

    public BoardOpResult claimTask(String taskId, String owner, int expectedVersion) {
        return applyAction(owner, false, taskId, "claim", owner,
                null, null, null, null, null, expectedVersion);
    }

    public BoardOpResult updateTask(String taskId, String owner, String status,
                                    String result, int expectedVersion) {
        return parseOpResult(AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardUpdateTask",
                nativeHandle, taskId, owner, status, result, expectedVersion));
    }

    public BoardOpResult applyAction(String caller, boolean isLead, String taskId,
                                     String action, String targetOwner,
                                     String title, String description,
                                     List<String> dependsOn, List<String> writeScopes,
                                     String result, int expectedVersion) {
        JSONObject p = new JSONObject();
        try {
            p.put("caller", caller == null ? "" : caller);
            p.put("isLead", isLead);
            p.put("taskId", taskId == null ? "" : taskId);
            p.put("action", action == null ? "" : action);
            p.put("targetOwner", targetOwner == null ? "" : targetOwner);
            p.put("title", title != null ? title : JSONObject.NULL);
            p.put("description", description != null ? description : JSONObject.NULL);
            p.put("dependsOn", dependsOn != null ? new JSONArray(dependsOn) : JSONObject.NULL);
            p.put("writeScopes", writeScopes != null ? new JSONArray(writeScopes) : JSONObject.NULL);
            p.put("result", result != null ? result : JSONObject.NULL);
            p.put("expectedVersion", expectedVersion);
        } catch (Exception ignored) { }
        return parseOpResult(AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardApplyAction", nativeHandle, p.toString()));
    }

    public TeamTask getTask(String taskId) {
        String raw = AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardGetTask", nativeHandle, taskId);
        if (raw == null || raw.isEmpty() || "null".equals(raw)) return null;
        try {
            return TeamTask.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    public boolean isTaskReady(TeamTask task) {
        if (task == null) return false;
        return AissistantCoreNative.callBoolean(
                "runtime-teamwork-rs", "boardIsTaskReady", nativeHandle, task.id);
    }

    public List<String> writeScopeWarnings(TeamTask task) {
        if (task == null) return Collections.emptyList();
        String raw = AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardWriteScopeWarnings", nativeHandle, task.id);
        try {
            return Collections.unmodifiableList(jsonToList(new JSONArray(raw)));
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public TeamMessage postMessage(String from, String to, String body) {
        String raw = AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardPostMessage", nativeHandle, from, to, body);
        try {
            return TeamMessage.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return new TeamMessage("", "coordinator", "all", "", 0L);
        }
    }

    public List<TeamMessage> readMessages(String recipient) {
        String raw = AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardReadMessages", nativeHandle, recipient);
        List<TeamMessage> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                TeamMessage m = TeamMessage.fromJson(arr.optJSONObject(i));
                if (m != null) out.add(m);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public List<TeamTask> listTasks() {
        String raw = AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardListTasks", nativeHandle);
        List<TeamTask> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                TeamTask t = TeamTask.fromJson(arr.optJSONObject(i));
                if (t != null) out.add(t);
            }
        } catch (Throwable ignored) { }
        return Collections.unmodifiableList(out);
    }

    public String renderCompactSummary() {
        return renderFilteredSummary(null, null, null, null, null, null);
    }

    public String renderFilteredSummary(String taskId, String statusFilter, String ownerFilter,
                                        Boolean unownedFilter, Boolean readyFilter,
                                        String rosterSection) {
        JSONObject p = new JSONObject();
        try {
            p.put("taskId", taskId == null ? "" : taskId);
            p.put("statusFilter", statusFilter == null ? "" : statusFilter);
            p.put("ownerFilter", ownerFilter == null ? "" : ownerFilter);
            p.put("unownedFilter", unownedFilter != null ? unownedFilter : JSONObject.NULL);
            p.put("readyFilter", readyFilter != null ? readyFilter : JSONObject.NULL);
            p.put("rosterSection", rosterSection == null ? "" : rosterSection);
        } catch (Exception ignored) { }
        return AissistantCoreNative.callString(
                "runtime-teamwork-rs", "boardRenderFilteredSummary", nativeHandle, p.toString());
    }

    private static BoardOpResult parseOpResult(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            TeamTask t = o.isNull("task") ? null : TeamTask.fromJson(o.optJSONObject("task"));
            return new BoardOpResult(o.optBoolean("ok", false), o.optString("message", ""), t);
        } catch (Throwable e) {
            return new BoardOpResult(false, "Board RPC error: " + e.getMessage(), null);
        }
    }

    private static List<String> jsonToList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }
}
