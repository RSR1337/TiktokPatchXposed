package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class FeatureStatusTest {
    @Test
    public void observesProblemKeywordsOnlyWhileFeatureActive() {
        String ok = "status-test-ok";
        FeatureStatus.begin(ok);
        FeatureStatus.observe("initialized cleanly: hooks=4");
        FeatureStatus.end();
        assertNull(FeatureStatus.problem(ok));

        String missing = "status-test-missing";
        FeatureStatus.begin(missing);
        FeatureStatus.observe("LIVE reveal: partial targets missing (settings=2, fuzzy=0, smoke=0, enigma=2)");
        FeatureStatus.end();
        assertEquals("LIVE reveal: partial targets missing (settings=2, fuzzy=0, smoke=0, enigma=2)",
                FeatureStatus.problem(missing));
    }
}
