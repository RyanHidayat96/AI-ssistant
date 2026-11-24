package com.aissistant.app.ui.theme;

import rustanything.AissistantCoreNative;

/**
 * Visual design system tokens for AI-ssistant mobile UI:
 * Dark mode palette (OLED Black, Surface, Elevated, Accent),
 * touch target geometry (min 48dp), radius scales, and WCAG AA contrast helpers.
 */
public final class AppTheme {

    private AppTheme() { }

    // ── Color Palette (OLED Dark Mode) ──────────────────────────────────────
    /** Primary background: OLED Pure Black for power efficiency on AMOLED displays. */
    public static final int COLOR_BG_MAIN = 0xFF121212;

    /** Secondary background: Navigation Drawer & Sheet backdrop. */
    public static final int COLOR_BG_DRAWER = 0xFF181818;

    /** User chat bubble surface (solid dark gray, high contrast). */
    public static final int COLOR_SURFACE_USER = 0xFF262626;

    /** Assistant chat bubble surface (fluid / transparent). */
    public static final int COLOR_SURFACE_ASSISTANT = 0x00000000;

    /** Card container surface: code blocks, table scroll boxes, tool progress cards. */
    public static final int COLOR_SURFACE_CARD = 0xFF1E1E1E;

    /** Elevated surface: dialogs, composer input bar, popup menus. */
    public static final int COLOR_SURFACE_ELEVATED = 0xFF2A2A2A;

    /** Brand accent: OpenAI-style emerald green for active state and success. */
    public static final int COLOR_ACCENT_BRAND = 0xFF10A37F;

    /** Secondary accent: Cyan for informative tags and active tool calls. */
    public static final int COLOR_ACCENT_CYAN = 0xFF1D9BF0;

    /** Warning accent: Amber for cautions, timeouts, and rate limits. */
    public static final int COLOR_ACCENT_WARNING = 0xFFFFAB00;

    /** Subtle border line for cards and divider separators. */
    public static final int COLOR_BORDER_SUBTLE = 0xFF2E2E2E;

    /** Primary typography color: clean off-white with high readability. */
    public static final int COLOR_TEXT_PRIMARY = 0xFFECECEC;

    /** Muted typography color: metadata, timestamps, tokens, hints. */
    public static final int COLOR_TEXT_MUTED = 0xFF9E9E9E;

    // ── Geometry & Dimensions (dp) ──────────────────────────────────────────
    /** Radius for primary chat bubble corners. */
    public static final int RADIUS_BUBBLE_DP = 18;

    /** Radius for user chat bubble tail corner (bottom-right notch). */
    public static final int RADIUS_BUBBLE_TAIL_DP = 4;

    /** Radius for cards, code boxes, and table containers. */
    public static final int RADIUS_CARD_DP = 12;

    /** Radius for chip capsules (model switcher, mentions, tags). */
    public static final int RADIUS_CHIP_DP = 16;

    /** Minimum touch target size required for accessibility compliance. */
    public static final int MIN_TOUCH_TARGET_DP = 48;

    /** Standard screen horizontal gutter margin. */
    public static final int GUTTER_SCREEN_DP = 14;

    /** Horizontal padding inside user chat bubble. */
    public static final int PADDING_BUBBLE_H_DP = 14;

    /** Vertical padding inside user chat bubble. */
    public static final int PADDING_BUBBLE_V_DP = 10;

    // ── Typography Scale (sp) ───────────────────────────────────────────────
    public static final int TEXT_SIZE_TITLE_SP = 18;
    public static final int TEXT_SIZE_SUBTITLE_SP = 16;
    public static final int TEXT_SIZE_BODY_SP = 15;
    public static final int TEXT_SIZE_CODE_SP = 13;
    public static final int TEXT_SIZE_CAPTION_SP = 12;
    public static final int TEXT_SIZE_TINY_SP = 10;

    // ── Contrast & Accessibility Helpers ────────────────────────────────────
    /**
     * Calculates the relative luminance of an sRGB color.
     */
    public static double relativeLuminance(int color) {
        if (AissistantCoreNative.isLoaded()) {
            return AissistantCoreNative.relativeLuminance(color);
        }
        double r = ((color >> 16) & 0xFF) / 255.0;
        double g = ((color >> 8) & 0xFF) / 255.0;
        double b = (color & 0xFF) / 255.0;

        r = (r <= 0.03928) ? r / 12.92 : Math.pow((r + 0.055) / 1.055, 2.4);
        g = (g <= 0.03928) ? g / 12.92 : Math.pow((g + 0.055) / 1.055, 2.4);
        b = (b <= 0.03928) ? b / 12.92 : Math.pow((b + 0.055) / 1.055, 2.4);

        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    /**
     * Calculates the contrast ratio between foreground and background colors.
     * Complies with WCAG 2.1 specifications (1.0 to 21.0).
     */
    public static double contrastRatio(int fgColor, int bgColor) {
        if (AissistantCoreNative.isLoaded()) {
            return AissistantCoreNative.contrastRatio(fgColor, bgColor);
        }
        double l1 = relativeLuminance(fgColor);
        double l2 = relativeLuminance(bgColor);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    /**
     * Verifies if color combination satisfies WCAG AA minimum contrast ratio (>= 4.5:1).
     */
    public static boolean isWcagAaCompliant(int fgColor, int bgColor) {
        if (AissistantCoreNative.isLoaded()) {
            return AissistantCoreNative.isWcagAaCompliant(fgColor, bgColor);
        }
        return contrastRatio(fgColor, bgColor) >= 4.5;
    }
}
