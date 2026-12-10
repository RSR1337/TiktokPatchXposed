package com.golda.patchertiktok;

import java.util.Locale;

/**
 * Pure color math, curated theme presets, share-code serialization, and TikTok color-role mapping.
 * Kept free of Android framework UI calls so all logic runs in fast JVM unit tests as well as
 * inside TikTok's rendering hooks.
 */
final class ThemeEngine {
    static final int BASE_AUTO = 0;
    static final int BASE_DARK = 1;
    static final int BASE_LIGHT = 2;

    static final int ROLE_GENERAL = 0;
    static final int ROLE_SURFACE = 1;
    static final int ROLE_BAR = 2;
    static final int ROLE_TEXT = 3;
    static final int ROLE_TINT = 4;
    static final int ROLE_OUTLINE = 5;

    static final int PRESET_CUSTOM = 0;
    static final int PRESET_AMOLED = 1;
    static final int PRESET_CATPPUCCIN = 2;
    static final int PRESET_TOKYO = 3;
    static final int PRESET_NORD = 4;
    static final int PRESET_ROSE = 5;
    static final int PRESET_EMERALD = 6;
    static final int PRESET_CYBER = 7;
    static final int PRESET_CREAM = 8;

    /** Primary TikTok brand reds/corals across hearts, follow buttons, badges, and double-tap animations. */
    static final int[] BRAND_REDS = {
            0xFE2C55, 0xFF2C55, 0xFF3B5C, 0xFF576F, 0xFF5B48, 0xFF3059,
            0xF51230, 0xEA284E, 0xEE1D52, 0xFF004F, 0xE6284F
    };
    /** Picture-only primary brand match so streak flames / stickers keep their own pinks. */
    static final int BRAND_PRIMARY = 0xFE2C55;

    /** TikTok cyan/aqua/sky secondary accents (toggles, chips, highlights, links, live rings, avatar +). */
    static final int[] BRAND_CYANS = {
            0x20D5EC, 0x00F2EA, 0x25F4EE, 0x16C7E0, 0x20B2EC, 0x1CA9C9, 0x0FACE0,
            0x13BFE5, 0x16BBE8, 0x24B2F9, 0x00B2FF, 0x18A0FB, 0x0CA5E9
    };

    private static final int[] LEGACY_AMOLED_DARK = {0x121212, 0x161616, 0x161823, 0x181818};
    private static final int LEGACY_AMOLED_SURFACE = 0x1E1E1E;
    private static final int LEGACY_AMOLED_SURFACE_OUT = 0x151515;

    private static final int[] DARK_BGS = {
            0x0B0B0B, 0x0E0E0E, 0x111111, 0x121212, 0x141414,
            0x151515, 0x161616, 0x161823, 0x171717, 0x181818, 0x191919
    };
    private static final int[] DARK_SURFACES = {
            0x1B1B1B, 0x1C1C1E, 0x1E1E1E, 0x1F1F1F, 0x202020, 0x222222, 0x242424,
            0x252525, 0x262626, 0x282828, 0x2A2A2A, 0x2B2B2B, 0x2C2C2E, 0x2E2E2E, 0x2F2F2F
    };
    private static final int[] DARK_OUTLINES = {0x262626, 0x2A2A2A, 0x2E2E2E, 0x333333, 0x383838, 0x3A3A3A};

    private static final int[] LIGHT_BGS = {0xFFFFFF, 0xFAFAFA, 0xF8F8F8, 0xF5F5F5};
    private static final int[] LIGHT_SURFACES = {0xF2F2F2, 0xF1F1F2, 0xEFEFEF, 0xEDEDED, 0xEAEAEA, 0xE8E8E8};
    private static final int[] LIGHT_OUTLINES = {0xDCDCDC, 0xE0E0E0, 0xE3E3E4, 0xE6E6E6, 0xEBEBEB};

    static final class Preset {
        final int id;
        final I18n.S label;
        final int baseMode;
        final int accent;
        final int secondary;
        final int bg;
        final int surface;
        final int bar;
        final int textPrimary;
        final int textSecondary;

