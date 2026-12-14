package com.aissistant.app.ui.render;

import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Factory and coordinator for modern asymmetrical mobile chat bubbles:
 * 1. User Bubble: Right-aligned, dark solid surface (#262626), 18dp rounded with 4dp tail notch.
 * 2. Assistant Bubble: Left-aligned, full-bleed document layout, integrating thinking views,
 *    code block cards, and horizontal scrollable table containers.
 * 3. Tool / Progress Bubble: Bordered card container (#1E1E1E) with execution indicators.
 */
public final class BubbleViewFactory {

    public static final class BubbleSpec {
        public final String role;
        public final String formattedText;
        public final int backgroundColor;
        public final int textColor;
        public final int cornerRadiusTopLeft;
        public final int cornerRadiusTopRight;
        public final int cornerRadiusBottomLeft;
        public final int cornerRadiusBottomRight;
        public final boolean isRightAligned;
        public final boolean isCardContainer;
        public final List<CodeBlockCardView.CodeBlock> codeBlocks;
        public final TableScrollRenderer.TableModel tableModel;
        public final CollapsibleThinkingView.ThinkingResult thinkingResult;

        public BubbleSpec(String role, String formattedText, int backgroundColor, int textColor,
                          int cornerRadiusTopLeft, int cornerRadiusTopRight,
                          int cornerRadiusBottomLeft, int cornerRadiusBottomRight,
                          boolean isRightAligned, boolean isCardContainer,
                          List<CodeBlockCardView.CodeBlock> codeBlocks,
                          TableScrollRenderer.TableModel tableModel,
                          CollapsibleThinkingView.ThinkingResult thinkingResult) {
            this.role = role == null ? "note" : role;
            this.formattedText = formattedText == null ? "" : formattedText;
            this.backgroundColor = backgroundColor;
            this.textColor = textColor;
            this.cornerRadiusTopLeft = cornerRadiusTopLeft;
            this.cornerRadiusTopRight = cornerRadiusTopRight;
            this.cornerRadiusBottomLeft = cornerRadiusBottomLeft;
            this.cornerRadiusBottomRight = cornerRadiusBottomRight;
            this.isRightAligned = isRightAligned;
            this.isCardContainer = isCardContainer;
            this.codeBlocks = codeBlocks == null ? Collections.<CodeBlockCardView.CodeBlock>emptyList() : codeBlocks;
            this.tableModel = tableModel;
            this.thinkingResult = thinkingResult;
        }
    }

    private BubbleViewFactory() { }

    /**
     * Creates a lightweight specification for AndroidBubbleRenderer without double-parsing
     * code blocks or tables (AndroidBubbleRenderer parses interleaved blocks once via MarkdownBlockParser).
     */
    public static BubbleSpec createSpecLightweight(UiMessageItem item) {
        if (item == null) {
            return new BubbleSpec("note", "", AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_TEXT_PRIMARY,
                    AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP,
                    false, true, null, null, null);
        }
        if (item.isUser()) {
            return createUserBubbleSpec(item.rawText());
        } else if (item.isAssistant()) {
            CollapsibleThinkingView.ThinkingResult thinking =
                    CollapsibleThinkingView.extractThinking(item.rawText(), item.thinkingContent());
            return new BubbleSpec(
                    UiMessageItem.ROLE_ASSISTANT,
                    thinking.cleanedVisibleText(),
                    AppTheme.COLOR_SURFACE_ASSISTANT,
                    AppTheme.COLOR_TEXT_PRIMARY,
                    AppTheme.RADIUS_BUBBLE_DP,
                    AppTheme.RADIUS_BUBBLE_DP,
                    AppTheme.RADIUS_BUBBLE_DP,
                    AppTheme.RADIUS_BUBBLE_DP,
                    false,
                    false,
                    null,
                    null,
                    thinking
            );
        } else if (item.isToolOrProgress()) {
            return createToolBubbleSpec(item.role(), item.rawText());
        } else {
            return createNoteBubbleSpec(item.rawText());
        }
    }

    /**
     * Creates a complete visual specification for rendering a message item.
     */
    public static BubbleSpec createSpec(UiMessageItem item) {
        if (item == null) {
            return new BubbleSpec("note", "", AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_TEXT_PRIMARY,
                    AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP,
                    false, true, null, null, null);
        }

        if (item.isUser()) {
            return createUserBubbleSpec(item.rawText());
        } else if (item.isAssistant()) {
            return createAssistantBubbleSpec(item.rawText(), item.thinkingContent());
        } else if (item.isToolOrProgress()) {
            return createToolBubbleSpec(item.role(), item.rawText());
        } else {
            return createNoteBubbleSpec(item.rawText());
        }
    }

    /**
     * User Bubble: Right-aligned, dark gray (#262626), 18dp corners with 4dp bottom-right notch.
     */
    public static BubbleSpec createUserBubbleSpec(String text) {
        return new BubbleSpec(
                UiMessageItem.ROLE_USER,
                text,
                AppTheme.COLOR_SURFACE_USER,
                AppTheme.COLOR_TEXT_PRIMARY,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_TAIL_DP, // Tail notch on bottom-right
                true, // Right-aligned
                false,
                null,
                null,
                null
        );
    }

    /**
     * Assistant Bubble: Left-aligned, transparent/fluid document layout,
     * integrating thinking blocks, code cards, and tables.
     */
    public static BubbleSpec createAssistantBubbleSpec(String rawText, String reasoningContent) {
        CollapsibleThinkingView.ThinkingResult thinking = CollapsibleThinkingView.extractThinking(rawText, reasoningContent);
        String visibleText = thinking.cleanedVisibleText();

        List<CodeBlockCardView.CodeBlock> codeBlocks = CodeBlockCardView.extractCodeBlocks(visibleText);
        TableScrollRenderer.TableModel table = TableScrollRenderer.containsTable(visibleText)
                ? TableScrollRenderer.parseTable(visibleText)
                : null;

        return new BubbleSpec(
                UiMessageItem.ROLE_ASSISTANT,
                visibleText,
                AppTheme.COLOR_SURFACE_ASSISTANT,
                AppTheme.COLOR_TEXT_PRIMARY,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_DP,
                AppTheme.RADIUS_BUBBLE_DP,
                false, // Left-aligned
                false,
                codeBlocks,
                table,
                thinking
        );
    }

    /**
     * Tool/Progress Card: Centered or Left card container (#1E1E1E) with subtle border.
     */
    public static BubbleSpec createToolBubbleSpec(String role, String text) {
        return new BubbleSpec(
                role,
                text,
                AppTheme.COLOR_SURFACE_CARD,
                AppTheme.COLOR_TEXT_PRIMARY,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                false,
                true,
                null,
                null,
                null
        );
    }

    public static BubbleSpec createNoteBubbleSpec(String text) {
        return new BubbleSpec(
                UiMessageItem.ROLE_NOTE,
                text,
                AppTheme.COLOR_SURFACE_CARD,
                AppTheme.COLOR_TEXT_MUTED,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                AppTheme.RADIUS_CARD_DP,
                false,
                true,
                null,
                null,
                null
        );
    }

}
