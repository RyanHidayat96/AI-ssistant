package com.aissistant.app.ui.render;

import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;
import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Factory for asymmetrical mobile chat bubble specifications, backed by Rust {@code ui.bubble_spec}.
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

    public static BubbleSpec createSpecLightweight(UiMessageItem item) {
        return createFromNative(item == null, item == null ? "" : item.role(),
                item == null ? "" : item.rawText(), item == null ? "" : item.thinkingContent(), true);
    }

    public static BubbleSpec createSpec(UiMessageItem item) {
        return createFromNative(item == null, item == null ? "" : item.role(),
                item == null ? "" : item.rawText(), item == null ? "" : item.thinkingContent(), false);
    }

    public static BubbleSpec createUserBubbleSpec(String text) {
        return createFromNative(false, UiMessageItem.ROLE_USER, text, "", false);
    }

    public static BubbleSpec createAssistantBubbleSpec(String rawText, String reasoningContent) {
        return createFromNative(false, UiMessageItem.ROLE_ASSISTANT, rawText, reasoningContent, false);
    }

    public static BubbleSpec createToolBubbleSpec(String role, String text) {
        String r = (role == null || (!"tool".equalsIgnoreCase(role.trim()) && !"agent_progress".equalsIgnoreCase(role.trim())))
                ? UiMessageItem.ROLE_TOOL : role;
        return createFromNative(false, r, text, "", false);
    }

    public static BubbleSpec createNoteBubbleSpec(String text) {
        return createFromNative(false, UiMessageItem.ROLE_NOTE, text, "", false);
    }

    private static BubbleSpec createFromNative(boolean isNullItem, String role, String rawText,
                                             String thinkingContent, boolean lightweight) {
        String json = NativeCore.callString("ui.bubble_spec", "createSpec",
                isNullItem, role == null ? "" : role, rawText == null ? "" : rawText,
                thinkingContent == null ? "" : thinkingContent, lightweight);
        try {
            JSONObject o = new JSONObject(json);
            List<CodeBlockCardView.CodeBlock> blocks = null;
            JSONArray cbArr = o.optJSONArray("codeBlocks");
            if (cbArr != null) {
                blocks = new ArrayList<>(cbArr.length());
                for (int i = 0; i < cbArr.length(); i++) {
                    JSONObject b = cbArr.optJSONObject(i);
                    if (b != null) {
                        blocks.add(new CodeBlockCardView.CodeBlock(
                                b.optString("language", "text"), b.optString("code", "")));
                    }
                }
                blocks = Collections.unmodifiableList(blocks);
            }
            TableScrollRenderer.TableModel table = parseTableModel(o.optJSONObject("tableModel"));
            CollapsibleThinkingView.ThinkingResult thinking = null;
            JSONObject th = o.optJSONObject("thinkingResult");
            if (th != null) {
                thinking = new CollapsibleThinkingView.ThinkingResult(
                        th.optString("thoughtText", ""),
                        th.optString("cleanedVisibleText", ""),
                        th.optBoolean("hasThinking", false));
            }
            return new BubbleSpec(
                    o.optString("role", "note"),
                    o.optString("formattedText", ""),
                    o.optInt("backgroundColor", AppTheme.COLOR_SURFACE_CARD),
                    o.optInt("textColor", AppTheme.COLOR_TEXT_PRIMARY),
                    o.optInt("cornerRadiusTopLeft", AppTheme.RADIUS_CARD_DP),
                    o.optInt("cornerRadiusTopRight", AppTheme.RADIUS_CARD_DP),
                    o.optInt("cornerRadiusBottomLeft", AppTheme.RADIUS_CARD_DP),
                    o.optInt("cornerRadiusBottomRight", AppTheme.RADIUS_CARD_DP),
                    o.optBoolean("isRightAligned", false),
                    o.optBoolean("isCardContainer", true),
                    blocks,
                    table,
                    thinking);
        } catch (Throwable ignored) {
            return new BubbleSpec("note", "", AppTheme.COLOR_SURFACE_CARD, AppTheme.COLOR_TEXT_PRIMARY,
                    AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP, AppTheme.RADIUS_CARD_DP,
                    false, true, null, null, null);
        }
    }

    private static TableScrollRenderer.TableModel parseTableModel(JSONObject obj) {
        if (obj == null) return null;
        JSONArray hArr = obj.optJSONArray("headers");
        JSONArray rArr = obj.optJSONArray("rows");
        JSONArray wArr = obj.optJSONArray("columnWidths");
        List<String> headers = new ArrayList<>();
        if (hArr != null) {
            for (int i = 0; i < hArr.length(); i++) headers.add(hArr.optString(i, ""));
        }
        List<List<String>> rows = new ArrayList<>();
        if (rArr != null) {
            for (int i = 0; i < rArr.length(); i++) {
                JSONArray rowArr = rArr.optJSONArray(i);
                List<String> row = new ArrayList<>();
                if (rowArr != null) {
                    for (int j = 0; j < rowArr.length(); j++) row.add(rowArr.optString(j, ""));
                }
                rows.add(Collections.unmodifiableList(row));
            }
        }
        List<Integer> widths = new ArrayList<>();
        if (wArr != null) {
            for (int i = 0; i < wArr.length(); i++) widths.add(wArr.optInt(i, 3));
        }
        return new TableScrollRenderer.TableModel(headers, rows, widths);
    }
}
