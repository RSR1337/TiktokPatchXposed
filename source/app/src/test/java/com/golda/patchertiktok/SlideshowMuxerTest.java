package com.golda.patchertiktok;

import android.media.MediaExtractor;

import org.junit.Test;

import java.io.IOException;
import java.nio.ByteBuffer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SlideshowMuxerTest {
    @Test public void animatedSlidesDoNotRepeatTimestampsAtOneSecondBoundaries() {
        long previousTick = -1;
        for (long start = 0; start < 4_000_000; start += 1_000_000) {
            long[] times = SlideshowMuxer.frameTimesUs(start, start + 1_000_000, 12);
            assertEquals(12, times.length);
            assertEquals(start, times[0]);
            for (long pts : times) {
                long tick = Math.round(pts * 90_000d / 1_000_000);
                if (previousTick >= 0) assertEquals(7500L, tick - previousTick);
                previousTick = tick;
            }
        }
    }

    @Test public void fractionalSlideDurationLeavesRoomForTheNextFrame() {
        long[] times = SlideshowMuxer.frameTimesUs(333_333, 1_333_334, 12);
        assertEquals(12, times.length);
        assertEquals(333_333L, times[0]);
        assertTrue(1_333_334 - times[11] >= 83_333);
        assertArrayEquals(new long[]{0L, 250_000L}, SlideshowMuxer.frameTimesUs(0, 500_000, 4));
    }

    @Test public void planarRowsRespectBufferOffsetAndPadding() {
        byte[] target = new byte[7];
        ByteBuffer plane = ByteBuffer.wrap(target, 1, 6);
        SlideshowMuxer.writePlane(plane, 3, 1, new byte[]{1, 2, 3, 4}, 2, 2);
        assertArrayEquals(new byte[]{0, 1, 2, 0, 3, 4, 0}, target);
    }

    @Test public void sharedChromaPlanesPreserveUvAndVuLayouts() {
        for (int uOffset : new int[]{0, 1}) {
            byte[] target = new byte[10];
            ByteBuffer u = ByteBuffer.wrap(target, uOffset, target.length - uOffset);
            ByteBuffer v = ByteBuffer.wrap(target, 1 - uOffset, target.length - 1 + uOffset);
            SlideshowMuxer.writePlane(u, 6, 2, new byte[]{1, 2, 3, 4}, 2, 2);
            SlideshowMuxer.writePlane(v, 6, 2, new byte[]{5, 6, 7, 8}, 2, 2);
            assertArrayEquals(uOffset == 0 ? new byte[]{1, 5, 2, 6, 0, 0, 3, 7, 4, 8}
                    : new byte[]{5, 1, 6, 2, 0, 0, 7, 3, 8, 4}, target);
        }
    }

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
