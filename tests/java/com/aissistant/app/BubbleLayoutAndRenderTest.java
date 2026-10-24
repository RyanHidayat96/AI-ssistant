package com.aissistant.app;

import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.render.BubbleViewFactory;
import com.aissistant.app.ui.render.CodeBlockCardView;
import com.aissistant.app.ui.render.CollapsibleThinkingView;
import com.aissistant.app.ui.render.TableScrollRenderer;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.List;

/**
 * Unit test suite for Phase 1: Modern Bubble Layout & Rich Content Renderers.
 */
public final class BubbleLayoutAndRenderTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testTableScrollDetectionAndParsing();
        testTableAlignedFormatting();
        testCodeBlockExtractionAndCard();
        testCollapsibleThinkingExtraction();
        testBubbleViewFactoryUserSpec();
        testBubbleViewFactoryAssistantSpec();
        testBubbleViewFactoryToolSpec();
        System.out.println("BubbleLayoutAndRenderTest: PASS");
    }

    private static void testTableScrollDetectionAndParsing() {
        String md = "Intro:\n| Tool | Status | Speed |\n|---|---|---|\n| adb | PASS | Fast |\n| rizin | OK | Slow |\nOutro";

        check(TableScrollRenderer.containsTable(md), "Table detected in text");
        TableScrollRenderer.TableModel model = TableScrollRenderer.parseTable(md);

        check(model.columnCount() == 3, "Expected 3 columns, got: " + model.columnCount());
        check(model.rowCount() == 2, "Expected 2 rows, got: " + model.rowCount());
        check("Tool".equals(model.headers().get(0)), "First header is Tool");
        check("Status".equals(model.headers().get(1)), "Second header is Status");
        check("rizin".equals(model.rows().get(1).get(0)), "Second row first cell is rizin");
    }

    private static void testTableAlignedFormatting() {
        String md = "| Name | Description |\n|---|---|\n| pm | Package manager CLI |\n";
        TableScrollRenderer.TableModel model = TableScrollRenderer.parseTable(md);
        String aligned = model.formatAligned();

        check(aligned.contains("| Name"), "Aligned output contains header");
        check(aligned.contains("| pm"), "Aligned output contains row");
        check(aligned.contains("---|"), "Aligned output contains separator");
    }

    private static void testCodeBlockExtractionAndCard() {
        String md = "Here is the payload:\n```sh\npm path com.example.targetapp\nsu -c 'id'\n```\nExecute with root.";

        check(CodeBlockCardView.containsCodeBlock(md), "Code block detected");
        List<CodeBlockCardView.CodeBlock> blocks = CodeBlockCardView.extractCodeBlocks(md);

        check(blocks.size() == 1, "Expected 1 code block, got: " + blocks.size());
        CodeBlockCardView.CodeBlock b = blocks.get(0);
        check("sh".equals(b.language()), "Language is sh");
        check(b.lineCount() == 2, "Expected 2 lines in code block, got: " + b.lineCount());
        check(b.headerLabel().contains("SH • 2 lines"), "Header label formatted correctly: " + b.headerLabel());
        check(b.code().contains("pm path"), "Code content preserved");
    }

    private static void testCollapsibleThinkingExtraction() {
        String raw = "<think>\nAnalyzing the requested package and looking for feature checks.\n</think>\nDone. Here is the answer.";
        CollapsibleThinkingView.ThinkingResult res = CollapsibleThinkingView.extractThinking(raw, null);

        check(res.hasThinking(), "Thinking detected from <think> tag");
        check(res.thoughtText().contains("Analyzing the requested package"), "Thought text extracted");
        check(!res.cleanedVisibleText().contains("<think>"), "Thinking tags removed from visible text");
        check("Done. Here is the answer.".equals(res.cleanedVisibleText()), "Visible text cleaned: " + res.cleanedVisibleText());
        check(res.wordCount() > 0, "Word count calculated");
        check(res.toCollapsibleMarkdown().contains("<details>"), "Collapsible markdown formatted with <details>");
    }

    private static void testBubbleViewFactoryUserSpec() {
        UiMessageItem userItem = new UiMessageItem("u1", "user", "coba cek com.example.targetapp", 1000L, false, "", "", null);
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(userItem);

        check(spec.isRightAligned, "User bubble must be right-aligned");
        check(!spec.isCardContainer, "User bubble is not a tool card container");
        check(spec.backgroundColor == AppTheme.COLOR_SURFACE_USER, "User bubble has #262626 surface");
        check(spec.textColor == AppTheme.COLOR_TEXT_PRIMARY, "User bubble text is #ECECEC");

        // Asymmetrical corner radii: top corners and bottom-left are 18dp, bottom-right notch is 4dp
        check(spec.cornerRadiusTopLeft == 18, "Top-left radius is 18dp");
        check(spec.cornerRadiusTopRight == 18, "Top-right radius is 18dp");
        check(spec.cornerRadiusBottomLeft == 18, "Bottom-left radius is 18dp");
        check(spec.cornerRadiusBottomRight == 4, "Bottom-right notch radius is 4dp");
    }

    private static void testBubbleViewFactoryAssistantSpec() {
        String asstText = "<think>\nQuick reasoning\n</think>\nHere is the plan:\n```bash\nls -la\n```\n| Step | Status |\n|---|---|\n| 1 | Done |\n";
        UiMessageItem asstItem = new UiMessageItem("a1", "assistant", asstText, 2000L, false, "deepseek-flash", "", null);
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(asstItem);

        check(!spec.isRightAligned, "Assistant bubble must be left-aligned");
        check(spec.backgroundColor == AppTheme.COLOR_SURFACE_ASSISTANT, "Assistant bubble has fluid surface");
        check(spec.codeBlocks.size() == 1, "Assistant bubble extracts 1 code block");
        check(spec.tableModel != null && spec.tableModel.columnCount() == 2, "Assistant bubble extracts table model");
        check(spec.thinkingResult != null && spec.thinkingResult.hasThinking(), "Assistant bubble extracts thinking result");
    }

    private static void testBubbleViewFactoryToolSpec() {
        UiMessageItem toolItem = new UiMessageItem("t1", "agent_progress", "⚡ Step 1 of 4", 3000L, false, "", "", null);
        BubbleViewFactory.BubbleSpec spec = BubbleViewFactory.createSpec(toolItem);

        check(!spec.isRightAligned, "Tool bubble is left-aligned");
        check(spec.isCardContainer, "Tool bubble is card container");
        check(spec.backgroundColor == AppTheme.COLOR_SURFACE_CARD, "Tool bubble surface is #1E1E1E");
        check(spec.cornerRadiusTopLeft == 12, "Card corner radius is 12dp");
    }
}
