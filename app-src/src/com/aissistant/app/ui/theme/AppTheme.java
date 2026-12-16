package com.aissistant.app.ui.theme;

import com.aissistant.core.NativeCore;

import java.util.Locale;

/**
 * Visual design system tokens for AI-ssistant mobile UI:
 * Dark mode palette (OLED Black, Surface, Elevated, Accent),
 * touch target geometry (min 48dp), radius scales, and WCAG AA contrast helpers.
 */
public final class AppTheme {

    public static final String MODE_OLED = "oled";
    public static final String MODE_LIGHT = "light";

    public enum AccentPreset {
        EMERALD("emerald", 0xFF10A37F, 0xFF0E3A2F, 0xFFE6F6F1),
        SLATE("slate", 0xFF8CA3C5, 0xFF283548, 0xFFEDF2F8),
        INDIGO("indigo", 0xFF6366F1, 0xFF23254D, 0xFFEEF0FE),
        AMBER("amber", 0xFFF59E0B, 0xFF3E2D0F, 0xFFFEF6E6),
        ROSE("rose", 0xFFF43F5E, 0xFF421923, 0xFFFEECEE),
        VIOLET("violet", 0xFF8B5CF6, 0xFF2E224C, 0xFFF3EEFE);

        private final String id;
        private final int color;
        private final int darkSurfaceTint;
        private final int lightSurfaceTint;

        AccentPreset(String id, int color, int darkSurfaceTint, int lightSurfaceTint) {
            this.id = id;
            this.color = color;
            this.darkSurfaceTint = darkSurfaceTint;
            this.lightSurfaceTint = lightSurfaceTint;
        }

        public String id() { return id; }
        public int color() { return color; }
        public int surfaceTint(boolean dark) { return dark ? darkSurfaceTint : lightSurfaceTint; }

        public static AccentPreset fromId(String raw) {
            if (raw != null) {
                String norm = raw.trim().toLowerCase(Locale.ROOT);
                for (AccentPreset p : values()) {
                    if (p.id.equals(norm)) return p;
                }
            }
            return EMERALD;
        }
    }

    public static final class ThemePalette {
        public final boolean dark;
        public final String mode;
        public final AccentPreset accentPreset;
        public final int bg;
        public final int drawer;
        public final int surfaceUser;
        public final int surfaceUserBubble;
        public final int surfaceUserBubbleBorder;
        public final int surfaceCard;
        public final int surfaceElevated;
        public final int toolBg;
        public final int border;
        public final int divider;
        public final int fgStrong;
        public final int fg;
        public final int muted;
        public final int stamp;
        public final int listMarker;
        public final int mathBg;
        public final int mathBorder;
        public final int inlineCodeBg;
        public final int inlineCodeBorder;
        public final int quoteBg;
        public final int quoteBar;
        public final int accent;
        public final int accentBg;
        public final int onAccent;
        public final int command;
        public final int output;
        public final int codeBg;
        public final int codeHeaderBg;
        public final int codeFg;
        public final int tableHeaderBg;
        public final int tableBorder;
        public final int ok;
        public final int warn;
        public final int danger;
        public final int synKeyword;
        public final int synString;
        public final int synComment;
        public final int synNumber;
        public final int synType;
        public final int synFunction;
        public final int synVar;
        public final int diffAddBg;
        public final int diffAddFg;
        public final int diffDelBg;
        public final int diffDelFg;
        public final int diffHunkFg;