        Preset(int id, I18n.S label, int baseMode, int accent, int secondary,
                int bg, int surface, int bar, int textPrimary, int textSecondary) {
            this.id = id;
            this.label = label;
            this.baseMode = baseMode;
            this.accent = accent & 0xFFFFFF;
            this.secondary = secondary & 0xFFFFFF;
            this.bg = bg & 0xFFFFFF;
            this.surface = surface & 0xFFFFFF;
            this.bar = bar & 0xFFFFFF;
            this.textPrimary = textPrimary & 0xFFFFFF;
            this.textSecondary = textSecondary & 0xFFFFFF;
        }
    }

    static final Preset[] PRESETS = {
            new Preset(PRESET_AMOLED, I18n.S.THEME_PRESET_AMOLED, BASE_DARK,
                    0xFE2C55, 0x20D5EC, 0x000000, 0x141416, 0x000000, 0xF6F6F6, 0x8E8E93),
            new Preset(PRESET_CATPPUCCIN, I18n.S.THEME_PRESET_CATPPUCCIN, BASE_DARK,
                    0xCBA6F7, 0x94E2D5, 0x1E1E2E, 0x2A2B3D, 0x181825, 0xCDD6F4, 0xA6ADC8),
            new Preset(PRESET_TOKYO, I18n.S.THEME_PRESET_TOKYO, BASE_DARK,
                    0x7AA2F7, 0xBB9AF7, 0x1A1B26, 0x24283B, 0x16161E, 0xC0CAF5, 0x787C99),
            new Preset(PRESET_NORD, I18n.S.THEME_PRESET_NORD, BASE_DARK,
                    0x88C0D0, 0x81A1C1, 0x2E3440, 0x3B4252, 0x242933, 0xECEFF4, 0xD8DEE9),
            new Preset(PRESET_ROSE, I18n.S.THEME_PRESET_ROSE, BASE_DARK,
                    0xEB6F92, 0x9CCFD8, 0x191724, 0x26233A, 0x1F1D2E, 0xE0DEF4, 0x908CAA),
            new Preset(PRESET_EMERALD, I18n.S.THEME_PRESET_EMERALD, BASE_DARK,
                    0x10B981, 0x34D399, 0x091511, 0x12261E, 0x07100D, 0xECFDF5, 0x86EFAC),
            new Preset(PRESET_CYBER, I18n.S.THEME_PRESET_CYBER, BASE_DARK,
                    0xFF2A85, 0x00F0FF, 0x090912, 0x151526, 0x05050A, 0xF5F5FF, 0x9B9BC2),
            new Preset(PRESET_CREAM, I18n.S.THEME_PRESET_CREAM, BASE_LIGHT,
                    0xD9534F, 0x2F855A, 0xF7F3EB, 0xFFFFFF, 0xEFE9DC, 0x1F1D1A, 0x6E675F),
    };

    static final class Profile {
        final boolean customTheme;
        final boolean legacyAccent;
        final boolean legacyAmoled;
        final int baseMode;
        final int accent;
        final int secondary;
        final int bg;
        final int surface;
        final int bar;
        final int textPrimary;
        final int textSecondary;
        final int outlineDark;
        final int outlineLight;

        Profile(boolean customTheme, boolean legacyAccent, boolean legacyAmoled, int baseMode,
                int accent, int secondary, int bg, int surface, int bar, int textPrimary, int textSecondary) {
            this.customTheme = customTheme;
            this.legacyAccent = legacyAccent;
            this.legacyAmoled = legacyAmoled;
            this.baseMode = baseMode;
            this.accent = accent & 0xFFFFFF;
            this.secondary = secondary & 0xFFFFFF;
            this.bg = bg & 0xFFFFFF;
            this.surface = surface & 0xFFFFFF;
            this.bar = bar & 0xFFFFFF;
            this.textPrimary = textPrimary & 0xFFFFFF;
            this.textSecondary = textSecondary & 0xFFFFFF;
            this.outlineDark = shiftLightness(this.surface, 0.08f);
            this.outlineLight = shiftLightness(this.surface, -0.10f);
        }

