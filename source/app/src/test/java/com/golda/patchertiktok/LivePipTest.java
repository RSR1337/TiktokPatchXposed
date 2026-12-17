package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;

import org.junit.Test;

public class LivePipTest {
    private static class BaseProperty {
        // Read reflectively by the property lookup.
        final String repo = "live_sdk_core";
        final String key;

        BaseProperty(String key) {
            this.key = key;
        }
    }

    private static final class PipProperty extends BaseProperty {
        PipProperty(String key) {
            super(key);
        }
    }

    @Test
    public void overridesOnlyLivePipKeys() {
        assertEquals(Boolean.TRUE, LivePip.overrideFor("live_pip_disable_auto_finish"));
        assertEquals(Boolean.TRUE, LivePip.overrideFor("live_pip_resume_enable"));
        assertEquals(Boolean.TRUE, LivePip.overrideFor("live_pip_icon_redirect_room_id_enable"));
        assertEquals(Boolean.FALSE, LivePip.overrideFor("live_harmony_os_disable_pip"));
        assertNull(LivePip.overrideFor("hit_high_score_modifications"));
        assertNull(LivePip.overrideFor("unrelated_key"));
        assertNull(LivePip.overrideFor(null));
    }

    @Test
    public void detectsPipSwitcherPropertyInSuperclassField() {
        Field[] fields = LivePip.stringFields(PipProperty.class);
        assertTrue(LivePip.isPipSwitcherProperty(new PipProperty("live_pip_switcher_open"), fields));
        assertFalse(LivePip.isPipSwitcherProperty(new PipProperty("live_bg_audio_play_open"), fields));
        assertFalse(LivePip.isPipSwitcherProperty(null, fields));
    }
}
