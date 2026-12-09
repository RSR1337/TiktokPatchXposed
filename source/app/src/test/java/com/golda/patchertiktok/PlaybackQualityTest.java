package com.golda.patchertiktok;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class PlaybackQualityTest {
    public static final class Gear {
        final int width;
        final int height;
        final long bitrate;
        final int codec;
        final int hdr;
        final int fps;

        Gear(int width, int height, long bitrate, int codec, int hdr, int fps) {
            this.width = width;
            this.height = height;
            this.bitrate = bitrate;
            this.codec = codec;
            this.hdr = hdr;
            this.fps = fps;
        }

        public int getVideoWidth() { return width; }
        public int getVideoHeight() { return height; }
        public long getBitRate() { return bitrate; }
        public int getCodecType() { return codec; }
        public int getHdrType() { return hdr; }
        public int getFps() { return fps; }
    }

    @Test public void capsFilterToRenditionsAtOrBelowTargetShortSide() {
        Gear p1080 = new Gear(1080, 1920, 4_000_000, 0, 0, 60);
        Gear p720 = new Gear(720, 1280, 2_000_000, 0, 0, 30);
        Gear p576 = new Gear(576, 1024, 1_000_000, 0, 0, 30);
        List<Gear> gears = Arrays.asList(p1080, p720, p576);

        assertEquals(Arrays.asList(p720, p576),
                PlaybackQuality.choose(gears, false, false, false, PlaybackQuality.CAP_720P));
        assertEquals(Arrays.asList(p576),
                PlaybackQuality.choose(gears, false, false, false, PlaybackQuality.CAP_576P));
    }

    @Test public void capFallsBackToSmallestWhenAllExceedCap() {
        Gear p1080 = new Gear(1080, 1920, 4_000_000, 0, 0, 30);
        Gear p720 = new Gear(720, 1280, 2_000_000, 0, 0, 30);
        assertEquals(Arrays.asList(p720),
                PlaybackQuality.choose(Arrays.asList(p1080, p720), false, false, false, PlaybackQuality.CAP_576P));
    }

    @Test public void prefer60FpsFiltersHighFpsAndBestPicksHighest() {
        Gear g30 = new Gear(1080, 1920, 4_000_000, 0, 0, 30);
        Gear g60 = new Gear(1080, 1920, 3_500_000, 0, 0, 60);
        assertEquals(Arrays.asList(g60),
                PlaybackQuality.choose(Arrays.asList(g30, g60), false, false, true, PlaybackQuality.BEST));
    }
}
