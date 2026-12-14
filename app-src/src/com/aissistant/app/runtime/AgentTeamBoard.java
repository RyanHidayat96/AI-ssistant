package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Durable shared task board and cross-agent message log modeled after DeepSeek Harness
 * (`dsh-agent-team`), using strict Compare-And-Set (CAS) versioned task ownership,
 * DAG cycle validation, advisory write-scope overlap warnings, and atomic persistence.
 */
public final class AgentTeamBoard {

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_BLOCKED = "BLOCKED";
    public static final String STATUS_DELETED = "DELETED";
    public static final int MAX_TASKS = 64;
    public static final int MAX_MESSAGES = 64;
    private static final int MAX_SUMMARY_CHARS = 3200;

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
                JSONArray deps = new JSONArray();
                for (String dep : dependsOn) deps.put(dep);
                obj.put("depends_on", deps);
                JSONArray scopes = new JSONArray();
                for (String sc : writeScopes) scopes.put(sc);
                obj.put("write_scopes", scopes);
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
            List<String> scopes = new ArrayList<String>();
            JSONArray scopesArr = obj.optJSONArray("write_scopes");
            if (scopesArr != null) {
                for (int i = 0; i < scopesArr.length(); i++) {
                    String sc = scopesArr.optString(i, "").trim();
                    if (!sc.isEmpty()) scopes.add(sc);
                }
            }
            return new TeamTask(
                    obj.optString("id", ""),
                    obj.optString("title", ""),
                    obj.optString("description", ""),
                    normalizeStatus(obj.optString("status", STATUS_OPEN)),
                    obj.optString("owner", ""),
                    deps,
                    normalizeWriteScopes(scopes),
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
        return createTask(title, description, dependsOn, null);
    }

    public synchronized BoardOpResult createTask(String title, String description,
                                               List<String> dependsOn, List<String> writeScopes) {
        String cleanTitle = safeTrim(title);
        if (cleanTitle.isEmpty()) {
            return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: title is required", null);
        }
        int activeCount = 0;
        for (TeamTask t : tasks.values()) {
            if (!STATUS_DELETED.equals(t.status)) activeCount++;
        }
        if (activeCount >= MAX_TASKS) {
            return new BoardOpResult(false, "TEAM_TASK_LIMIT: max " + MAX_TASKS + " active tasks reached", null);
        }
        String cleanDesc = safeTrim(description);
        List<String> deps = cleanDepsList(dependsOn);
        List<String> scopes = normalizeWriteScopes(writeScopes);

        String id = "t" + nextTaskSeq;
        int seq = nextTaskSeq + 1;
        while (tasks.containsKey(id)) {
            id = "t" + (seq++);
        }
        TeamTask created = new TeamTask(
                id, cleanTitle, cleanDesc, STATUS_OPEN, "", deps, scopes, "",
                1, System.currentTimeMillis());
        String dagError = validateTaskGraph(created);
        if (!dagError.isEmpty()) {
            return new BoardOpResult(false, dagError, null);
        }
        nextTaskSeq = seq;
        tasks.put(id, created);
        saveToDisk();
        List<String> warnings = writeScopeWarnings(created);
        String msg = "Created task " + id + " (v1): " + cleanTitle
                + (warnings.isEmpty() ? "" : " [WARNINGS: " + joinStrings(warnings, "; ") + "]");
        return new BoardOpResult(true, msg, created);
    }

    public synchronized BoardOpResult claimTask(String taskId, String owner, int expectedVersion) {
        return applyAction(owner, false, taskId, "claim", owner,
                null, null, null, null, null, expectedVersion);
    }

