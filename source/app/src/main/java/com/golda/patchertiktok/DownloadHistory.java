package com.golda.patchertiktok;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tracks recently downloaded TikTok post IDs on disk so the download sheet can mark posts the user
 * already saved. Follows the same compact binary ring + open-addressing set layout as {@link SeenVideos}.
 */
final class DownloadHistory {
    private static final int LIMIT = 5_000;
    private static final String FILE_NAME = "tpx_downloaded_ids";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(Safe.run("download history", task), "tpx-dl-history");
        thread.setDaemon(true);
        return thread;
    });
    private static final SeenIds SAVED = new SeenIds(LIMIT);

    private static volatile File file;
    private static volatile boolean loaded;
    private static int appended;

    private DownloadHistory() { }

    static void init(Context context) {
        if (context == null || file != null) return;
        File dir = context.getFilesDir();
        if (dir == null) return;
        file = new File(dir, FILE_NAME);
        IO.execute(Safe.run("download history", DownloadHistory::load));
    }

    static boolean contains(String aid) {
        long id = key(aid);
        if (id == 0) return false;
        if (!loaded) {
            if (file != null) IO.execute(Safe.run("download history", DownloadHistory::load));
            return false;
        }
        synchronized (SAVED) {
            return SAVED.contains(id);
        }
    }

    static void record(String aid) {
        long id = key(aid);
        if (id == 0) return;
        synchronized (SAVED) {
            if (!SAVED.add(id)) return;
        }
        IO.execute(Safe.run("download history", () -> {
            load();
            synchronized (SAVED) {
                SAVED.add(id);
            }
            append(id);
        }));
    }

    static long key(String aid) {
        if (aid == null || aid.isEmpty()) return 0;
        try {
            long numeric = Long.parseLong(aid);
            if (numeric != 0) return numeric;
        } catch (NumberFormatException ignored) { }
        long hash = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < aid.length(); i++) {
            hash = (hash * 31L) ^ aid.charAt(i);
        }
        return hash == 0 ? 1L : hash;
    }

    private static void load() {
        File target = file;
        if (loaded || target == null) return;
        synchronized (SAVED) {
            if (loaded) return;
            if (target.isFile()) {
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(target)))) {
                    while (true) SAVED.add(in.readLong());
                } catch (EOFException ignored) {
                } catch (Exception error) {
                    RuntimeLog.log("download history read failed: " + error.getClass().getSimpleName());
                }
            }
            appended = 0;
            loaded = true;
        }
    }

    private static void append(long id) {
        File target = file;
        if (target == null) return;
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(target, true))) {
            out.writeLong(id);
        } catch (Exception error) {
            return;
        }
        if (++appended > LIMIT / 4) compact(target);
    }

    private static void compact(File target) {
        long[] ids;
        synchronized (SAVED) {
            ids = SAVED.toArray();
        }
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            for (long id : ids) out.writeLong(id);
            out.flush();
            if (tmp.renameTo(target)) appended = 0;
            else tmp.delete();
        } catch (Exception ignored) {
            tmp.delete();
        }
    }
}
