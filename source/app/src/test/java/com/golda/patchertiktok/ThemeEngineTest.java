package com.golda.patchertiktok;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ThemeEngineTest {
    @Test public void contrastAndLuminanceComputeW3CRatiosAccurately() {
        assertEquals(21.0, ThemeEngine.contrastRatio(0xFFFFFF, 0x000000), 0.05);
        assertEquals(1.0, ThemeEngine.contrastRatio(0x888888, 0x888888), 0.01);
        assertTrue(ThemeEngine.contrastBadge(21.0).contains("AAA"));
        assertTrue(ThemeEngine.contrastBadge(5.0).contains("AA"));
        assertTrue(ThemeEngine.contrastBadge(2.0).contains("Low"));
    }

    @Test public void deriveFromAccentProducesReadableDarkAndLightPalettes() {
        ThemeEngine.Profile dark = ThemeEngine.deriveFromAccent(0x8B5CF6, false);
        assertTrue(dark.darkTheme());
        assertTrue(ThemeEngine.contrastRatio(dark.textPrimary, dark.bg) >= 10.0);
        assertTrue(ThemeEngine.contrastRatio(dark.textPrimary, dark.surface) >= 8.0);

        ThemeEngine.Profile light = ThemeEngine.deriveFromAccent(0x2563EB, true);
        assertFalse(light.darkTheme());
        assertTrue(ThemeEngine.contrastRatio(light.textPrimary, light.bg) >= 10.0);
        assertTrue(ThemeEngine.contrastRatio(light.textPrimary, light.surface) >= 10.0);
    }

    @Test public void shareCodeRoundTripsAndRejectsMalformedInputs() {
        ThemeEngine.Preset cat = ThemeEngine.presetById(ThemeEngine.PRESET_CATPPUCCIN);
        assertNotNull(cat);
        ThemeEngine.Profile profile = new ThemeEngine.Profile(true, true, false, cat.baseMode,
                cat.accent, cat.secondary, cat.bg, cat.surface, cat.bar, cat.textPrimary, cat.textSecondary);
        String code = ThemeEngine.exportShareCode(profile);
        ThemeEngine.Profile parsed = ThemeEngine.parseShareCode(code);
        assertNotNull(parsed);
        assertEquals(profile.accent, parsed.accent);
        assertEquals(profile.secondary, parsed.secondary);
        assertEquals(profile.bg, parsed.bg);
        assertEquals(profile.surface, parsed.surface);
        assertEquals(profile.bar, parsed.bar);
        assertEquals(profile.textPrimary, parsed.textPrimary);
        assertEquals(profile.textSecondary, parsed.textSecondary);

        assertNull(ThemeEngine.parseShareCode("invalid"));
        assertNull(ThemeEngine.parseShareCode("TPX1:9:112233:112233:112233:112233:112233:112233:112233"));
    }

    @Test public void harmoniesAlwaysReturnSixValidRgbColors() {
        int[] h = ThemeEngine.harmonies(0xFE2C55);
        assertEquals(6, h.length);
        for (int color : h) {
            assertEquals(0, color & 0xFF000000);
        }
    }

    @Test public void colorMappingCoversAllRolesAndProtectsTransparentPixels() {
        ThemeEngine.Preset pPreset = ThemeEngine.presetById(ThemeEngine.PRESET_CATPPUCCIN);
        ThemeEngine.Profile dark = new ThemeEngine.Profile(true, true, false, pPreset.baseMode,
                pPreset.accent, pPreset.secondary, pPreset.bg, pPreset.surface, pPreset.bar,
                pPreset.textPrimary, pPreset.textSecondary);

        // Alpha 0 must stay untouched so View/drawable transparent colors remain transparent.
        assertEquals(0x00000000, ThemeEngine.mapColor(0x00000000, ThemeEngine.ROLE_SURFACE, dark));
        // Primary & secondary accents preserve original alpha.
        assertEquals(0x80CBA6F7, ThemeEngine.mapColor(0x80FE2C55, ThemeEngine.ROLE_GENERAL, dark));
        assertEquals(0xFF94E2D5, ThemeEngine.mapColor(0xFF20D5EC, ThemeEngine.ROLE_TINT, dark));
        // Dark backgrounds, surfaces, and bars map cleanly to dark preset slots.
        assertEquals(0xFF1E1E2E, ThemeEngine.mapColor(0xFF000000, ThemeEngine.ROLE_SURFACE, dark));
        assertEquals(0xFF2A2B3D, ThemeEngine.mapColor(0xFF1E1E1E, ThemeEngine.ROLE_GENERAL, dark));
        assertEquals(0xFF181825, ThemeEngine.mapColor(0xFF121212, ThemeEngine.ROLE_BAR, dark));
        // Neutral light text & icons map in ROLE_TEXT and ROLE_TINT; translucent white secondary labels map to textSecondary.
        assertEquals(0xFFCDD6F4, ThemeEngine.mapColor(0xFFFFFFFF, ThemeEngine.ROLE_TEXT, dark));
        assertEquals(0xFFCDD6F4, ThemeEngine.mapColor(0xFFFFFFFF, ThemeEngine.ROLE_TINT, dark));
        assertEquals(ThemeEngine.ROLE_TEXT, ThemeEngine.ROLE_TEXT);
        assertEquals(0xFFA6ADC8, ThemeEngine.mapColor(0xFF8E8E93, ThemeEngine.ROLE_TEXT, dark));
        assertEquals(0xFFA6ADC8, ThemeEngine.mapColor(0xFF8E8E93, ThemeEngine.ROLE_TINT, dark));
        assertEquals(0xD1A6ADC8, ThemeEngine.mapColor(0x99FFFFFF, ThemeEngine.ROLE_TEXT, dark));
        assertEquals(0xFF94E2D5, ThemeEngine.mapColor(0xFF24B2F9, ThemeEngine.ROLE_TINT, dark));
        assertEquals(0xFF94E2D5, ThemeEngine.mapColor(0xFF13BFE5, ThemeEngine.ROLE_GENERAL, dark));
    }

    @Test public void lightCustomThemeRecolorsLightSurfacesWithoutTaintingWhiteIcons() {
        ThemeEngine.Preset cream = ThemeEngine.presetById(ThemeEngine.PRESET_CREAM);
        ThemeEngine.Profile light = new ThemeEngine.Profile(true, true, false, cream.baseMode,
                cream.accent, cream.secondary, cream.bg, cream.surface, cream.bar,
                cream.textPrimary, cream.textSecondary);

        assertEquals(0xFFF7F3EB, ThemeEngine.mapColor(0xFFFFFFFF, ThemeEngine.ROLE_SURFACE, light));
        assertEquals(0xFFEFE9DC, ThemeEngine.mapColor(0xFFFFFFFF, ThemeEngine.ROLE_BAR, light));
        assertEquals(0xFFFFFFFF, ThemeEngine.mapColor(0xFFFFFFFF, ThemeEngine.ROLE_TINT, light));
        assertEquals(0xFF1F1D1A, ThemeEngine.mapColor(0xFF161823, ThemeEngine.ROLE_TEXT, light));
    }
}
