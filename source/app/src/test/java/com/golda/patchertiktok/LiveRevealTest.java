package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class LiveRevealTest {
    static final class ScoreConfig { }

    static final class ScoreComponent {
        void apply(ScoreConfig cfg) { }
        boolean enabled(ScoreConfig cfg) { return true; }
    }

    static final class ScoreHelper {
        static void compute(ScoreConfig cfg, List<?> users, boolean reported) { }
    }

    static final class EventLogger {
        void report(List<Long> users) { }
    }

    @Test
    public void findsScoreComponentWhen4824LogsTheEventElsewhere() throws Exception {
        Set<Method> methods = LiveReveal.scoreConfigMethods(getClass().getClassLoader(), ScoreConfig.class, key ->
                "hit_high_score_modifications".equals(key)
                        ? Arrays.asList(ScoreHelper.class.getName(), ScoreComponent.class.getName())
                        : Collections.singletonList(EventLogger.class.getName()));
        assertEquals(Collections.singleton(ScoreComponent.class.getDeclaredMethod("apply", ScoreConfig.class)), methods);
    }

    @Test
    public void fallsBackToLegacyEventOwnerWhenOnlyTheHelperReadsTheSetting() throws Exception {
        Set<Method> methods = LiveReveal.scoreConfigMethods(getClass().getClassLoader(), ScoreConfig.class, key ->
                Collections.singletonList("livesdk_match_blood_vague".equals(key)
                        ? ScoreComponent.class.getName() : ScoreHelper.class.getName()));
        assertEquals(Collections.singleton(ScoreComponent.class.getDeclaredMethod("apply", ScoreConfig.class)), methods);
    }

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
