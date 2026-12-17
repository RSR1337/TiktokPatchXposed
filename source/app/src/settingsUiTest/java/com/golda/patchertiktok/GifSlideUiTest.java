package com.golda.patchertiktok;

import static org.junit.Assert.*;

import android.graphics.Color;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {27, 36})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GifSlideUiTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void animationFollowsMediaTimestampsAndLoops() throws Exception {
        // One red pixel for 100 ms, then one blue pixel for 200 ms.
        File file = files.newFile("slide");
        Files.write(file.toPath(), new byte[]{
                'G','I','F','8','9','a', 1,0,1,0, -128,0,0, -1,0,0, 0,0,-1,
                33,-7,4,0,10,0,0,0, 44,0,0,0,0,1,0,1,0,0, 2,2,68,1,0,
                33,-7,4,0,20,0,0,0, 44,0,0,0,0,1,0,1,0,0, 2,2,76,1,0, 59
        });
        assertTrue(GifSlide.isGif(file));
        try (GifSlide gif = GifSlide.open(file, 1080, 1920)) {
            assertNotNull(gif);
            assertTrue(gif.advanceTo(0));
            assertEquals(Color.RED, gif.frame().getPixel(0, 0));
            assertFalse(gif.advanceTo(99));
            assertTrue(gif.advanceTo(100));
            assertEquals(Color.BLUE, gif.frame().getPixel(0, 0));
            assertFalse(gif.advanceTo(299));
            assertTrue(gif.advanceTo(300));
            assertEquals(Color.RED, gif.frame().getPixel(0, 0));
        }
    }

    @Test public void samplingPreservesSmallFramesAndBoundsLargeOnes() {
        assertEquals(1, GifSlide.sampleSize(1, 1, 1080, 1920));
        assertEquals(4, GifSlide.sampleSize(8192, 4096, 1920, 1080));
        assertEquals(4, GifSlide.sampleSize(4096, 8192, 1080, 1920));
        assertEquals(1, GifSlide.sampleSize(8192, 1, 1920, 1080));
    }
}
