package com.golda.patchertiktok;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FeedFilterTest {
    @Test public void hidesVideosOutsideTheChosenLength() {
        assertTrue(FeedFilter.outsideLength(9_000, 10, 0));
        assertTrue(FeedFilter.outsideLength(181_000, 0, 180));
        assertFalse(FeedFilter.outsideLength(10_000, 10, 180));
        assertFalse(FeedFilter.outsideLength(180_000, 10, 180));
    }

    @Test public void comparesWholeSeconds() {
        assertFalse(FeedFilter.outsideLength(180_400, 0, 180));
        assertTrue(FeedFilter.outsideLength(180_600, 0, 180));
        assertFalse(FeedFilter.outsideLength(9_600, 10, 0));
    }

    @Test public void judgesNothingWithoutLimitsOrLength() {
        assertFalse(FeedFilter.outsideLength(5_000, 0, 0));
        assertFalse(FeedFilter.outsideLength(0, 10, 180));
        assertFalse(FeedFilter.outsideLength(-1, 10, 180));
    }

    @Test public void identifiesPhotoAndTextPosts() {
        assertTrue(FeedFilter.isPhotoPost(150, false, false));
        assertTrue(FeedFilter.isPhotoPost(0, true, false));
        assertTrue(FeedFilter.isPhotoPost(0, false, true));
        assertFalse(FeedFilter.isPhotoPost(0, false, false));
        assertFalse(FeedFilter.isPhotoPost(null, false, false));
    }
}
