package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Durable shared task board and cross-agent message log modeled after DeepSeek Harness
 * (`dsh-agent-team`), using Compare-And-Set (CAS) versioned task ownership.
 */
public final class AgentTeamBoard {

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_BLOCKED = "BLOCKED";
    public static final int MAX_MESSAGES = 64;
    private static final int MAX_SUMMARY_CHARS = 2800;

    public static final class TeamTask {
        public final String id;
        public final String title;
        public final String description;
        public final String status;
        public final String owner;
        public final List<String> dependsOn;
        public final String result;
        public final int version;
        public final long updatedAtMs;

        TeamTask(String id, String title, String description, String status, String owner,
                 List<String> dependsOn, String result, int version, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.status = status;
            this.owner = owner;
            this.dependsOn = dependsOn == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(dependsOn));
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
                JSONArray deps = new JSONArray();
                for (String dep : dependsOn) deps.put(dep);
                obj.put("depends_on", deps);
                obj.put("result", result);
                obj.put("version", version);
                obj.put("updated_at_ms", updatedAtMs);
            } catch (Exception ignored) { }
            return obj;
        }

        static TeamTask fromJson(JSONObject obj) {
            List<String> deps = new ArrayList<String>();
            JSONArray depsArr = obj.optJSONArray("depends_on");
            if (depsArr != null) {
                for (int i = 0; i < depsArr.length(); i++) {
                    String d = depsArr.optString(i, "").trim();
                    if (!d.isEmpty()) deps.add(d);
                }
            }
            return new TeamTask(
                    obj.optString("id", ""),
                    obj.optString("title", ""),
                    obj.optString("description", ""),
                    normalizeStatus(obj.optString("status", STATUS_OPEN)),
                    obj.optString("owner", ""),
                    deps,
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

    private final File boardFile;
    private final Map<String, TeamTask> tasks = new LinkedHashMap<String, TeamTask>();
    private final ArrayDeque<TeamMessage> messages = new ArrayDeque<TeamMessage>();
    private int nextTaskSeq = 1;
    private int nextMsgSeq = 1;

    public AgentTeamBoard(File workDir) {
        File teamDir = workDir != null ? new File(workDir, ".team") : null;
        this.boardFile = teamDir != null ? new File(teamDir, "board.json") : null;
        loadFromDisk();
    }

    public synchronized BoardOpResult createTask(String title, String description, List<String> dependsOn) {
        String cleanTitle = title == null ? "" : title.trim();
        if (cleanTitle.isEmpty()) {
            return new BoardOpResult(false, "title is required", null);
        }
        String cleanDesc = description == null ? "" : description.trim();
        List<String> deps = new ArrayList<String>();
        if (dependsOn != null) {
            for (String dep : dependsOn) {
                if (dep != null && !dep.trim().isEmpty()) {
                    deps.add(dep.trim());
                }
            }
        }
        String id = "t" + (nextTaskSeq++);
        while (tasks.containsKey(id)) {
            id = "t" + (nextTaskSeq++);
        }
        TeamTask created = new TeamTask(
                id, cleanTitle, cleanDesc, STATUS_OPEN, "", deps, "", 1, System.currentTimeMillis());
        tasks.put(id, created);
        saveToDisk();
        return new BoardOpResult(true, "Created task " + id + " (v1): " + cleanTitle, created);
    }

    public synchronized BoardOpResult claimTask(String taskId, String owner, int expectedVersion) {
        String id = safeTrim(taskId);
        String cleanOwner = safeTrim(owner);
        if (id.isEmpty() || cleanOwner.isEmpty()) {
            return new BoardOpResult(false, "task_id and owner are required", null);
        }
        TeamTask existing = tasks.get(id);
        if (existing == null) {
            return new BoardOpResult(false, "Task not found: " + id, null);
        }
        if (expectedVersion >= 0 && existing.version != expectedVersion) {
            return new BoardOpResult(false,
                    "CAS_CONFLICT on " + id + ": expected v" + expectedVersion + " but current is v" + existing.version,
                    existing);
        }
        if (STATUS_DONE.equals(existing.status)) {
            return new BoardOpResult(false, "Task " + id + " is already DONE by " + existing.owner, existing);
        }
        if (STATUS_IN_PROGRESS.equals(existing.status) && !existing.owner.isEmpty()
                && !existing.owner.equals(cleanOwner)) {
            return new BoardOpResult(false,
                    "CAS_CONFLICT: task " + id + " already owned by '" + existing.owner + "' (v" + existing.version + ")",
                    existing);
        }
        String blockedReason = unsatisfiedDependencies(existing);
        if (!blockedReason.isEmpty()) {
            return new BoardOpResult(false, blockedReason, existing);
        }
        TeamTask updated = new TeamTask(
                existing.id, existing.title, existing.description, STATUS_IN_PROGRESS,
                cleanOwner, existing.dependsOn, existing.result,
                existing.version + 1, System.currentTimeMillis());
        tasks.put(id, updated);
        saveToDisk();
        return new BoardOpResult(true, "Claimed " + id + " for " + cleanOwner + " (v" + updated.version + ")", updated);
    }

    public synchronized BoardOpResult updateTask(String taskId, String owner, String status,
                                               String result, int expectedVersion) {
        String id = safeTrim(taskId);
        if (id.isEmpty()) {
            return new BoardOpResult(false, "task_id is required", null);
        }
        TeamTask existing = tasks.get(id);
        if (existing == null) {
            return new BoardOpResult(false, "Task not found: " + id, null);
        }
        if (expectedVersion >= 0 && existing.version != expectedVersion) {
            return new BoardOpResult(false,
                    "CAS_CONFLICT on " + id + ": expected v" + expectedVersion + " but current is v" + existing.version,
                    existing);
        }
        String nextStatus = normalizeStatus(status);
        String nextOwner = safeTrim(owner).isEmpty() ? existing.owner : safeTrim(owner);
        if (STATUS_IN_PROGRESS.equals(nextStatus)) {
            if (!existing.owner.isEmpty() && !nextOwner.isEmpty() && !existing.owner.equals(nextOwner)
                    && STATUS_IN_PROGRESS.equals(existing.status)) {
                return new BoardOpResult(false,
                        "CAS_CONFLICT: task " + id + " already owned by '" + existing.owner + "'",
                        existing);
            }
            String blockedReason = unsatisfiedDependencies(existing);
            if (!blockedReason.isEmpty()) {
                return new BoardOpResult(false, blockedReason, existing);
            }
        }
        String nextResult = result != null ? result.trim() : existing.result;
        if (nextResult.length() > 1600) {
            nextResult = nextResult.substring(0, 1600) + "... [truncated]";
        }
        TeamTask updated = new TeamTask(
                existing.id, existing.title, existing.description, nextStatus,
                nextOwner, existing.dependsOn, nextResult,
                existing.version + 1, System.currentTimeMillis());
        tasks.put(id, updated);
        saveToDisk();
        return new BoardOpResult(true,
                "Updated " + id + " -> " + updated.status + " (owner=" + updated.owner + ", v" + updated.version + ")",
                updated);
    }

    public synchronized TeamMessage postMessage(String from, String to, String body) {
        String cleanFrom = safeTrim(from).isEmpty() ? "coordinator" : safeTrim(from);
        String cleanTo = safeTrim(to).isEmpty() ? "all" : safeTrim(to);
        String cleanBody = safeTrim(body);
        if (cleanBody.length() > 800) {
            cleanBody = cleanBody.substring(0, 800) + "... [truncated]";
        }
        TeamMessage msg = new TeamMessage("m" + (nextMsgSeq++), cleanFrom, cleanTo, cleanBody, System.currentTimeMillis());
        messages.addLast(msg);
        while (messages.size() > MAX_MESSAGES) {
            messages.removeFirst();
        }
        saveToDisk();
        return msg;
    }

    public synchronized List<TeamMessage> readMessages(String recipient) {
        String target = safeTrim(recipient);
        List<TeamMessage> out = new ArrayList<TeamMessage>();
        for (TeamMessage msg : messages) {
            if (target.isEmpty() || "all".equalsIgnoreCase(msg.to) || target.equalsIgnoreCase(msg.to)
                    || target.equalsIgnoreCase(msg.from)) {
                out.add(msg);
            }
        }
        return out;
    }

    public synchronized List<TeamTask> listTasks() {
        return Collections.unmodifiableList(new ArrayList<TeamTask>(tasks.values()));
    }

    public synchronized String renderCompactSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("[TEAM BOARD: ").append(tasks.size()).append(" task(s), ")
                .append(messages.size()).append(" message(s)]\n");
        if (tasks.isEmpty()) {
            sb.append("(no tasks created yet)\n");
        } else {
            for (TeamTask t : tasks.values()) {
                sb.append("- ").append(t.id).append(" [").append(t.status).append(" v").append(t.version);
                if (!t.owner.isEmpty()) sb.append(" owner=").append(t.owner);
                if (!t.dependsOn.isEmpty()) sb.append(" deps=").append(String.join(",", t.dependsOn));
                sb.append("] ").append(t.title);
                if (!t.result.isEmpty()) {
                    String snippet = t.result.replace('\n', ' ').trim();
                    if (snippet.length() > 140) snippet = snippet.substring(0, 140) + "...";
                    sb.append(" => ").append(snippet);
                }
                sb.append('\n');
                if (sb.length() > MAX_SUMMARY_CHARS - 400) {
                    sb.append("... (older/remaining tasks omitted)\n");
                    break;
                }
            }
        }
        if (!messages.isEmpty()) {
            sb.append("RECENT MESSAGES:\n");
            List<TeamMessage> all = new ArrayList<TeamMessage>(messages);
            int start = Math.max(0, all.size() - 8);
            for (int i = start; i < all.size(); i++) {
                TeamMessage m = all.get(i);
                sb.append("  * ").append(m.from).append(" -> ").append(m.to).append(": ")
                        .append(m.body.replace('\n', ' ')).append('\n');
                if (sb.length() > MAX_SUMMARY_CHARS) break;
            }
        }
        String res = sb.toString().trim();
        return res.length() > MAX_SUMMARY_CHARS ? res.substring(0, MAX_SUMMARY_CHARS) + "\n...[truncated]" : res;
    }

    private String unsatisfiedDependencies(TeamTask task) {
        if (task.dependsOn.isEmpty()) return "";
        List<String> pending = new ArrayList<String>();
        for (String depId : task.dependsOn) {
            TeamTask dep = tasks.get(depId);
            if (dep == null || !STATUS_DONE.equals(dep.status)) {
                pending.add(depId);
            }
        }
        if (pending.isEmpty()) return "";
        return "DEPENDENCY_BLOCKED: " + task.id + " waiting on unfinished task(s): " + String.join(", ", pending);
    }

    private static String normalizeStatus(String raw) {
        String s = safeTrim(raw).toUpperCase(Locale.US);
        if (STATUS_IN_PROGRESS.equals(s) || "INPROGRESS".equals(s) || "RUNNING".equals(s)) return STATUS_IN_PROGRESS;
        if (STATUS_DONE.equals(s) || "COMPLETED".equals(s)) return STATUS_DONE;
        if (STATUS_BLOCKED.equals(s) || "FAILED".equals(s)) return STATUS_BLOCKED;
        return STATUS_OPEN;
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private void loadFromDisk() {
        if (boardFile == null || !boardFile.isFile() || !boardFile.canRead()) {
            return;
        }
        try {
            byte[] raw = Files.readAllBytes(boardFile.toPath());
            JSONObject root = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            nextTaskSeq = Math.max(1, root.optInt("next_task_seq", 1));
            nextMsgSeq = Math.max(1, root.optInt("next_msg_seq", 1));
            JSONArray tArr = root.optJSONArray("tasks");
            if (tArr != null) {
                for (int i = 0; i < tArr.length(); i++) {
                    JSONObject item = tArr.optJSONObject(i);
                    if (item == null) continue;
                    TeamTask t = TeamTask.fromJson(item);
                    if (!t.id.isEmpty()) tasks.put(t.id, t);
                }
            }
            JSONArray mArr = root.optJSONArray("messages");
            if (mArr != null) {
                for (int i = 0; i < mArr.length(); i++) {
                    JSONObject item = mArr.optJSONObject(i);
                    if (item == null) continue;
                    messages.addLast(TeamMessage.fromJson(item));
                }
            }
        } catch (Throwable ignored) { }
    }

    private void saveToDisk() {
        if (boardFile == null) return;
        try {
            File parent = boardFile.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            JSONObject root = new JSONObject();
            root.put("next_task_seq", nextTaskSeq);
            root.put("next_msg_seq", nextMsgSeq);
            JSONArray tArr = new JSONArray();
            for (TeamTask t : tasks.values()) tArr.put(t.toJson());
            root.put("tasks", tArr);
            JSONArray mArr = new JSONArray();
            for (TeamMessage m : messages) mArr.put(m.toJson());
            root.put("messages", mArr);
            try (FileOutputStream fos = new FileOutputStream(boardFile)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }
}
