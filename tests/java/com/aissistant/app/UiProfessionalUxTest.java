package com.aissistant.app;

import com.aissistant.app.runtime.RunActivitySummary;
import com.aissistant.app.ui.model.ToolPresentation;
import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.render.BubbleViewFactory;
import com.aissistant.app.ui.render.InlineMarkdownParser;
import com.aissistant.app.ui.render.MarkdownBlockParser;
import com.aissistant.app.ui.theme.AppTheme;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Unit tests for Professional Agent UI & UX upgrades:
 * ToolPresentation semantic summaries + internal noise filtering,
 * RunActivitySummary file-change extraction for LocalFileTools,
 * MarkdownBlockParser LRU caching & extended diff/log/asm/yaml/sql/go highlights,
 * InlineMarkdownParser formatting safety, and WCAG AA diff contrast.
 */
public final class UiProfessionalUxTest {

    private static void check(boolean condition, String msg) {
        if (!condition) {
            throw new AssertionError("UiProfessionalUxTest failed: " + msg);
        }
    }

    private UiProfessionalUxTest() { }

    public static void main(String[] args) throws Exception {
        run();
    }

    public static void run() throws Exception {
        testToolPresentationCodingAndShell();
        testToolPresentationUiInspectAndTeamwork();
        testToolPresentationInternalDirectiveFilter();
        testRunActivitySummaryLocalFileToolsChangedFiles();
        testMarkdownCacheAndExtendedHighlights();
        testInlineMarkdownParser();
        testThemeDiffContrastWcagAa();
        testBubbleViewFactoryLightweight();
        testCanvasArtifactSheetEdgeToEdgeAndToolInspector();
        testUnifiedDialogsMenusAndThemeParity();
        System.out.println("UiProfessionalUxTest: PASS");
    }