        boolean active() {
            return customTheme || recolorAccent() || legacyAmoled;
        }

        boolean recolorAccent() {
            return (customTheme || legacyAccent) && accent != BRAND_PRIMARY;
        }

        boolean darkTheme() {
            if (baseMode == BASE_DARK) return true;
            if (baseMode == BASE_LIGHT) return false;
            return isDarkColor(bg);
        }
    }

    private ThemeEngine() { }

    static Profile fromPrefs() {
        return new Profile(
                Prefs.on(Prefs.THEME_ENABLED),
                Prefs.on(Prefs.ACCENT),
                Prefs.on(Prefs.AMOLED),
                (int) Prefs.number(Prefs.THEME_BASE),
                (int) Prefs.number(Prefs.ACCENT_COLOR),
                (int) Prefs.number(Prefs.THEME_SECONDARY_COLOR),
                (int) Prefs.number(Prefs.THEME_BG_COLOR),
                (int) Prefs.number(Prefs.THEME_SURFACE_COLOR),
                (int) Prefs.number(Prefs.THEME_BAR_COLOR),
                (int) Prefs.number(Prefs.THEME_TEXT_COLOR),
                (int) Prefs.number(Prefs.THEME_TEXT2_COLOR));
    }

    static Preset presetById(int id) {
        for (Preset preset : PRESETS) if (preset.id == id) return preset;
        return null;
    }

    static void applyPreset(Preset preset) {
        if (preset == null) return;
        Prefs.set(Prefs.THEME_ENABLED, true);
        Prefs.set(Prefs.ACCENT, preset.accent != BRAND_PRIMARY);
        Prefs.set(Prefs.AMOLED, preset.id == PRESET_AMOLED);
        Prefs.setNumber(Prefs.THEME_PRESET, preset.id);
        Prefs.setNumber(Prefs.THEME_BASE, preset.baseMode);
        Prefs.setNumber(Prefs.ACCENT_COLOR, preset.accent);
        Prefs.setNumber(Prefs.THEME_SECONDARY_COLOR, preset.secondary);
        Prefs.setNumber(Prefs.THEME_BG_COLOR, preset.bg);
        Prefs.setNumber(Prefs.THEME_SURFACE_COLOR, preset.surface);
        Prefs.setNumber(Prefs.THEME_BAR_COLOR, preset.bar);
        Prefs.setNumber(Prefs.THEME_TEXT_COLOR, preset.textPrimary);
        Prefs.setNumber(Prefs.THEME_TEXT2_COLOR, preset.textSecondary);
    }

    static void applyProfile(Profile p) {
        if (p == null) return;
        Prefs.set(Prefs.THEME_ENABLED, true);
        Prefs.set(Prefs.ACCENT, p.accent != BRAND_PRIMARY);
        Prefs.setNumber(Prefs.THEME_PRESET, PRESET_CUSTOM);
        Prefs.setNumber(Prefs.THEME_BASE, p.baseMode);
        Prefs.setNumber(Prefs.ACCENT_COLOR, p.accent);
        Prefs.setNumber(Prefs.THEME_SECONDARY_COLOR, p.secondary);
        Prefs.setNumber(Prefs.THEME_BG_COLOR, p.bg);
        Prefs.setNumber(Prefs.THEME_SURFACE_COLOR, p.surface);
        Prefs.setNumber(Prefs.THEME_BAR_COLOR, p.bar);
        Prefs.setNumber(Prefs.THEME_TEXT_COLOR, p.textPrimary);
        Prefs.setNumber(Prefs.THEME_TEXT2_COLOR, p.textSecondary);
    }

