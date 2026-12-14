package com.aissistant.app;

import com.aissistant.app.execution.FileSnapshotStore;
import com.aissistant.app.execution.FuzzyEditReplacer;
import com.aissistant.app.execution.LocalFileTools;
import com.aissistant.app.runtime.AgentExecutionRouter;
import com.aissistant.app.runtime.ContextCompactor;
import com.aissistant.app.runtime.DoomLoopDetector;
import com.aissistant.app.runtime.FencedToolCallParser;
import com.aissistant.app.runtime.SubagentPrompt;
import com.aissistant.app.runtime.TaskRunPolicy;
import com.aissistant.app.runtime.TaskStepController;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OpenCodeIntelligenceTest {

    public static void run() throws Exception {
        testFuzzyEditReplacer();
        testLocalFileToolsAndSnapshots();
        testCompactionStage1PruningAndAntiLoop();
        testDoomLoopAndStepController();
        testAgentModesFamiliesAndSubagent();
        testDynamicWorkspaceInstructionsAndSkills();
        System.out.println("[PASS] OpenCodeIntelligenceTest");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
    }

    private static void testFuzzyEditReplacer() {
        String sample = "public class Demo {\n    public int add(int a, int b) {\n        return a + b;\n    }\n}\n";

        // 1. Exact replace
        FuzzyEditReplacer.ReplaceResult r1 = FuzzyEditReplacer.replace(
                sample, "return a + b;", "return a + b + 1;", false);
        check(r1.ok && "exact".equals(r1.strategy) && r1.updatedContent.contains("a + b + 1"),
                "exact replacement works");

        // 2. Indent flexible replace (target indented 8 spaces, model sends 2/0 spaces)
        FuzzyEditReplacer.ReplaceResult r2 = FuzzyEditReplacer.replace(
                sample,
                "public int add(int a, int b) {\n    return a + b;\n}",
                "public int add(int a, int b) {\n    return (a + b) * 2;\n}",
                false);
        check(r2.ok && ("line_trimmed".equals(r2.strategy) || "indent_flexible".equals(r2.strategy))
                        && r2.updatedContent.contains("    return (a + b) * 2;"),
                "indent-flexible / line-trimmed replacement succeeds with preserved block");

        // 3. Block anchor replace (first + last line match, slightly altered middle whitespace/var)
        String blockSrc = "void calc() {\n    int stepOne = 10;\n    int stepTwo = 20;\n    log(stepOne + stepTwo);\n}\n";
        FuzzyEditReplacer.ReplaceResult r3 = FuzzyEditReplacer.replace(
                blockSrc,
                "void calc() {\n    int stepOne = 10;\n    int stepTwo = 21;\n    log(stepOne + stepTwo);\n}",
                "void calc() {\n    log(30);\n}",
                false);
        check(r3.ok && "block_anchor".equals(r3.strategy) && r3.updatedContent.contains("log(30);"),
                "block_anchor replacement handles minor inner drift");

        // 4. Multiple exact matches without replace_all rejected
        String dup = "foo = 1;\nfoo = 1;\n";
        FuzzyEditReplacer.ReplaceResult r4 = FuzzyEditReplacer.replace(dup, "foo = 1;", "foo = 2;", false);
        check(!r4.ok && r4.error.toLowerCase().contains("multiple"),
                "ambiguous exact replacement fails safely when replace_all=false");

        FuzzyEditReplacer.ReplaceResult r5 = FuzzyEditReplacer.replace(dup, "foo = 1;", "foo = 2;", true);
        check(r5.ok && !r5.updatedContent.contains("foo = 1;"),
                "replace_all=true updates all exact matches");
    }

    private static void testLocalFileToolsAndSnapshots() throws Exception {
        Path tmp = Files.createTempDirectory("oc_file_test");
        File workDir = tmp.toFile();
        FileSnapshotStore snaps = new FileSnapshotStore(workDir);
        LocalFileTools.ShellBridge noRoot = new LocalFileTools.ShellBridge() {
            @Override public boolean hasRoot() { return false; }
            @Override public String runShell(String command, int timeoutSec) { return ""; }
        };

        String writeOut = LocalFileTools.writeFile("src/Hello.txt", "alpha\nbeta\ngamma\ndelta\n", workDir, snaps, noRoot);
        check(writeOut.contains("Created ") && snaps.size() == 1, "writeFile creates file + snapshot");

        String readOut = LocalFileTools.readFile("src/Hello.txt", 2, 2, workDir, noRoot);
        check(readOut.contains("2: beta") && readOut.contains("3: gamma") && !readOut.contains("1: alpha"),
                "readFile respects offset and limit");

        String editOut = LocalFileTools.editFile("src/Hello.txt", "beta\ngamma", "BETA\nGAMMA", false, workDir, snaps, noRoot);
        check(editOut.contains("Edited ") && snaps.size() == 2, "editFile captures prior snapshot and prints diff");

        String globOut = LocalFileTools.globFiles("**/*.txt", "", workDir, noRoot);
        check(globOut.contains("src/Hello.txt"), "globFiles discovers nested files");

        String grepOut = LocalFileTools.grepFiles("GAMMA", "", "*.txt", 10, workDir, noRoot);
        check(grepOut.contains("src/Hello.txt:3: GAMMA"), "grepFiles reports path:line match");

        // Revert edit -> restores beta/gamma
        String rev1 = LocalFileTools.revertFile("src/Hello.txt", workDir, snaps, noRoot);
        String afterRev1 = new String(Files.readAllBytes(new File(workDir, "src/Hello.txt").toPath()), StandardCharsets.UTF_8);
        check(rev1.contains("Reverted") && afterRev1.contains("beta\ngamma"),
                "revertFile restores prior content");

        // Revert creation -> removes newly created file
        String rev2 = LocalFileTools.revertFile("src/Hello.txt", workDir, snaps, noRoot);
        check(rev2.contains("deleted") && !new File(workDir, "src/Hello.txt").exists(),
                "revertFile removes newly created file when existedBefore=false");

        // Binary guard
        File binFile = new File(workDir, "blob.bin");
        try (FileOutputStream fos = new FileOutputStream(binFile)) {
            fos.write(new byte[]{0x7f, 'E', 'L', 'F', 0, 1, 2, 3});
        }
        boolean binaryRejected = false;
        try {
            LocalFileTools.readFile("blob.bin", 1, 10, workDir, noRoot);
        } catch (Exception expected) {
            binaryRejected = expected.getMessage().toLowerCase().contains("binary");
        }
        check(binaryRejected, "binary file with NUL bytes is rejected by readFile");
    }

    private static void testCompactionStage1PruningAndAntiLoop() throws Exception {
        List<JSONObject> msgs = new ArrayList<JSONObject>();
        msgs.add(new JSONObject().put("role", "system").put("content", "sys"));
        msgs.add(new JSONObject().put("role", "user").put("content", "inspect files"));
        String bigOld = new String(new char[900]).replace('\0', 'x');
        msgs.add(new JSONObject().put("role", "tool").put("tool_call_id", "c1").put("name", "read_file").put("content", bigOld));
        msgs.add(new JSONObject().put("role", "assistant").put("content", "done reading first"));
        msgs.add(new JSONObject().put("role", "user").put("content", "now inspect recent output"));
        String recent = new String(new char[1800]).replace('\0', 'y');
        msgs.add(new JSONObject().put("role", "tool").put("tool_call_id", "c2").put("name", "grep_files").put("content", recent));

        int pruned = ContextCompactor.pruneOldToolOutputs(msgs, 1600);
        check(pruned == 1
                        && msgs.get(2).getString("content").startsWith("[Old tool output pruned")
                        && msgs.get(5).getString("content").equals(recent),
                "Stage 1 pruneOldToolOutputs prunes older bulky tool result while preserving recent turns");

        // Prior checkpoint in suffix should not stack endlessly
        msgs.add(1, new JSONObject().put("role", "user").put("content", "[CONTEXT COMPACTION CHECKPOINT]\nstale"));
        ContextCompactor.CompactionResult compacted = ContextCompactor.compact(
                msgs, 900, "inspect files", null, Collections.<com.aissistant.app.data.run.Evidence>emptyList(), "");
        int cpCount = 0;
        for (JSONObject m : compacted.compactedMessages) {
            if (m.optString("content", "").startsWith("[CONTEXT COMPACTION CHECKPOINT]")) cpCount++;
        }
        check(cpCount == 1, "ContextCompactor keeps at most 1 active compaction checkpoint");
    }

    private static void testDoomLoopAndStepController() {
        DoomLoopDetector detector = new DoomLoopDetector();
        JSONObject a1 = new JSONObject().put("path", "x.txt").put("offset", 1);
        JSONObject a2 = new JSONObject().put("offset", 1).put("path", "x.txt");
        check(!detector.record("read_file", a1).tripped, "1st call does not trip");
        check(!detector.record("read_file", a2).tripped, "2nd identical canonical call does not trip");
        DoomLoopDetector.CheckResult c3 = detector.record("read_file", a1);
        check(c3.tripped && c3.streak == 3 && c3.guidance.contains("DOOM_LOOP_DETECTED"),
                "3rd consecutive identical call trips DoomLoopDetector");
        check(!detector.record("read_file", new JSONObject().put("path", "y.txt")).tripped,
                "changed arguments reset doom-loop streak");

        check(!TaskStepController.mayHaveSideEffect("read_file", "x")
                        && !TaskStepController.mayHaveSideEffect("glob_files", "*")
                        && !TaskStepController.mayHaveSideEffect("grep_files", "foo")
                        && !TaskStepController.mayHaveSideEffect("delegate_explore", "scan"),
                "new OpenCode read-only tools short-circuit mayHaveSideEffect to false");
        check(TaskStepController.mayHaveSideEffect("edit_file", "x")
                        && TaskStepController.mayHaveSideEffect("write_file", "x"),
                "file mutation tools remain effectful");

        TaskStepController steps = new TaskStepController();
        steps.record("scroll_app", "scroll_app forward", "{\"ok\":true,\"timed_duration\":true,\"steps\":4}");
        check(steps.verified() && !steps.outcomeCheckRequired(),
                "completed timed scroll_app verifies itself without trapping idle verification loop");

        TaskStepController blockedSteps = new TaskStepController();
        blockedSteps.record("scroll_app", "scroll_app forward", "{\"ok\":false,\"timed_duration\":true,\"blocked_by_protection\":true}");
        check(!blockedSteps.verified() && blockedSteps.outcomeCheckRequired(),
                "protected/failed scroll_app stays unverified");
    }

    private static void testAgentModesFamiliesAndSubagent() throws Exception {
        check(AgentExecutionRouter.classifyAgentMode("/plan audit codebase without edits", TaskRunPolicy.Mode.REPAIR)
                        == AgentExecutionRouter.AgentMode.PLAN_READONLY,
                "/plan routes to PLAN_READONLY");
        check(AgentExecutionRouter.classifyAgentMode("analisa script ini jangan ubah file apapun", TaskRunPolicy.Mode.DIAGNOSIS)
                        == AgentExecutionRouter.AgentMode.PLAN_READONLY,
                "explicit Indonesian no-modify request routes to PLAN_READONLY");
        check(AgentExecutionRouter.classifyAgentMode("fix typo di MainActivity.java", TaskRunPolicy.Mode.REPAIR)
                        == AgentExecutionRouter.AgentMode.BUILD,
                "normal fix request stays in BUILD mode");

        JSONArray roTools = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.CODING, false, false,
                AgentExecutionRouter.AgentMode.PLAN_READONLY, true);
        List<String> roNames = new ArrayList<String>();
        for (int i = 0; i < roTools.length(); i++) {
            roNames.add(roTools.getJSONObject(i).getJSONObject("function").getString("name"));
        }
        check(roNames.contains("read_file") && roNames.contains("grep_files") && roNames.contains("delegate_explore")
                        && !roNames.contains("edit_file") && !roNames.contains("write_file") && !roNames.contains("revert_file"),
                "PLAN_READONLY strips mutating file tools while keeping read/search/subagent");

        // Boolean validator check via AgentTools.arguments
        JSONObject okBoolArgs = AgentTools.arguments(new JSONObject().put("type", "function").put("function", new JSONObject()
                .put("name", "edit_file")
                .put("arguments", new JSONObject().put("path", "a").put("old_string", "x").put("new_string", "y").put("replace_all", true).toString())));
        boolean badBoolRejected = false;
        try {
            AgentTools.arguments(new JSONObject().put("type", "function").put("function", new JSONObject()
                    .put("name", "edit_file")
                    .put("arguments", new JSONObject().put("path", "a").put("old_string", "x").put("new_string", "y").put("replace_all", "true").toString())));
        } catch (IllegalArgumentException expected) {
            badBoolRejected = expected.getMessage() != null && expected.getMessage().contains("boolean");
        }
        check(okBoolArgs.getBoolean("replace_all") && badBoolRejected,
                "AgentTools boolean type check enforces real Boolean");

        check(AgentExecutionRouter.classifyFamily(new JSONObject().put("name", "gemma-4-E4B-heretic.gguf"))
                        == AgentExecutionRouter.ModelFamily.GEMMA,
                "ModelFamily detects Gemma");
        check(AgentExecutionRouter.classifyFamily(new JSONObject().put("name", "deepseek-chat"))
                        == AgentExecutionRouter.ModelFamily.DEEPSEEK,
                "ModelFamily detects DeepSeek");
        check(!AgentExecutionRouter.familyCalibrationHint(AgentExecutionRouter.ModelFamily.QWEN).isEmpty(),
                "familyCalibrationHint provides non-empty hint");

        String subPrompt = SubagentPrompt.buildExplorePrompt("app-src");
        check(subPrompt.contains("READ-ONLY") && subPrompt.contains("read_file") && subPrompt.contains("grep_files"),
                "SubagentPrompt describes strict read-only tools");

        JSONArray fenced = FencedToolCallParser.extractToolCalls(
                "```tool\n{\"tool\":\"read_file\",\"path\":\"a.txt\",\"offset\":1}\n```\n"
                        + "```tool\n{\"tool\":\"grep_files\",\"pattern\":\"hello\"}\n```");
        check(fenced != null && fenced.length() == 2
                        && "read_file".equals(fenced.getJSONObject(0).getJSONObject("function").getString("name"))
                        && "grep_files".equals(fenced.getJSONObject(1).getJSONObject("function").getString("name")),
                "FencedToolCallParser recognizes new OpenCode tool names");
    }

    private static void testDynamicWorkspaceInstructionsAndSkills() throws Exception {
        Path tmp = Files.createTempDirectory("oc_ws_test");
        File ws = tmp.toFile();
        String huge = new String(new char[4000]).replace('\0', 'A');
        Files.write(new File(ws, "AGENTS.md").toPath(), huge.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(ws, "CLAUDE.md").toPath(), "fallback".getBytes(StandardCharsets.UTF_8));

        String loaded = DynamicWorkspaceLoader.loadWorkspaceInstructions(ws, null);
        check(loaded.contains("AGENTS.md") && !loaded.contains("fallback")
                        && loaded.length() <= DynamicWorkspaceLoader.MAX_INSTRUCTIONS_CHARS,
                "DynamicWorkspaceLoader prioritizes AGENTS.md over CLAUDE.md and respects 2500-char cap");

        File skillDir = new File(ws, "skills/custom-probe-skill");
        skillDir.mkdirs();
        String skillMd = "---\nname: custom-probe-skill\ndescription: Custom probe workflow for verification\nkeywords: customprobe|diagnostic\n---\n\nAlways inspect X before Y.\n";
        Files.write(new File(skillDir, "SKILL.md").toPath(), skillMd.getBytes(StandardCharsets.UTF_8));

        AgentSkills.setCustomSkillsDirs(Collections.singletonList(new File(ws, "skills")));
        try {
            String body = AgentSkills.read("custom-probe-skill");
            JSONArray routed = AgentSkills.selectedSkillIdsForTask("run customprobe on target");
            check(body.contains("Always inspect X before Y")
                            && routed.toString().contains("custom-probe-skill"),
                    "AgentSkills dynamically merges custom SKILL.md directories");
        } finally {
            AgentSkills.setCustomSkillsDirs(Collections.<File>emptyList());
        }
    }
}