    public synchronized BoardOpResult updateTask(String taskId, String owner, String status,
                                               String result, int expectedVersion) {
        String id = safeTrim(taskId);
        if (id.isEmpty()) {
            return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: task_id is required", null);
        }
        TeamTask existing = tasks.get(id);
        if (existing == null) {
            return new BoardOpResult(false, "TEAM_TASK_NOT_FOUND: " + id, null);
        }
        if (STATUS_DELETED.equals(existing.status)) {
            return new BoardOpResult(false, "TEAM_TASK_DELETED: task " + id + " is deleted", existing);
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
        String nextResult = capResult(result != null ? result.trim() : existing.result);
        TeamTask updated = new TeamTask(
                existing.id, existing.title, existing.description, nextStatus,
                nextOwner, existing.dependsOn, existing.writeScopes, nextResult,
                existing.version + 1, System.currentTimeMillis());
        tasks.put(id, updated);
        saveToDisk();
        List<String> warnings = writeScopeWarnings(updated);
        String msg = "Updated " + id + " -> " + updated.status
                + " (owner=" + updated.owner + ", v" + updated.version + ")"
                + (warnings.isEmpty() ? "" : " [WARNINGS: " + joinStrings(warnings, "; ") + "]");
        return new BoardOpResult(true, msg, updated);
    }

    /**
     * Strict DeepSeek Harness-compatible task state machine transition.
     * Supports: claim, release, edit, set_dependencies, complete, reopen, reassign, delete.
     */
    public synchronized BoardOpResult applyAction(String caller, boolean isLead, String taskId,
                                                String action, String targetOwner,
                                                String title, String description,
                                                List<String> dependsOn, List<String> writeScopes,
                                                String result, int expectedVersion) {
        String id = safeTrim(taskId);
        if (id.isEmpty()) {
            return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: task_id is required", null);
        }
        String act = safeTrim(action).toLowerCase(Locale.US);
        if (act.isEmpty()) {
            return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: action is required", null);
        }
        TeamTask existing = tasks.get(id);
        if (existing == null) {
            return new BoardOpResult(false, "TEAM_TASK_NOT_FOUND: " + id, null);
        }
        if (STATUS_DELETED.equals(existing.status)) {
            return new BoardOpResult(false, "TEAM_TASK_DELETED: task " + id + " is deleted", existing);
        }
        if (expectedVersion >= 0 && existing.version != expectedVersion) {
            return new BoardOpResult(false,
                    "CAS_CONFLICT on " + id + ": expected v" + expectedVersion + " but current is v" + existing.version,
                    existing);
        }
        String cleanCaller = safeTrim(caller);
        boolean isOwner = !cleanCaller.isEmpty() && cleanCaller.equalsIgnoreCase(existing.owner);

        String nextTitle = existing.title;
        String nextDesc = existing.description;
        String nextStatus = existing.status;
        String nextOwner = existing.owner;
        List<String> nextDeps = existing.dependsOn;
        List<String> nextScopes = existing.writeScopes;
        String nextResult = existing.result;

        if ("claim".equals(act)) {
            String claimOwner = cleanCaller.isEmpty() ? safeTrim(targetOwner) : cleanCaller;
            if (claimOwner.isEmpty()) {
                return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: owner is required to claim", existing);
            }
            if (!existing.owner.isEmpty() && !existing.owner.equalsIgnoreCase(claimOwner)) {
                return new BoardOpResult(false,
                        "CAS_CONFLICT: task " + id + " already owned by '" + existing.owner + "' (v" + existing.version + ")",
                        existing);
            }
            if (!STATUS_OPEN.equals(existing.status)) {
                if (STATUS_DONE.equals(existing.status)) {
                    return new BoardOpResult(false, "Task " + id + " is already DONE by " + existing.owner, existing);
                }
                return new BoardOpResult(false, "TEAM_TASK_BLOCKED: task " + id + " is " + existing.status, existing);
            }
            String blocked = unsatisfiedDependencies(existing);
            if (!blocked.isEmpty()) {
                return new BoardOpResult(false, blocked, existing);
            }
            nextStatus = STATUS_IN_PROGRESS;
            nextOwner = claimOwner;
        } else if ("release".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can release " + id, existing);
            }
            if (!STATUS_IN_PROGRESS.equals(existing.status)) {
                return new BoardOpResult(false, "TEAM_TASK_INVALID_TRANSITION: only IN_PROGRESS task can be released", existing);
            }
            nextStatus = STATUS_OPEN;
            nextOwner = "";
        } else if ("edit".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can edit " + id, existing);
            }
            if (title == null && description == null && writeScopes == null && result == null) {
                return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: edit requires title, description, write_scopes, or result", existing);
            }
            if (title != null && !safeTrim(title).isEmpty()) nextTitle = safeTrim(title);
            if (description != null) nextDesc = safeTrim(description);
            if (writeScopes != null) nextScopes = normalizeWriteScopes(writeScopes);
            if (result != null) nextResult = capResult(result.trim());
        } else if ("set_dependencies".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can set dependencies on " + id, existing);
            }
            if (dependsOn == null) {
                return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: set_dependencies requires depends_on", existing);
            }
            nextDeps = cleanDepsList(dependsOn);
        } else if ("complete".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can complete " + id, existing);
            }
            if (!STATUS_IN_PROGRESS.equals(existing.status)) {
                return new BoardOpResult(false, "TEAM_TASK_INVALID_TRANSITION: only IN_PROGRESS task can complete", existing);
            }
            nextStatus = STATUS_DONE;
            if (result != null) nextResult = capResult(result.trim());
        } else if ("reopen".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can reopen " + id, existing);
            }
            if (!STATUS_DONE.equals(existing.status)) {
                return new BoardOpResult(false, "TEAM_TASK_INVALID_TRANSITION: only DONE task can reopen", existing);
            }
            nextStatus = STATUS_OPEN;
            nextOwner = "";
        } else if ("reassign".equals(act)) {
            if (!isLead) {
                return new BoardOpResult(false, "TEAM_LEAD_REQUIRED: only coordinator can reassign tasks", existing);
            }
            if (!STATUS_OPEN.equals(existing.status) && !STATUS_IN_PROGRESS.equals(existing.status)) {
                return new BoardOpResult(false, "TEAM_TASK_INVALID_TRANSITION: only OPEN or IN_PROGRESS task can be reassigned", existing);
            }
            String newOwner = safeTrim(targetOwner);
            if (newOwner.isEmpty()) {
                nextStatus = STATUS_OPEN;
                nextOwner = "";
            } else {
                String blocked = unsatisfiedDependencies(existing);
                if (!blocked.isEmpty()) {
                    return new BoardOpResult(false, blocked, existing);
                }
                nextStatus = STATUS_IN_PROGRESS;
                nextOwner = newOwner;
            }
        } else if ("delete".equals(act)) {
            if (!isLead && !isOwner) {
                return new BoardOpResult(false, "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can delete " + id, existing);
            }
            for (TeamTask other : tasks.values()) {
                if (!STATUS_DELETED.equals(other.status) && !other.id.equals(id)
                        && other.dependsOn.contains(id)) {
                    return new BoardOpResult(false,
                            "TEAM_TASK_HAS_DEPENDENTS: task " + id + " still blocks " + other.id,
                            existing);
                }
            }
            nextStatus = STATUS_DELETED;
        } else {
            return new BoardOpResult(false, "TEAM_INVALID_ARGUMENT: unsupported action '" + act + "'", existing);
        }

        TeamTask updated = new TeamTask(
                existing.id, nextTitle, nextDesc, nextStatus,
                nextOwner, nextDeps, nextScopes, nextResult,
                existing.version + 1, System.currentTimeMillis());
        if ("set_dependencies".equals(act)) {
            String dagError = validateTaskGraph(updated);
            if (!dagError.isEmpty()) {
                return new BoardOpResult(false, dagError, existing);
            }
        }
        tasks.put(id, updated);
        saveToDisk();
        List<String> warnings = writeScopeWarnings(updated);
        String msg = "Applied " + act + " on " + id + " -> " + updated.status
                + (updated.owner.isEmpty() ? "" : " (owner=" + updated.owner + ")")
                + " (v" + updated.version + ")"
                + (warnings.isEmpty() ? "" : " [WARNINGS: " + joinStrings(warnings, "; ") + "]");
        return new BoardOpResult(true, msg, updated);
    }

    public synchronized TeamTask getTask(String taskId) {
        return tasks.get(safeTrim(taskId));
    }

    public synchronized boolean isTaskReady(TeamTask task) {
        return task != null && STATUS_OPEN.equals(task.status) && unsatisfiedDependencies(task).isEmpty();
    }

    public synchronized List<String> writeScopeWarnings(TeamTask task) {
        if (task == null || task.writeScopes.isEmpty() || STATUS_DELETED.equals(task.status)
                || STATUS_DONE.equals(task.status)) {
            return Collections.emptyList();
        }
        Set<String> warnings = new LinkedHashSet<String>();
        for (TeamTask other : tasks.values()) {
            if (other.id.equals(task.id) || !STATUS_IN_PROGRESS.equals(other.status)) continue;
            for (String left : task.writeScopes) {
                for (String right : other.writeScopes) {
                    if (scopesOverlap(left, right)) {
                        warnings.add("write scopes overlap with " + other.id
                                + (other.owner.isEmpty() ? "" : " (" + other.owner + ")"));
                    }
                }
            }
        }
        return warnings.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(warnings));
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

    /** Returns non-deleted tasks in creation order. */
    public synchronized List<TeamTask> listTasks() {
        List<TeamTask> out = new ArrayList<TeamTask>();
        for (TeamTask t : tasks.values()) {
            if (!STATUS_DELETED.equals(t.status)) {
                out.add(t);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized String renderCompactSummary() {
        return renderFilteredSummary(null, null, null, null, null, null);
    }

    public synchronized String renderFilteredSummary(String taskId, String statusFilter, String ownerFilter,
                                                     Boolean unownedFilter, Boolean readyFilter,
                                                     String rosterSection) {
        String cleanTaskId = safeTrim(taskId);
        if (!cleanTaskId.isEmpty()) {
            TeamTask t = tasks.get(cleanTaskId);
            if (t == null) {
                return "[TEAM_TASK_NOT_FOUND: " + cleanTaskId + "]";
            }
            StringBuilder detail = new StringBuilder();
            detail.append("TASK ").append(t.id).append(" [").append(t.status).append(" v").append(t.version);
            detail.append(isTaskReady(t) ? " READY" : "");
            detail.append("]\n");
            detail.append("Title: ").append(t.title).append('\n');
            if (!t.owner.isEmpty()) detail.append("Owner: ").append(t.owner).append('\n');
            if (!t.dependsOn.isEmpty()) detail.append("Depends on: ").append(joinStrings(t.dependsOn, ", ")).append('\n');
            if (!t.writeScopes.isEmpty()) detail.append("Write scopes: ").append(joinStrings(t.writeScopes, ", ")).append('\n');
            List<String> warns = writeScopeWarnings(t);
            if (!warns.isEmpty()) detail.append("Warnings: ").append(joinStrings(warns, "; ")).append('\n');
            if (!t.description.isEmpty()) detail.append("Description: ").append(t.description).append('\n');
            if (!t.result.isEmpty()) detail.append("Result: ").append(t.result).append('\n');
            return detail.toString().trim();
        }

        String cleanOwner = safeTrim(ownerFilter);
        if (!cleanOwner.isEmpty() && unownedFilter != null) {
            return "[TEAM_INVALID_ARGUMENT: owner and unowned filters cannot be combined]";
        }
        String cleanStatus = safeTrim(statusFilter).isEmpty() ? "" : normalizeStatus(statusFilter);

        List<TeamTask> active = listTasks();
        List<TeamTask> filtered = new ArrayList<TeamTask>();
        for (TeamTask t : active) {
            if (!cleanStatus.isEmpty() && !cleanStatus.equals(t.status)) continue;
            if (!cleanOwner.isEmpty() && !cleanOwner.equalsIgnoreCase(t.owner)) continue;
            if (unownedFilter != null && (t.owner.isEmpty() != unownedFilter.booleanValue())) continue;
            if (readyFilter != null && (isTaskReady(t) != readyFilter.booleanValue())) continue;
            filtered.add(t);
        }

        StringBuilder sb = new StringBuilder();
        if (rosterSection != null && !rosterSection.trim().isEmpty()) {
            sb.append(rosterSection.trim()).append("\n\n");
        }
        sb.append("[TEAM BOARD: ").append(filtered.size());
        if (filtered.size() != active.size()) sb.append("/").append(active.size());
        sb.append(" task(s), ").append(messages.size()).append(" message(s)]\n");
        if (filtered.isEmpty()) {
            sb.append(active.isEmpty() ? "(no tasks created yet)\n" : "(no tasks match filter)\n");
        } else {
            for (TeamTask t : filtered) {
                sb.append("- ").append(t.id).append(" [").append(t.status).append(" v").append(t.version);
                if (!t.owner.isEmpty()) sb.append(" owner=").append(t.owner);
                if (!t.dependsOn.isEmpty()) sb.append(" deps=").append(joinStrings(t.dependsOn, ","));
                if (!t.writeScopes.isEmpty()) sb.append(" scopes=").append(joinStrings(t.writeScopes, ","));
                if (STATUS_OPEN.equals(t.status)) {
                    sb.append(isTaskReady(t) ? " ready" : " blocked");
                }
                sb.append("] ").append(t.title);
                List<String> warns = writeScopeWarnings(t);
                if (!warns.isEmpty()) {
                    sb.append(" [WARN: ").append(joinStrings(warns, "; ")).append(']');
                }
                if (!t.result.isEmpty()) {
                    String snippet = t.result.replace('\n', ' ').trim();
                    if (snippet.length() > 140) snippet = snippet.substring(0, 140) + "...";
                    sb.append(" => ").append(snippet);
                }
                sb.append('\n');
                if (sb.length() > MAX_SUMMARY_CHARS - 420) {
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

    private String validateTaskGraph(TeamTask candidate) {
        Map<String, TeamTask> view = new LinkedHashMap<String, TeamTask>(tasks);
        view.put(candidate.id, candidate);

        for (TeamTask task : view.values()) {
            if (STATUS_DELETED.equals(task.status)) continue;
            Set<String> seen = new HashSet<String>();
            for (String blockerId : task.dependsOn) {
                if (blockerId.equals(task.id)) {
                    return "TEAM_TASK_DEPENDENCY_CYCLE: task " + task.id + " cannot depend on itself";
                }
                if (!seen.add(blockerId)) {
                    return "TEAM_INVALID_ARGUMENT: task " + task.id + " repeats dependency " + blockerId;
                }
                TeamTask blocker = view.get(blockerId);
                if (blocker == null || STATUS_DELETED.equals(blocker.status)) {
                    return "TEAM_TASK_NOT_FOUND: blocker task '" + blockerId + "' for " + task.id + " is missing or deleted";
                }
            }
        }

        Set<String> visiting = new HashSet<String>();
        Set<String> visited = new HashSet<String>();
        for (TeamTask task : view.values()) {
            String err = detectCycleDfs(task.id, view, visiting, visited);
            if (!err.isEmpty()) return err;
        }
        return "";
    }

    private static String detectCycleDfs(String id, Map<String, TeamTask> view,
                                         Set<String> visiting, Set<String> visited) {
        if (visiting.contains(id)) {
            return "TEAM_TASK_DEPENDENCY_CYCLE: dependency cycle includes " + id;
        }
        if (visited.contains(id)) return "";
        TeamTask task = view.get(id);
        if (task == null || STATUS_DELETED.equals(task.status)) return "";
        visiting.add(id);
        for (String depId : task.dependsOn) {
            String err = detectCycleDfs(depId, view, visiting, visited);
            if (!err.isEmpty()) return err;
        }
        visiting.remove(id);
        visited.add(id);
        return "";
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
        return "DEPENDENCY_BLOCKED: " + task.id + " waiting on unfinished task(s): " + joinStrings(pending, ", ");
    }

    private static List<String> cleanDepsList(List<String> dependsOn) {
        List<String> deps = new ArrayList<String>();
        if (dependsOn != null) {
            for (String dep : dependsOn) {
                String clean = safeTrim(dep);
                if (!clean.isEmpty()) deps.add(clean);
            }
        }
        return deps;
    }

    private static List<String> normalizeWriteScopes(List<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        Set<String> seen = new LinkedHashSet<String>();
        for (String entry : raw) {
            if (entry == null) continue;
            String s = entry.trim().replace('\\', '/');
            while (s.startsWith("./")) s = s.substring(2);
            while (s.endsWith("/") && s.length() > 1) s = s.substring(0, s.length() - 1);
            if (!s.isEmpty()) seen.add(s);
        }
        return seen.isEmpty() ? Collections.<String>emptyList() : new ArrayList<String>(seen);
    }

    private static boolean scopesOverlap(String left, String right) {
        if (left.equals(right)) return true;
        if ("/".equals(left) || "/".equals(right)) return true;
        return left.startsWith(right + "/") || right.startsWith(left + "/");
    }

    private static String capResult(String res) {
        if (res == null) return "";
        return res.length() > 1600 ? res.substring(0, 1600) + "... [truncated]" : res;
    }

    private static String joinStrings(List<String> list, String sep) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String normalizeStatus(String raw) {
        String s = safeTrim(raw).toUpperCase(Locale.US);
        if (STATUS_IN_PROGRESS.equals(s) || "INPROGRESS".equals(s) || "RUNNING".equals(s)) return STATUS_IN_PROGRESS;
        if (STATUS_DONE.equals(s) || "COMPLETED".equals(s)) return STATUS_DONE;
        if (STATUS_BLOCKED.equals(s) || "FAILED".equals(s)) return STATUS_BLOCKED;
        if (STATUS_DELETED.equals(s)) return STATUS_DELETED;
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
        File tempFile = null;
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

            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            String tag = UUID.randomUUID().toString().substring(0, 8);
            tempFile = new File(parent, "board.json." + tag + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                fos.write(bytes);
                fos.flush();
            }
            try {
                Files.move(tempFile.toPath(), boardFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception atomicUnsupported) {
                try {
                    Files.move(tempFile.toPath(), boardFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception moveFallback) {
                    if (boardFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        boardFile.delete();
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.renameTo(boardFile);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (tempFile != null && tempFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }
}
