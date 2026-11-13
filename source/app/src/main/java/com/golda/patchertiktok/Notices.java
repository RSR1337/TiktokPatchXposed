package com.golda.patchertiktok;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * The module's notifications. They are posted as TikTok's own, from inside its process, so
 * TikTok's notification permission and settings apply to them.
 */
final class Notices {
    /** With {@link SettingsEntry#OPEN_EXTRA}: the settings page to open, e.g. {@link #PAGE_FOLLOWERS}. */
    static final String PAGE_EXTRA = "com.golda.patchertiktok.PAGE";
    static final String PAGE_FOLLOWERS = "followers";

    private Notices() { }

    /** Runs inside TikTok, which holds its own POST_NOTIFICATIONS permission. */
    @SuppressLint("NotificationPermission")
    static void post(Context context, String channel, String channelName, int id, int icon, String title, String text,
            Intent open) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            manager.createNotificationChannel(new NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent tap = open == null ? null : PendingIntent.getActivity(context, id, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notification = new Notification.Builder(context, channel)
                    .setSmallIcon(icon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(tap)
                    .setAutoCancel(true)
                    .build();
            manager.notify(id, notification);
        } catch (RuntimeException error) {
            // Notifications may be off for TikTok; the log still records what happened.
            RuntimeLog.log("notice " + channel + " unavailable: " + error.getClass().getSimpleName());
        }
    }

    static void cancel(Context context, int id) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) manager.cancel(id);
        } catch (RuntimeException ignored) {
            // Nothing to take back.
        }
    }

    /** Opens TikTok as its launcher icon does. */
    static Intent launch(Context context) {
        return context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
    }

    /** Opens TikTok and, on its first screen, this module's settings at {@code page}. */
    static Intent settings(Context context, String page) {
        Intent launch = launch(context);
        if (launch == null) return null;
        // A distinct action makes Android deliver a new intent even if TikTok is already running.
        launch.setAction(SettingsEntry.OPEN_EXTRA).removeCategory(Intent.CATEGORY_LAUNCHER);
        launch.putExtra(SettingsEntry.OPEN_EXTRA, true);
        if (page != null) launch.putExtra(PAGE_EXTRA, page);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return launch;
    }
}
