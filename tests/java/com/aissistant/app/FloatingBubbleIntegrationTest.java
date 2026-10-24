package com.aissistant.app;

import com.aissistant.app.ui.overlay.FloatingTaskBubble;
import com.aissistant.app.ui.theme.AppTheme;
import org.json.JSONObject;

/**
 * Unit test suite for Phase 5: Floating Overlay Bubble ("AI-ssistant Remote Bubble" & Multitasking).
 */
public final class FloatingBubbleIntegrationTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testInitialBubbleState();
        testTaskUpdateAndWorkingState();
        testMagneticEdgeSnapping();
        testVerticalBoundaryClamping();
        testMiniCardStatusFormatting();
        testBadgeColorsAndReset();
        System.out.println("FloatingBubbleIntegrationTest: PASS");
    }

    private static void testInitialBubbleState() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();
        check(FloatingTaskBubble.STATE_IDLE.equals(bubble.state()), "Initial state must be IDLE");
        check(!bubble.isExpanded(), "Bubble should not be expanded initially");
        check(bubble.stepProgress().isEmpty(), "Step progress is empty initially");
        check(bubble.startedAtMs() == 0L, "Started timestamp is 0 initially");
    }

    private static void testTaskUpdateAndWorkingState() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();
        bubble.updateTask("Step 2 of 4: Extracting DEX", "apktool d base.apk");

        check(FloatingTaskBubble.STATE_WORKING.equals(bubble.state()), "State must transition to WORKING");
        check("Step 2 of 4: Extracting DEX".equals(bubble.stepProgress()), "Step progress updated");
        check("apktool d base.apk".equals(bubble.latestCommand()), "Latest command updated");
        check(bubble.startedAtMs() > 0L, "Started timestamp initialized");
    }

    private static void testMagneticEdgeSnapping() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();
        int screenW = 1080;
        int screenH = 2400;

        // Release on left side (x = 200 < 540)
        FloatingTaskBubble.Position posLeft = bubble.snapToEdge(200, 500, screenW, screenH, 80, 100);
        check(posLeft.x == 0, "Expected snap to left edge (x=0), got: " + posLeft.x);
        check(!posLeft.isAttachedToRight, "Must report attached to left");
        check(posLeft.y == 500, "Y position preserved within bounds");

        // Release on right side (x = 900 >= 540)
        FloatingTaskBubble.Position posRight = bubble.snapToEdge(900, 600, screenW, screenH, 80, 100);
        int expectedRightX = screenW - FloatingTaskBubble.BUBBLE_SIZE_DP; // 1080 - 56 = 1024
        check(posRight.x == expectedRightX, "Expected snap to right edge (x=" + expectedRightX + "), got: " + posRight.x);
        check(posRight.isAttachedToRight, "Must report attached to right");
    }

    private static void testVerticalBoundaryClamping() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();
        int screenW = 1080;
        int screenH = 2400;
        int topMargin = 100;
        int bottomMargin = 150;

        // Dragged above status bar (y = 20 < topMargin = 100)
        FloatingTaskBubble.Position posTop = bubble.snapToEdge(100, 20, screenW, screenH, topMargin, bottomMargin);
        check(posTop.y == topMargin, "Y clamped to top margin: " + posTop.y);

        // Dragged below navigation bar (y = 2390)
        FloatingTaskBubble.Position posBottom = bubble.snapToEdge(100, 2390, screenW, screenH, topMargin, bottomMargin);
        int maxAllowedY = screenH - bottomMargin - FloatingTaskBubble.BUBBLE_SIZE_DP;
        check(posBottom.y == maxAllowedY, "Y clamped to bottom margin: " + posBottom.y);
    }

    private static void testMiniCardStatusFormatting() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();
        long t0 = 1000_000L;
        bubble.updateTask("Step 1: Inspecting Package", "pm path com.target");

        // Simulate 15 seconds elapsed
        String status = bubble.miniCardStatusText(bubble.startedAtMs() + 15_000L);
        check(status.contains("⚡ Step 1: Inspecting Package"), "Contains step name: " + status);
        check(status.contains("15s"), "Contains 15s elapsed time: " + status);

        bubble.setExpanded(true);
        check(bubble.isExpanded(), "Expanded state set to true");
    }

    private static void testBadgeColorsAndReset() {
        FloatingTaskBubble bubble = new FloatingTaskBubble();

        bubble.setState(FloatingTaskBubble.STATE_WORKING);
        check(bubble.badgeColor() == AppTheme.COLOR_ACCENT_BRAND, "Working badge is Brand Emerald");

        bubble.setState(FloatingTaskBubble.STATE_WAITING_APPROVAL);
        check(bubble.badgeColor() == AppTheme.COLOR_ACCENT_WARNING, "Approval badge is Warning Amber");

        bubble.setState(FloatingTaskBubble.STATE_COMPLETED);
        check(bubble.badgeColor() == AppTheme.COLOR_ACCENT_CYAN, "Completed badge is Cyan");

        bubble.resetTask();
        check(FloatingTaskBubble.STATE_IDLE.equals(bubble.state()), "Reset restores state to IDLE");
        check(!bubble.isExpanded(), "Reset collapses mini-card");
        check(bubble.stepProgress().isEmpty(), "Reset clears step progress");
    }
}
