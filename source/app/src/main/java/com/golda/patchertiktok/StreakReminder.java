package com.golda.patchertiktok;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.golda.patchertiktok.I18n.S;
import com.golda.patchertiktok.StreakReminderPlan.Entry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A notification before a streak ends, also while TikTok is closed. Each time TikTok is put away,
 * the live streaks are read from TikTok's memory (nothing is asked from the server) and saved as a
 * plan with one alarm for the earliest reminder. The alarm is a broadcast to one of TikTok's own
 * receivers in its main process: Android starts TikTok for it if needed, the module loads with it,
 * and the hook on that receiver posts the reminder instead. Nothing is sent to anyone.
 */
final class StreakReminder {
    static final String ACTION = "com.golda.patchertiktok.STREAK_REMINDER";
    private static final String FILE = "tpx_streak_reminders.json";
    private static final String CHANNEL = "tiktokpatchxposed_streak_reminders";
    private static final int REQUEST = 0x7470_0101;
    private static final int NOTICE = 0x7470_1000;
    /** Receivers TikTok runs in its main process; the first one declared carries the alarm. */
    private static final String[] RECEIVERS = {
            "com.ss.android.ugc.aweme.lifecycle.LifecycleActiveReceiver",
            "com.ss.android.ugc.aweme.push.am.CrossProcReceiver",
            "com.ss.android.push.DefaultReceiver",
    };
    /** An alarm that rings while TikTok is on screen tries again this much later. */
    private static final long SHOWN_RETRY_MS = 15 * 60_000L;
    /** Alarms in Doze may ring a little early or late; one this close counts as due. */
    private static final long SLACK_MS = 60_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "tpx-streak-reminder");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Application app;
    private static volatile ClassLoader loader;
    private static volatile boolean shown;
    private static boolean lastEnabled;

    private StreakReminder() { }

    static void install(Application application, ClassLoader classLoader) {
        app = application;
        loader = classLoader;
        int receivers = 0;
        for (String name : RECEIVERS) {
            Class<?> type = Hooks.findClass(name, classLoader);
            if (type == null) continue;
            try {
                Hooks.findAndHook(type, "onReceive", Context.class, Intent.class, new Hooks.Hook() {
                    @Override protected void before(Hooks.Call param) {
                        Object intent = param.args[1];
                        if (!(intent instanceof Intent) || !ACTION.equals(((Intent) intent).getAction())) return;
                        // Ours: TikTok's receiver never sees it.
                        param.setResult(null);
                        Context context = param.args[0] instanceof Context ? (Context) param.args[0] : application;
                        Safe.run("streak reminder", () -> ring(context.getApplicationContext())).run();
                    }
                });
                receivers++;
            } catch (Throwable error) {
                RuntimeLog.log("streak reminder: " + name + " skipped, " + error.getClass().getSimpleName());
            }
        }
        if (receivers == 0) RuntimeLog.log("streak reminder receiver not found");
        lastEnabled = Prefs.on(Prefs.STREAK_REMINDER);
        Prefs.listen(() -> MAIN.post(Safe.run("streak reminder", StreakReminder::onSettingsChanged)));
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            private int started;

            @Override public void onActivityStarted(Activity activity) {
                if (started++ == 0) shown = true;
            }

            @Override public void onActivityStopped(Activity activity) {
                if (started > 0 && --started == 0) {
                    shown = false;
                    if (Prefs.on(Prefs.STREAK_REMINDER)) WORK.execute(Safe.run("streak reminder", StreakReminder::plan));
                }
            }

            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityResumed(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) { }
        });
    }

    private static void onSettingsChanged() {
        boolean now = Prefs.on(Prefs.STREAK_REMINDER);
        if (now == lastEnabled) return;
        lastEnabled = now;
        if (!now) WORK.execute(Safe.run("streak reminder", () -> clear(app)));
    }

    /** TikTok was put away: the plan is made again from the streaks as they are now. */
    private static void plan() {
        Application context = app;
        if (context == null || shown || !Prefs.on(Prefs.STREAK_REMINDER)) return;
        List<StreakApi.Ending> endings;
        try {
            StreakApi api = new StreakApi(loader);
            String account = api.account();
            List<?> items = api.items();
            if (account == null || items == null) return;
            endings = api.endings(items, account, System.currentTimeMillis());
        } catch (Throwable error) {
            // TikTok has not loaded its streaks this time; the plan from last time stays.
            RuntimeLog.log("streak reminder: streaks not read, " + error.getClass().getSimpleName());
            return;
        }
        List<AutoStreakManager.Partner> partners = new ArrayList<>();
        for (StreakApi.Ending ending : endings) partners.add(new AutoStreakManager.Partner(ending.conversation, ending.peer, ending.days));
        Map<String, StreakPeople.Person> people = partners.isEmpty() ? new HashMap<>() : StreakPeople.lookup(partners);
        Map<String, Boolean> notified = new HashMap<>();
        for (Entry entry : read(context)) notified.put(entry.key(), entry.notified);
        long now = System.currentTimeMillis();
        int hours = StreakReminderPlan.hours(Prefs.number(Prefs.STREAK_REMIND_HOURS));
        List<Entry> plan = new ArrayList<>();
        for (StreakApi.Ending ending : endings) {
            long at = StreakReminderPlan.remindAt(now, ending.fadesAt, ending.endsAt, hours);
            if (at < 0) continue;
            Entry entry = new Entry(ending.conversation, name(people.get(ending.peer)), ending.days, at, ending.endsAt, false);
            Boolean done = notified.get(entry.key());
            entry.notified = done != null && done;
            plan.add(entry);
        }
        write(context, plan);
        schedule(context, StreakReminderPlan.next(plan, now));
        RuntimeLog.log("streak reminder: " + endings.size() + " streaks, " + plan.size() + " planned");
    }

    /** The alarm rang: every reminder that is due now is posted, then the next alarm is set. */
    private static void ring(Context context) {
        if (!Prefs.on(Prefs.STREAK_REMINDER)) {
            clear(context);
            return;
        }
        long now = System.currentTimeMillis();
        if (shown) {
            // TikTok is open; leaving it makes a fresh plan, this is only in case that fails.
            schedule(context, now + SHOWN_RETRY_MS);
            return;
        }
        List<Entry> plan = read(context);
        java.text.DateFormat time = android.text.format.DateFormat.getTimeFormat(context);
        int posted = 0;
        for (Entry entry : plan) {
            if (!StreakReminderPlan.due(entry, now, SLACK_MS)) continue;
            String name = entry.name.isEmpty() ? I18n.get(S.STREAK_PREVIEW_NAME) : entry.name;
            Notices.post(context, CHANNEL, I18n.get(S.STREAK_REMINDER), NOTICE + (entry.conversation.hashCode() & 0xFFF),
                    android.R.drawable.ic_popup_reminder, String.format(I18n.get(S.STREAK_REMIND_TITLE), name),
                    String.format(I18n.get(S.STREAK_REMIND_TEXT), entry.days, time.format(new java.util.Date(entry.endsAt))),
                    Notices.launch(context));
            entry.notified = true;
            posted++;
        }
        write(context, plan);
        schedule(context, StreakReminderPlan.next(plan, now));
        RuntimeLog.log("streak reminder: rang, " + posted + " posted");
    }

    private static String name(StreakPeople.Person person) {
        if (person == null) return "";
        if (person.name != null) return person.name;
        return person.handle != null ? "@" + person.handle : "";
    }

    // ---- alarm -------------------------------------------------------------------------------

    private static void schedule(Context context, long when) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent ring = pending(context, false);
        if (alarms == null || ring == null) return;
        alarms.cancel(ring);
        if (when < 0) return;
        // Not exact: that needs a permission TikTok may lack, and a few minutes do not matter here.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, ring);
    }

    private static void clear(Context context) {
        if (context == null) return;
        PendingIntent ring = pending(context, true);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (ring != null && alarms != null) alarms.cancel(ring);
        for (Entry entry : read(context)) Notices.cancel(context, NOTICE + (entry.conversation.hashCode() & 0xFFF));
        File file = new File(context.getFilesDir(), FILE);
        if (file.isFile() && !file.delete()) RuntimeLog.log("streak reminder: plan not removed");
    }

    private static PendingIntent pending(Context context, boolean existingOnly) {
        ComponentName receiver = receiver(context);
        if (receiver == null) return null;
        Intent intent = new Intent(ACTION).setComponent(receiver);
        int flags = PendingIntent.FLAG_IMMUTABLE | (existingOnly ? PendingIntent.FLAG_NO_CREATE : PendingIntent.FLAG_UPDATE_CURRENT);
        return PendingIntent.getBroadcast(context, REQUEST, intent, flags);
    }

    /** The first of {@link #RECEIVERS} that TikTok declares in its main process. */
    private static ComponentName receiver(Context context) {
        PackageManager manager = context.getPackageManager();
        String main = context.getApplicationInfo().processName;
        for (String name : RECEIVERS) {
            ComponentName component = new ComponentName(context.getPackageName(), name);
            try {
                ActivityInfo info = manager.getReceiverInfo(component, 0);
                if (info.processName == null || info.processName.equals(main)) return component;
            } catch (PackageManager.NameNotFoundException ignored) {
                // Not in this TikTok version.
            }
        }
        RuntimeLog.log("streak reminder receiver not declared");
        return null;
    }

    // ---- plan file ---------------------------------------------------------------------------

    private static synchronized List<Entry> read(Context context) {
        List<Entry> plan = new ArrayList<>();
        File file = new File(context.getFilesDir(), FILE);
        if (!file.isFile()) return plan;
        try {
            JSONArray array = new JSONArray(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.optJSONObject(index);
                if (item == null || item.optString("c").isEmpty()) continue;
                plan.add(new Entry(item.optString("c"), item.optString("n"), item.optLong("d"), item.optLong("r"),
                        item.optLong("e"), item.optBoolean("s")));
            }
        } catch (Exception error) {
            RuntimeLog.log("streak reminder: plan not read, " + error.getClass().getSimpleName());
        }
        return plan;
    }

    private static synchronized void write(Context context, List<Entry> plan) {
        JSONArray array = new JSONArray();
        try {
            for (Entry entry : plan) {
                array.put(new JSONObject().put("c", entry.conversation).put("n", entry.name).put("d", entry.days)
                        .put("r", entry.remindAt).put("e", entry.endsAt).put("s", entry.notified));
            }
            File file = new File(context.getFilesDir(), FILE);
            File temp = new File(file.getPath() + ".tmp");
            Files.write(temp.toPath(), array.toString().getBytes(StandardCharsets.UTF_8));
            if (!temp.renameTo(file)) throw new java.io.IOException("not saved");
        } catch (Exception error) {
            RuntimeLog.log("streak reminder: plan not saved, " + error.getClass().getSimpleName());
        }
    }
}
