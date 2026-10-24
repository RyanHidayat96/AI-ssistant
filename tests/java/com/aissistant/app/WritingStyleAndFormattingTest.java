package com.aissistant.app;

import com.aissistant.app.ui.format.ResponseStyleFormatter;

/**
 * Unit test suite for Phase 4: Writing Style & Response Formatting Engine.
 */
public final class WritingStyleAndFormattingTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testIndonesianSlopStripping();
        testEnglishSlopStripping();
        testTrailingSlopStripping();
        testZeroSlopCompliance();
        testActionableReportFormatting();
        System.out.println("WritingStyleAndFormattingTest: PASS");
    }

    private static void testIndonesianSlopStripping() {
        String raw1 = "Tentu, saya akan bantu kamu membongkar APK ini.\npm path com.example.targetapp";
        String cleaned1 = ResponseStyleFormatter.stripAiSlop(raw1);
        check(!cleaned1.contains("Tentu, saya akan bantu"), "Indonesian 'Tentu' preamble stripped");
        check(cleaned1.startsWith("pm path"), "Cleaned text starts directly with command: " + cleaned1);

        String raw2 = "Baiklah, berikut adalah perintah untuk cek root:\nsu -c 'id'";
        String cleaned2 = ResponseStyleFormatter.stripAiSlop(raw2);
        check(!cleaned2.contains("Baiklah, berikut adalah"), "Indonesian 'Baiklah' preamble stripped");
        check("su -c 'id'".equals(cleaned2), "Cleaned text matches direct command");

        String raw3 = "Sebagai asisten, saya sarankan:\nls -la";
        String cleaned3 = ResponseStyleFormatter.stripAiSlop(raw3);
        check(!cleaned3.contains("Sebagai asisten"), "Meta-role preamble stripped");
        check("ls -la".equals(cleaned3), "Cleaned text matches direct command");
    }

    private static void testEnglishSlopStripping() {
        String raw1 = "Sure! I'd be happy to help with that.\npm path com.example.targetapp";
        String cleaned1 = ResponseStyleFormatter.stripAiSlop(raw1);
        check(!cleaned1.contains("Sure! I'd be happy"), "English 'Sure' preamble stripped");
        check(cleaned1.startsWith("pm path"), "Starts directly with command");

        String raw2 = "Certainly, here is the command you requested:\nlogcat -d";
        String cleaned2 = ResponseStyleFormatter.stripAiSlop(raw2);
        check(!cleaned2.contains("Certainly, here is"), "English 'Certainly' preamble stripped");
        check("logcat -d".equals(cleaned2), "Direct command preserved");
    }

    private static void testTrailingSlopStripping() {
        String raw = "DEX class decompiled.\n\nSemoga membantu!";
        String cleaned = ResponseStyleFormatter.stripAiSlop(raw);
        check(!cleaned.contains("Semoga membantu"), "Trailing pleasantry stripped");
        check("DEX class decompiled.".equals(cleaned), "Core content preserved");

        String rawEn = "File patched.\n\nHope this helps! Let me know if you need anything else.";
        String cleanedEn = ResponseStyleFormatter.stripAiSlop(rawEn);
        check(!cleanedEn.contains("Hope this helps"), "Trailing English filler stripped");
        check("File patched.".equals(cleanedEn), "Core content preserved");
    }

    private static void testZeroSlopCompliance() {
        String bad = "Tentu saja, ini jawabannya:\nls";
        check(!ResponseStyleFormatter.isZeroSlopCompliant(bad), "Text with filler is not compliant");

        String good = "Pipeline decompilation selesai:\n```sh\napktool d base.apk\n```";
        check(ResponseStyleFormatter.isZeroSlopCompliant(good), "Direct technical text is compliant");
    }

    private static void testActionableReportFormatting() {
        String outcome = "Tentu, verifikasi status aktivasi berhasil:";
        String cmd = "pm path com.example.targetapp";
        String table = "| Tool | Status |\n|---|---|\n| apktool | OK |";
        String evidence = "/data/local/tmp/smali/TargetManager.smali (SHA256: 112233)";

        String formatted = ResponseStyleFormatter.formatActionableReport(outcome, cmd, table, evidence);

        check(!formatted.contains("Tentu,"), "Preamble stripped in formatted report");
        check(formatted.contains("verifikasi status aktivasi berhasil:"), "Outcome preserved");
        check(formatted.contains("```sh\npm path"), "Command wrapped in sh fence");
        check(formatted.contains("| Tool | Status |"), "Table preserved");
        check(formatted.contains("> **Bukti & Artefak:** /data/local/tmp/smali"), "Evidence block formatted");
    }
}
