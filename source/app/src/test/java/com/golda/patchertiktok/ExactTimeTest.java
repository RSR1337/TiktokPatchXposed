package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.lang.reflect.Field;

public class ExactTimeTest {
    static final class Item {
        Item getAweme() { return this; }
        long getCreateTime() { return 1_700_000_000L; }
    }

    @Test public void preservesPlayCountsInTheSharedPostTimeField() {
        ExactTime.FeedDate date = new ExactTime.FeedDate(null);
        date.record(1_200_000L, "1.2M");
        assertEquals(0, date.timeFor("· 1.2M", new Item()));
        date.record(2, "2d");
        assertEquals(0, date.timeFor("· 1.2M views", new Item()));
        assertEquals(0, date.timeFor("· unrelated 2d", new Item()));
    }

    @Test public void usesTheHighlightRepostTimestampInsteadOfTheOriginalPostTime() {
        ExactTime.FeedDate date = new ExactTime.FeedDate(null);
        date.record(2, "2h");
        date.record(1_720_000_000_123L, "2h");
        assertEquals(1_720_000_000_123L, date.timeFor("· 2h", new Item()));
    }

    @Test public void usesPostTimeForRelativeLabelsAndKeepsNestedRowsIndependent() {
        ExactTime.FeedDate outer = new ExactTime.FeedDate(null);
        outer.record(3, "3h");
        ExactTime.FeedDate nested = new ExactTime.FeedDate(outer);
        nested.record(1_720_000_000_123L, "Yesterday");
        assertEquals(1_700_000_000_000L, outer.timeFor(" · 3h", new Item()));
        assertEquals(0, outer.timeFor("· 3h", null));
        assertEquals(0, nested.timeFor(" · 3h", new Item()));
    }

    static final class ObfuscatedFeedState {
        final String LL;
        final int LLJJIJI = 0;
        final String LLJJJ;

        ObfuscatedFeedState(String title, String postTime) {
            this.LL = title;
            this.LLJJJ = postTime;
        }

        @Override public String toString() {
            return "VideoAuthorInfoState(titleViewText=" + LL + ", titleViewVisible=" + LLJJIJI
                    + ", postTimeText=" + LLJJJ + ")";
        }
    }

    static final class StrippedToStringState {
        final String a;
        final String b;

        StrippedToStringState(String a, String b) {
            this.a = a;
            this.b = b;
        }

        @Override public String toString() {
            return "Stripped@" + System.identityHashCode(this);
        }
    }

    @Test public void resolvesPostTimeFieldFromToString() throws Exception {
        ObfuscatedFeedState state = new ObfuscatedFeedState("author", "· 2d ago");
        Field field = ExactTime.feedTimeField(state);
        assertEquals("LLJJJ", field.getName());
        assertEquals("· 2d ago", field.get(state));
    }

    @Test public void fallsBackToBulletPrefixWhenToStringIsStripped() throws Exception {
        StrippedToStringState state = new StrippedToStringState("author", " · 3h");
        Field field = ExactTime.feedTimeField(state);
        assertEquals("b", field.getName());
    }

    @Test public void ignoresEmptyToStringMarkerWhenNoBulletMatches() {
        StrippedToStringState empty = new StrippedToStringState("author", "");
        assertNull(ExactTime.feedTimeField(empty));
    }

    @Test public void preservesPrefixWhitespaceAndFallsBackCleanly() {
        assertEquals("· ", ExactTime.feedPrefix("· 2d ago"));
        assertEquals(" · ", ExactTime.feedPrefix(" · 3h"));
        assertEquals("· ", ExactTime.feedPrefix("·2d"));
        assertEquals("· ", ExactTime.feedPrefix(""));
        assertEquals("· ", ExactTime.feedPrefix(null));
    }
}
