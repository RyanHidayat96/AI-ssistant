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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class AgentTeamworkTest {

    public static void run() throws Exception {
        testTeamBoardCasDepsAndPersistence();
        testCoordinatorCloudParallelAndLocalSequential();
        testCoordinatorGuardsAndCancellation();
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

        // Reload from disk preserves durable board state
        AgentTeamBoard reloaded = new AgentTeamBoard(wd);
        check(reloaded.listTasks().size() == 2 && reloaded.renderCompactSummary().contains("found Main.java"),
                "board persists and reloads cleanly from .team/board.json");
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

        // Role=explore must block recursive spawn_teammate AND block edit_file + mutating rea_dispatch,
        // while permitting static inspect rea_dispatch and benign uname -m.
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
                            JSONArray reaCalls = new JSONArray()
                                    .put(new JSONObject().put("id", "c5").put("type", "function")
                                            .put("function", new JSONObject().put("name", "rea_dispatch")
                                                    .put("arguments", "{\"tool\":\"inspect_android_class\",\"target\":\"/tmp/a.apk\"}")))
                                    .put(new JSONObject().put("id", "c6").put("type", "function")
                                            .put("function", new JSONObject().put("name", "rea_dispatch")
                                                    .put("arguments", "{\"tool\":\"install_adb_package\",\"target\":\"/tmp/a.apk\"}")));
                            return new AgentTeamCoordinator.ModelTurn(true, "", reaCalls, "");
                        }
                        String msgDump = messages.toString();
                        check(msgDump.contains("rea-ro-ok") && msgDump.contains("install_adb_package"),
                                "teammate allows read-only REA while blocking mutating REA");
                        return new AgentTeamCoordinator.ModelTurn(true, "read-only audit finished", null, "");
                    }
                },
                new AgentTeamCoordinator.ToolExecutor() {
                    @Override
                    public String execute(String toolName, JSONObject args) {
                        if ("run_shell".equals(toolName) && "uname -m".equals(args.optString("command"))) {
                            return "aarch64-ok";
                        }
                        if ("rea_dispatch".equals(toolName) && "inspect_android_class".equals(args.optString("tool"))) {
                            return "rea-ro-ok";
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
            check(snaps.size() == 1 && snaps.get(0).done && snaps.get(0).succeeded,
                    "successful teammate snapshot marks done && succeeded");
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

        // Teammate prompt check
        String tp = SubagentPrompt.buildTeammatePrompt("auditor", "explore", "scan dir", "[TEAM BOARD]", true);
        check(tp.contains("STRICTLY READ-ONLY") && tp.contains("team_task_update"),
                "SubagentPrompt.buildTeammatePrompt includes role discipline");
    }

    private static void testToolGatingParserAndStepController() throws Exception {
        check(AgentTools.definitions().length() == 29, "all 29 tools registered (23 + 6 teamwork)");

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
        check(!offNames.contains("spawn_teammate") && !offNames.contains("team_wait"),
                "teamwork OFF adds 0 team tools (zero overhead)");
        check(onNames.contains("team_task_create") && onNames.contains("spawn_teammate")
                        && onNames.contains("team_wait") && onNames.contains("team_board_read")
                        && onNames.contains("team_task_update") && onNames.contains("team_message"),
                "teamwork ON mounts all 6 team tools");
        check(casualOn.length() == 0, "ToolSubset.NONE stays empty even when teamwork is ON");

        List<String> exploreMate = toolNames(AgentTools.definitionsForTeammate(
                "explore", AgentExecutionRouter.AgentMode.BUILD, true));
        List<String> workerMate = toolNames(AgentTools.definitionsForTeammate(
                "worker", AgentExecutionRouter.AgentMode.BUILD, true));
        check(exploreMate.contains("read_file") && exploreMate.contains("rea_dispatch")
                        && !exploreMate.contains("edit_file") && !exploreMate.contains("spawn_teammate"),
                "explore teammate gets read-only rea_dispatch while excluding write tools & recursive spawn");
        check(workerMate.contains("edit_file") && workerMate.contains("rea_dispatch")
                        && !workerMate.contains("spawn_teammate"),
                "worker teammate has edit/rea tools and no recursive spawn");

        JSONArray fenced = FencedToolCallParser.extractToolCalls(
                "```tool\n{\"tool\":\"spawn_teammate\",\"name\":\"w1\",\"role\":\"explore\",\"brief\":\"scan\"}\n```\n"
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