    private static void testToolPresentationCodingAndShell() throws Exception {
        JSONObject readArgs = new JSONObject().put("path", "/sdcard/work/MainActivity.java").put("offset", 10).put("limit", 50);
        ToolPresentation.Entry readEntry = ToolPresentation.fromToolCall(
                "read_file", readArgs, "FILE: /sdcard/work/MainActivity.java\n10: foo\n[Shown lines 10-59 of 400]", 85L);
        check("Read MainActivity.java".equals(readEntry.headline()), "read headline: " + readEntry.headline());
        check("L10-59".equals(readEntry.detail), "read detail: " + readEntry.detail);
        check(readEntry.ok && ToolPresentation.KIND_FILE.equals(readEntry.kind), "read kind ok");
        check(readEntry.rawCommand.contains("MainActivity.java") && readEntry.inlineOutputSnippet(2, 200).contains("10: foo"),
                "read_file preserves inspectable path and inline snippet");

        JSONObject editArgs = new JSONObject().put("path", "src/Foo.java");
        String diffOut = "Edited /data/local/tmp/src/Foo.java [strategy=exact, line=4, snapshot=s1]\n"
                + "@@ -2 +2 @@\n context\n-oldLine()\n+newLineA()\n+newLineB()";
        ToolPresentation.Entry editEntry = ToolPresentation.fromToolCall("edit_file", editArgs, diffOut, 420L);
        check("Edited Foo.java".equals(editEntry.headline()), "edit headline");
        check(editEntry.hasDiff && editEntry.diffAdd == 2 && editEntry.diffDel == 1,
                "diff counts +2/-1 got +" + editEntry.diffAdd + "/-" + editEntry.diffDel);
        check(editEntry.compactRowLabel().contains("+2 -1"), "compact row shows diff badge");

        JSONObject failShellArgs = new JSONObject().put("command", "pytest tests/");
        ToolPresentation.Entry failShell = ToolPresentation.fromToolCall(
                "run_shell", failShellArgs, "AssertionError: boom\n[exit 2]", 1350L);
        check(!failShell.ok && failShell.exitCode == 2, "failed shell exitCode=2");
        check("1.4s".equals(failShell.durationLabel()), "duration 1.4s got " + failShell.durationLabel());
        check(failShell.compactRowLabel().contains("\u2715 Run pytest tests/"), "failed shell compact row");

        JSONObject boilerplateArgs = new JSONObject().put("command",
                "export PATH=/system/bin:/system/xbin; unset LD_LIBRARY_PATH; WD=/data/local/tmp/w; mkdir -p $WD; cd $WD; unzip -o -q base.apk 'classes*.dex'");
        ToolPresentation.Entry cleanShell = ToolPresentation.fromToolCall("run_shell", boilerplateArgs, "OK", 120L);
        check("Run unzip -o -q base.apk 'classes*.dex'".equals(cleanShell.headline()),
                "shell boilerplate stripped, got: " + cleanShell.headline());
        check("Extract".equals(cleanShell.displayVerb()) && "base.apk".equals(cleanShell.displayTarget()),
                "clean shell display summary: " + cleanShell.displayHeadline());

        ToolPresentation.Entry cpBase = ToolPresentation.fromToolCall("run_shell",
                new JSONObject().put("command", "cp \"/data/app/~~hash123==/pkg.demo/base.apk\" \"/data/user/0/com.aissistant.app/files/work/app-base.apk\""),
                "OK", 180L);
        ToolPresentation.Entry cpSplit = ToolPresentation.fromToolCall("run_shell",
                new JSONObject().put("command", "cp \"/data/app/~~hash123==/pkg.demo/split_arm64.apk\" \"/data/user/0/com.aissistant.app/files/work/app-split.apk\""),
                "OK", 150L);
        check("Copy".equals(cpBase.displayVerb()) && "app-base.apk".equals(cpBase.displayTarget()),
                "cp distinguishes base apk: " + cpBase.displayHeadline());
        check("Copy".equals(cpSplit.displayVerb()) && "app-split.apk".equals(cpSplit.displayTarget()),
                "cp distinguishes split apk: " + cpSplit.displayHeadline());
        check(ToolPresentation.inFlightLabel("inspect_dispatch",
                new JSONObject().put("op", "inspect_android_package").put("path", "/tmp/sample.apk"))
                .equals("Inspecting APK \u00B7 sample.apk"),
                "inFlightLabel humanizes inspection ops cleanly");

        ToolPresentation.Entry chainedCp = ToolPresentation.fromToolCall("run_shell",
                new JSONObject().put("command", "cp -f $B/base.apk app-base.apk;ls -la"),
                "OK", 90L);
        check("Copy".equals(chainedCp.displayVerb()) && "app-base.apk".equals(chainedCp.displayTarget()),
                "unspaced semicolon splits shell tokens cleanly: " + chainedCp.displayHeadline());

        ToolPresentation.Entry inspectCls = ToolPresentation.fromToolCall("inspect_dispatch",
                new JSONObject().put("tool", "inspect_android_class").put("target", "/tmp/base.apk")
                        .put("options", new JSONObject().put("class", "com.example.vip.SubscriptionInfo")),
                "found=true", 100L);
        check("Inspect class".equals(inspectCls.displayVerb()) && "SubscriptionInfo".equals(inspectCls.displayTarget()),
                "inspect_android_class surfaces class name: " + inspectCls.displayHeadline());

        ToolPresentation.Entry inspectMethod = ToolPresentation.fromToolCall("inspect_dispatch",
                new JSONObject().put("tool", "inspect_android_method").put("target", "/tmp/base.apk")
                        .put("options", new JSONObject().put("class", "com.example.vip.VipManager").put("method", "k")),
                "found=true", 80L);
        check("Disassemble method".equals(inspectMethod.displayVerb()) && "VipManager.k".equals(inspectMethod.displayTarget()),
                "inspect_android_method surfaces Class.method: " + inspectMethod.displayHeadline());

        ToolPresentation.Entry echoLs = ToolPresentation.fromToolCall("run_shell",
                new JSONObject().put("command", "echo \"== .tools ==\"; ls -la .tools"),
                "total 0", 50L);
        check("Browse".equals(echoLs.displayVerb()) && ".tools".equals(echoLs.displayTarget()),
                "leading echo banner skipped cleanly before ls: " + echoLs.displayHeadline());
    }