        private ThemePalette(boolean dark, String mode, AccentPreset preset) {
            this.dark = dark;
            this.mode = mode;
            this.accentPreset = preset;
            this.accent = preset.color();
            this.accentBg = preset.surfaceTint(dark);
            this.onAccent = dark ? 0xFFFFFFFF : 0xFF111318;
            this.surfaceUserBubble = preset.surfaceTint(dark);
            this.surfaceUserBubbleBorder = (preset.color() & 0x00FFFFFF) | (dark ? 0x48000000 : 0x55000000);
            this.quoteBar = preset.color();
            if (dark) {
                this.bg = 0xFF000000;
                this.drawer = 0xFF141414;
                this.surfaceUser = 0xFF262626;
                this.surfaceCard = 0xFF1A1A1A;
                this.surfaceElevated = 0xFF212121;
                this.toolBg = 0xFF16181C;
                this.border = 0xFF333333;
                this.divider = 0xFF242424;
                this.fgStrong = 0xFFFFFFFF;
                this.fg = 0xFFE6E8ED;
                this.muted = 0xFF9B9B9B;
                this.stamp = 0xFF8E97A4;
                this.listMarker = 0xFF9CA3AF;
                this.mathBg = 0xFF111318;
                this.mathBorder = 0xFF2B303B;
                this.inlineCodeBg = 0xFF1F242D;
                this.inlineCodeBorder = 0xFF343B48;
                this.quoteBg = 0xFF14161B;
                this.command = 0xFF86EFAC;
                this.output = 0xFFCBD5E1;
                this.codeBg = 0xFF16181D;
                this.codeHeaderBg = 0xFF1F2229;
                this.codeFg = 0xFFE2E8F0;
                this.tableHeaderBg = 0xBF262626;
                this.tableBorder = 0xFF414141;
                this.ok = 0xFF22C55E;
                this.warn = 0xFFF59E0B;
                this.danger = 0xFFF87171;
                this.synKeyword = 0xFFC084FC;
                this.synString = 0xFF86EFAC;
                this.synComment = 0xFF7B8494;
                this.synNumber = 0xFFFBBF24;
                this.synType = 0xFF67E8F9;
                this.synFunction = 0xFF60A5FA;
                this.synVar = 0xFF34D399;
                this.diffAddBg = 0xFF0E2A1E;
                this.diffAddFg = 0xFF86EFAC;
                this.diffDelBg = 0xFF2D1216;
                this.diffDelFg = 0xFFFCA5A5;
                this.diffHunkFg = 0xFF67E8F9;
            } else {
                this.bg = 0xFFFFFFFF;
                this.drawer = 0xFFF7F7F8;
                this.surfaceUser = 0xFFECEEF1;
                this.surfaceCard = 0xFFF4F5F7;
                this.surfaceElevated = 0xFFFFFFFF;
                this.toolBg = 0xFFF2F4F7;
                this.border = 0xFFD9DCE1;
                this.divider = 0xFFE5E7EB;
                this.fgStrong = 0xFF0B0F19;
                this.fg = 0xFF1A1D24;
                this.muted = 0xFF5F6672;
                this.stamp = 0xFF6B7280;
                this.listMarker = 0xFF64748B;
                this.mathBg = 0xFFF5F7FA;
                this.mathBorder = 0xFFDCE1E8;
                this.inlineCodeBg = 0xFFEDF0F5;
                this.inlineCodeBorder = 0xFFD5DCE4;
                this.quoteBg = 0xFFF5F7FA;
                this.command = 0xFF15803D;
                this.output = 0xFF334155;
                this.codeBg = 0xFFF6F8FA;
                this.codeHeaderBg = 0xFFEAEEF2;
                this.codeFg = 0xFF1F2937;
                this.tableHeaderBg = 0xFFEFF1F5;
                this.tableBorder = 0xFFD1D5DB;
                this.ok = 0xFF16A34A;
                this.warn = 0xFFD97706;
                this.danger = 0xFFDC2626;
                this.synKeyword = 0xFF7C3AED;
                this.synString = 0xFF047857;
                this.synComment = 0xFF6B7280;
                this.synNumber = 0xFFB45309;
                this.synType = 0xFF0E7490;
                this.synFunction = 0xFF1D4ED8;
                this.synVar = 0xFF0F766E;
                this.diffAddBg = 0xFFE6F7EC;
                this.diffAddFg = 0xFF14532D;
                this.diffDelBg = 0xFFFDECEC;
                this.diffDelFg = 0xFF991B1B;
                this.diffHunkFg = 0xFF0E7490;
            }
        }

        public static ThemePalette forMode(String modeRaw, String accentRaw) {
            boolean light = MODE_LIGHT.equalsIgnoreCase(modeRaw == null ? "" : modeRaw.trim());
            return new ThemePalette(!light, light ? MODE_LIGHT : MODE_OLED, AccentPreset.fromId(accentRaw));
        }

        public int syntaxColor(String kind) {
            if (kind == null) return codeFg;
            switch (kind) {
                case "kw": return synKeyword;
                case "str": return synString;
                case "cmt": return synComment;
                case "num": return synNumber;
                case "typ": return synType;
                case "fn": return synFunction;
                case "var": return synVar;
                case "add": return diffAddFg;
                case "del": return diffDelFg;
                case "hunk": return diffHunkFg;
                default: return codeFg;
            }
        }

        /** Returns [bgColor, accentFgColor] for callout blocks (note, tip, important, warning, caution). */
        public int[] calloutColors(String kind) {
            String k = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
            switch (k) {
                case "tip":
                    return new int[] { dark ? 0xFF0D261D : 0xFFEBF9F3, ok };
                case "important":
                    return new int[] { dark ? 0xFF1E1938 : 0xFFF3EEFE, dark ? 0xFFA78BFA : 0xFF6D28D9 };
                case "warning":
                    return new int[] { dark ? 0xFF281D0A : 0xFFFEF7E6, warn };
                case "caution":
                    return new int[] { dark ? 0xFF2B1217 : 0xFFFEECEE, danger };
                case "note":
                default:
                    return new int[] { dark ? 0xFF102130 : 0xFFEFF6FF, dark ? 0xFF60A5FA : 0xFF2563EB };
            }
        }
    }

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
        return NativeCore.relativeLuminance(color);
    }

    /**
     * Calculates the contrast ratio between foreground and background colors.
     * Complies with WCAG 2.1 specifications (1.0 to 21.0).
     */
    public static double contrastRatio(int fgColor, int bgColor) {
        return NativeCore.contrastRatio(fgColor, bgColor);
    }

    /**
     * Verifies if color combination satisfies WCAG AA minimum contrast ratio (>= 4.5:1).
     */
    public static boolean isWcagAaCompliant(int fgColor, int bgColor) {
        return NativeCore.isWcagAaCompliant(fgColor, bgColor);
    }
}
