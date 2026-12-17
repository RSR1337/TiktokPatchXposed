package com.golda.patchertiktok;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Progress, cancellation, and completion/share notifications for downloads running inside TikTok's
 * process. Uses system {@code android.R.drawable} icons because Xposed hooks run inside the host app.
 */
final class DownloadNotice {
    private static final String CHANNEL_ID = "tiktokpatchxposed_downloads";
    // Older Android versions lack RECEIVER_NOT_EXPORTED. Scope cancellation to this process's downloads.
    private static final String ACTION_CANCEL = "com.golda.patchertiktok.CANCEL_DOWNLOAD." + java.util.UUID.randomUUID();
    private static final String EXTRA_ID = "download_id";
    private static final int SHARE_REQUEST_OFFSET = 10_000;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(0x4400);
    private static final ConcurrentHashMap<Integer, AtomicBoolean> TOKENS = new ConcurrentHashMap<>();
    private static volatile boolean channelCreated;
    private static volatile boolean receiverRegistered;

    static final class Session {
        final int id;
        final Context context;
        final String label;
        final AtomicBoolean cancelled;
        private long lastUpdateMs;
        private int lastPercent = -1;

        Session(int id, Context context, String label, AtomicBoolean cancelled) {
            this.id = id;
            this.context = context;
            this.label = label;
            this.cancelled = cancelled;
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        void progress(int percent, String detail) {
            if (cancelled.get()) return;
            long now = SystemClock.elapsedRealtime();
            int clamped = percent < 0 ? -1 : Math.min(100, percent);
            if (clamped >= 0 && clamped == lastPercent && now - lastUpdateMs < 500L) return;
            if (lastUpdateMs > 0 && now - lastUpdateMs < 250L && clamped < 100) return;
            lastUpdateMs = now;
            lastPercent = clamped;
            postProgress(context, id, label, detail, clamped);
        }

        void finishSuccess(String title, String text, Uri shareUri, String mime) {
            TOKENS.remove(id);
            postResult(context, id, android.R.drawable.stat_sys_download_done, title, text, shareUri, mime);
        }

        void finishCancelled(String title, String text) {
            TOKENS.remove(id);
            postResult(context, id, android.R.drawable.stat_notify_error, title, text, null, null);
        }

        void finishFailed(String title, String text) {
            TOKENS.remove(id);
            postResult(context, id, android.R.drawable.stat_notify_error, title, text, null, null);
        }
    }

    private DownloadNotice() { }

    static Session start(Context context, String label, String initialDetail) {
        Context app = context.getApplicationContext();
        ensureSetup(app);
        int id = NEXT_ID.getAndIncrement();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        TOKENS.put(id, cancelled);
        postProgress(app, id, label, initialDetail, -1);
        return new Session(id, app, label, cancelled);
    }

    private static void ensureSetup(Context app) {
        if (!channelCreated) {
            try {
                NotificationManager manager = app.getSystemService(NotificationManager.class);
                if (manager != null) {
                    manager.createNotificationChannel(new NotificationChannel(
                            CHANNEL_ID, I18n.get(I18n.S.DL_PROGRESS_CHANNEL), NotificationManager.IMPORTANCE_LOW));
                    channelCreated = true;
                }
            } catch (RuntimeException ignored) { }
        }
        if (!receiverRegistered) {
            synchronized (DownloadNotice.class) {
                if (!receiverRegistered) {
                    try {
                        BroadcastReceiver receiver = new BroadcastReceiver() {
                            @Override public void onReceive(Context ctx, Intent intent) {
                                int id = intent.getIntExtra(EXTRA_ID, -1);
                                AtomicBoolean token = TOKENS.get(id);
                                if (token != null) token.set(true);
                            }
                        };
                        IntentFilter filter = new IntentFilter(ACTION_CANCEL);
                        int flags = Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_NOT_EXPORTED : 0;
                        app.registerReceiver(receiver, filter, flags);
                        receiverRegistered = true;
                    } catch (RuntimeException ignored) { }
                }
            }
        }
    }

    @SuppressLint("NotificationPermission")
    private static void postProgress(Context context, int id, String title, String detail, int percent) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            Intent cancelIntent = new Intent(ACTION_CANCEL)
                    .setPackage(context.getPackageName())
                    .putExtra(EXTRA_ID, id);
            PendingIntent cancelPending = PendingIntent.getBroadcast(context, id, cancelIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Action cancelAction = new Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                    I18n.get(I18n.S.DL_CANCEL_ACTION),
                    cancelPending).build();
            Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(title)
                    .setContentText(detail == null ? "" : detail)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .addAction(cancelAction);
            if (percent < 0) {
                builder.setProgress(100, 0, true);
            } else {
                builder.setProgress(100, percent, false);
            }
            manager.notify(id, builder.build());
        } catch (RuntimeException ignored) { }
    }

    @SuppressLint("NotificationPermission")
    private static void postResult(Context context, int id, int icon, String title, String text,
            Uri shareUri, String mime) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(icon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .setAutoCancel(true);
            if (shareUri != null && mime != null && !mime.isEmpty()) {
                Intent view = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(shareUri, mime)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                PendingIntent tap = PendingIntent.getActivity(context, id, view,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                builder.setContentIntent(tap);

                Intent share = new Intent(Intent.ACTION_SEND)
                        .setType(mime)
                        .putExtra(Intent.EXTRA_STREAM, shareUri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                share.setClipData(ClipData.newRawUri("", shareUri));
                Intent chooser = Intent.createChooser(share, I18n.get(I18n.S.DL_SHARE_ACTION))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                PendingIntent sharePending = PendingIntent.getActivity(context, id + SHARE_REQUEST_OFFSET,
                        chooser, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                builder.addAction(new Notification.Action.Builder(
                        Icon.createWithResource(context, android.R.drawable.ic_menu_share),
                        I18n.get(I18n.S.DL_SHARE_ACTION),
                        sharePending).build());
            }
            manager.notify(id, builder.build());
        } catch (RuntimeException ignored) { }
    }
}