    private static void testToolPresentationUiInspectAndTeamwork() throws Exception {
        ToolPresentation.Entry ui = ToolPresentation.fromToolCall(
                "scroll_app", new JSONObject().put("direction", "forward").put("duration_ms", 3000), "steps=6 ok=true", 3050L);
        check(ToolPresentation.KIND_UI.equals(ui.kind) && ui.headline().contains("forward"), "scroll ui entry");

        ToolPresentation.Entry inspectEntry = ToolPresentation.fromToolCall(
                "inspect_dispatch", new JSONObject().put("op", "android_inspect").put("path", "/tmp/sample.apk"), "pkg=ok", 250L);
        check(ToolPresentation.KIND_INSPECT.equals(inspectEntry.kind) && inspectEntry.headline().contains("android_inspect"), "inspect entry");

        ToolPresentation.Entry tm = ToolPresentation.fromToolCall(
                "spawn_teammate", new JSONObject().put("name", "explorer").put("role", "explore"), "Spawned teammate", 12L);
        check(ToolPresentation.KIND_TEAM.equals(tm.kind) && tm.headline().contains("explorer (explore)"), "teamwork entry");
    }

    private static void testToolPresentationInternalDirectiveFilter() {
        ToolPresentation.Entry internal1 = ToolPresentation.fromToolCall(
                "run_shell", null, "[RUNTIME NOT_EXECUTED: TARGET_UI_BASELINE_REQUIRED]", 5L);
        ToolPresentation.Entry internal2 = ToolPresentation.fromToolCall(
                "read_evidence", null, "[EVIDENCE LOOP STOPPED: historical evidence budget exhausted.]", 5L);
        ToolPresentation.Entry visibleErr = ToolPresentation.fromToolCall(
                "edit_file", null, "[TOOL ERROR: old_string not found]", 5L);
        check(internal1.internalOnly, "RUNTIME NOT_EXECUTED filtered");
        check(internal2.internalOnly, "EVIDENCE LOOP STOPPED filtered");
        check(!visibleErr.internalOnly && !visibleErr.ok, "TOOL ERROR stays visible as error");
    }

    private static void testRunActivitySummaryLocalFileToolsChangedFiles() throws Exception {
        JSONArray bubbles = new JSONArray();
        bubbles.put(new JSONObject().put("role", "tool")
                .put("text", "Edited /storage/work/Main.java [strategy=exact, line=10]\n@@ -9 +9 @@\n-a\n+b")
                .put("tool_kind", "edit")
                .put("tool_target_path", "/storage/work/Main.java"));
        bubbles.put(new JSONObject().put("role", "tool")
                .put("text", "Created /storage/work/Helper.java (24 lines, 640 bytes)"));
        bubbles.put(new JSONObject().put("role", "tool")
                .put("text", "Overwrote /storage/work/Config.json (10 lines, 120 bytes)"));
        bubbles.put(new JSONObject().put("role", "tool")
                .put("text", "--- a/old/Foo.kt\n+++ b/src/Foo.kt\n@@ -1 +1 @@\n-x\n+y"));

        List<String> changed = RunActivitySummary.changedFiles(bubbles, 0, bubbles.length(), 10);
        check(changed.contains("/storage/work/Main.java"), "captures Edited path: " + changed);
        check(changed.contains("/storage/work/Helper.java"), "captures Created path: " + changed);
        check(changed.contains("/storage/work/Config.json"), "captures Overwrote path: " + changed);
        check(changed.contains("src/Foo.kt"), "retains git diff path: " + changed);
    }

    private static void testMarkdownCacheAndExtendedHighlights() {
        MarkdownBlockParser.clearCaches();
        String sampleMd = "# Title\n\n```diff\n@@ -1,2 +1,2 @@\n-old\n+new\n```\n";
        List<MarkdownBlockParser.Block> b1 = MarkdownBlockParser.parseBlocks(sampleMd);
        List<MarkdownBlockParser.Block> b2 = MarkdownBlockParser.parseBlocks(sampleMd);
        check(b1 == b2, "LRU cache returns identical cached immutable block list");
        check(MarkdownBlockParser.cacheSizes()[0] >= 1, "block cache populated");

        String diffCode = "@@ -10,2 +10,2 @@\n-badLine\n+goodLine";
        List<MarkdownBlockParser.HighlightSpan> dSpans = MarkdownBlockParser.highlightCode("diff", diffCode);
        check(dSpans.size() == 3, "diff highlight produces hunk/del/add spans: " + dSpans.size());
        check("hunk".equals(dSpans.get(0).kind) && "del".equals(dSpans.get(1).kind) && "add".equals(dSpans.get(2).kind),
                "diff highlight kinds");

        List<MarkdownBlockParser.HighlightSpan> logSpans = MarkdownBlockParser.highlightCode("log",
                "I ok ready\nW low memory\nE Fatal Exception: boom");
        check(logSpans.size() >= 2, "log highlight produces warn/error spans");

        List<MarkdownBlockParser.HighlightSpan> ymlSpans = MarkdownBlockParser.highlightCode("yaml",
                "name: ai-ssistant\nversion: 1 # tag");
        check(!ymlSpans.isEmpty(), "yaml highlight produces spans");

        MarkdownBlockParser.clearCaches();
        check(MarkdownBlockParser.cacheSizes()[0] == 0 && MarkdownBlockParser.cacheSizes()[1] == 0,
                "clearCaches empties both LRU caches");
    }

