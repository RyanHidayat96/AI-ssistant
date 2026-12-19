package com.aissistant.app;

import com.aissistant.app.runtime.UiReadinessAdvisor;
import com.aissistant.app.runtime.UiReadinessAdvisor.Action;
import com.aissistant.app.runtime.UiReadinessAdvisor.IssueId;
import com.aissistant.app.runtime.UiReadinessAdvisor.Item;
import com.aissistant.app.runtime.UiReadinessAdvisor.Report;
import com.aissistant.app.runtime.UiReadinessAdvisor.Severity;
import com.aissistant.app.runtime.UiReadinessAdvisor.Snapshot;

import java.util.Collections;
import java.util.EnumSet;

/** Unit tests for the pure-Java UI readiness & guided next-steps evaluator. */
public final class UiReadinessAdvisorTest {
    private UiReadinessAdvisorTest() { }

    public static void run() {
        testHealthyStates();
        testModelBlockersTakeTopPriority();
        testAccessibilityCrashedGraceWindow();
        testAccessibilityDisabledImmediate();
        testWarningsDismissibleBlockersNotDismissible();
        testNonRootOnlyRecommendations();
        testBatteryAndNotificationsAreInfoOnly();
        testAccessibilityServiceListCodec();
        testImeListCodec();
        System.out.println("UiReadinessAdvisorTest: PASS");
    }

    private static void testHealthyStates() {
        Snapshot healthyRoot = new Snapshot(
                true, true, true,
                true, true, true,
                true, true,
                false, false,
                false, false,
                true, false);
        Report rRoot = UiReadinessAdvisor.evaluate(healthyRoot);
        check(rRoot.isAutomationReady(), "healthy root should be automation ready");
        check(rRoot.items().isEmpty(), "healthy root should have zero items, got " + rRoot.items().size());
        check(rRoot.primaryBannerItem(null) == null, "healthy root must hide chat banner");

        Snapshot healthyNonRoot = new Snapshot(
                true, true, false,
                true, true, true,
                true, true,
                true, true,
                true, false,
                true, true);
        Report rNonRoot = UiReadinessAdvisor.evaluate(healthyNonRoot);
        check(rNonRoot.isAutomationReady(), "healthy non-root should be automation ready");
        check(rNonRoot.items().isEmpty(), "healthy non-root should have zero items");
        check(rNonRoot.primaryBannerItem(null) == null, "healthy non-root must hide chat banner");
    }

    private static void testModelBlockersTakeTopPriority() {
        Snapshot noModel = new Snapshot(
                false, false, false,
                false, false, true,
                false, false,
                true, false,
                false, false,
                false, false);
        Report r1 = UiReadinessAdvisor.evaluate(noModel);
        check(!r1.isAutomationReady(), "no model must not be ready");
        Item p1 = r1.primaryBannerItem(null);
        check(p1 != null && p1.id == IssueId.NO_ACTIVE_MODEL
                && p1.severity == Severity.BLOCKER && p1.action == Action.OPEN_MODELS && !p1.dismissible,
                "NO_ACTIVE_MODEL must be highest priority non-dismissible blocker");

        Snapshot disabledModel = new Snapshot(
                true, false, false,
                true, true, true,
                true, true,
                false, false,
                true, true,
                true, true);
        Report r2 = UiReadinessAdvisor.evaluate(disabledModel);
        Item p2 = r2.primaryBannerItem(null);
        check(p2 != null && p2.id == IssueId.ACTIVE_MODEL_DISABLED
                && p2.severity == Severity.BLOCKER && !p2.dismissible,
                "ACTIVE_MODEL_DISABLED must be non-dismissible blocker");
    }

