package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LiveRevealTest {
    @Test
    public void overridesOnlyHighScoreModificationKey() {
        assertTrue(LiveReveal.shouldOverrideLiveSetting("hit_high_score_modifications"));
        assertFalse(LiveReveal.shouldOverrideLiveSetting("other_live_setting"));
        assertFalse(LiveReveal.shouldOverrideLiveSetting(null));
    }

    @Test
    public void rewritesEnigmaRecognitionFlagInQuery() {
        assertEquals(
                "https://api.tiktokv.com/webcast/room/profile_card/?room_id=1&can_recognize_enigma_role=true",
                LiveReveal.rewriteEnigmaUrl(
                        "https://api.tiktokv.com/webcast/room/profile_card/?room_id=1&can_recognize_enigma_role=false"));
        assertEquals(
                "https://api.tiktokv.com/webcast/user/?can_recognize_enigma_role=true&target_uid=2",
                LiveReveal.rewriteEnigmaUrl(
                        "https://api.tiktokv.com/webcast/user/?can_recognize_enigma_role=0&target_uid=2"));
    }

    @Test
    public void leavesUnrelatedAndAlreadyTrueUrlsUntouched() {
        String alreadyTrue = "https://api.tiktokv.com/webcast/user/?can_recognize_enigma_role=true";
        assertEquals(alreadyTrue, LiveReveal.rewriteEnigmaUrl(alreadyTrue));
        String unrelated = "https://api.tiktokv.com/webcast/room/info/?room_id=1";
        assertEquals(unrelated, LiveReveal.rewriteEnigmaUrl(unrelated));
        assertNull(LiveReveal.rewriteEnigmaUrl(null));
    }
}
