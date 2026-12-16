package com.golda.patchertiktok;

import android.media.MediaExtractor;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SlideshowMuxerTest {
    @Test public void onlySyncSamplesAreMarkedAsKeyFrames() throws IOException {
        assertTrue(SlideshowMuxer.audioSyncSample(MediaExtractor.SAMPLE_FLAG_SYNC));
        assertFalse(SlideshowMuxer.audioSyncSample(0));
    }

    @Test(expected = IOException.class) public void encryptedAudioIsNotCodecConfig() throws IOException {
        SlideshowMuxer.audioSyncSample(MediaExtractor.SAMPLE_FLAG_ENCRYPTED | MediaExtractor.SAMPLE_FLAG_SYNC);
    }

    @Test(expected = IOException.class) public void partialAudioIsNotEndOfStream() throws IOException {
        SlideshowMuxer.audioSyncSample(MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME);
    }

    @Test public void targetDimensionsPreserveAspectRatioAndAlignToEight() {
        assertArrayEquals(new int[]{1080, 1920}, SlideshowMuxer.targetDimensions(1080, 1920, 1080, 1920));
        assertArrayEquals(new int[]{1080, 1440}, SlideshowMuxer.targetDimensions(3000, 4000, 1080, 1920));
        assertArrayEquals(new int[]{1920, 1080}, SlideshowMuxer.targetDimensions(3840, 2160, 1080, 1920));
        int[] odd = SlideshowMuxer.targetDimensions(723, 1285, 1080, 1920);
        assertEquals(0, odd[0] % 8);
        assertEquals(0, odd[1] % 8);
        assertTrue(odd[0] >= 64 && odd[1] >= 64);
    }

    @Test public void durationMatchesAudioWhenKnownAndEnforcesMinimumPerPhoto() {
        assertEquals(0L, SlideshowMuxer.totalDurationMs(0, 15_000L));
        assertEquals(15_000L, SlideshowMuxer.totalDurationMs(4, 15_000L));
        assertEquals(10_000L, SlideshowMuxer.totalDurationMs(20, 5_000L));
        assertEquals(300_000L, SlideshowMuxer.totalDurationMs(3, 900_000L));
        assertEquals(5_000L, SlideshowMuxer.totalDurationMs(1, 0L));
        assertEquals(12_000L, SlideshowMuxer.totalDurationMs(4, 0L));
        assertEquals(8_000L, SlideshowMuxer.totalDurationMs(4, 30_000L, 2));
        assertEquals(15_000L, SlideshowMuxer.totalDurationMs(3, 5_000L, 5));
        assertEquals(300_000L, SlideshowMuxer.totalDurationMs(100, 0L, 5));
    }

    @Test public void slideEndTimesIncreaseMonotonicallyToExactTotal() {
        long[] ends = SlideshowMuxer.slideEndTimesUs(3, 10_000L);
        assertEquals(3, ends.length);
        assertTrue(ends[0] > 0);
        assertTrue(ends[1] > ends[0]);
        assertEquals(10_000_000L, ends[2]);
    }

    @Test public void rgbToYuv420ProducesExpectedStudioRangeForBlackAndWhite() {
        int width = 4;
        int height = 4;
        int[] black = new int[width * height];
        for (int i = 0; i < black.length; i++) black[i] = 0xFF000000;
        byte[] y = new byte[width * height];
        byte[] u = new byte[(width * height) / 4];
        byte[] v = new byte[(width * height) / 4];
        SlideshowMuxer.rgbToYuv420(black, width, height, y, u, v);
        for (byte val : y) assertEquals(16, val & 0xFF);
        for (byte val : u) assertEquals(128, val & 0xFF);
        for (byte val : v) assertEquals(128, val & 0xFF);

        int[] white = new int[width * height];
        for (int i = 0; i < white.length; i++) white[i] = 0xFFFFFFFF;
        SlideshowMuxer.rgbToYuv420(white, width, height, y, u, v);
        for (byte val : y) assertEquals(235, val & 0xFF);
        for (byte val : u) assertEquals(128, val & 0xFF);
        for (byte val : v) assertEquals(128, val & 0xFF);
    }
}
