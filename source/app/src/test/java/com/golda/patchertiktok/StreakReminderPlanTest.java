package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.golda.patchertiktok.StreakReminderPlan.Entry;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class StreakReminderPlanTest {
    private static final long HOUR = 3_600_000L;
    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void remindsTheChosenHoursBeforeTheEnd() {
        long end = NOW + 20 * HOUR;
        assertEquals(end - 2 * HOUR, StreakReminderPlan.remindAt(NOW, NOW + 10 * HOUR, end, 2));
        assertEquals(end - 6 * HOUR, StreakReminderPlan.remindAt(NOW, NOW + 10 * HOUR, end, 6));
    }

    @Test
    public void notBeforeTheStreakStartsFading() {
        long end = NOW + 20 * HOUR;
        long fades = end - 3 * HOUR;
        assertEquals(fades, StreakReminderPlan.remindAt(NOW, fades, end, 6));
    }

    @Test
    public void alreadyDueWaitsAFewMinutes() {
        long end = NOW + HOUR;
        assertEquals(NOW + StreakReminderPlan.SOON_MS, StreakReminderPlan.remindAt(NOW, NOW - HOUR, end, 2));
    }

    @Test
    public void tooLateGivesNoReminder() {
        assertEquals(-1, StreakReminderPlan.remindAt(NOW, NOW - HOUR, NOW + 5 * 60_000L, 2));
        assertEquals(-1, StreakReminderPlan.remindAt(NOW, NOW - HOUR, NOW - 1, 2));
    }

    @Test
    public void unknownHoursFallBackToTheDefault() {
        assertEquals(3, StreakReminderPlan.hours(3));
        assertEquals(StreakReminderPlan.DEFAULT_HOURS, StreakReminderPlan.hours(0));
        assertEquals(StreakReminderPlan.DEFAULT_HOURS, StreakReminderPlan.hours(5));
    }

    @Test
    public void nextSkipsRungAndEndedStreaks() {
        Entry rung = new Entry("a", "", 3, NOW + HOUR, NOW + 3 * HOUR, true);
        Entry ended = new Entry("b", "", 3, NOW - 2 * HOUR, NOW - HOUR, false);
        Entry waiting = new Entry("c", "", 3, NOW + 2 * HOUR, NOW + 4 * HOUR, false);
        assertEquals(NOW + 2 * HOUR, StreakReminderPlan.next(Arrays.asList(rung, ended, waiting), NOW));
        assertEquals(-1, StreakReminderPlan.next(Collections.singletonList(rung), NOW));
    }

    @Test
    public void dueAllowsAnEarlyAlarm() {
        Entry entry = new Entry("a", "", 3, NOW + 30_000L, NOW + HOUR, false);
        assertTrue(StreakReminderPlan.due(entry, NOW, 60_000L));
        assertFalse(StreakReminderPlan.due(entry, NOW, 10_000L));
        entry.notified = true;
        assertFalse(StreakReminderPlan.due(entry, NOW, 60_000L));
    }

    @Test
    public void aRenewedStreakIsANewReminder() {
        Entry before = new Entry("a", "", 3, NOW, NOW + HOUR, true);
        Entry renewed = new Entry("a", "", 4, NOW + 20 * HOUR, NOW + 25 * HOUR, false);
        assertFalse(before.key().equals(renewed.key()));
    }
}