    /** Generates a complete harmonious dark or light palette seeded from a primary accent RGB. */
    static Profile deriveFromAccent(int accentRgb, boolean lightBase) {
        float[] hsl = new float[3];
        rgbToHsl(accentRgb & 0xFFFFFF, hsl);
        float hue = hsl[0];
        float sat = Math.max(0.18f, Math.min(0.65f, hsl[1]));
        int secondary = hslToRgb((hue + 150f) % 360f, Math.max(0.45f, hsl[1]), lightBase ? 0.42f : 0.65f);
        if (lightBase) {
            int bg = hslToRgb(hue, sat * 0.35f, 0.96f);
            int surface = 0xFFFFFF;
            int bar = hslToRgb(hue, sat * 0.40f, 0.92f);
            int text1 = hslToRgb(hue, sat * 0.25f, 0.11f);
            int text2 = hslToRgb(hue, sat * 0.20f, 0.42f);
            return new Profile(true, true, false, BASE_LIGHT, accentRgb, secondary, bg, surface, bar, text1, text2);
        }
        int bg = hslToRgb(hue, sat * 0.45f, 0.08f);
        int surface = hslToRgb(hue, sat * 0.40f, 0.14f);
        int bar = hslToRgb(hue, sat * 0.50f, 0.05f);
        int text1 = hslToRgb(hue, sat * 0.20f, 0.95f);
        int text2 = hslToRgb(hue, sat * 0.22f, 0.66f);
        return new Profile(true, true, false, BASE_DARK, accentRgb, secondary, bg, surface, bar, text1, text2);
    }

    /** Maps a single ARGB color according to its UI role and active theme profile. */
    static int mapColor(int color, int role, Profile p) {
        if (p == null || !p.active() || (color >>> 24) == 0) return color;
        int alpha = color & 0xFF000000;
        int rgb = color & 0xFFFFFF;

        if (p.recolorAccent() && nearAny(rgb, BRAND_REDS, 3)) {
            return alpha | p.accent;
        }
        if (p.customTheme) {
            if (p.secondary != 0x20D5EC && nearAny(rgb, BRAND_CYANS, 5)) {
                return alpha | p.secondary;
            }
            if (p.darkTheme()) {
                return mapDarkThemeColor(alpha, rgb, role, p);
            }
            return mapLightThemeColor(alpha, rgb, role, p);
        }
        if (p.legacyAmoled && role != ROLE_OUTLINE && role != ROLE_TEXT && role != ROLE_TINT) {
            if (role == ROLE_BAR && (rgb == 0x000000 || inSet(rgb, LEGACY_AMOLED_DARK) || rgb == LEGACY_AMOLED_SURFACE)) {
                return alpha;
            }
            if (inSet(rgb, LEGACY_AMOLED_DARK)) return alpha;
            if (rgb == LEGACY_AMOLED_SURFACE) return alpha | LEGACY_AMOLED_SURFACE_OUT;
        }
        return color;
    }

    private static int mapDarkThemeColor(int alpha, int rgb, int role, Profile p) {
        if (role == ROLE_BAR) {
            if (rgb == 0x000000 || inSet(rgb, DARK_BGS) || inSet(rgb, DARK_SURFACES)) {
                return alpha | p.bar;
            }
            return alpha | rgb;
        }
        if (role == ROLE_OUTLINE) {
            return inSet(rgb, DARK_OUTLINES) ? alpha | p.outlineDark : alpha | rgb;
        }
        if (role == ROLE_TEXT || role == ROLE_TINT) {
            int a = (alpha >>> 24) & 0xFF;
            if (isNeutralLight(rgb)) {
                if (a >= 0xDC && relativeLuminance(p.textPrimary) >= 0.40) {
                    return alpha | p.textPrimary;
                }
                if (a >= 0x48 && a < 0xDC && relativeLuminance(p.textSecondary) >= 0.15) {
                    int boostedAlpha = Math.min(255, a + 56);
                    return (boostedAlpha << 24) | p.textSecondary;
                }
                if (relativeLuminance(p.textPrimary) >= 0.40) return alpha | p.textPrimary;
            } else if (isNeutralMidGrey(rgb) && relativeLuminance(p.textSecondary) >= 0.15) {
                return alpha | p.textSecondary;
            }
            return alpha | rgb;
        }

        if (role == ROLE_SURFACE && (rgb == 0x000000 || inSet(rgb, DARK_BGS))) {
            return alpha | p.bg;
        }
        if (role == ROLE_GENERAL && inSet(rgb, DARK_BGS)) {
            return alpha | p.bg;
        }
        if (inSet(rgb, DARK_SURFACES)) return alpha | p.surface;
        return alpha | rgb;
    }

