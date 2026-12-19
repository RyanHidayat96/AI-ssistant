package com.aissistant.app.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java evaluator that turns live Android/app capability signals into a prioritized list of
 * actionable readiness items and next-step guidance.
 *
 * Kept free of Android SDK imports so priority, grace-window, dismiss, and non-root rules can be
 * verified deterministically in desktop unit tests.
 */
public final class UiReadinessAdvisor {

    public enum Severity {
        BLOCKER,
        WARNING,
        INFO
    }

    public enum IssueId {
        NO_ACTIVE_MODEL,
        ACTIVE_MODEL_DISABLED,
        A11Y_CRASHED_UNBOUND,
        A11Y_DISABLED,
        OVERLAY_MISSING,
        FAST_UI_INCOMPLETE,
        NON_ROOT_IME_RECOMMENDED,
        BATTERY_OPTIMIZED,
        NOTIFICATIONS_DISABLED,
        ALL_FILES_NON_ROOT
    }

    public enum Action {
        OPEN_MODELS,
        OPEN_ACCESSIBILITY,
        OPEN_OVERLAY,
        OPEN_FAST_UI_SETTINGS,
        OPEN_IME_SETTINGS,
        SHOW_IME_PICKER,
        OPEN_BATTERY_SETTINGS,
        OPEN_AUTOSTART_SETTINGS,
        OPEN_NOTIFICATION_SETTINGS,
        OPEN_ALL_FILES_SETTINGS,
        COPY_ADB_GRANT,
        OPEN_WIRELESS_ADB_SETUP,
        REQUEST_ROOT
    }

    public static final class Snapshot {
        public final boolean hasConfiguredModel;
        public final boolean activeModelEnabled;
        public final boolean hasRoot;
        public final boolean a11yEnabledInSettings;
        public final boolean a11yBound;
        public final boolean a11yBindGraceElapsed;
        public final boolean overlayGranted;
        public final boolean notificationsEnabled;
        public final boolean fastUiEnabled;
        public final boolean fastUiConfigured;
        public final boolean imeEnabled;
        public final boolean imeSelected;
        public final boolean ignoringBatteryOptimizations;
        public final boolean allFilesAccessGranted;

        public Snapshot(
                boolean hasConfiguredModel,
                boolean activeModelEnabled,
                boolean hasRoot,
                boolean a11yEnabledInSettings,
                boolean a11yBound,
                boolean a11yBindGraceElapsed,
                boolean overlayGranted,
                boolean notificationsEnabled,
                boolean fastUiEnabled,
                boolean fastUiConfigured,
                boolean imeEnabled,
                boolean imeSelected,
                boolean ignoringBatteryOptimizations,
                boolean allFilesAccessGranted) {
            this.hasConfiguredModel = hasConfiguredModel;
            this.activeModelEnabled = activeModelEnabled;
            this.hasRoot = hasRoot;
            this.a11yEnabledInSettings = a11yEnabledInSettings;
            this.a11yBound = a11yBound;
            this.a11yBindGraceElapsed = a11yBindGraceElapsed;
            this.overlayGranted = overlayGranted;
            this.notificationsEnabled = notificationsEnabled;
            this.fastUiEnabled = fastUiEnabled;
            this.fastUiConfigured = fastUiConfigured;
            this.imeEnabled = imeEnabled;
            this.imeSelected = imeSelected;
            this.ignoringBatteryOptimizations = ignoringBatteryOptimizations;
            this.allFilesAccessGranted = allFilesAccessGranted;
        }
    }

    public static final class Item {
        public final IssueId id;
        public final Severity severity;
        public final Action action;
        public final boolean dismissible;

        public Item(IssueId id, Severity severity, Action action, boolean dismissible) {
            this.id = id;
            this.severity = severity;
            this.action = action;
            this.dismissible = dismissible;
        }
    }

    public static final class Report {
        private final List<Item> items;
        private final int blockerCount;
        private final int warningCount;
        private final int infoCount;
        private final boolean automationReady;

        Report(List<Item> items, int blockerCount, int warningCount, int infoCount, boolean automationReady) {
            this.items = Collections.unmodifiableList(items);
            this.blockerCount = blockerCount;
            this.warningCount = warningCount;
            this.infoCount = infoCount;
            this.automationReady = automationReady;
        }

        public List<Item> items() { return items; }
        public int blockerCount() { return blockerCount; }
        public int warningCount() { return warningCount; }
        public int infoCount() { return infoCount; }
        public int attentionCount() { return blockerCount + warningCount; }
        public boolean isAutomationReady() { return automationReady; }

        /**
         * Highest-priority item eligible for the compact chat banner.
         * Blockers are never hidden by dismissal; INFO items never appear in the chat banner.
         */
        public Item primaryBannerItem(Set<IssueId> dismissedWarnings) {
            for (Item item : items) {
                if (item.severity == Severity.BLOCKER) {
                    return item;
                }
                if (item.severity == Severity.WARNING) {
                    if (dismissedWarnings != null && dismissedWarnings.contains(item.id)) {
                        continue;
                    }
                    return item;
                }
            }
            return null;
        }
    }

    private UiReadinessAdvisor() { }

