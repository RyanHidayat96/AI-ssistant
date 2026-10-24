package com.aissistant.app;

import com.aissistant.app.ui.composer.ChatComposerView;
import com.aissistant.app.ui.composer.MentionAutocompletePopup;
import com.aissistant.app.ui.composer.ModelSelectorChip;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/**
 * Unit test suite for Phase 3: Smart Input Composer, Autocomplete Mention & Model Chip.
 */
public final class ComposerAndMentionTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testModelSelectorChip();
        testMentionDetection();
        testMentionFilteringAndReplacement();
        testChatComposerCoordinator();
        System.out.println("ComposerAndMentionTest: PASS");
    }

    private static void testModelSelectorChip() {
        ModelSelectorChip chip = new ModelSelectorChip("m1", "deepseek-flash", "Deepseek", true, false, false);

        check("m1".equals(chip.modelId()), "Model ID matches");
        check("deepseek-flash".equals(chip.modelName()), "Model name matches");
        check(chip.supportsVision(), "Supports vision");
        check(!chip.isLocal(), "Not local");
        check(chip.chipText().contains("deepseek-flash"), "Chip text contains model name");

        JSONObject json = chip.toJson();
        ModelSelectorChip restored = ModelSelectorChip.fromJson(json);
        check("deepseek-flash".equals(restored.modelName()), "Restored model name matches");
        check(restored.supportsVision(), "Restored vision matches");
    }

    private static void testMentionDetection() {
        // Simple start of line: "@cam"
        MentionAutocompletePopup.QueryContext q1 = MentionAutocompletePopup.detectQuery("@cam", 4);
        check(q1.isActive, "Mention must be active at @cam");
        check("cam".equals(q1.query), "Expected query 'cam', got: " + q1.query);
        check(q1.atIndex == 0, "atIndex is 0");

        // Middle of sentence with leading space: "coba cek @vStudio"
        String text2 = "coba cek @vStudio";
        MentionAutocompletePopup.QueryContext q2 = MentionAutocompletePopup.detectQuery(text2, text2.length());
        check(q2.isActive, "Mention must be active for mid-sentence @");
        check("vStudio".equals(q2.query), "Expected query 'vStudio', got: " + q2.query);
        check(q2.atIndex == 9, "atIndex is 9");

        // Regular email address: "user@example.com" should NOT trigger mention autocomplete
        String email = "contact user@example.com";
        MentionAutocompletePopup.QueryContext qEmail = MentionAutocompletePopup.detectQuery(email, 18);
        check(!qEmail.isActive, "Email @ preceded by character must not trigger mention");

        // Plain text without @
        MentionAutocompletePopup.QueryContext qPlain = MentionAutocompletePopup.detectQuery("hello world", 8);
        check(!qPlain.isActive, "Plain text must not trigger mention");
    }

    private static void testMentionFilteringAndReplacement() {
        MentionAutocompletePopup.MentionItem m1 = new MentionAutocompletePopup.MentionItem(
                MentionAutocompletePopup.MentionType.PACKAGE, "vStudio.Android.Camera360", "Camera360", "Camera App");
        MentionAutocompletePopup.MentionItem m2 = new MentionAutocompletePopup.MentionItem(
                MentionAutocompletePopup.MentionType.TOOL, "rea_dispatch", "rea_dispatch", "REA Tool");
        MentionAutocompletePopup.MentionItem m3 = new MentionAutocompletePopup.MentionItem(
                MentionAutocompletePopup.MentionType.SKILL, "reverse-engineering", "reverse-engineering", "RE Skill");

        List<MentionAutocompletePopup.MentionItem> all = Arrays.asList(m1, m2, m3);

        List<MentionAutocompletePopup.MentionItem> filtered = MentionAutocompletePopup.filterMentions(all, "camera", 5);
        check(filtered.size() == 1, "Expected 1 filtered mention for 'camera'");
        check("vStudio.Android.Camera360".equals(filtered.get(0).identifier()), "Matched Camera360");

        // Test replacement
        String originalText = "coba analisa @cam lalu patch";
        MentionAutocompletePopup.QueryContext ctx = MentionAutocompletePopup.detectQuery(originalText, 17);
        check(ctx.isActive, "Query is active");

        MentionAutocompletePopup.ReplacementResult rep = MentionAutocompletePopup.applyMention(originalText, ctx, m1);
        check(rep.updatedText.contains("@vStudio.Android.Camera360 "), "Updated text contains inserted mention tag with trailing space");
        check(rep.updatedText.endsWith("lalu patch"), "Tail of text preserved");
        check(rep.newCursorPosition > ctx.atIndex, "Cursor positioned after inserted mention");
    }

    private static void testChatComposerCoordinator() {
        ModelSelectorChip defaultChip = new ModelSelectorChip("m0", "gpt-4o", "OpenAI", false, false, false);
        ChatComposerView composer = new ChatComposerView(defaultChip);

        check(!composer.canSend(), "Empty composer cannot send");

        composer.updateText("   ", 3);
        check(!composer.canSend(), "Whitespace-only composer cannot send");

        composer.updateText("coba crack @cam", 15);
        check(composer.canSend(), "Non-empty composer can send");
        check(composer.mentionQuery().isActive, "Mention query active in composer");
        check("cam".equals(composer.mentionQuery().query), "Mention query matches");

        composer.addAttachment("/data/local/tmp/app.apk", "app.apk", 1024L, false);
        check(composer.attachments().size() == 1, "Attachment added");

        composer.resetAfterSend();
        check("".equals(composer.inputText()), "Text cleared after send");
        check(composer.attachments().isEmpty(), "Attachments cleared after send");
        check(!composer.canSend(), "Cannot send after reset");
    }
}
