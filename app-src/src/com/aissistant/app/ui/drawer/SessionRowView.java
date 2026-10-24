package com.aissistant.app.ui.drawer;

import com.aissistant.app.ui.theme.AppTheme;

/**
 * Model and visual specification for rendering an individual session row in the drawer:
 * Title, model badge, active selection styling, and action triggers (Rename, Delete, Export).
 */
public final class SessionRowView {

    public static final String ACTION_OPEN = "open";
    public static final String ACTION_RENAME = "rename";
    public static final String ACTION_DELETE = "delete";
    public static final String ACTION_EXPORT = "export";

    public static final class RowSpec {
        public final String sessionId;
        public final String displayTitle;
        public final String previewText;
        public final String modelBadge;
        public final int backgroundColor;
        public final int titleTextColor;
        public final int cornerRadiusDp;
        public final boolean isHighlighted;

        public RowSpec(String sessionId, String displayTitle, String previewText, String modelBadge,
                       int backgroundColor, int titleTextColor, int cornerRadiusDp, boolean isHighlighted) {
            this.sessionId = sessionId == null ? "" : sessionId;
            this.displayTitle = displayTitle == null ? "" : displayTitle;
            this.previewText = previewText == null ? "" : previewText;
            this.modelBadge = modelBadge == null ? "" : modelBadge;
            this.backgroundColor = backgroundColor;
            this.titleTextColor = titleTextColor;
            this.cornerRadiusDp = cornerRadiusDp;
            this.isHighlighted = isHighlighted;
        }
    }

    private SessionRowView() { }

    /**
     * Builds the visual specification for a session row.
     */
    public static RowSpec createRowSpec(SessionItem item) {
        if (item == null) {
            return new RowSpec("", "", "", "", 0, AppTheme.COLOR_TEXT_PRIMARY, AppTheme.RADIUS_CARD_DP, false);
        }

        int bg = item.isActive() ? AppTheme.COLOR_SURFACE_USER : 0x00000000;
        int titleColor = item.isActive() ? AppTheme.COLOR_TEXT_PRIMARY : 0xFFD0D0D0;

        return new RowSpec(
                item.id(),
                item.title(),
                item.previewSnippet(),
                item.modelLabel(),
                bg,
                titleColor,
                AppTheme.RADIUS_CARD_DP,
                item.isActive()
        );
    }
}
