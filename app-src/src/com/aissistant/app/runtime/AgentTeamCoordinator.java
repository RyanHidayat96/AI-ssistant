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
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded continuable mobile teammate execution engine modeled after DeepSeek Harness
 * (`dsh-agent-team` & `dsh-subagent`):
 * - Supports up to 3 parallel workers on Cloud APIs or 1 sequential worker on Local GGUF.
 * - Teammates retain conversation history across turns (`IDLE` after completion) and can be
 *   steered while `WORKING` or woken from `IDLE`/`INTERRUPTED` via `sendMessage(...)`.
 * - Completion notices and messages to `coordinator` enqueue into the coordinator inbox.
 */
public final class AgentTeamCoordinator {

    public static final int MAX_CLOUD_CONCURRENCY = 3;
    public static final int MAX_LOCAL_CONCURRENCY = 1;
    public static final int MAX_TEAMMATES_PER_RUN = 6;
    public static final int MAX_TEAMMATE_TURNS = 12;
    public static final int MAX_RESUME_TURNS = 8;
    public static final int MAX_TOTAL_TURNS = 24;
    private static final int MAX_COORDINATOR_INBOX = 32;

    public enum TeammateState {
        WORKING,
        IDLE,
        INTERRUPTED,
        FAILED
    }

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
        final boolean readOnly;
        final JSONArray conversation = new JSONArray();
        final ConcurrentLinkedQueue<String> inbox = new ConcurrentLinkedQueue<String>();
        final AtomicBoolean turnCancelled = new AtomicBoolean(false);
        volatile TeammateState state = TeammateState.WORKING;
        volatile int totalTurns = 0;
        volatile boolean done = false;
        volatile String finalSummary = "";
        volatile Future<String> future;

        TeammateHandle(String name, String role, String taskId, boolean readOnly) {
            this.name = name;
            this.role = role;
            this.taskId = taskId;
            this.readOnly = readOnly;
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
    private final ConcurrentLinkedQueue<String> coordinatorInbox = new ConcurrentLinkedQueue<String>();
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
        return spawnTeammate(name, role, brief, taskId, "");
    }