    private static void testInlineMarkdownParser() {
        List<InlineMarkdownParser.Segment> segs = InlineMarkdownParser.parse(
                "See **bold** and *italic* and _emph_ plus ~~old~~ `cmd` foo_bar_baz [docs](https://example.org/a)");
        boolean hasBold = false, hasItalic = false, hasEmph = false, hasStrike = false, hasCode = false, hasLink = false, hasSnake = false;
        for (InlineMarkdownParser.Segment s : segs) {
            if (s.style == InlineMarkdownParser.Style.BOLD && "bold".equals(s.text)) hasBold = true;
            if (s.style == InlineMarkdownParser.Style.ITALIC && "italic".equals(s.text)) hasItalic = true;
            if (s.style == InlineMarkdownParser.Style.ITALIC && "emph".equals(s.text)) hasEmph = true;
            if (s.style == InlineMarkdownParser.Style.STRIKE && "old".equals(s.text)) hasStrike = true;
            if (s.style == InlineMarkdownParser.Style.CODE && "cmd".equals(s.text)) hasCode = true;
            if (s.style == InlineMarkdownParser.Style.LINK && "docs".equals(s.text) && "https://example.org/a".equals(s.url)) hasLink = true;
            if (s.style == InlineMarkdownParser.Style.TEXT && s.text.contains("foo_bar_baz")) hasSnake = true;
        }
        check(hasBold && hasItalic && hasEmph && hasStrike && hasCode && hasLink && hasSnake,
                "inline parser supports all styles while leaving snake_case literal");
    }

    private static void testThemeDiffContrastWcagAa() {
        AppTheme.ThemePalette oled = AppTheme.ThemePalette.forMode(AppTheme.MODE_OLED, "emerald");
        AppTheme.ThemePalette light = AppTheme.ThemePalette.forMode(AppTheme.MODE_LIGHT, "indigo");
        check(AppTheme.isWcagAaCompliant(oled.diffAddFg, oled.diffAddBg), "OLED diffAdd AA contrast");
        check(AppTheme.isWcagAaCompliant(oled.diffDelFg, oled.diffDelBg), "OLED diffDel AA contrast");
        check(AppTheme.isWcagAaCompliant(light.diffAddFg, light.diffAddBg), "Light diffAdd AA contrast");
        check(AppTheme.isWcagAaCompliant(light.diffDelFg, light.diffDelBg), "Light diffDel AA contrast");
    }

    private static void testBubbleViewFactoryLightweight() {
        String txt = "<think>Check diff</think>\n```sh\nid\n```\n| A | B |\n|---|---|\n| 1 | 2 |";
        UiMessageItem item = new UiMessageItem("m1", UiMessageItem.ROLE_ASSISTANT, txt, 100L, false, "m", "", null);
        BubbleViewFactory.BubbleSpec light = BubbleViewFactory.createSpecLightweight(item);
        check(light.thinkingResult != null && light.thinkingResult.hasThinking(), "lightweight spec extracts thinking");
        check(light.codeBlocks.isEmpty() && light.tableModel == null, "lightweight spec skips double-parse");
        check(light.formattedText.contains("```sh"), "lightweight spec retains markdown body");
    }

