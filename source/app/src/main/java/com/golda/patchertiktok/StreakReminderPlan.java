package com.golda.patchertiktok;

import java.util.List;

/** When the streak reminder rings; no Android types, so it is tested on its own. */
final class StreakReminderPlan {
    static final int[] HOUR_CHOICES = {1, 2, 3, 6};
    static final int DEFAULT_HOURS = 2;
    /** A reminder that is already due waits this long, so leaving TikTok is not answered at once. */
    static final long SOON_MS = 5 * 60_000L;
    /** With less time left than this a reminder would only report the loss. */
    static final long LAST_MS = 10 * 60_000L;

    /** One streak in the saved plan. */
    static final class Entry {
        final String conversation;
        final String name;
        final long days;
        final long remindAt;
        final long endsAt;
        boolean notified;

        Entry(String conversation, String name, long days, long remindAt, long endsAt, boolean notified) {
            this.conversation = conversation;
            this.name = name;
            this.days = days;
            this.remindAt = remindAt;
            this.endsAt = endsAt;
            this.notified = notified;
        }

        /** The same streak window; a renewed streak gets a new end and so a new reminder. */
        String key() {
            return conversation + ":" + endsAt / 1000L;
        }
    }

    private StreakReminderPlan() { }

    static int hours(long stored) {
        for (int choice : HOUR_CHOICES) if (choice == stored) return choice;
        return DEFAULT_HOURS;
    }

    /**
     * The moment to remind about a streak that starts fading at {@code fadesAt} and ends at
     * {@code endsAt}, all in milliseconds; -1 when it is too late. It comes {@code hours} before the
     * end, but not before the streak starts fading, and never sooner than {@link #SOON_MS} from now.
     */
    static long remindAt(long now, long fadesAt, long endsAt, int hours) {
        if (endsAt - now < LAST_MS) return -1;
        long at = endsAt - hours * 3_600_000L;
        if (fadesAt > 0 && fadesAt < endsAt && at < fadesAt) at = fadesAt;
        at = Math.max(at, now + SOON_MS);
        return at < endsAt - LAST_MS / 2 ? at : -1;
    }

    /** The earliest reminder still to ring, or -1. */
    static long next(List<Entry> plan, long now) {
        long next = Long.MAX_VALUE;
        for (Entry entry : plan) {
            if (!entry.notified && entry.endsAt > now) next = Math.min(next, entry.remindAt);
        }
        return next == Long.MAX_VALUE ? -1 : next;
    }

    /** Whether {@code entry} rings now; {@code slack} lets an alarm that comes a little early count. */
    static boolean due(Entry entry, long now, long slack) {
        return !entry.notified && entry.remindAt <= now + slack && entry.endsAt > now;
    }
}
