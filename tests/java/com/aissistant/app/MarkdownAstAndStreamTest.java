package com.aissistant.app;

import com.aissistant.app.data.SessionRepository;
import com.aissistant.app.data.SessionStore;
import com.aissistant.app.runtime.LiveStreamBuffer;
import com.aissistant.app.ui.render.InlineMarkdownParser;
import com.aissistant.app.ui.render.MarkdownBlockParser;
import com.aissistant.app.ui.theme.AppTheme;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Unit tests for Wave A–E upgrades:
 * markdown-ast-rs interleaved AST, UTF-16 syntax highlighting, thinking durations,
 * LiveStreamBuffer refusal suppression & throttling, and OLED/Light theme contrast.
 */
public final class MarkdownAstAndStreamTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("MarkdownAstAndStreamTest failed: " + msg);
        }
    }

    private MarkdownAstAndStreamTest() { }

    public static void main(String[] args) throws Exception {
        run();
    }

    public static void run() throws Exception {
        testInterleavedMarkdownAst();
        testEditorialAstListMathCalloutAndInline();
        testUtf16HighlightSpans();
        testThinkingDurationLabels();
        testThemePaletteContrast();
        testLiveStreamBufferThinkingAndThrottle();
        testLiveStreamBufferRefusalAndPrefillGate();
        testVariantsAndBranching();
        testTemporarySessionZeroPersistence();
        testPersonalizationAndRecall();
        System.out.println("MarkdownAstAndStreamTest: PASS");
    }

    private static void testInterleavedMarkdownAst() {
        String md = "# Summary\n\nFirst prose.\n\n```sh\nid\n```\n\n| Key | Val |\n| --- | --- |\n| A | 1 |\n\n> Quoted note\n\n---\n\nTail prose.";
        List<MarkdownBlockParser.Block> blocks = MarkdownBlockParser.parseBlocks(md);
        check(blocks.size() == 7, "Expected 7 interleaved blocks, got " + blocks.size());
        check(blocks.get(0).type == MarkdownBlockParser.BlockType.HEADING && blocks.get(0).level == 1, "heading");
        check(blocks.get(1).type == MarkdownBlockParser.BlockType.PROSE, "first prose");
        check(blocks.get(2).type == MarkdownBlockParser.BlockType.CODE && blocks.get(2).shell, "shell code card");
        check(blocks.get(3).type == MarkdownBlockParser.BlockType.TABLE && blocks.get(3).rows.size() == 1, "table");
        check(blocks.get(4).type == MarkdownBlockParser.BlockType.QUOTE, "quote");
        check(blocks.get(5).type == MarkdownBlockParser.BlockType.HR, "hr");
        check(blocks.get(6).type == MarkdownBlockParser.BlockType.PROSE && "Tail prose.".equals(blocks.get(6).text), "tail prose");

        // Unclosed streaming code fence should still render cleanly as CODE
        List<MarkdownBlockParser.Block> streaming = MarkdownBlockParser.parseBlocks("Working:\n```rust\nfn main() {}");
        check(streaming.size() == 2 && streaming.get(1).type == MarkdownBlockParser.BlockType.CODE
                && "rust".equals(streaming.get(1).lang), "unclosed streaming code block");
    }

    private static void testUtf16HighlightSpans() {
        String code = "// \uD83D\uDE00\nfn demo() { let x = 42; }";
        List<MarkdownBlockParser.HighlightSpan> spans = MarkdownBlockParser.highlightCode("rust", code);
        check(!spans.isEmpty(), "Expected highlight spans for rust code");
        for (MarkdownBlockParser.HighlightSpan s : spans) {
            check(s.start >= 0 && s.end <= code.length() && s.start < s.end,
                    "Span out of UTF-16 bounds: " + s.start + ".." + s.end + " max=" + code.length());
        }
        check(spans.get(0).start == 0 && spans.get(0).end == 5 && "cmt".equals(spans.get(0).kind),
                "UTF-16 emoji comment span");
    }

    private static void testThinkingDurationLabels() {
        check("Thinking".equals(MarkdownBlockParser.formatThinkingDuration(500L, true)), "active <1s");
        check("Thinking \u00B7 5s".equals(MarkdownBlockParser.formatThinkingDuration(5000L, true)), "active 5s");
        check("Thought for a second".equals(MarkdownBlockParser.formatThinkingDuration(1000L, false)), "done 1s");
        check("Thought for 12s".equals(MarkdownBlockParser.formatThinkingDuration(12000L, false)), "done 12s");
        check("Thought for 1m 5s".equals(MarkdownBlockParser.formatThinkingDuration(65000L, false)), "done 1m 5s");
    }

    private static void testEditorialAstListMathCalloutAndInline() {
        String md = "Para one.\n\nPara two.\n\n1. First step\n2. Second step\n  - Nested detail\n- [x] Done item\n\n$$F = G \\frac{m_1 m_2}{r^2}$$\n\n> [!TIP]\n> Core gravity principle.\n\n| Symbol | Meaning |\n| :---: | ---: |\n| F | Force |";
        List<MarkdownBlockParser.Block> blocks = MarkdownBlockParser.parseBlocks(md);
        check(blocks.size() == 7, "Expected 7 editorial blocks, got " + blocks.size());
        check(blocks.get(0).type == MarkdownBlockParser.BlockType.PROSE
                && blocks.get(1).type == MarkdownBlockParser.BlockType.PROSE, "blank line splits paragraphs");
        check(blocks.get(2).type == MarkdownBlockParser.BlockType.LIST
                && blocks.get(2).ordered
                && blocks.get(2).items.size() == 3
                && blocks.get(2).items.get(2).depth == 1, "ordered list + nested item");
        check(blocks.get(3).type == MarkdownBlockParser.BlockType.LIST
                && !blocks.get(3).ordered
                && Boolean.TRUE.equals(blocks.get(3).items.get(0).checked), "task checklist");
        check(blocks.get(4).type == MarkdownBlockParser.BlockType.MATH
                && blocks.get(4).tex.contains("\\frac{m_1 m_2}{r^2}"), "display math block");
        check(blocks.get(5).type == MarkdownBlockParser.BlockType.QUOTE
                && "tip".equals(blocks.get(5).callout)
                && "Core gravity principle.".equals(blocks.get(5).text), "callout quote");
        check(blocks.get(6).type == MarkdownBlockParser.BlockType.TABLE
                && blocks.get(6).alignments.size() == 2
                && "center".equals(blocks.get(6).alignments.get(0))
                && "right".equals(blocks.get(6).alignments.get(1)), "table alignments");

        String ast = MarkdownBlockParser.parseMathAst("F = G \\frac{m_1 m_2}{r^2}");
        check(ast.contains("\"frac\"") && ast.contains("\"script\""), "math AST has frac & script: " + ast);
        check("F = G(m\u2081m\u2082)/r\u00B2".equals(MarkdownBlockParser.formatInlineMath("F = G \\frac{m_1 m_2}{r^2}")),
                "inline math formatting");

        List<InlineMarkdownParser.Segment> segs = InlineMarkdownParser.parse("Law $E=mc^2$ vs price $100 to $200.");
        boolean hasMath = false;
        boolean currencyWrong = false;
        for (InlineMarkdownParser.Segment s : segs) {
            if (s.style == InlineMarkdownParser.Style.MATH && "E=mc^2".equals(s.text)) hasMath = true;
            if (s.style == InlineMarkdownParser.Style.MATH && s.text.contains("100")) currencyWrong = true;
        }
        check(hasMath && !currencyWrong, "inline math parsed while currency stays literal TEXT");
    }

    private static void testThemePaletteContrast() {
        AppTheme.ThemePalette oled = AppTheme.ThemePalette.forMode("oled", "emerald");
        AppTheme.ThemePalette light = AppTheme.ThemePalette.forMode("light", "indigo");
        check(oled.bg == 0xFF000000 && oled.dark, "OLED background must be #000000");
        check(light.bg == 0xFFFFFFFF && !light.dark, "Light background must be #FFFFFF");
        check(AppTheme.isWcagAaCompliant(oled.fgStrong, oled.bg), "OLED fgStrong/bg contrast");
        check(AppTheme.isWcagAaCompliant(oled.fg, oled.bg), "OLED fg/bg contrast");
        check(AppTheme.isWcagAaCompliant(oled.muted, oled.bg), "OLED muted/bg contrast");
        check(AppTheme.isWcagAaCompliant(light.fgStrong, light.bg), "Light fgStrong/bg contrast");
        check(AppTheme.isWcagAaCompliant(light.fg, light.bg), "Light fg/bg contrast");
        check(AppTheme.isWcagAaCompliant(light.muted, light.bg), "Light muted/bg contrast");
        for (AppTheme.AccentPreset preset : AppTheme.AccentPreset.values()) {
            AppTheme.ThemePalette dp = AppTheme.ThemePalette.forMode("oled", preset.id());
            AppTheme.ThemePalette lp = AppTheme.ThemePalette.forMode("light", preset.id());
            check(AppTheme.isWcagAaCompliant(dp.fgStrong, dp.surfaceUserBubble),
                    "Dark user bubble contrast failed for " + preset.id());
            check(AppTheme.isWcagAaCompliant(lp.fgStrong, lp.surfaceUserBubble),
                    "Light user bubble contrast failed for " + preset.id());
        }
    }

    private static void testLiveStreamBufferThinkingAndThrottle() {
        LiveStreamBuffer buf = new LiveStreamBuffer();
        buf.beginAttempt(1000L);

        LiveStreamBuffer.Snapshot s1 = buf.onDelta("", "Step 1 analyze", 1010L);
        check(s1.status == LiveStreamBuffer.Status.THINKING && s1.shouldPaint, "phase IDLE->THINKING paints");
        check("Step 1 analyze".equals(s1.displayThinking), "thinking captured");

        LiveStreamBuffer.Snapshot s2 = buf.onDelta("", "Step 1 analyze more", 1030L);
        check(!s2.shouldPaint, "within 60ms same phase is throttled");

        LiveStreamBuffer.Snapshot s3 = buf.onDelta("", "Step 1 analyze more + wait", 1080L);
        check(s3.shouldPaint && s3.thinkingMs == 70L, "after 60ms repaints with elapsed thinkingMs");

        LiveStreamBuffer.Snapshot s4 = buf.onDelta("Final answer.", "Step 1 analyze more + wait", 2500L);
        check(s4.status == LiveStreamBuffer.Status.STREAMING && s4.shouldPaint, "phase THINKING->STREAMING paints");
        check(s4.thinkingMs == 1490L, "thinking duration freezes on first visible content");
        check("Final answer.".equals(s4.displayContent), "visible prose");

        LiveStreamBuffer.Result res = buf.finish(3000L);
        check(res.thinkingMs == 1490L && "Final answer.".equals(res.content), "final finish preserves frozen thinkingMs");
    }

    private static void testLiveStreamBufferRefusalAndPrefillGate() {
        LiveStreamBuffer buf = new LiveStreamBuffer();
        buf.beginAttempt(1000L);

        // Model responds with execution prefill followed by an explicit refusal:
        // must strip prefill first and trigger refusal suppression!
        String payload = AiClient.PREFILL_EXECUTING + "Maaf, saya tidak bisa membantu melakukan hal tersebut.";
        LiveStreamBuffer.Snapshot s1 = buf.onDelta(payload, "", 1100L);
        check(s1.refusalSuspected, "Refusal after PREFILL_EXECUTING must be detected");
        check(s1.status == LiveStreamBuffer.Status.REROUTING, "Status switches to REROUTING");
        check(s1.displayContent.isEmpty(), "Refusal prose must NEVER be returned for display");

        // Subsequent chunks remain suppressed
        LiveStreamBuffer.Snapshot s2 = buf.onDelta(payload + " Ini berbahaya.", "", 1200L);
        check(s2.refusalSuspected && s2.displayContent.isEmpty(), "Refusal remains latched");
    }

    private static void testVariantsAndBranching() throws Exception {
        JSONObject user1 = new JSONObject().put("role", "user").put("text", "explain dex").put("t", 1L);
        JSONObject asst = new JSONObject()
                .put("role", "assistant")
                .put("text", "First draft")
                .put("reasoning", "Step A")
                .put("thinking_ms", 2000L)
                .put("model", "model-a")
                .put("t", 2L);
        check(ChatBranch.recordVariant(asst, "Second draft", "Step B", 3500L, "model-b"), "recordVariant");
        check(ChatBranch.variantCount(asst) == 2, "variantCount == 2");
        check(ChatBranch.activeVariantIndex(asst) == 1, "activeVariantIndex == 1");
        check("Second draft".equals(asst.optString("text")), "active text synced");

        check(ChatBranch.selectVariant(asst, 0), "selectVariant(0)");
        check("First draft".equals(asst.optString("text")), "variant 0 restored");
        check("model-a".equals(asst.optString("model")), "variant 0 model restored");

        JSONArray bubbles = new JSONArray().put(user1).put(asst);
        JSONArray forked = ChatBranch.forkPrefix(bubbles, 1);
        check(forked.length() == 2, "forkPrefix length");
        forked.getJSONObject(0).put("text", "mutated");
        check("explain dex".equals(user1.optString("text")), "forkPrefix deep-copies bubbles");

        InMemorySessionStore mem = new InMemorySessionStore();
        SessionRepository repo = new SessionRepository(mem, null);
        JSONObject src = SessionRepository.newSession("Main");
        src.put("bubbles", bubbles);
        JSONArray sessions = new JSONArray().put(src);
        SessionRepository.State forkedState = repo.forkSession(sessions, src, 0, "Branch:");
        check(forkedState.sessions.length() == 2, "forkSession added session");
        check("Branch: Main".equals(forkedState.current.optString("title")), "forkSession title");
        check(SessionRepository.bubblesOf(forkedState.current).length() == 1, "forkSession truncated to inclusive index");
    }

    private static void testTemporarySessionZeroPersistence() throws Exception {
        InMemorySessionStore mem = new InMemorySessionStore();
        SessionRepository repo = new SessionRepository(mem, null);
        JSONObject temp = SessionRepository.newSession("Temp");
        temp.put("temporary", true);
        temp.getJSONArray("bubbles").put(new JSONObject().put("role", "user").put("text", "secret"));
        JSONArray sessions = new JSONArray();
        SessionRepository.State st = repo.persist(sessions, temp, "Temp");
        check(st.sessions.length() == 0 && mem.savedSessions.isEmpty(),
                "Temporary chat must NEVER be persisted to store");
    }

    private static void testPersonalizationAndRecall() throws Exception {
        String prompt = AgentPrompt.build("/tmp/wd", "", "device", "", "", "", "", "Respond tersely in English.");
        int corePos = prompt.indexOf("OPERATING CORE");
        int userPos = prompt.indexOf("USER PREFERENCES & CONTEXT");
        check(corePos >= 0 && userPos > corePos,
                "Personalization block must sit strictly AFTER SOUL.md / CORE.md");
        check(prompt.contains("Respond tersely in English."), "Custom instructions included");

        JSONObject tempSess = SessionRepository.newSession("SecretTemp");
        tempSess.put("temporary", true);
        tempSess.getJSONArray("bubbles").put(new JSONObject().put("role", "user").put("text", "dump dex secret"));
        tempSess.getJSONArray("bubbles").put(new JSONObject().put("role", "assistant").put("text", "done dex"));

        JSONObject curSess = SessionRepository.newSession("CurrentSess");
        curSess.getJSONArray("bubbles").put(new JSONObject().put("role", "user").put("text", "current dex work"));

        JSONObject savedSess = SessionRepository.newSession("Frida SSL Notes");
        savedSess.getJSONArray("bubbles").put(new JSONObject().put("role", "user").put("text", "hook okhttp dex ssl"));
        savedSess.getJSONArray("bubbles").put(new JSONObject().put("role", "assistant").put("text", "Used TrustManager hook."));

        JSONArray sessions = new JSONArray().put(tempSess).put(curSess).put(savedSess);
        String recall = AgentPrompt.buildCrossSessionRecall(sessions, curSess.optString("id"), "dex ssl", 800);
        check(!recall.contains("SecretTemp") && !recall.contains("secret"), "Temporary chat excluded from recall");
        check(!recall.contains("CurrentSess"), "Current session excluded from recall");
        check(recall.contains("Frida SSL Notes") && recall.contains("TrustManager hook"),
                "Saved non-temporary session included in recall: " + recall);
    }

    private static final class InMemorySessionStore implements SessionStore {
        String savedSessions = "";
        String active = "";
        @Override public String sessionsJson() { return savedSessions; }
        @Override public void saveSessions(String json) { savedSessions = json; }
        @Override public String activeId() { return active; }
        @Override public void setActiveId(String id) { active = id; }
        @Override public String legacyHistory() { return ""; }
        @Override public void clearLegacyHistory() { }
    }
}