    private static void testAccessibilityCrashedGraceWindow() {
        Snapshot beforeGrace = new Snapshot(
                true, true, false,
                true, false, false,
                true, true,
                false, false,
                true, false,
                true, true);
        Report rBefore = UiReadinessAdvisor.evaluate(beforeGrace);
        check(!rBefore.isAutomationReady(), "unbound a11y is not ready");
        check(rBefore.blockerCount() == 0, "grace window must suppress false-positive crashed blocker");
        check(rBefore.primaryBannerItem(null) == null, "grace window must not flash banner");

        Snapshot afterGrace = new Snapshot(
                true, true, false,
                true, false, true,
                true, true,
                false, false,
                true, false,
                true, true);
        Report rAfter = UiReadinessAdvisor.evaluate(afterGrace);
        Item p = rAfter.primaryBannerItem(null);
        check(p != null && p.id == IssueId.A11Y_CRASHED_UNBOUND
                && p.severity == Severity.BLOCKER && p.action == Action.OPEN_ACCESSIBILITY && !p.dismissible,
                "after grace window, enabled+unbound a11y must surface A11Y_CRASHED_UNBOUND blocker");
    }

    private static void testAccessibilityDisabledImmediate() {
        Snapshot disabled = new Snapshot(
                true, true, false,
                false, false, false,
                true, true,
                false, false,
                true, false,
                true, true);
        Report r = UiReadinessAdvisor.evaluate(disabled);
        Item p = r.primaryBannerItem(null);
        check(p != null && p.id == IssueId.A11Y_DISABLED && p.severity == Severity.BLOCKER,
                "truly disabled a11y must trigger immediately regardless of grace window");
    }

    private static void testWarningsDismissibleBlockersNotDismissible() {
        Snapshot warnings = new Snapshot(
                true, true, true,
                true, true, true,
                false, true,
                true, false,
                true, true,
                true, true);
        Report r = UiReadinessAdvisor.evaluate(warnings);
        check(r.blockerCount() == 0 && r.warningCount() == 2 && r.attentionCount() == 2,
                "expected 2 warnings (overlay + fast ui)");
        Item first = r.primaryBannerItem(Collections.<IssueId>emptySet());
        check(first != null && first.id == IssueId.OVERLAY_MISSING && first.dismissible,
                "OVERLAY_MISSING should be first warning");
        Item second = r.primaryBannerItem(EnumSet.of(IssueId.OVERLAY_MISSING));
        check(second != null && second.id == IssueId.FAST_UI_INCOMPLETE && second.dismissible,
                "dismissing OVERLAY_MISSING should advance to FAST_UI_INCOMPLETE");
        Item none = r.primaryBannerItem(EnumSet.of(IssueId.OVERLAY_MISSING, IssueId.FAST_UI_INCOMPLETE));
        check(none == null, "dismissing all warnings should hide banner");

        Snapshot blocker = new Snapshot(
                true, true, false,
                true, false, true,
                true, true,
                false, false,
                true, true,
                true, true);
        Report rb = UiReadinessAdvisor.evaluate(blocker);
        Item stillShown = rb.primaryBannerItem(EnumSet.of(IssueId.A11Y_CRASHED_UNBOUND));
        check(stillShown != null && stillShown.id == IssueId.A11Y_CRASHED_UNBOUND,
                "BLOCKER must never be hidden by dismissedWarnings");
    }

    private static void testNonRootOnlyRecommendations() {
        Snapshot nonRoot = new Snapshot(
                true, true, false,
                true, true, true,
                true, true,
                false, false,
                false, false,
                true, false);
        Report rNon = UiReadinessAdvisor.evaluate(nonRoot);
        check(rNon.primaryBannerItem(null) == null, "INFO recommendations must not appear in chat banner");
        check(rNon.infoCount() == 2, "expected NON_ROOT_IME_RECOMMENDED + ALL_FILES_NON_ROOT, got " + rNon.infoCount());
        check(contains(rNon, IssueId.NON_ROOT_IME_RECOMMENDED) && contains(rNon, IssueId.ALL_FILES_NON_ROOT),
                "non-root should recommend IME and All Files Access");

        Snapshot root = new Snapshot(
                true, true, true,
                true, true, true,
                true, true,
                false, false,
                false, false,
                true, false);
        Report rRoot = UiReadinessAdvisor.evaluate(root);
        check(!contains(rRoot, IssueId.NON_ROOT_IME_RECOMMENDED) && !contains(rRoot, IssueId.ALL_FILES_NON_ROOT),
                "root mode must not emit non-root-only IME/All Files INFO items");
    }

