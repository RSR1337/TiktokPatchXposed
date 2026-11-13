package com.golda.patchertiktok;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.golda.patchertiktok.FollowerDiff.Person;
import com.golda.patchertiktok.I18n.S;

import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The follower check from "Who unfollowed me", run by itself: at most once a day, a few minutes
 * after TikTok comes to the screen, never while it is put away. It reads the same lists as
 * "Check now", at the same pace, and keeps the same history. A notification names who left.
 */
final class UnfollowAlerts {
    static final long INTERVAL_MS = 24 * 60 * 60_000L;
    /** A check that failed (no network, a list cut short) is tried again no sooner than this. */
    static final long RETRY_MS = 60 * 60_000L;
    private static final String CHANNEL = "tiktokpatchxposed_followers";
    private static final int NOTICE = 0x7470_0201;
    private static final int NAMES = 5;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final Random RANDOM = new Random();
    private static final Runnable CHECK = Safe.run("unfollow alerts", UnfollowAlerts::start);
    private static volatile Application app;
    private static volatile long lastAttempt;
    private static boolean lastEnabled;

    private UnfollowAlerts() { }

    static void install(Application application) {
        app = application;
        lastEnabled = Prefs.on(Prefs.UNFOLLOW_ALERTS);
        Foreground.listen(UnfollowAlerts::schedule);
        Prefs.listen(() -> MAIN.post(Safe.run("unfollow alerts", () -> {
            boolean now = Prefs.on(Prefs.UNFOLLOW_ALERTS);
            if (now != lastEnabled && now) schedule();
            lastEnabled = now;
        })));
    }

    /** A person opens their followers at some point, not the moment TikTok starts. */
    private static void schedule() {
        MAIN.removeCallbacks(CHECK);
        if (Prefs.on(Prefs.UNFOLLOW_ALERTS)) MAIN.postDelayed(CHECK, 120_000L + (long) (RANDOM.nextDouble() * 120_000L));
    }

    private static void start() {
        Application context = app;
        if (context == null || !Prefs.on(Prefs.UNFOLLOW_ALERTS) || !Foreground.shown()) return;
        long elapsed = SystemClock.elapsedRealtime();
        if (lastAttempt != 0 && elapsed - lastAttempt < RETRY_MS) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                if (!FollowerDiff.due(System.currentTimeMillis(), Unfollowers.saved(context).checked, INTERVAL_MS)) return;
                lastAttempt = SystemClock.elapsedRealtime();
                Unfollowers.Report report = Unfollowers.check(context, count -> { });
                RuntimeLog.log("unfollow alerts: " + report.outcome + ", " + report.left + " left");
                if (report.outcome == Unfollowers.Outcome.COMPARED && report.left > 0) notify(context, report);
            } catch (Throwable error) {
                RuntimeLog.log("unfollow alerts: check failed, " + error.getClass().getSimpleName() + " " + error.getMessage());
            } finally {
                RUNNING.set(false);
            }
        }, "tpx-unfollow-alerts");
        worker.setDaemon(true);
        worker.start();
    }

    private static void notify(Application context, Unfollowers.Report report) {
        // The history is newest first, so the ones who left in this check lead it.
        List<Person> left = report.history.subList(0, Math.min(report.left, report.history.size()));
        String title = report.left == 1 && !left.isEmpty()
                ? String.format(I18n.get(S.UNFOLLOW_ONE), FollowerDiff.label(left.get(0)))
                : String.format(I18n.get(S.UNFOLLOW_MANY), report.left);
        Notices.post(context, CHANNEL, I18n.get(S.FOLLOWERS_CHANNEL), NOTICE, android.R.drawable.ic_dialog_info, title,
                FollowerDiff.labels(left, NAMES), Notices.settings(context, Notices.PAGE_FOLLOWERS));
    }
}
