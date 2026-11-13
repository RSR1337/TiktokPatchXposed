package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DoubleTapSeekPolicyTest {
    @Test
    public void edgeDirectionDetectsLeftRightAndCenter() {
        assertEquals(-1, DoubleTapSeekPolicy.edgeDirection(50f, 1000));
        assertEquals(-1, DoubleTapSeekPolicy.edgeDirection(219f, 1000));
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(220f, 1000));
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(500f, 1000));
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(780f, 1000));
        assertEquals(1, DoubleTapSeekPolicy.edgeDirection(781f, 1000));
        assertEquals(1, DoubleTapSeekPolicy.edgeDirection(999f, 1000));
    }

    @Test
    public void edgeDirectionIgnoresInvalidCoordinatesAndWidths() {
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(100f, 0));
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(-1f, 1000));
        assertEquals(0, DoubleTapSeekPolicy.edgeDirection(1001f, 1000));
    }

    @Test
    public void targetPositionClampsToVideoBounds() {
        assertEquals(0L, DoubleTapSeekPolicy.targetPositionMs(2_000L, 30_000L, -1, 5));
        assertEquals(15_000L, DoubleTapSeekPolicy.targetPositionMs(20_000L, 30_000L, -1, 5));
        assertEquals(25_000L, DoubleTapSeekPolicy.targetPositionMs(20_000L, 30_000L, 1, 5));
        assertEquals(29_800L, DoubleTapSeekPolicy.targetPositionMs(28_000L, 30_000L, 1, 5));
        assertEquals(-1L, DoubleTapSeekPolicy.targetPositionMs(5_000L, 0L, 1, 5));
        assertEquals(-1L, DoubleTapSeekPolicy.targetPositionMs(5_000L, 30_000L, 0, 5));
    }

    @Test
    public void targetPercentStaysWithinPlayerRange() {
        assertEquals(50f, DoubleTapSeekPolicy.targetPercent(15_000L, 30_000L), 0.01f);
        float end = DoubleTapSeekPolicy.targetPercent(29_950L, 30_000L);
        assertTrue(end <= 99.5f && end >= 99.0f);
        assertEquals(-1f, DoubleTapSeekPolicy.targetPercent(-1L, 30_000L), 0.01f);
    }

    @Test
    public void quickFollowUpTapsDoNotSeekAgain() {
        assertTrue(DoubleTapSeekPolicy.startsNewSeek(10_000L, 0L));
        assertFalse(DoubleTapSeekPolicy.startsNewSeek(10_163L, 10_000L));
        assertTrue(DoubleTapSeekPolicy.startsNewSeek(12_000L, 10_163L));
    }

    @Test
    public void normalizeStepSecondsFallsBackToDefault() {
        assertEquals(5, DoubleTapSeekPolicy.normalizeStepSeconds(0));
        assertEquals(5, DoubleTapSeekPolicy.normalizeStepSeconds(-10));
        assertEquals(10, DoubleTapSeekPolicy.normalizeStepSeconds(10));
        assertEquals(30, DoubleTapSeekPolicy.normalizeStepSeconds(30));
    }
}