    public synchronized String spawnTeammate(String name, String role, String brief,
                                             String taskId, String inheritedContext) {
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
        if ("coordinator".equals(cleanName) || "lead".equals(cleanName) || "all".equals(cleanName)) {
            return "[TEAM_ERROR: teammate name '" + cleanName + "' is reserved]";
        }
        if (cleanBrief.isEmpty()) {
            return "[TEAM_ERROR: brief is required for spawn_teammate]";
        }
        if (handles.containsKey(cleanName)) {
            return "[TEAM_ERROR: teammate '" + cleanName + "' already exists in this run; use team_message to steer or wake it]";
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

        boolean readOnly = forceReadOnly
                || "explore".equals(cleanRole)
                || "reviewer".equals(cleanRole);
        final TeammateHandle handle = new TeammateHandle(cleanName, cleanRole, cleanTaskId, readOnly);
        String sysPrompt = SubagentPrompt.buildTeammateSystemPrompt(readOnly);
        String initUser = SubagentPrompt.buildTeammateInitialUserMessage(
                cleanName, cleanRole, cleanBrief, board.renderCompactSummary(), inheritedContext);
        try {
            synchronized (handle.conversation) {
                handle.conversation.put(new JSONObject().put("role", "system").put("content", sysPrompt));
                handle.conversation.put(new JSONObject().put("role", "user").put("content", initUser));
            }
        } catch (Exception e) {
            return "[TEAMMATE INIT ERROR: " + e.getMessage() + "]";
        }

        handles.put(cleanName, handle);
        notifyStatus();
        submitTurnBatchLocked(handle, MAX_TEAMMATE_TURNS);

        boolean forked = inheritedContext != null && !inheritedContext.trim().isEmpty();
        return "Spawned teammate '" + cleanName + "' (role=" + cleanRole
                + ", concurrency=" + maxConcurrency
                + (forked ? ", fork=true" : "")
                + (cleanTaskId.isEmpty() ? "" : ", claimed=" + cleanTaskId)
                + "). Use team_wait when ready or team_message to steer.";
    }

    /**
     * DeepSeek Harness-compatible Steer / Wake messaging:
     * - To `coordinator`/`lead`: logs to board and queues in Coordinator Inbox.
     * - To a `WORKING` teammate: delivers Steer input before its next model step.
     * - To an `IDLE` or `INTERRUPTED` teammate: wakes/resumes it with preserved conversation.
     */
    public String sendMessage(String from, String to, String body) {
        String cleanFrom = from == null || from.trim().isEmpty() ? "coordinator" : from.trim().toLowerCase(Locale.US);
        String cleanToRaw = to == null || to.trim().isEmpty() ? "coordinator" : to.trim();
        String cleanTo = cleanToRaw.toLowerCase(Locale.US);
        String cleanBody = body == null ? "" : body.trim();
        if (cleanBody.isEmpty()) {
            return "[TEAM_ERROR: message is required]";
        }

        AgentTeamBoard.TeamMessage logged = board.postMessage(cleanFrom, cleanTo, cleanBody);

        if ("coordinator".equals(cleanTo) || "lead".equals(cleanTo)) {
            enqueueCoordinatorNotice("[" + cleanFrom + " -> coordinator]: " + snippet(cleanBody, 280));
            return "Delivered message " + logged.id + " to coordinator inbox.";
        }

        if ("all".equals(cleanTo)) {
            if (!"coordinator".equals(cleanFrom)) {
                enqueueCoordinatorNotice("[" + cleanFrom + " -> all]: " + snippet(cleanBody, 280));
            }
            int steered = 0;
            String framed = "[TEAM MESSAGE from " + cleanFrom + " -> all]: " + cleanBody;
            synchronized (this) {
                for (TeammateHandle h : handles.values()) {
                    if (h.name.equalsIgnoreCase(cleanFrom)) continue;
                    if (h.state == TeammateState.WORKING && !h.done) {
                        h.inbox.offer(framed);
                        steered++;
                    }
                }
            }
            return "Posted broadcast message " + logged.id + " (steered " + steered + " working teammate(s)).";
        }

        synchronized (this) {
            TeammateHandle target = handles.get(cleanTo);
            if (target == null) {
                return "Posted message " + logged.id + " to board (no active teammate named '" + cleanTo + "').";
            }
            if (cleanFrom.equalsIgnoreCase(target.name)) {
                return "[TEAM_ERROR: cannot send team_message to self]";
            }
            String framed = "[TEAM MESSAGE from " + cleanFrom + "]: " + cleanBody;
            if (target.state == TeammateState.WORKING && !target.done) {
                target.inbox.offer(framed);
                return "Steered running teammate '" + target.name + "' (message " + logged.id
                        + "; will inject before next turn).";
            }
            if (target.state == TeammateState.IDLE || target.state == TeammateState.INTERRUPTED) {
                if (cancelled) {
                    return "[TEAM_ERROR: team coordinator has been shut down]";
                }
                if (target.totalTurns >= MAX_TOTAL_TURNS) {
                    return "[TEAM_ERROR: teammate '" + target.name + "' reached total turn limit ("
                            + MAX_TOTAL_TURNS + ")]";
                }
                target.inbox.offer(framed);
                target.turnCancelled.set(false);
                target.done = false;
                target.state = TeammateState.WORKING;
                int budget = Math.min(MAX_RESUME_TURNS, MAX_TOTAL_TURNS - target.totalTurns);
                notifyStatus();
                submitTurnBatchLocked(target, budget);
                return "Woke teammate '" + target.name + "' (message " + logged.id
                        + ", budget=" + budget + " turns). Use team_wait to collect follow-up result.";
            }
            return "Posted message " + logged.id + " to board (teammate '" + target.name
                    + "' is in " + target.state.name() + " state).";
        }
    }

    public synchronized String interruptTeammate(String name) {
        String cleanName = name == null ? "" : name.trim().toLowerCase(Locale.US);
        if (cleanName.isEmpty()) {
            return "[TEAM_ERROR: teammate name is required]";
        }
        TeammateHandle h = handles.get(cleanName);
        if (h == null) {
            return "[TEAM_ERROR: unknown teammate '" + cleanName + "']";
        }
        if (h.done || h.state != TeammateState.WORKING) {
            return "Teammate '" + cleanName + "' is already "
                    + h.state.name().toLowerCase(Locale.US) + " (no-op).";
        }
        h.turnCancelled.set(true);
        if (h.future != null) {
            h.future.cancel(true);
        }
        h.state = TeammateState.INTERRUPTED;
        h.done = true;
        h.finalSummary = "[INTERRUPTED: stopped by coordinator; task ownership preserved and teammate can be resumed via team_message]";
        notifyStatus();
        return "Interrupt requested for teammate '" + cleanName
                + "'. Conversation history and task ownership preserved; use team_message to resume.";
    }

    public List<String> drainCoordinatorInbox() {
        List<String> drained = new ArrayList<String>();
        for (int i = 0; i < 16; i++) {
            String item = coordinatorInbox.poll();
            if (item == null) break;
            drained.add(item);
        }
        return drained;
    }

    public synchronized String renderRosterSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("TEAM ROSTER:\n");
        sb.append("- lead [running] -- coordinator\n");
        for (TeammateHandle h : handles.values()) {
            sb.append("- ").append(h.name).append(" (").append(h.role).append(") [")
                    .append(h.state.name().toLowerCase(Locale.US))
                    .append(", turns=").append(h.totalTurns).append('/').append(MAX_TOTAL_TURNS);
            if (!h.taskId.isEmpty()) {
                sb.append(", task=").append(h.taskId);
            }
            int pending = h.inbox.size();
            if (pending > 0) {
                sb.append(", pending_inbox=").append(pending);
            }
            sb.append("]\n");
        }
        return sb.toString().trim();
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
            return "No matching teammates found.\n" + renderRosterSummary() + "\n\n" + board.renderCompactSummary();
        }
        long deadlineMs = System.currentTimeMillis() + Math.max(5, Math.min(90, timeoutSec)) * 1000L;
        StringBuilder out = new StringBuilder();
        for (TeammateHandle h : targets) {
            Future<String> fut = h.future;
            long remMs = Math.max(250L, deadlineMs - System.currentTimeMillis());
            String outcome;
            try {
                outcome = fut == null ? h.finalSummary : fut.get(remMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                outcome = "[STILL_RUNNING: timed out waiting after " + timeoutSec + "s]";
            } catch (CancellationException ce) {
                outcome = "[INTERRUPTED: stopped by coordinator]";
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                outcome = "[CANCELLED]";
            } catch (ExecutionException ee) {
                outcome = "[FAILED: " + (ee.getCause() != null ? ee.getCause().getMessage() : ee.getMessage()) + "]";
            }
            out.append("=== Teammate ").append(h.name).append(" (").append(h.role)
                    .append(", state=").append(h.state.name().toLowerCase(Locale.US))
                    .append(", turns=").append(h.totalTurns).append(") ===\n")
                    .append(outcome == null ? "(empty)" : outcome.trim()).append("\n\n");
        }
        out.append(renderRosterSummary()).append("\n\n").append(board.renderCompactSummary());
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
        public final TeammateState state;
        public final int turnsUsed;
        public final int pendingInbox;

        TeammateSnapshot(String name, String role, String taskId, boolean done, String summary,
                         TeammateState state, int turnsUsed, int pendingInbox) {
            this.name = name;
            this.role = role;
            this.taskId = taskId;
            this.done = done;
            this.summary = summary == null ? "" : summary;
            this.state = state == null ? (done ? TeammateState.IDLE : TeammateState.WORKING) : state;
            this.turnsUsed = turnsUsed;
            this.pendingInbox = pendingInbox;
            this.succeeded = done
                    && this.state != TeammateState.FAILED
                    && this.state != TeammateState.INTERRUPTED
                    && !this.summary.startsWith("[TEAMMATE_MAX_TURNS:")
                    && !this.summary.startsWith("[MODEL ERROR:")
                    && !this.summary.startsWith("[CANCELLED]")
                    && !this.summary.startsWith("[INTERRUPTED")
                    && !this.summary.startsWith("[FAILED:")
                    && !this.summary.startsWith("[STILL_RUNNING:");
        }
    }