    public static Report evaluate(Snapshot s) {
        if (s == null) {
            return new Report(Collections.<Item>emptyList(), 0, 0, 0, false);
        }
        ArrayList<Item> items = new ArrayList<Item>();
        int blockers = 0;
        int warnings = 0;
        int infos = 0;

        // 1-2. Active model availability
        if (!s.hasConfiguredModel) {
            items.add(new Item(IssueId.NO_ACTIVE_MODEL, Severity.BLOCKER, Action.OPEN_MODELS, false));
            blockers++;
        } else if (!s.activeModelEnabled) {
            items.add(new Item(IssueId.ACTIVE_MODEL_DISABLED, Severity.BLOCKER, Action.OPEN_MODELS, false));
            blockers++;
        }

        // 3-4. Accessibility service state (distinguish OS-killed/crashed vs truly disabled)
        if (s.a11yEnabledInSettings && !s.a11yBound) {
            if (s.a11yBindGraceElapsed) {
                items.add(new Item(IssueId.A11Y_CRASHED_UNBOUND, Severity.BLOCKER, Action.OPEN_ACCESSIBILITY, false));
                blockers++;
            }
        } else if (!s.a11yEnabledInSettings && !s.a11yBound) {
            items.add(new Item(IssueId.A11Y_DISABLED, Severity.BLOCKER, Action.OPEN_ACCESSIBILITY, false));
            blockers++;
        }

        // 5. Floating overlay permission
        if (!s.overlayGranted) {
            items.add(new Item(IssueId.OVERLAY_MISSING, Severity.WARNING, Action.OPEN_OVERLAY, true));
            warnings++;
        }

        // 6. Fast UI Accelerator incomplete config
        if (s.fastUiEnabled && !s.fastUiConfigured) {
            items.add(new Item(IssueId.FAST_UI_INCOMPLETE, Severity.WARNING, Action.OPEN_FAST_UI_SETTINGS, true));
            warnings++;
        }

        // 7. Non-root Automation IME recommendation
        if (!s.hasRoot && s.a11yBound && !s.imeEnabled) {
            items.add(new Item(IssueId.NON_ROOT_IME_RECOMMENDED, Severity.INFO, Action.OPEN_IME_SETTINGS, true));
            infos++;
        }

        // 8. Battery optimization warning (HyperOS/MIUI/OEM background kills)
        if (s.a11yBound && !s.ignoringBatteryOptimizations) {
            items.add(new Item(IssueId.BATTERY_OPTIMIZED, Severity.INFO, Action.OPEN_BATTERY_SETTINGS, true));
            infos++;
        }

        // 9. Notifications permission
        if (!s.notificationsEnabled) {
            items.add(new Item(IssueId.NOTIFICATIONS_DISABLED, Severity.INFO, Action.OPEN_NOTIFICATION_SETTINGS, true));
            infos++;
        }

        // 10. All Files Access in non-root mode
        if (!s.hasRoot && !s.allFilesAccessGranted) {
            items.add(new Item(IssueId.ALL_FILES_NON_ROOT, Severity.INFO, Action.OPEN_ALL_FILES_SETTINGS, true));
            infos++;
        }

        boolean automationReady = s.hasConfiguredModel && s.activeModelEnabled && s.a11yBound;
        return new Report(items, blockers, warnings, infos, automationReady);
    }

    /**
     * Removes any full or short component entry matching the given service from Android's
     * colon-separated {@code ENABLED_ACCESSIBILITY_SERVICES} setting while preserving all others.
     */
    public static String removeServiceEntry(String currentList, String fullComponent, String shortComponent) {
        if (currentList == null || currentList.trim().isEmpty()) return "";
        String full = fullComponent == null ? "" : fullComponent.trim();
        String shortName = shortComponent == null ? "" : shortComponent.trim();
        StringBuilder out = new StringBuilder();
        String[] parts = currentList.split(":");
        for (int i = 0; i < parts.length; i++) {
            String item = parts[i] == null ? "" : parts[i].trim();
            if (item.isEmpty()) continue;
            if (!full.isEmpty() && full.equals(item)) continue;
            if (!shortName.isEmpty() && shortName.equals(item)) continue;
            if (out.length() > 0) out.append(':');
            out.append(item);
        }
        return out.toString();
    }

    /**
     * Appends {@code fullComponent} to Android's colon-separated
     * {@code ENABLED_ACCESSIBILITY_SERVICES} setting without duplicates or stray colons.
     */
    public static String addServiceEntry(String currentList, String fullComponent, String shortComponent) {
        String full = fullComponent == null ? "" : fullComponent.trim();
        String cleaned = removeServiceEntry(currentList, full, shortComponent);
        if (full.isEmpty()) return cleaned;
        if (cleaned.isEmpty()) return full;
        return cleaned + ":" + full;
    }

    /**
     * Appends {@code imeId} to {@code Settings.Secure.ENABLED_INPUT_METHODS} only if not already
     * listed, preserving all existing entries and {@code ;subtypeHash} suffixes verbatim.
     */
    public static String addImeEntryIfMissing(String currentEnabled, String imeId) {
        String id = imeId == null ? "" : imeId.trim();
        String cur = currentEnabled == null ? "" : currentEnabled.trim();
        if (id.isEmpty()) return cur;
        if (cur.isEmpty()) return id;
        String[] entries = cur.split(":");
        for (String entry : entries) {
            if (entry == null) continue;
            int semi = entry.indexOf(';');
            String base = (semi >= 0 ? entry.substring(0, semi) : entry).trim();
            if (id.equals(base)) return cur;
        }
        return cur + ":" + id;
    }
}
