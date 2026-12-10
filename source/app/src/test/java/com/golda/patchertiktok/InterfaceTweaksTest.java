package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class InterfaceTweaksTest {
    @Test public void resolvesStartupTabTags() {
        assertNull(InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_DEFAULT));
        assertEquals("Following", InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_FOLLOWING));
        assertEquals("FRIENDS_FEED", InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_FRIENDS));
        assertEquals("homepage_explore", InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_EXPLORE));
        assertEquals("Stem", InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_STEM));
        assertEquals("Nearby", InterfaceTweaks.startupTag(InterfaceTweaks.STARTUP_NEARBY));
        assertNull(InterfaceTweaks.startupTag(-1));
        assertNull(InterfaceTweaks.startupTag(6));
        assertNull(InterfaceTweaks.startupTag(7));
        assertNull(InterfaceTweaks.startupTag(99));
    }

    @Test public void neverHidesChosenStartupTopTab() {
        String follow = "com.ss.android.ugc.aweme.feed.ui.FollowTabProtocol";
        String shop = "com.ss.android.ugc.aweme.ecommerce.mall.ShopTopTabProtocol";
        assertFalse(InterfaceTweaks.shouldHideTab(follow, true, follow, true));
        assertTrue(InterfaceTweaks.shouldHideTab(shop, true, follow, true));
        assertFalse(InterfaceTweaks.shouldHideTab(shop, true, follow, false));
    }

    @Test public void bottomTabsHideRegardlessOfTopStartupChoice() {
        String friendsBottom = "com.ss.android.ugc.aweme.tab.FriendsTabProtocol";
        assertTrue(InterfaceTweaks.shouldHideTab(friendsBottom, false, friendsBottom, true));
        assertFalse(InterfaceTweaks.shouldHideTab(friendsBottom, false, friendsBottom, false));
    }
}