    public synchronized List<TeammateSnapshot> snapshotTeammates() {
        List<TeammateSnapshot> out = new ArrayList<TeammateSnapshot>(handles.size());
        for (TeammateHandle h : handles.values()) {
            out.add(new TeammateSnapshot(h.name, h.role, h.taskId, h.done, h.finalSummary,
                    h.state, h.totalTurns, h.inbox.size()));
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized int activeCount() {
        int count = 0;
        for (TeammateHandle h : handles.values()) {
            if (!h.done && h.state == TeammateState.WORKING) count++;
        }
        return count;
    }

    public synchronized String activeNames() {
        List<String> names = new ArrayList<String>();
        for (TeammateHandle h : handles.values()) {
            if (!h.done && h.state == TeammateState.WORKING) names.add(h.name);
        }
        return joinStrings(names, ", ");
    }

    public void shutdown() {
        cancelled = true;
        synchronized (this) {
            for (TeammateHandle h : handles.values()) {
                h.turnCancelled.set(true);
            }
        }
        executor.shutdownNow();
        notifyStatus();
    }

    private void submitTurnBatchLocked(final TeammateHandle handle, final int turnBudget) {
        handle.future = executor.submit(new Callable<String>() {
            @Override
            public String call() {
                try {
                    String summary = runTeammateTurns(handle, turnBudget);
                    handle.finalSummary = summary;
                    return summary;
                } finally {
                    handle.done = true;
                    notifyStatus();
                }
            }
        });
    }

    private String runTeammateTurns(TeammateHandle handle, int turnBudget) {
        AgentExecutionRouter.AgentMode mode = handle.readOnly
                ? AgentExecutionRouter.AgentMode.PLAN_READONLY
                : AgentExecutionRouter.AgentMode.BUILD;
        JSONArray tools = null;
        if (!isFencedText) {
            try {
                tools = AgentTools.definitionsForTeammate(handle.role, mode, includeReaTools);
            } catch (Exception ignored) { }
        }

        int batchTurns = Math.max(1, turnBudget);
        for (int turn = 0; turn < batchTurns; turn++) {
            if (isTurnAborted(handle)) {
                return markInterrupted(handle);
            }
            drainTeammateInboxIntoConversation(handle);

            JSONArray snapshotMsgs;
            synchronized (handle.conversation) {
                snapshotMsgs = copyJsonArray(handle.conversation);
            }
            handle.totalTurns++;

            ModelTurn reply;
            try {
                reply = modelCaller.call(snapshotMsgs, tools, isFencedText);
            } catch (Exception e) {
                if (isTurnAborted(handle)) {
                    return markInterrupted(handle);
                }
                String err = "[MODEL ERROR: " + e.getMessage() + "]";
                handle.state = TeammateState.FAILED;
                board.postMessage(handle.name, "coordinator", err);
                enqueueCoordinatorNotice("[FAILED: teammate " + handle.name + " -> " + snippet(err, 180) + "]");
                return err;
            }
            if (isTurnAborted(handle)) {
                return markInterrupted(handle);
            }
            if (reply == null || !reply.ok) {
                String err = "[MODEL ERROR: " + (reply == null ? "null reply" : reply.error) + "]";
                handle.state = TeammateState.FAILED;
                board.postMessage(handle.name, "coordinator", err);
                enqueueCoordinatorNotice("[FAILED: teammate " + handle.name + " -> " + snippet(err, 180) + "]");
                return err;
            }

            JSONArray calls = (reply.toolCalls != null && reply.toolCalls.length() > 0)
                    ? reply.toolCalls
                    : FencedToolCallParser.extractToolCalls(reply.text);
            boolean nativeCalls = reply.toolCalls != null && reply.toolCalls.length() > 0;
            synchronized (handle.conversation) {
                try {
                    JSONObject am = new JSONObject().put("role", "assistant").put("content", reply.text);
                    if (nativeCalls) am.put("tool_calls", calls);
                    handle.conversation.put(am);
                } catch (Exception ignored) { }
            }

            if (calls == null || calls.length() == 0) {
                String ans = reply.text.trim();
                if (ans.length() > 2400) ans = ans.substring(0, 2400) + "\n[truncated]";
                handle.state = TeammateState.IDLE;
                if (!handle.taskId.isEmpty()) {
                    AgentTeamBoard.TeamTask currentTask = board.getTask(handle.taskId);
                    if (currentTask != null
                            && AgentTeamBoard.STATUS_IN_PROGRESS.equals(currentTask.status)
                            && handle.name.equalsIgnoreCase(currentTask.owner)) {
                        board.updateTask(handle.taskId, handle.name, AgentTeamBoard.STATUS_DONE, ans, -1);
                    }
                }
                board.postMessage(handle.name, "coordinator", ans);
                enqueueCoordinatorNotice("[COMPLETION: teammate " + handle.name + " (" + handle.role
                        + ") idle -> " + snippet(ans, 220) + "]");
                return ans;
            }

            StringBuilder fencedOut = new StringBuilder();
            for (int c = 0; c < Math.min(calls.length(), 4); c++) {
                if (isTurnAborted(handle)) {
                    return markInterrupted(handle);
                }
                JSONObject call = calls.optJSONObject(c);
                TaskStepController.ToolValidation val = TaskStepController.validateToolCall(call);
                String tName = val.name;
                String tRes;
                if (!val.valid) {
                    tRes = "[TOOL ERROR: " + val.error + "]";
                } else {
                    tRes = executeTeammateTool(handle, handle.readOnly, tName, val.arguments);
                }
                if (tRes == null) tRes = "";
                if (tRes.length() > 2400) tRes = tRes.substring(0, 2400) + "\n[truncated]";
                tRes = UntrustedDataBoundary.redactSensitiveData(tRes);
                String callId = call == null ? ("tm_" + c) : call.optString("id", "tm_" + c);
                if (nativeCalls) {
                    synchronized (handle.conversation) {
                        try {
                            handle.conversation.put(new JSONObject().put("role", "tool")
                                    .put("tool_call_id", callId).put("name", tName).put("content", tRes));
                        } catch (Exception ignored) { }
                    }
                } else {
                    fencedOut.append("TOOL OUTPUT (").append(tName).append("):\n").append(tRes).append('\n');
                }
            }
            if (!nativeCalls && fencedOut.length() > 0) {
                synchronized (handle.conversation) {
                    try {
                        handle.conversation.put(new JSONObject().put("role", "user").put("content", fencedOut.toString()));
                    } catch (Exception ignored) { }
                }
            }
        }

        if (isTurnAborted(handle)) {
            return markInterrupted(handle);
        }
        handle.state = handle.totalTurns >= MAX_TOTAL_TURNS ? TeammateState.FAILED : TeammateState.IDLE;
        String limitMsg = "[TEAMMATE_MAX_TURNS: reached " + batchTurns + " turns (total="
                + handle.totalTurns + "/" + MAX_TOTAL_TURNS + "); review board or send team_message to continue]";
        board.postMessage(handle.name, "coordinator", limitMsg);
        enqueueCoordinatorNotice("[MAX_TURNS: teammate " + handle.name + " paused after " + handle.totalTurns + " turns]");
        return limitMsg;
    }

    private boolean isTurnAborted(TeammateHandle handle) {
        return cancelled || handle.turnCancelled.get() || Thread.currentThread().isInterrupted();
    }

    private String markInterrupted(TeammateHandle handle) {
        if (cancelled) {
            handle.state = TeammateState.FAILED;
            return "[CANCELLED]";
        }
        handle.state = TeammateState.INTERRUPTED;
        return "[INTERRUPTED: current turn stopped; task ownership preserved and resumable via team_message]";
    }

    private void drainTeammateInboxIntoConversation(TeammateHandle handle) {
        if (handle.inbox.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        int drained = 0;
        while (drained < 8) {
            String msg = handle.inbox.poll();
            if (msg == null) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(msg);
            drained++;
        }
        if (sb.length() > 0) {
            synchronized (handle.conversation) {
                try {
                    handle.conversation.put(new JSONObject().put("role", "user").put("content", sb.toString()));
                } catch (Exception ignored) { }
            }
        }
    }

    private void enqueueCoordinatorNotice(String notice) {
        if (notice == null || notice.trim().isEmpty()) return;
        while (coordinatorInbox.size() >= MAX_COORDINATOR_INBOX) {
            coordinatorInbox.poll();
        }
        coordinatorInbox.offer(notice.trim());
    }

    private String executeTeammateTool(TeammateHandle handle, boolean readOnly,
                                       String toolName, JSONObject args) {
        if ("spawn_teammate".equals(toolName) || "team_wait".equals(toolName)
                || "team_interrupt".equals(toolName) || "delegate_explore".equals(toolName)) {
            return "[TEAM_GUARD: recursive '" + toolName + "' is disabled inside a teammate]";
        }
        if ("team_task_create".equals(toolName)) {
            String title = args != null ? args.optString("title", "") : "";
            String desc = args != null ? args.optString("description", "") : "";
            List<String> deps = jsonStringList(args != null ? args.optJSONArray("depends_on") : null);
            List<String> scopes = jsonStringList(args != null ? args.optJSONArray("write_scopes") : null);
            return board.createTask(title, desc, deps, scopes).message;
        }
        if ("team_board_read".equals(toolName)) {
            String taskId = args != null ? args.optString("task_id", "") : "";
            String status = args != null ? args.optString("status", "") : "";
            String owner = args != null ? args.optString("owner", "") : "";
            Boolean unowned = (args != null && args.has("unowned")) ? Boolean.valueOf(args.optBoolean("unowned")) : null;
            Boolean ready = (args != null && args.has("ready")) ? Boolean.valueOf(args.optBoolean("ready")) : null;
            return board.renderFilteredSummary(taskId, status, owner, unowned, ready, renderRosterSummary());
        }
        if ("team_task_update".equals(toolName)) {
            String tid = args != null ? args.optString("task_id", handle.taskId) : handle.taskId;
            if (tid.trim().isEmpty()) tid = handle.taskId;
            int expectedVer = (args != null && args.has("expected_version"))
                    ? args.optInt("expected_version", -1) : -1;
            String action = args != null ? args.optString("action", "").trim() : "";
            if (!action.isEmpty()) {
                String owner = args.optString("owner", "");
                String title = args.has("title") ? args.optString("title", null) : null;
                String desc = args.has("description") ? args.optString("description", null) : null;
                List<String> deps = args.has("depends_on") ? jsonStringList(args.optJSONArray("depends_on")) : null;
                List<String> scopes = args.has("write_scopes") ? jsonStringList(args.optJSONArray("write_scopes")) : null;
                String res = args.has("result") ? args.optString("result", "") : null;
                return board.applyAction(handle.name, false, tid, action, owner,
                        title, desc, deps, scopes, res, expectedVer).message;
            }
            String owner = args != null ? args.optString("owner", "") : "";
            if (owner.trim().isEmpty()) owner = handle.name;
            String status = args != null ? args.optString("status", AgentTeamBoard.STATUS_IN_PROGRESS)
                    : AgentTeamBoard.STATUS_IN_PROGRESS;
            String result = (args != null && args.has("result")) ? args.optString("result", "") : null;
            return board.updateTask(tid, owner, status, result, expectedVer).message;
        }
        if ("team_message".equals(toolName)) {
            String to = args != null ? args.optString("to", "coordinator") : "coordinator";
            String body = args != null ? args.optString("message", "") : "";
            return sendMessage(handle.name, to, body);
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

    private static List<String> jsonStringList(JSONArray arr) {
        if (arr == null) return null;
        List<String> out = new ArrayList<String>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static JSONArray copyJsonArray(JSONArray src) {
        JSONArray copy = new JSONArray();
        for (int i = 0; i < src.length(); i++) {
            copy.put(src.opt(i));
        }
        return copy;
    }

    private static String snippet(String text, int maxLen) {
        if (text == null) return "";
        String clean = text.replace('\n', ' ').trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) + "..." : clean;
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
