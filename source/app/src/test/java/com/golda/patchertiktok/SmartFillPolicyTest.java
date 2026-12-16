package com.golda.patchertiktok;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SmartFillPolicyTest {
    @Test public void incomingPageAlignsBothEdgesBeforeItStops() {
        for (int direction : new int[]{-1, 1}) {
            assertEquals(0f, SmartFillPolicy.settleOffset(direction * 300, 1000), 0f);
            assertEquals(direction * 75f, SmartFillPolicy.settleOffset(direction * 150, 1000), 0f);
            assertEquals(direction * 90f, SmartFillPolicy.settleOffset(direction * 90, 1000), 0f);
        }
        assertEquals(0f, SmartFillPolicy.settleOffset(0, 1000), 0f);
    }
    @Test public void tallPlayerStillNeedsTransparentBarsAtNativeScale() {
        org.junit.Assert.assertTrue(SmartFillPolicy.alreadyCovers(1272, 2862, 1272, 2772));
        org.junit.Assert.assertTrue(SmartFillPolicy.alreadyCovers(1272, 2772, 1272, 2772));
        org.junit.Assert.assertFalse(SmartFillPolicy.alreadyCovers(1272, 4000, 1272, 2772));
        org.junit.Assert.assertFalse(SmartFillPolicy.alreadyCovers(1272, 2261, 1272, 2772));
    }
    @Test public void extendPortraitUnderTabsOnlyForSuitableVideos() {
        assertEquals(2772f / 2261, SmartFillPolicy.fullScreen(1272, 2261, 1272, 2772), 0f);
        assertEquals(1f, SmartFillPolicy.fullScreen(1272, 1696, 1272, 2772), 0f);
        assertEquals(2724f / 2261, SmartFillPolicy.fullScreen(1272, 2261, 1272, 2724), 0f);
        for (int h : new int[]{1696, 1272, 954, 715})
            assertEquals(1f, SmartFillPolicy.fullScreen(1272, h, 1272, 2724), 0f);
        assertEquals(1.25f, SmartFillPolicy.fullScreen(500, 800, 500, 1000), 0f);
        assertEquals(1f, SmartFillPolicy.fullScreen(500, 799, 500, 1000), 0f);
    }

    @Test public void portraitFeedLeavesWidePostsAlone() {
        for (int h : new int[]{1440, 1080, 810, 608})
            assertEquals(1f, SmartFillPolicy.scale(1080, h, 1080, 2100), 0f);
    }

    @Test public void smallBarsCanBeRemovedOnEitherAxis() {
        assertEquals(2100f / 1920, SmartFillPolicy.scale(1080, 1920, 1080, 2100), 0f);
        assertEquals(2100f / 1920, SmartFillPolicy.scale(1920, 1080, 2100, 1080), 0f);
    }

    @Test public void tenPercentIsInclusiveAcrossBothEdges() {
        assertEquals(1000f / 900, SmartFillPolicy.scale(600, 900, 600, 1000), 0f);
        assertEquals(1f, SmartFillPolicy.scale(600, 899, 600, 1000), 0f);
        assertEquals(1f, SmartFillPolicy.scale(899, 600, 1000, 600), 0f);
    }

    @Test public void noShrinkOrZoomOnInvalidSizes() {
        assertEquals(1f, SmartFillPolicy.scale(0, 200, 100, 200), 0f);
        assertEquals(1f, SmartFillPolicy.scale(100, 200, 100, 0), 0f);
        assertEquals(1f, SmartFillPolicy.scale(100, 200, 100, 200), 0f);
        assertEquals(1f, SmartFillPolicy.scale(200, 400, 100, 200), 0f);
    }
}
