package com.aissistant.app;

import com.aissistant.app.ui.model.UiMessageItem;
import com.aissistant.app.ui.theme.AppTheme;
import org.json.JSONObject;

/**
 * Unit test suite for Phase 0: Design System Tokens & UI Architecture Contracts.
 */
public final class UiThemeAndModelTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testColorTokensAndAccessibility();
        testDimensionAndTouchTargets();
        testUiMessageItemRoles();
        testRichContentDetection();
        testSerializationRoundtrip();
        System.out.println("UiThemeAndModelTest: PASS");
    }

    private static void testColorTokensAndAccessibility() {
        // Verify OLED dark background
        check(AppTheme.COLOR_BG_MAIN == 0xFF121212, "Background is OLED Dark #121212");
        check(AppTheme.COLOR_BG_DRAWER == 0xFF181818, "Drawer is #181818");
        check(AppTheme.COLOR_SURFACE_USER == 0xFF262626, "User surface is #262626");
        check(AppTheme.COLOR_ACCENT_BRAND == 0xFF10A37F, "Accent brand is OpenAI Emerald #10A37F");

        // Verify WCAG AA Contrast Compliance (ratio >= 4.5:1)
        double textOnBgContrast = AppTheme.contrastRatio(AppTheme.COLOR_TEXT_PRIMARY, AppTheme.COLOR_BG_MAIN);
        check(textOnBgContrast >= 4.5, "Primary text on background must satisfy WCAG AA, got: " + textOnBgContrast);

        double textOnUserBubble = AppTheme.contrastRatio(AppTheme.COLOR_TEXT_PRIMARY, AppTheme.COLOR_SURFACE_USER);
        check(textOnUserBubble >= 4.5, "Primary text on user bubble must satisfy WCAG AA, got: " + textOnUserBubble);

        double mutedTextOnBg = AppTheme.contrastRatio(AppTheme.COLOR_TEXT_MUTED, AppTheme.COLOR_BG_MAIN);
        check(mutedTextOnBg >= 4.5, "Muted text on background must satisfy WCAG AA, got: " + mutedTextOnBg);

        check(AppTheme.isWcagAaCompliant(AppTheme.COLOR_TEXT_PRIMARY, AppTheme.COLOR_BG_MAIN), "Direct WCAG AA check passes");
    }

    private static void testDimensionAndTouchTargets() {
        // Accessibility requirement: minimum 48dp touch target
        check(AppTheme.MIN_TOUCH_TARGET_DP >= 48, "Min touch target must be at least 48dp for accessibility");

        // Bubble and card geometry
        check(AppTheme.RADIUS_BUBBLE_DP == 18, "Bubble radius is 18dp");
        check(AppTheme.RADIUS_BUBBLE_TAIL_DP == 4, "Bubble tail notch radius is 4dp");
        check(AppTheme.RADIUS_CARD_DP == 12, "Card radius is 12dp");
        check(AppTheme.RADIUS_CHIP_DP == 16, "Chip radius is 16dp");
        check(AppTheme.GUTTER_SCREEN_DP == 14, "Gutter is 14dp");
    }

    private static void testUiMessageItemRoles() {
        UiMessageItem userMsg = new UiMessageItem("u1", UiMessageItem.ROLE_USER, "Hello AI", 1000L, false, "", "", null);
        check(userMsg.isUser(), "User role identified");
        check(!userMsg.isAssistant(), "Not assistant");
        check(!userMsg.isToolOrProgress(), "Not tool");

        UiMessageItem asstMsg = new UiMessageItem("a1", UiMessageItem.ROLE_ASSISTANT, "Hello User", 2000L, true, "deepseek-flash", "", null);
        check(asstMsg.isAssistant(), "Assistant role identified");
        check(asstMsg.isStreaming(), "Streaming state preserved");
        check("deepseek-flash".equals(asstMsg.modelLabel()), "Model label preserved");

        UiMessageItem progMsg = new UiMessageItem("p1", UiMessageItem.ROLE_PROGRESS, "Step 1", 3000L, false, "", "", null);
        check(progMsg.isToolOrProgress(), "Progress role identified as tool/progress");
    }

    private static void testRichContentDetection() {
        // Plain text
        UiMessageItem plain = new UiMessageItem("m1", "assistant", "Just plain text without code or table", 0L, false, "", "", null);
        check(!plain.hasCodeBlocks(), "Plain text has no code blocks");
        check(!plain.hasTables(), "Plain text has no tables");
        check(!plain.hasThinking(), "Plain text has no thinking");

        // Code block detection
        String codeText = "Here is the solution:\n```sh\npm path com.camera\n```\nAll done.";
        UiMessageItem withCode = new UiMessageItem("m2", "assistant", codeText, 0L, false, "", "", null);
        check(withCode.hasCodeBlocks(), "Code block successfully detected");
        check(!withCode.hasTables(), "No table in code text");

        // Table detection
        String tableText = "Summary:\n| Tool | Status |\n|---|---|\n| adb | OK |\n";
        UiMessageItem withTable = new UiMessageItem("m3", "assistant", tableText, 0L, false, "", "", null);
        check(withTable.hasTables(), "Markdown table successfully detected");

        // Thinking content
        UiMessageItem withThink = new UiMessageItem("m4", "assistant", "Answer", 0L, false, "", "Analyzing request...", null);
        check(withThink.hasThinking(), "Thinking content successfully detected");
        check("Analyzing request...".equals(withThink.thinkingContent()), "Thinking content preserved");
    }

    private static void testSerializationRoundtrip() {
        JSONObject meta = new JSONObject();
        try {
            meta.put("tool_call_id", "call_123");
        } catch (Exception ignored) { }

        UiMessageItem original = new UiMessageItem("msg_roundtrip", "assistant",
                "Text with ```python\nprint(1)\n```", 1700000000L, false, "gpt-4o", "Deep reasoning", meta);

        JSONObject json = original.toJson();
        UiMessageItem restored = UiMessageItem.fromJson(json);

        check("msg_roundtrip".equals(restored.id()), "ID restored");
        check("assistant".equals(restored.role()), "Role restored");
        check(restored.hasCodeBlocks(), "Code block flag preserved in restored object");
        check("gpt-4o".equals(restored.modelLabel()), "Model label restored");
        check("Deep reasoning".equals(restored.thinkingContent()), "Thinking content restored");
        check("call_123".equals(restored.metadata().optString("tool_call_id")), "Metadata restored");
    }
}