    private static void testBatteryAndNotificationsAreInfoOnly() {
        Snapshot snap = new Snapshot(
                true, true, true,
                true, true, true,
                true, false,
                false, false,
                false, false,
                false, true);
        Report r = UiReadinessAdvisor.evaluate(snap);
        check(r.blockerCount() == 0 && r.warningCount() == 0 && r.infoCount() == 2,
                "battery + notifications should be INFO only");
        check(contains(r, IssueId.BATTERY_OPTIMIZED) && contains(r, IssueId.NOTIFICATIONS_DISABLED),
                "expected BATTERY_OPTIMIZED and NOTIFICATIONS_DISABLED");
        check(r.primaryBannerItem(null) == null, "INFO items must not show chat banner");
    }

    private static void testAccessibilityServiceListCodec() {
        String full = "com.aissistant.app/com.aissistant.app.AgentA11y";
        String shortName = "com.aissistant.app/.AgentA11y";
        String other = "com.miui.screenshot/com.miui.screenshot.accessibility.ScreenshotAccessibilityService";

        check("".equals(UiReadinessAdvisor.removeServiceEntry(null, full, shortName)),
                "null list should normalize to empty");
        check("".equals(UiReadinessAdvisor.removeServiceEntry(full, full, shortName)),
                "single full entry removed should be empty");
        check(other.equals(UiReadinessAdvisor.removeServiceEntry(other + ":" + full, full, shortName)),
                "removeServiceEntry must preserve other services (full)");
        check(other.equals(UiReadinessAdvisor.removeServiceEntry(shortName + ":" + other, full, shortName)),
                "removeServiceEntry must preserve other services (short)");

        check(full.equals(UiReadinessAdvisor.addServiceEntry("", full, shortName)),
                "addServiceEntry to empty should return full component");
        check(full.equals(UiReadinessAdvisor.addServiceEntry(null, full, shortName)),
                "addServiceEntry to null should return full component");
        check((other + ":" + full).equals(UiReadinessAdvisor.addServiceEntry(other, full, shortName)),
                "addServiceEntry should append with single colon");
        check((other + ":" + full).equals(
                UiReadinessAdvisor.addServiceEntry(shortName + ":" + other + ":" + full, full, shortName)),
                "addServiceEntry must deduplicate both short and full entries");
    }

    private static void testImeListCodec() {
        String imeId = "com.aissistant.app/.AgentImeService";
        String gboardWithSubtypes = "com.google.android.inputmethod.latin/com.google.android.inputmethod.latin.LatinIME;105749194;-921088104";

        check(imeId.equals(UiReadinessAdvisor.addImeEntryIfMissing("", imeId)),
                "empty enabled IMEs should become imeId");
        check(imeId.equals(UiReadinessAdvisor.addImeEntryIfMissing(null, imeId)),
                "null enabled IMEs should become imeId");
        check((gboardWithSubtypes + ":" + imeId).equals(
                UiReadinessAdvisor.addImeEntryIfMissing(gboardWithSubtypes, imeId)),
                "existing IME subtype suffixes must stay intact when appending");
        check((gboardWithSubtypes + ":" + imeId + ";1").equals(
                UiReadinessAdvisor.addImeEntryIfMissing(gboardWithSubtypes + ":" + imeId + ";1", imeId)),
                "existing imeId with subtype suffix must not be duplicated");
    }

    private static boolean contains(Report r, IssueId id) {
        for (Item i : r.items()) {
            if (i.id == id) return true;
        }
        return false;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("UiReadinessAdvisorTest failed: " + msg);
    }
}
