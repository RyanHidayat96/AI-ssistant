package com.aissistant.app.runtime;

import com.aissistant.app.AgentTools;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Bounded mobile teammate execution engine modeled after DeepSeek Harness (`dsh-agent-team`).
 * Runs up to 3 parallel workers on Cloud APIs or 1 sequential worker on Local GGUF,
 * forbids recursive spawns, and honors coordinator read-only / cancellation policies.
 */
public final class AgentTeamCoordinator {

    public static final int MAX_CLOUD_CONCURRENCY = 3;
    public static final int MAX_LOCAL_CONCURRENCY = 1;
    public static final int MAX_TEAMMATES_PER_RUN = 6;
    public static final int MAX_TEAMMATE_TURNS = 12;

    public static final class ModelTurn {
        public final boolean ok;
        public final String text;
        public final JSONArray toolCalls;
        public final String error;

        public ModelTurn(boolean ok, String text, JSONArray toolCalls, String error) {
            this.ok = ok;
            this.text = text == null ? "" : text;
            this.toolCalls = toolCalls;
            this.error = error == null ? "" : error;
        }
    }

    public interface ModelCaller {
        ModelTurn call(JSONArray messages, JSONArray tools, boolean isFencedText) throws Exception;
    }

    public interface ToolExecutor {
        String execute(String toolName, JSONObject args) throws Exception;
    }

    public interface StatusListener {
        void onStatusChanged(int activeCount, String activeNames);
    }

    private static final class TeammateHandle {
        final String name;
        final String role;
        final String taskId;
        volatile boolean done = false;
        volatile String finalSummary = "";
        volatile Future<String> future;

        TeammateHandle(String name, String role, String taskId) {
            this.name = name;
            this.role = role;
            this.taskId = taskId;
        }
    }

    private final AgentTeamBoard board;
    private final int maxConcurrency;
    private final boolean forceReadOnly;
    private final boolean includeReaTools;
    private final boolean isFencedText;
    private final ModelCaller modelCaller;
    private final ToolExecutor toolExecutor;
    private final StatusListener statusListener;
    private final ExecutorService executor;
    private final Map<String, TeammateHandle> handles = new LinkedHashMap<String, TeammateHandle>();
    private volatile boolean cancelled = false;

    public AgentTeamCoordinator(AgentTeamBoard board, int maxConcurrency, boolean forceReadOnly,
                                boolean includeReaTools, boolean isFencedText,
                                ModelCaller modelCaller, ToolExecutor toolExecutor,
                                StatusListener statusListener) {
        this.board = board;
        this.maxConcurrency = Math.max(1, Math.min(MAX_CLOUD_CONCURRENCY, maxConcurrency));
        this.forceReadOnly = forceReadOnly;
        this.includeReaTools = includeReaTools;
        this.isFencedText = isFencedText;
        this.modelCaller = modelCaller;
        this.toolExecutor = toolExecutor;
        this.statusListener = statusListener;
        this.executor = Executors.newFixedThreadPool(this.maxConcurrency);
    }

    public synchronized String spawnTeammate(String name, String role, String brief, String taskId) {
        if (cancelled) {
            return "[TEAM_ERROR: team coordinator has been shut down]";
        }
        String cleanName = name == null ? "" : name.trim().toLowerCase(Locale.US);
        String cleanRole = normalizeRole(role);
        String cleanBrief = brief == null ? "" : brief.trim();
        String cleanTaskId = taskId == null ? "" : taskId.trim();

        if (cleanName.isEmpty() || !cleanName.matches("[a-z0-9_-]{1,24}")) {
            return "[TEAM_ERROR: teammate name must match [a-z0-9_-]{1,24}]";
        }
        if (cleanBrief.isEmpty()) {
            return "[TEAM_ERROR: brief is required for spawn_teammate]";
        }
        if (handles.containsKey(cleanName)) {
            return "[TEAM_ERROR: teammate '" + cleanName + "' already spawned in this run]";
        }
        if (handles.size() >= MAX_TEAMMATES_PER_RUN) {
            return "[TEAM_ERROR: max " + MAX_TEAMMATES_PER_RUN + " teammates reached for this run]";
        }
        if (!cleanTaskId.isEmpty()) {
            AgentTeamBoard.BoardOpResult claimRes = board.claimTask(cleanTaskId, cleanName, -1);
            if (!claimRes.ok) {
                return "[TEAM_ERROR: " + claimRes.message + "]";
            }
        }

        final TeammateHandle handle = new TeammateHandle(cleanName, cleanRole, cleanTaskId);
        handles.put(cleanName, handle);
        notifyStatus();

        handle.future = executor.submit(new Callable<String>() {
            @Override
            public String call() {
                try {
                    String summary = runTeammateLoop(handle, cleanBrief);
                    handle.finalSummary = summary;
                    return summary;
                } finally {
                    handle.done = true;
                    notifyStatus();
                }
            }
        });
        return "Spawned teammate '" + cleanName + "' (role=" + cleanRole
                + ", concurrency=" + maxConcurrency
                + (cleanTaskId.isEmpty() ? "" : ", claimed=" + cleanTaskId)
                + "). Use team_wait when ready to collect results.";
    }