    private static int mapLightThemeColor(int alpha, int rgb, int role, Profile p) {
        if (role == ROLE_BAR) {
            if (inSet(rgb, LIGHT_BGS) || inSet(rgb, LIGHT_SURFACES)) return alpha | p.bar;
            return alpha | rgb;
        }
        if (role == ROLE_OUTLINE) {
            return inSet(rgb, LIGHT_OUTLINES) ? alpha | p.outlineLight : alpha | rgb;
        }
        if (role == ROLE_TEXT || role == ROLE_TINT) {
            if (isNeutralDark(rgb) && relativeLuminance(p.textPrimary) <= 0.45) {
                return alpha | p.textPrimary;
            }
            if (isNeutralMidGrey(rgb)) return alpha | p.textSecondary;
            return alpha | rgb;
        }

        if (role == ROLE_SURFACE && inSet(rgb, LIGHT_BGS)) {
            return alpha | p.bg;
        }
        if (inSet(rgb, LIGHT_SURFACES)) return alpha | p.surface;
        if (role == ROLE_GENERAL && (rgb == 0xF8F8F8 || rgb == 0xF5F5F5)) return alpha | p.bg;
        return alpha | rgb;
    }

    static boolean isNeutralLight(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return min >= 0xC8 && (max - min) <= 18;
    }

    static boolean isNeutralMidGrey(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        int avg = (r + g + b) / 3;
        return avg >= 0x4A && avg <= 0xC7 && (max - min) <= 22;
    }

    static boolean isNeutralDark(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return max <= 0x48 && (max - min) <= 18;
    }

    static boolean wantsDarkMode(Profile p) {
        if (p == null) return false;
        if (p.customTheme) {
            if (p.baseMode == BASE_DARK) return true;
            if (p.baseMode == BASE_LIGHT) return false;
            return isDarkColor(p.bg);
        }
        return p.legacyAmoled;
    }

    static boolean wantsLightMode(Profile p) {
        return p != null && p.customTheme && p.baseMode == BASE_LIGHT;
    }

    static boolean isDarkColor(int rgb) {
        return relativeLuminance(rgb & 0xFFFFFF) < 0.25;
    }

