package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LiveRegionTest {
    @Test
    public void showsMatchesFullAndEllipsizedNicknamesOnly() {
        assertTrue(LiveRegion.shows("Alice", "Alice"));
        assertTrue(LiveRegion.shows("Ali…", "Alice"));
        assertTrue(LiveRegion.shows("Ali...", "Alice"));
        assertFalse(LiveRegion.shows("…", "Alice"));
        assertFalse(LiveRegion.shows("Bob…", "Alice"));
        assertFalse(LiveRegion.shows("A", "Alice"));
    }

    @Test
    public void pickRegionPrefersAuthorAndValidatesHandleAndCode() {
        assertEquals("DE", LiveRegion.pickRegion("de", "us", "alice", "alice"));
        assertEquals("US", LiveRegion.pickRegion("", " us ", "alice", "alice"));
        assertEquals("FR", LiveRegion.pickRegion("invalid", "fr", null, "alice"));
        assertEquals("", LiveRegion.pickRegion("de", "us", "alice", "other"));
        assertEquals("", LiveRegion.pickRegion("12", "invalid", "alice", "alice"));
    }
}