    public String waitForTeammates(List<String> optionalNames, int timeoutSec) {
        List<TeammateHandle> targets = new ArrayList<TeammateHandle>();
        synchronized (this) {
            if (handles.isEmpty()) {
                return "No teammates have been spawned yet.\n" + board.renderCompactSummary();
            }
            if (optionalNames == null || optionalNames.isEmpty()) {
                targets.addAll(handles.values());
            } else {
                for (String n : optionalNames) {
                    if (n == null) continue;
                    TeammateHandle h = handles.get(n.trim().toLowerCase(Locale.US));
                    if (h != null) targets.add(h);
                }
            }
        }
        if (targets.isEmpty()) {
            return "No matching teammates found.\n" + board.renderCompactSummary();
        }
        long deadlineMs = System.currentTimeMillis() + Math.max(5, Math.min(90, timeoutSec)) * 1000L;
        StringBuilder out = new StringBuilder();
        for (TeammateHandle h : targets) {
            long remMs = Math.max(250L, deadlineMs - System.currentTimeMillis());
            String outcome;
            try {
                outcome = h.future == null ? h.finalSummary : h.future.get(remMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                outcome = "[STILL_RUNNING: timed out waiting after " + timeoutSec + "s]";
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                outcome = "[CANCELLED]";
            } catch (ExecutionException ee) {
                outcome = "[FAILED: " + (ee.getCause() != null ? ee.getCause().getMessage() : ee.getMessage()) + "]";
            }
            out.append("=== Teammate ").append(h.name).append(" (").append(h.role).append(") ===\n")
                    .append(outcome == null ? "(empty)" : outcome.trim()).append("\n\n");
        }
        out.append(board.renderCompactSummary());
        String joined = out.toString().trim();
        return joined.length() > 6000 ? joined.substring(0, 6000) + "\n...[truncated]" : joined;
    }

    public static final class TeammateSnapshot {
        public final String name;
        public final String role;
        public final String taskId;
        public final boolean done;
        public final boolean succeeded;
        public final String summary;

        TeammateSnapshot(String name, String role, String taskId, boolean done, String summary) {
            this.name = name;
            this.role = role;
            this.taskId = taskId;
            this.done = done;
            this.summary = summary == null ? "" : summary;
            this.succeeded = done
                    && !this.summary.startsWith("[TEAMMATE_MAX_TURNS:")
                    && !this.summary.startsWith("[MODEL ERROR:")
                    && !this.summary.startsWith("[CANCELLED]")
                    && !this.summary.startsWith("[FAILED:")
                    && !this.summary.startsWith("[STILL_RUNNING:");
        }
    }

    public synchronized List<TeammateSnapshot> snapshotTeammates() {
        List<TeammateSnapshot> out = new ArrayList<TeammateSnapshot>(handles.size());
        for (TeammateHandle h : handles.values()) {
            out.add(new TeammateSnapshot(h.name, h.role, h.taskId, h.done, h.finalSummary));
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized int activeCount() {
        int count = 0;
        for (TeammateHandle h : handles.values()) {
            if (!h.done) count++;
        }
        return count;
    }

    public synchronized String activeNames() {
        List<String> names = new ArrayList<String>();
        for (TeammateHandle h : handles.values()) {
            if (!h.done) names.add(h.name);
        }
        return String.join(", ", names);
    }

    public void shutdown() {
        cancelled = true;
        executor.shutdownNow();
        notifyStatus();
    }

    private String runTeammateLoop(TeammateHandle handle, String brief) {
        boolean readOnly = forceReadOnly
                || "explore".equals(handle.role)
                || "reviewer".equals(handle.role);
        AgentExecutionRouter.AgentMode mode = readOnly
                ? AgentExecutionRouter.AgentMode.PLAN_READONLY
                : AgentExecutionRouter.AgentMode.BUILD;
        JSONArray tools = null;
        if (!isFencedText) {
            try {
                tools = AgentTools.definitionsForTeammate(handle.role, mode, includeReaTools);
            } catch (Exception ignored) { }
        }

        JSONArray msgs = new JSONArray();
        try {
            msgs.put(new JSONObject().put("role", "system")
                    .put("content", SubagentPrompt.buildTeammatePrompt(
                            handle.name, handle.role, brief, board.renderCompactSummary(), readOnly)));
            msgs.put(new JSONObject().put("role", "user").put("content", brief));
        } catch (Exception e) {
            return "[TEAMMATE INIT ERROR: " + e.getMessage() + "]";
        }

        for (int turn = 0; turn < MAX_TEAMMATE_TURNS && !cancelled && !Thread.currentThread().isInterrupted(); turn++) {
            ModelTurn reply;
            try {
                reply = modelCaller.call(msgs, tools, isFencedText);
            } catch (Exception e) {
                String err = "[MODEL ERROR: " + e.getMessage() + "]";
                board.postMessage(handle.name, "coordinator", err);
                return err;
            }
            if (reply == null || !reply.ok) {
                String err = "[MODEL ERROR: " + (reply == null ? "null reply" : reply.error) + "]";
                board.postMessage(handle.name, "coordinator", err);
                return err;
            }

            JSONArray calls = (reply.toolCalls != null && reply.toolCalls.length() > 0)
                    ? reply.toolCalls
                    : FencedToolCallParser.extractToolCalls(reply.text);
            boolean nativeCalls = reply.toolCalls != null && reply.toolCalls.length() > 0;
            try {
                JSONObject am = new JSONObject().put("role", "assistant").put("content", reply.text);
                if (nativeCalls) am.put("tool_calls", calls);
                msgs.put(am);
            } catch (Exception ignored) { }

            if (calls == null || calls.length() == 0) {
                String ans = reply.text.trim();
                if (ans.length() > 2400) ans = ans.substring(0, 2400) + "\n[truncated]";
                if (!handle.taskId.isEmpty()) {
                    List<AgentTeamBoard.TeamTask> cur = board.listTasks();
                    for (AgentTeamBoard.TeamTask t : cur) {
                        if (t.id.equals(handle.taskId) && !AgentTeamBoard.STATUS_DONE.equals(t.status)) {
                            board.updateTask(handle.taskId, handle.name, AgentTeamBoard.STATUS_DONE, ans, -1);
                            break;
                        }
                    }
                }
                board.postMessage(handle.name, "coordinator", ans);
                return ans;
            }

            StringBuilder fencedOut = new StringBuilder();
            for (int c = 0; c < Math.min(calls.length(), 4) && !cancelled; c++) {
                JSONObject call = calls.optJSONObject(c);
                TaskStepController.ToolValidation val = TaskStepController.validateToolCall(call);
                String tName = val.name;
                String tRes;
                if (!val.valid) {
                    tRes = "[TOOL ERROR: " + val.error + "]";
                } else {
                    tRes = executeTeammateTool(handle, readOnly, tName, val.arguments);
                }
                if (tRes == null) tRes = "";
                if (tRes.length() > 2400) tRes = tRes.substring(0, 2400) + "\n[truncated]";
                tRes = UntrustedDataBoundary.redactSensitiveData(tRes);
                String callId = call == null ? ("tm_" + c) : call.optString("id", "tm_" + c);
                if (nativeCalls) {
                    try {
                        msgs.put(new JSONObject().put("role", "tool")
                                .put("tool_call_id", callId).put("name", tName).put("content", tRes));
                    } catch (Exception ignored) { }
                } else {
                    fencedOut.append("TOOL OUTPUT (").append(tName).append("):\n").append(tRes).append('\n');
                }
            }
            if (!nativeCalls && fencedOut.length() > 0) {
                try {
                    msgs.put(new JSONObject().put("role", "user").put("content", fencedOut.toString()));
                } catch (Exception ignored) { }
            }
        }
        String limitMsg = cancelled
                ? "[CANCELLED]"
                : "[TEAMMATE_MAX_TURNS: reached " + MAX_TEAMMATE_TURNS + " turns; review board for partial findings]";
        board.postMessage(handle.name, "coordinator", limitMsg);
        return limitMsg;
    }

    private String executeTeammateTool(TeammateHandle handle, boolean readOnly,
                                       String toolName, JSONObject args) {
        if ("spawn_teammate".equals(toolName) || "team_wait".equals(toolName)
                || "delegate_explore".equals(toolName) || "team_task_create".equals(toolName)) {
            return "[TEAM_GUARD: recursive '" + toolName + "' is disabled inside a teammate]";
        }
        if ("team_board_read".equals(toolName)) {
            return board.renderCompactSummary();
        }
        if ("team_task_update".equals(toolName)) {
            String tid = args.optString("task_id", handle.taskId);
            String owner = args.optString("owner", "");
            if (owner.trim().isEmpty()) owner = handle.name;
            String status = args.optString("status", AgentTeamBoard.STATUS_IN_PROGRESS);
            String result = args.has("result") ? args.optString("result", "") : null;
            int expectedVer = args.has("expected_version") ? args.optInt("expected_version", -1) : -1;
            return board.updateTask(tid, owner, status, result, expectedVer).message;
        }
        if ("team_message".equals(toolName)) {
            AgentTeamBoard.TeamMessage msg = board.postMessage(
                    handle.name, args.optString("to", "coordinator"), args.optString("message", ""));
            return "Posted message " + msg.id + " to " + msg.to;
        }
        String action = "run_shell".equals(toolName) ? args.optString("command", "") : toolName;
        if (readOnly) {
            boolean blocked;
            if ("rea_dispatch".equals(toolName)) {
                String reaOp = args == null ? "" : args.optString("tool", args.optString("op", "")).toLowerCase(Locale.US);
                blocked = reaOp.contains("install") || reaOp.contains("patch")
                        || reaOp.contains("start_adb") || reaOp.contains("stop_adb")
                        || reaOp.contains("frida") || reaOp.contains("reboot")
                        || reaOp.contains("delete") || reaOp.contains("write");
            } else {
                blocked = "edit_file".equals(toolName) || "write_file".equals(toolName)
                        || "revert_file".equals(toolName) || "act_app".equals(toolName) || "scroll_app".equals(toolName)
                        || ("run_shell".equals(toolName)
                        ? (!isBenignReadOnlyShell(action) && TaskStepController.mayHaveSideEffect(toolName, action))
                        : TaskStepController.mayHaveSideEffect(toolName, action));
            }
            if (blocked) {
                return "[TEAM_READONLY: '" + toolName + "' mutation blocked for role=" + handle.role + "]";
            }
        }
        if (toolExecutor == null) {
            return "[TEAM_ERROR: no tool executor configured]";
        }
        try {
            return toolExecutor.execute(toolName, args);
        } catch (Exception e) {
            return "[TOOL ERROR: " + e.getMessage() + "]";
        }
    }

    private void notifyStatus() {
        if (statusListener == null) return;
        statusListener.onStatusChanged(activeCount(), activeNames());
    }

    private static boolean isBenignReadOnlyShell(String cmd) {
        if (cmd == null) return false;
        String trimmed = cmd.trim();
        if (trimmed.isEmpty()) return false;
        String low = trimmed.toLowerCase(Locale.US);
        if (low.contains(">") || low.contains("<<")) return false;
        if (low.matches("(?s).*\\b(?:rm|mv|cp|mkdir|rmdir|touch|chmod|chown|chgrp|ln|tee|dd|sed\\s+-i|install|uninstall|am\\s|pm\\s+(?:install|uninstall|clear|disable|enable)|kill|pkill|setenforce|setprop|reboot|su\\s+-c)\\b.*")) {
            return false;
        }
        return low.matches("(?s)^\\s*(?:(?:/system/bin/|/system/xbin/)?(?:uname|arch|id|whoami|pwd|ls|cat|head|tail|find|grep|wc|stat|file|ps|pidof|getprop|getenforce|dumpsys|pm\\s+(?:list|path|dump)|df|free|uptime|date|md5sum|sha(?:1|256)?sum|xxd|od|which|command\\s+-v|echo))\\b.*");
    }

    private static String normalizeRole(String role) {
        String low = role == null ? "" : role.trim().toLowerCase(Locale.US);
        if ("explore".equals(low) || "researcher".equals(low)) return "explore";
        if ("verifier".equals(low) || "reviewer".equals(low)) return "verifier";
        return "worker";
    }
}