    static double relativeLuminance(int rgb) {
        double r = linearize(((rgb >> 16) & 0xFF) / 255.0);
        double g = linearize(((rgb >> 8) & 0xFF) / 255.0);
        double b = linearize((rgb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    static double contrastRatio(int fgRgb, int bgRgb) {
        double l1 = relativeLuminance(fgRgb);
        double l2 = relativeLuminance(bgRgb);
        double bright = Math.max(l1, l2);
        double dark = Math.min(l1, l2);
        return (bright + 0.05) / (dark + 0.05);
    }

    static String contrastBadge(double ratio) {
        String level;
        if (ratio >= 7.0) level = "AAA";
        else if (ratio >= 4.5) level = "AA";
        else if (ratio >= 3.0) level = "AA+";
        else level = "Low";
        return String.format(Locale.ROOT, "%.1f:1 · %s", ratio, level);
    }

    /** Returns 6 harmony colors: complementary, analogous -, analogous +, triadic 1/2, contrasting shade. */
    static int[] harmonies(int rgb) {
        float[] hsl = new float[3];
        rgbToHsl(rgb & 0xFFFFFF, hsl);
        float h = hsl[0];
        float s = Math.max(0.25f, hsl[1]);
        float l = Math.max(0.25f, Math.min(0.75f, hsl[2]));
        return new int[]{
                hslToRgb((h + 180f) % 360f, s, l),
                hslToRgb((h + 330f) % 360f, s, l),
                hslToRgb((h + 30f) % 360f, s, l),
                hslToRgb((h + 120f) % 360f, s, l),
                hslToRgb((h + 240f) % 360f, s, l),
                hslToRgb(h, s, hsl[2] > 0.5f ? Math.max(0.18f, hsl[2] - 0.25f) : Math.min(0.85f, hsl[2] + 0.25f))
        };
    }

    static String exportShareCode(Profile p) {
        return String.format(Locale.ROOT, "TPX1:%d:%06X:%06X:%06X:%06X:%06X:%06X:%06X",
                p.baseMode, p.accent, p.secondary, p.bg, p.surface, p.bar, p.textPrimary, p.textSecondary);
    }

    static Profile parseShareCode(String raw) {
        if (raw == null) return null;
        String[] parts = raw.trim().split(":");
        if (parts.length != 9 || !"TPX1".equalsIgnoreCase(parts[0])) return null;
        try {
            int base = Integer.parseInt(parts[1]);
            if (base < BASE_AUTO || base > BASE_LIGHT) return null;
            int[] c = new int[7];
            for (int i = 0; i < 7; i++) {
                String hex = parts[i + 2].trim();
                if (hex.startsWith("#")) hex = hex.substring(1);
                if (hex.length() != 6) return null;
                c[i] = Integer.parseInt(hex, 16) & 0xFFFFFF;
            }
            return new Profile(true, c[0] != BRAND_PRIMARY, false, base, c[0], c[1], c[2], c[3], c[4], c[5], c[6]);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static int shiftLightness(int rgb, float delta) {
        float[] hsl = new float[3];
        rgbToHsl(rgb & 0xFFFFFF, hsl);
        float next = Math.max(0f, Math.min(1f, hsl[2] + delta));
        return hslToRgb(hsl[0], hsl[1], next);
    }

    static void rgbToHsl(int rgb, float[] out) {
        float r = ((rgb >> 16) & 0xFF) / 255f;
        float g = ((rgb >> 8) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float d = max - min;
        float l = (max + min) / 2f;
        float h = 0f;
        float s = 0f;
        if (d > 1e-5f) {
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == r) h = ((g - b) / d + (g < b ? 6f : 0f)) * 60f;
            else if (max == g) h = ((b - r) / d + 2f) * 60f;
            else h = ((r - g) / d + 4f) * 60f;
        }
        out[0] = h;
        out[1] = Math.max(0f, Math.min(1f, s));
        out[2] = Math.max(0f, Math.min(1f, l));
    }

    static int hslToRgb(float h, float s, float l) {
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float hp = ((h % 360f + 360f) % 360f) / 60f;
        float x = c * (1f - Math.abs(hp % 2f - 1f));
        float r = 0, g = 0, b = 0;
        if (hp < 1f) { r = c; g = x; }
        else if (hp < 2f) { r = x; g = c; }
        else if (hp < 3f) { g = c; b = x; }
        else if (hp < 4f) { g = x; b = c; }
        else if (hp < 5f) { r = x; b = c; }
        else { r = c; b = x; }
        float m = l - c / 2f;
        int ri = Math.max(0, Math.min(255, Math.round((r + m) * 255f)));
        int gi = Math.max(0, Math.min(255, Math.round((g + m) * 255f)));
        int bi = Math.max(0, Math.min(255, Math.round((b + m) * 255f)));
        return (ri << 16) | (gi << 8) | bi;
    }

    static boolean nearAny(int rgb, int[] palette, int tol) {
        for (int ref : palette) {
            if (near(rgb, ref, tol)) return true;
        }
        return false;
    }

    static boolean near(int a, int b, int tol) {
        return Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) <= tol
                && Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) <= tol
                && Math.abs((a & 0xFF) - (b & 0xFF)) <= tol;
    }

    private static boolean inSet(int rgb, int[] set) {
        for (int candidate : set) if (rgb == candidate) return true;
        return false;
    }
}
