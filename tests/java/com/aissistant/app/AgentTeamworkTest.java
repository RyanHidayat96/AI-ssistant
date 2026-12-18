package com.aissistant.app;

import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.AgentTeamBoard;
import com.aissistant.app.runtime.AgentTeamCoordinator;
import com.aissistant.app.runtime.FencedToolCallParser;
import com.aissistant.app.runtime.SubagentPrompt;
import com.aissistant.app.runtime.TaskStepController;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class AgentTeamworkTest {

    public static void run() throws Exception {
        testTeamBoardCasDepsAndPersistence();
        testDagValidationWriteScopesAndStrictActions();
        testCoordinatorCloudParallelAndLocalSequential();
        testCoordinatorGuardsAndCancellation();
        testContinuableSteerWakeInterruptAndKvCache();
        testToolGatingParserAndStepController();
        System.out.println("[PASS] AgentTeamworkTest");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("AgentTeamworkTest FAILED: " + msg);
    }

    private static void testTeamBoardCasDepsAndPersistence() throws Exception {
        Path tmp = Files.createTempDirectory("team_board_test");
        File wd = tmp.toFile();
        AgentTeamBoard board = new AgentTeamBoard(wd);

        AgentTeamBoard.BoardOpResult r1 = board.createTask("Scan files", "Locate entry points", null);
        AgentTeamBoard.BoardOpResult r2 = board.createTask("Apply patch", "Fix bug", Collections.singletonList(r1.task.id));
        check(r1.ok && r2.ok && "t1".equals(r1.task.id) && "t2".equals(r2.task.id),
                "tasks created with sequential IDs");

        // Dependency gate prevents claiming t2 before t1 is DONE
        AgentTeamBoard.BoardOpResult depBlocked = board.claimTask("t2", "w2", 1);
        check(!depBlocked.ok && depBlocked.message.contains("DEPENDENCY_BLOCKED"),
                "dependency gate blocks premature claim");

        // CAS claim succeeds once on v1, rejects stale v1 and double-claim on v2
        AgentTeamBoard.BoardOpResult claimOk = board.claimTask("t1", "w1", 1);
        AgentTeamBoard.BoardOpResult claimStale = board.claimTask("t1", "w2", 1);
        AgentTeamBoard.BoardOpResult claimDup = board.claimTask("t1", "w2", 2);
        check(claimOk.ok && claimOk.task.version == 2, "valid CAS claim bumps version to 2");
        check(!claimStale.ok && claimStale.message.contains("CAS_CONFLICT"), "stale CAS version rejected");
        check(!claimDup.ok && claimDup.message.contains("CAS_CONFLICT"), "double-claim by another owner rejected");

        // Completing t1 unblocks t2
        AgentTeamBoard.BoardOpResult done1 = board.updateTask("t1", "w1", AgentTeamBoard.STATUS_DONE, "found Main.java", 2);
        AgentTeamBoard.BoardOpResult claim2 = board.claimTask("t2", "w2", 1);
        check(done1.ok && claim2.ok, "completing dependency unblocks t2 claim");

        // Message ring buffer cap at MAX_MESSAGES
        for (int i = 0; i < AgentTeamBoard.MAX_MESSAGES + 6; i++) {
            board.postMessage("w1", "coordinator", "msg-" + i);
        }
        check(board.readMessages("").size() == AgentTeamBoard.MAX_MESSAGES,
                "message log bounded at MAX_MESSAGES=" + AgentTeamBoard.MAX_MESSAGES);

        // Reload from disk preserves durable board state and cleans up atomic tmp files
        AgentTeamBoard reloaded = new AgentTeamBoard(wd);
        check(reloaded.listTasks().size() == 2 && reloaded.renderCompactSummary().contains("found Main.java"),
                "board persists and reloads cleanly from .team/board.json");
        File[] leftovers = new File(wd, ".team").listFiles();
        check(leftovers != null && leftovers.length == 1 && "board.json".equals(leftovers[0].getName()),
                "atomic save leaves no dangling .tmp files");
    }

    private static void testDagValidationWriteScopesAndStrictActions() throws Exception {
        Path tmp = Files.createTempDirectory("team_dag_scopes_test");
        File wd = tmp.toFile();
        AgentTeamBoard board = new AgentTeamBoard(wd);

        AgentTeamBoard.BoardOpResult t1 = board.createTask(
                "Edit main", "Update MainActivity", null,
                Arrays.asList("./app-src/src/com/aissistant/MainActivity.java/", "app-src\\res\\values"));
        AgentTeamBoard.BoardOpResult t2 = board.createTask(
                "Edit peer", "Parallel edit in same tree", null,
                Collections.singletonList("app-src/src/com/aissistant"));
        AgentTeamBoard.BoardOpResult t3 = board.createTask(
                "Disjoint task", "Edit tests", null,
                Collections.singletonList("tests/java"));
        check(t1.ok && t2.ok && t3.ok, "tasks with write_scopes created");
        check(t1.task.writeScopes.contains("app-src/src/com/aissistant/MainActivity.java")
                        && t1.task.writeScopes.contains("app-src/res/values"),
                "write_scopes normalized cleanly");

        // Missing dependency rejected
        AgentTeamBoard.BoardOpResult missingDep = board.createTask(
                "Bad dep", "desc", Collections.singletonList("t99"), null);
        check(!missingDep.ok && missingDep.message.contains("TEAM_TASK_NOT_FOUND"),
                "missing dependency rejected");

        // Cycle detection via set_dependencies: t2 -> t1 and then t1 -> t2 must reject cycle
        AgentTeamBoard.BoardOpResult depOk = board.applyAction(
                "coordinator", true, "t2", "set_dependencies", "", null, null,
                Collections.singletonList("t1"), null, null, 1);
        check(depOk.ok && depOk.task.version == 2, "valid dependency t2 -> t1 accepted");
        AgentTeamBoard.BoardOpResult cycErr = board.applyAction(
                "coordinator", true, "t1", "set_dependencies", "", null, null,
                Collections.singletonList("t2"), null, null, 1);
        check(!cycErr.ok && cycErr.message.contains("TEAM_TASK_DEPENDENCY_CYCLE"),
                "2-node DAG cycle rejected cleanly");

        // Deleting blocker t1 while t2 depends on it fails with TEAM_TASK_HAS_DEPENDENTS
        AgentTeamBoard.BoardOpResult delBlocked = board.applyAction(
                "coordinator", true, "t1", "delete", "", null, null, null, null, null, 1);
        check(!delBlocked.ok && delBlocked.message.contains("TEAM_TASK_HAS_DEPENDENTS"),
                "delete blocked when active task depends on target");

        // Remove t2 dep, then claim t1 & t2 and verify advisory write-scope overlap warning
        AgentTeamBoard.BoardOpResult clearDep = board.applyAction(
                "coordinator", true, "t2", "set_dependencies", "", null, null,
                Collections.<String>emptyList(), null, null, 2);
        check(clearDep.ok, "clearing dependencies unblocks t2");

        AgentTeamBoard.BoardOpResult c1 = board.applyAction("w1", false, "t1", "claim", "", null, null, null, null, null, 1);
        AgentTeamBoard.BoardOpResult c2 = board.applyAction("w2", false, "t2", "claim", "", null, null, null, null, null, 3);
        AgentTeamBoard.BoardOpResult c3 = board.applyAction("w3", false, "t3", "claim", "", null, null, null, null, null, 1);
        check(c1.ok && c2.ok && c3.ok, "concurrent claims succeeded");
        check(c2.message.contains("overlap") && !board.writeScopeWarnings(c1.task).isEmpty(),
                "overlapping write_scopes trigger warning on concurrent IN_PROGRESS tasks");
        check(board.writeScopeWarnings(c3.task).isEmpty(),
                "disjoint write_scopes produce zero warnings");

        // Authority checks: non-owner cannot complete/release; non-Lead cannot reassign
        AgentTeamBoard.BoardOpResult unauthComplete = board.applyAction(
                "intruder", false, "t1", "complete", "", null, null, null, null, "hack", 2);
        AgentTeamBoard.BoardOpResult nonLeadReassign = board.applyAction(
                "w1", false, "t1", "reassign", "w2", null, null, null, null, null, 2);
        check(!unauthComplete.ok && unauthComplete.message.contains("TEAM_TASK_UNAUTHORIZED"),
                "non-owner mutation rejected");
        check(!nonLeadReassign.ok && nonLeadReassign.message.contains("TEAM_LEAD_REQUIRED"),
                "non-Lead reassign rejected");

        // Valid release -> reassign -> complete -> reopen -> delete lifecycle
        AgentTeamBoard.BoardOpResult rel = board.applyAction("w1", false, "t1", "release", "", null, null, null, null, null, 2);
        check(rel.ok && AgentTeamBoard.STATUS_OPEN.equals(rel.task.status) && rel.task.owner.isEmpty(),
                "release returns task to OPEN without owner");
        AgentTeamBoard.BoardOpResult reass = board.applyAction("coordinator", true, "t1", "reassign", "w2", null, null, null, null, null, 3);
        check(reass.ok && AgentTeamBoard.STATUS_IN_PROGRESS.equals(reass.task.status) && "w2".equals(reass.task.owner),
                "coordinator reassign moves task to IN_PROGRESS under w2");
        AgentTeamBoard.BoardOpResult comp = board.applyAction("w2", false, "t1", "complete", "", null, null, null, null, "verified", 4);
        check(comp.ok && AgentTeamBoard.STATUS_DONE.equals(comp.task.status), "owner completes task");
        AgentTeamBoard.BoardOpResult reop = board.applyAction("coordinator", true, "t1", "reopen", "", null, null, null, null, null, 5);
        check(reop.ok && AgentTeamBoard.STATUS_OPEN.equals(reop.task.status), "reopen returns DONE task to OPEN");
        AgentTeamBoard.BoardOpResult del = board.applyAction("coordinator", true, "t1", "delete", "", null, null, null, null, null, 6);
        check(del.ok && AgentTeamBoard.STATUS_DELETED.equals(del.task.status), "delete sets DELETED tombstone");

        // Deleted task excluded from listTasks() and survived reload
        check(board.listTasks().size() == 2, "deleted tombstone excluded from active listTasks");
        AgentTeamBoard reloaded = new AgentTeamBoard(wd);
        check(reloaded.listTasks().size() == 2
                        && AgentTeamBoard.STATUS_DELETED.equals(reloaded.getTask("t1").status)
                        && !reloaded.getTask("t2").writeScopes.isEmpty(),
                "reload preserves tombstones and write_scopes");

        // Filtered summary check
        String filtered = board.renderFilteredSummary("", AgentTeamBoard.STATUS_IN_PROGRESS, "w3", null, null, "TEAM ROSTER:\n- lead");
        check(filtered.contains("t3") && !filtered.contains("t2") && filtered.contains("TEAM ROSTER"),
                "renderFilteredSummary filters by status/owner and renders roster");
    }

    private static void testCoordinatorCloudParallelAndLocalSequential() throws Exception {
        Path tmp = Files.createTempDirectory("team_coord_test");
        File wd = tmp.toFile();

        // 1. Cloud parallel (maxConcurrency = 3): all 3 workers enter ModelCaller concurrently
        AgentTeamBoard cloudBoard = new AgentTeamBoard(wd);
        final CountDownLatch all3Entered = new CountDownLatch(3);
        AgentTeamCoordinator cloudCoord = new AgentTeamCoordinator(
                cloudBoard,
                AgentTeamCoordinator.MAX_CLOUD_CONCURRENCY,
                false, false, false,
                new AgentTeamCoordinator.ModelCaller() {
                    @Override
                    public AgentTeamCoordinator.ModelTurn call(JSONArray messages, JSONArray tools, boolean isFencedText)
                            throws Exception {
                        all3Entered.countDown();
                        boolean metAll = all3Entered.await(1500, TimeUnit.MILLISECONDS);
                        check(metAll, "cloud coordinator must execute 3 workers concurrently");
                        return new AgentTeamCoordinator.ModelTurn(true, "parallel result ok", null, "");
                    }
                },
                null, null);
        try {
            cloudCoord.spawnTeammate("alpha", "explore", "scan module A", "");
            cloudCoord.spawnTeammate("beta", "explore", "scan module B", "");
            cloudCoord.spawnTeammate("gamma", "verifier", "check module C", "");
            String summary = cloudCoord.waitForTeammates(null, 15);
            check(summary.contains("Teammate alpha") && summary.contains("Teammate gamma")
                            && summary.contains("parallel result ok"),
                    "cloud team_wait collects all 3 parallel worker reports");
        } finally {
            cloudCoord.shutdown();
        }

        // 2. Local GGUF sequential (maxConcurrency = 1): never > 1 inFlight simultaneously
        AgentTeamBoard localBoard = new AgentTeamBoard(wd);
        final AtomicInteger inFlight = new AtomicInteger(0);
        final AtomicInteger maxInFlight = new AtomicInteger(0);
        AgentTeamCoordinator localCoord = new AgentTeamCoordinator(
                localBoard,
                AgentTeamCoordinator.MAX_LOCAL_CONCURRENCY,
                false, false, false,
                new AgentTeamCoordinator.ModelCaller() {
                    @Override
                    public AgentTeamCoordinator.ModelTurn call(JSONArray messages, JSONArray tools, boolean isFencedText)
                            throws Exception {
                        int cur = inFlight.incrementAndGet();
                        int prevMax;
                        do {
                            prevMax = maxInFlight.get();
                        } while (cur > prevMax && !maxInFlight.compareAndSet(prevMax, cur));
                        Thread.sleep(35);
                        inFlight.decrementAndGet();
                        return new AgentTeamCoordinator.ModelTurn(true, "seq ok", null, "");
                    }
                },
                null, null);
        try {
            localCoord.spawnTeammate("one", "worker", "task 1", "");
            localCoord.spawnTeammate("two", "worker", "task 2", "");
            localCoord.waitForTeammates(null, 15);
            check(maxInFlight.get() == 1, "local GGUF coordinator enforces strictly sequential concurrency=1");
        } finally {
            localCoord.shutdown();
        }
    }

    private static void testCoordinatorGuardsAndCancellation() throws Exception {
        Path tmp = Files.createTempDirectory("team_guard_test");
        AgentTeamBoard board = new AgentTeamBoard(tmp.toFile());
        final AtomicInteger turnIdx = new AtomicInteger(0);
        final AtomicInteger execCalled = new AtomicInteger(0);

        // Role=explore must allow team_task_create, block recursive spawn_teammate/team_interrupt AND block edit_file + mutating inspect_dispatch,
        // while permitting static inspect_dispatch and benign uname -m.
        AgentTeamCoordinator coord = new AgentTeamCoordinator(
                board, 2, false, true, false,
                new AgentTeamCoordinator.ModelCaller() {
                    @Override
                    public AgentTeamCoordinator.ModelTurn call(JSONArray messages, JSONArray tools, boolean isFencedText) {
                        int step = turnIdx.getAndIncrement();
                        if (step == 0) {
                            JSONArray calls = new JSONArray()
                                    .put(new JSONObject().put("id", "c1").put("type", "function")
                                            .put("function", new JSONObject().put("name", "spawn_teammate")
                                                    .put("arguments", "{\"name\":\"sub\",\"role\":\"worker\",\"brief\":\"loop\"}")))
                                    .put(new JSONObject().put("id", "c2").put("type", "function")
                                            .put("function", new JSONObject().put("name", "edit_file")
                                                    .put("arguments", "{\"path\":\"a\",\"old_string\":\"x\",\"new_string\":\"y\"}")))
                                    .put(new JSONObject().put("id", "c3").put("type", "function")
                                            .put("function", new JSONObject().put("name", "run_shell")
                                                    .put("arguments", "{\"command\":\"uname -m\"}")))
                                    .put(new JSONObject().put("id", "c4").put("type", "function")
                                            .put("function", new JSONObject().put("name", "run_shell")
                                                    .put("arguments", "{\"command\":\"rm -rf /tmp/x\"}")));
                            return new AgentTeamCoordinator.ModelTurn(true, "", calls, "");
                        }
                        if (step == 1) {
                            String msgDump = messages.toString();
                            check(msgDump.contains("TEAM_GUARD") && msgDump.contains("TEAM_READONLY")
                                            && msgDump.contains("aarch64-ok"),
                                    "teammate sees guard errors for recursive spawn/mutation and allows benign uname -m");
                            JSONArray inspectCalls = new JSONArray()
                                    .put(new JSONObject().put("id", "c5").put("type", "function")
                                            .put("function", new JSONObject().put("name", "inspect_dispatch")
                                                    .put("arguments", "{\"tool\":\"inspect_android_class\",\"target\":\"/tmp/a.apk\"}")))
                                    .put(new JSONObject().put("id", "c6").put("type", "function")
                                            .put("function", new JSONObject().put("name", "inspect_dispatch")
                                                    .put("arguments", "{\"tool\":\"install_adb_package\",\"target\":\"/tmp/a.apk\"}")))
                                    .put(new JSONObject().put("id", "c7").put("type", "function")
                                            .put("function", new JSONObject().put("name", "team_task_create")
                                                    .put("arguments", "{\"title\":\"Sub finding\",\"description\":\"Created by teammate\"}")));
                            return new AgentTeamCoordinator.ModelTurn(true, "", inspectCalls, "");
                        }
                        String msgDump = messages.toString();
                        check(msgDump.contains("inspect-ro-ok") && msgDump.contains("install_adb_package")
                                        && msgDump.contains("Created task"),
                                "teammate allows read-only inspection and team_task_create while blocking mutating inspection");
                        return new AgentTeamCoordinator.ModelTurn(true, "read-only audit finished", null, "");
                    }
                },
                new AgentTeamCoordinator.ToolExecutor() {
                    @Override
                    public String execute(String toolName, JSONObject args) {
                        if ("run_shell".equals(toolName) && "uname -m".equals(args.optString("command"))) {
                            return "aarch64-ok";
                        }
                        if ("inspect_dispatch".equals(toolName) && "inspect_android_class".equals(args.optString("tool"))) {
                            return "inspect-ro-ok";
                        }
                        execCalled.incrementAndGet();
                        return "unexpected execution";
                    }
                }, null);
        try {
            coord.spawnTeammate("auditor", "explore", "inspect safely", "");
            String res = coord.waitForTeammates(null, 15);
            check(execCalled.get() == 0 && res.contains("read-only audit finished"),
                    "blocked teammate calls never reach ToolExecutor");
            List<AgentTeamCoordinator.TeammateSnapshot> snaps = coord.snapshotTeammates();
            check(snaps.size() == 1 && snaps.get(0).done && snaps.get(0).succeeded
                            && snaps.get(0).state == AgentTeamCoordinator.TeammateState.IDLE,
                    "successful teammate snapshot marks done && succeeded && IDLE");
            check(board.listTasks().size() == 1 && "Sub finding".equals(board.listTasks().get(0).title),
                    "teammate created follow-up task on shared board");
        } finally {
            coord.shutdown();
        }

        // Max-turns teammate failure must set succeeded=false
        AgentTeamCoordinator limitCoord = new AgentTeamCoordinator(
                board, 1, false, true, false,
                new AgentTeamCoordinator.ModelCaller() {
                    @Override public AgentTeamCoordinator.ModelTurn call(JSONArray m, JSONArray t, boolean f) {
                        JSONArray calls = new JSONArray().put(new JSONObject().put("id", "c").put("type", "function")
                                .put("function", new JSONObject().put("name", "team_board_read").put("arguments", "{}")));
                        return new AgentTeamCoordinator.ModelTurn(true, "", calls, "");
                    }
                }, null, null);
        try {
            limitCoord.spawnTeammate("spinner", "explore", "spin", "");
            String limOut = limitCoord.waitForTeammates(null, 15);
            List<AgentTeamCoordinator.TeammateSnapshot> snaps = limitCoord.snapshotTeammates();
            check(limOut.contains("TEAMMATE_MAX_TURNS") && !snaps.get(0).succeeded,
                    "max-turns teammate sets succeeded=false");
        } finally {
            limitCoord.shutdown();
        }

        // KV-cache & prompt check: two teammates sharing readOnly mode must get byte-identical system prompt
        String sysA = SubagentPrompt.buildTeammateSystemPrompt(true);
        String sysB = SubagentPrompt.buildTeammateSystemPrompt(true);
        String userFork = SubagentPrompt.buildTeammateInitialUserMessage("auditor", "explore", "scan dir", "[TEAM BOARD]", "Lead found VIP flag");
        check(sysA.equals(sysB) && sysA.contains("STRICTLY READ-ONLY") && !sysA.contains("auditor"),
                "SubagentPrompt keeps teammate system prompt static & KV-cache identical");
        check(userFork.contains("auditor") && userFork.contains("Lead found VIP flag") && userFork.contains("scan dir"),
                "SubagentPrompt places identity & inherited context in initial user message");
        String tp = SubagentPrompt.buildTeammatePrompt("auditor", "explore", "scan dir", "[TEAM BOARD]", true);
        check(tp.contains("STRICTLY READ-ONLY") && tp.contains("team_task_update"),
                "SubagentPrompt.buildTeammatePrompt remains compatible");
    }

    private static void testContinuableSteerWakeInterruptAndKvCache() throws Exception {
        Path tmp = Files.createTempDirectory("team_continuable_test");
        AgentTeamBoard board = new AgentTeamBoard(tmp.toFile());
        board.createTask("Audit native lib", "Inspect .so", null, Collections.singletonList("lib/arm64"));
        board.createTask("Verify sibling", "Run check", null, Collections.singletonList("tests"));

        final CountDownLatch alphaEnteredStep0 = new CountDownLatch(1);
        final CountDownLatch peerSteeredGate = new CountDownLatch(1);
        final CountDownLatch slowInterruptEntered = new CountDownLatch(1);
        final List<String> alphaSysPrompts = new ArrayList<String>();
        final AtomicInteger alphaCalls = new AtomicInteger(0);

        AgentTeamCoordinator coord = new AgentTeamCoordinator(
                board, AgentTeamCoordinator.MAX_CLOUD_CONCURRENCY, false, false, false,
                new AgentTeamCoordinator.ModelCaller() {
                    @Override
                    public AgentTeamCoordinator.ModelTurn call(JSONArray messages, JSONArray tools, boolean isFencedText)
                            throws Exception {
                        String sys = messages.optJSONObject(0).optString("content", "");
                        String firstUser = messages.optJSONObject(1).optString("content", "");
                        if (firstUser.contains("teammate 'alpha'")) {
                            synchronized (alphaSysPrompts) {
                                alphaSysPrompts.add(sys);
                            }
                            int step = alphaCalls.getAndIncrement();
                            if (step == 0) {
                                alphaEnteredStep0.countDown();
                                peerSteeredGate.await(1500, TimeUnit.MILLISECONDS);
                                JSONArray calls = new JSONArray().put(new JSONObject().put("id", "s1").put("type", "function")
                                        .put("function", new JSONObject().put("name", "team_board_read").put("arguments", "{}")));
                                return new AgentTeamCoordinator.ModelTurn(true, "", calls, "");
                            }
                            if (step == 1) {
                                check(messages.toString().contains("STEER_HINT_1"),
                                        "running teammate received STEER message in conversation");
                                return new AgentTeamCoordinator.ModelTurn(true, "alpha phase1 complete", null, "");
                            }
                            // step >= 2: woke from IDLE! Must preserve prior assistant turn + contain WAKE_FOLLOWUP
                            String full = messages.toString();
                            check(full.contains("alpha phase1 complete") && full.contains("WAKE_FOLLOWUP"),
                                    "woken teammate preserved conversation history across IDLE state");
                            return new AgentTeamCoordinator.ModelTurn(true, "alpha phase2 followup done", null, "");
                        }
                        if (firstUser.contains("teammate 'slowpoke'")) {
                            slowInterruptEntered.countDown();
                            try {
                                Thread.sleep(5000);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                return new AgentTeamCoordinator.ModelTurn(false, "", null, "interrupted");
                            }
                            return new AgentTeamCoordinator.ModelTurn(true, "slowpoke resumed ok", null, "");
                        }
                        return new AgentTeamCoordinator.ModelTurn(true, "generic done", null, "");
                    }
                }, null, null);

        try {
            // 1. Spawn alpha with inherit_context & claimed task t1; steer while WORKING
            String spAlpha = coord.spawnTeammate("alpha", "worker", "audit", "t1", "Forked lead fact: check jni");
            check(spAlpha.contains("fork=true") && spAlpha.contains("claimed=t1"),
                    "spawn_teammate records fork=true and claim");
            check(alphaEnteredStep0.await(1500, TimeUnit.MILLISECONDS), "alpha entered turn 0");

            String steerRes = coord.sendMessage("coordinator", "alpha", "STEER_HINT_1: also verify signature");
            peerSteeredGate.countDown();
            check(steerRes.contains("Steered"),
                    "sendMessage steers running teammate: " + steerRes);

            String wait1 = coord.waitForTeammates(Collections.singletonList("alpha"), 15);
            check(wait1.contains("alpha phase1 complete"), "alpha completed initial phase");
            check(AgentTeamBoard.STATUS_DONE.equals(board.getTask("t1").status),
                    "normal completion marks claimed IN_PROGRESS task DONE");
            List<String> inbox = coord.drainCoordinatorInbox();
            check(!inbox.isEmpty() && inbox.get(0).contains("COMPLETION"),
                    "completion notice delivered into coordinatorInbox");

            // 2. Wake IDLE alpha with follow-up sendMessage
            String wakeRes = coord.sendMessage("coordinator", "alpha", "WAKE_FOLLOWUP: summarize ABI");
            check(wakeRes.contains("Woke teammate 'alpha'"), "sendMessage wakes IDLE teammate");
            String wait2 = coord.waitForTeammates(Collections.singletonList("alpha"), 15);
            check(wait2.contains("alpha phase2 followup done"), "woken teammate completes follow-up");

            // 3. Per-teammate interrupt stops slowpoke without affecting task t2 ownership or other teammates
            coord.spawnTeammate("slowpoke", "worker", "long job", "t2", "");
            check(slowInterruptEntered.await(1500, TimeUnit.MILLISECONDS), "slowpoke started execution");
            String intRes = coord.interruptTeammate("slowpoke");
            check(intRes.contains("Interrupt requested for teammate 'slowpoke'"), "interruptTeammate returns confirmation");
            AgentTeamBoard.TeamTask t2AfterInt = board.getTask("t2");
            check(AgentTeamBoard.STATUS_IN_PROGRESS.equals(t2AfterInt.status)
                            && "slowpoke".equals(t2AfterInt.owner),
                    "interrupt preserves IN_PROGRESS task ownership without auto-releasing or completing");
            List<AgentTeamCoordinator.TeammateSnapshot> snapsAfterInt = coord.snapshotTeammates();
            AgentTeamCoordinator.TeammateSnapshot slowSnap = null;
            for (AgentTeamCoordinator.TeammateSnapshot s : snapsAfterInt) {
                if ("slowpoke".equals(s.name)) slowSnap = s;
            }
            check(slowSnap != null && slowSnap.state == AgentTeamCoordinator.TeammateState.INTERRUPTED && !slowSnap.succeeded,
                    "interrupted teammate transitions to INTERRUPTED and !succeeded");

            // Coordinator inbox accepts direct message from coordinator/teammate helper
            String toCoord = coord.sendMessage("alpha", "coordinator", "found symbol XYZ");
            check(toCoord.contains("coordinator inbox"), "message to coordinator routed to inbox");
            check(!coord.drainCoordinatorInbox().isEmpty(), "coordinator inbox receives teammate message");
        } finally {
            coord.shutdown();
        }
    }

    private static void testToolGatingParserAndStepController() throws Exception {
        check(AgentTools.definitions().length() == 34, "all 34 tools registered (23 + 7 teamwork + 1 fast_ui + 1 take_screenshot + 2 hybrid_ui)");

        JSONArray codingOff = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.CODING, false, false,
                AgentExecutionRouter.AgentMode.BUILD, true, false);
        JSONArray codingOn = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.CODING, false, false,
                AgentExecutionRouter.AgentMode.BUILD, true, true);
        JSONArray casualOn = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.NONE, false, false,
                AgentExecutionRouter.AgentMode.BUILD, true, true);

        List<String> offNames = toolNames(codingOff);
        List<String> onNames = toolNames(codingOn);
        check(!offNames.contains("spawn_teammate") && !offNames.contains("team_wait") && !offNames.contains("team_interrupt"),
                "teamwork OFF adds 0 team tools (zero overhead)");
        check(onNames.contains("team_task_create") && onNames.contains("spawn_teammate")
                        && onNames.contains("team_wait") && onNames.contains("team_board_read")
                        && onNames.contains("team_task_update") && onNames.contains("team_message")
                        && onNames.contains("team_interrupt"),
                "teamwork ON mounts all 7 team tools");
        check(casualOn.length() == 0, "ToolSubset.NONE stays empty even when teamwork is ON");

        List<String> exploreMate = toolNames(AgentTools.definitionsForTeammate(
                "explore", AgentExecutionRouter.AgentMode.BUILD, true));
        List<String> workerMate = toolNames(AgentTools.definitionsForTeammate(
                "worker", AgentExecutionRouter.AgentMode.BUILD, true));
        check(exploreMate.contains("read_file") && exploreMate.contains("inspect_dispatch")
                        && exploreMate.contains("team_task_create")
                        && !exploreMate.contains("edit_file")
                        && !exploreMate.contains("spawn_teammate")
                        && !exploreMate.contains("team_interrupt"),
                "explore teammate gets read-only inspect_dispatch & team_task_create while excluding write tools & recursive spawn/interrupt");
        check(workerMate.contains("edit_file") && workerMate.contains("inspect_dispatch")
                        && workerMate.contains("team_task_create")
                        && !workerMate.contains("spawn_teammate")
                        && !workerMate.contains("team_interrupt"),
                "worker teammate has edit/inspect/task_create tools and no recursive spawn/interrupt");

        JSONArray fenced = FencedToolCallParser.extractToolCalls(
                "```tool\n{\"tool\":\"spawn_teammate\",\"name\":\"w1\",\"role\":\"explore\",\"brief\":\"scan\",\"inherit_context\":true}\n```\n"
                        + "```tool\n{\"tool\":\"team_wait\"}\n```");
        check(fenced != null && fenced.length() == 2,
                "FencedToolCallParser parses teamwork fenced blocks");

        check(!TaskStepController.mayHaveSideEffect("team_board_read", "")
                        && !TaskStepController.mayHaveSideEffect("team_wait", ""),
                "team_board_read & team_wait short-circuit mayHaveSideEffect to false");
    }

    private static List<String> toolNames(JSONArray arr) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject fn = arr.optJSONObject(i).optJSONObject("function");
            if (fn != null) out.add(fn.optString("name", ""));
        }
        return out;
    }
}