    private static void testCanvasArtifactSheetEdgeToEdgeAndToolInspector() throws Exception {
        String sheet = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/ui/render/CanvasArtifactSheet.java"));
        String main = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/MainActivity.java"));
        check(sheet.contains("setDecorFitsSystemWindows(false)")
                        && sheet.contains("WindowInsets.Type.statusBars()")
                        && sheet.contains("WindowInsets.Type.displayCutout()")
                        && sheet.contains("WindowInsets.Type.navigationBars()")
                        && sheet.contains("showToolEntry"),
                "CanvasArtifactSheet handles edge-to-edge system bar insets and exposes showToolEntry");
        check(main.contains("CanvasArtifactSheet.showToolEntry"),
                "MainActivity opens command/tool full details via CanvasArtifactSheet.showToolEntry");
    }

    private static void testUnifiedDialogsMenusAndThemeParity() throws Exception {
        String main = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/MainActivity.java"));
        String viewer = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/ui/render/ImageViewerDialog.java"));
        String sheet = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/ui/render/AppSheetDialog.java"));
        String menu = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/ui/render/AppPopupMenu.java"));
        String overlay = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/OverlayView.java"));

        check(!main.contains("new AlertDialog.Builder(") && !viewer.contains("new AlertDialog.Builder("),
                "no legacy platform AlertDialog.Builder left in MainActivity or ImageViewerDialog");
        check(!main.contains("new PopupMenu(") && !viewer.contains("new PopupMenu("),
                "no legacy platform PopupMenu left in MainActivity or ImageViewerDialog");
        check(sheet.contains("AppTheme.ThemePalette") && sheet.contains("WindowInsets.Type.navigationBars()")
                        && sheet.contains("isActivityAlive(") && sheet.contains("BadTokenException"),
                "AppSheetDialog uses ThemePalette, navigation bar insets, and BadTokenException/lifecycle guards");
        String canvas = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/ui/render/CanvasArtifactSheet.java"));
        check(canvas.contains("isActivityAlive(") && canvas.contains("BadTokenException"),
                "CanvasArtifactSheet guards Dialog.show()");
        check(viewer.contains("isActivityAlive(") && viewer.contains("BadTokenException"),
                "ImageViewerDialog guards Dialog.show()");
        check(main.contains("getApplicationContext()") && main.contains("killPgFile(") == false,
                "MainActivity toast uses ApplicationContext cleanly");
        check(main.contains("activeModelsTab") && main.contains("styleSwitch(")
                        && main.contains("R.string.models_tab_models")
                        && main.contains("R.string.models_tab_local")
                        && main.contains("R.string.models_tab_api")
                        && main.contains("activeModelsTab == 2")
                        && main.contains("cloudModels.size()")
                        && main.contains("addLocalApiSection(")
                        && main.contains("editLocalApiPortDialog(")
                        && main.contains("editLocalApiKeyDialog(")
                        && main.contains("pickLocalApiModelDialog(")
                        && main.contains("LocalOpenAiGateway")
                        && main.contains("SecretPreviewTransformationMethod")
                        && main.contains("maskSecretPreview(")
                        && main.contains("R.drawable.ic_visibility_20")
                        && main.contains("R.drawable.ic_visibility_off_20")
                        && main.contains("R.string.cd_copy_api_key")
                        && main.contains("setClipToOutline(true)")
                        && main.contains("ep != null || !runtimeOk"),
                "Models & Providers supports 3 tabs, editable Local API port/key/model, clipToOutline, unified gateway, and hidden idle row");
        String rs = java.nio.file.Files.readString(
                java.nio.file.Path.of("app-src/src/com/aissistant/app/RootShell.java"));
        check(rs.contains("killPgFile("), "RootShell cleans up process groups on timeout");
        check(menu.contains("AppTheme.ThemePalette") && menu.contains("PopupWindow")
                        && menu.contains("BadTokenException") && menu.contains("new Dialog("),
                "AppPopupMenu uses themed PopupWindow and falls back to positioned Dialog on BadTokenException");
        check(overlay.contains("AppTheme.ThemePalette"),
                "OverlayView adapts colors from AppTheme.ThemePalette");
        check(main.contains("WindowInsets.Type.displayCutout()") && main.contains("screen = 4"),
                "MainActivity handles displayCutout insets and promotes Local Model Library to sub-screen");
    }
}
