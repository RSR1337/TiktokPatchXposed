package com.golda.patchertiktok;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.function.Supplier;

/** Private to TikTok. Only hashes and the location of successfully published files are indexed. */
final class DownloadIndex {
    private static SQLiteDatabase database;

    private DownloadIndex() { }

    static synchronized void close() {
        if (database != null) database.close();
        database = null;
    }

    private static SQLiteDatabase db(Context context) {
        if (database == null || !database.isOpen()) {
            File file = new File(context.getNoBackupFilesDir(), "tpx-downloads.db");
            SQLiteDatabase opened = SQLiteDatabase.openOrCreateDatabase(file, null);
            try {
                opened.execSQL("CREATE TABLE IF NOT EXISTS saved (key TEXT PRIMARY KEY, uri TEXT NOT NULL,"
                        + " size INTEGER NOT NULL, modified INTEGER NOT NULL)");
                database = opened;
            } catch (RuntimeException error) {
                opened.close();
                throw error;
            }
        }
        return database;
    }

    // The download worker is serial. Never hold the publication lock while fetching or encoding.
    static MediaDownload.SaveResult once(Context context, String request, Supplier<MediaDownload.SaveResult> work) {
        if (request == null) return work.get();
        String key = "request:" + request;
        Uri previous = find(context, key);
        if (previous != null) return MediaDownload.SaveResult.duplicate(previous);
        MediaDownload.SaveResult result = work.get();
        if (result.ok && !result.cancelled && result.location != null) remember(context, key, result.location);
        return result;
    }

    interface Publisher { void publish() throws IOException; }

    /** Serialize the final check and publication for concurrent saves. */
    static synchronized MediaDownload.SaveResult publish(Context context, Uri location, String mime,
            String digest, Publisher publisher) throws IOException {
        Uri previous = find(context, digest);
        if (previous != null) return MediaDownload.SaveResult.duplicate(previous);
        publisher.publish();
        remember(context, digest, location);
        return new MediaDownload.SaveResult(true, location, mime, false);
    }

    private static synchronized Uri find(Context context, String key) {
        try {
            SQLiteDatabase store = db(context);
            try (Cursor cursor = store.rawQuery("SELECT uri,size,modified FROM saved WHERE key=?", new String[]{key})) {
                if (!cursor.moveToFirst()) return null;
                Uri uri = Uri.parse(cursor.getString(0));
                Stamp file = stamp(context, uri);
                if (file != null && file.bytes == cursor.getLong(1) && file.modified == cursor.getLong(2)) return uri;
            }
            store.delete("saved", "key=?", new String[]{key});
        } catch (RuntimeException unavailable) {
            // If the index cannot be read, allow the download instead of blocking it.
        }
        return null;
    }

    private static final class Stamp {
        final long bytes, modified;

        Stamp(long bytes, long modified) {
            this.bytes = bytes;
            this.modified = modified;
        }
    }

    private static Stamp stamp(Context context, Uri uri) {
        try {
            if ("file".equals(uri.getScheme())) {
                File file = new File(URI.create(uri.toString()));
                return file.isFile() && file.canRead() ? new Stamp(file.length(), file.lastModified()) : null;
            }
            String[] columns = Build.VERSION.SDK_INT >= 30
                    ? new String[]{MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
                            MediaStore.MediaColumns.IS_TRASHED}
                    : new String[]{MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED};
            try (Cursor c = context.getContentResolver().query(uri, columns, null, null, null)) {
                if (c == null || !c.moveToFirst() || (columns.length == 3 && c.getInt(2) != 0)) return null;
                try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
                    if (fd == null) return null;
                    long size = fd.getStatSize();
                    return new Stamp(size > 0 ? size : c.getLong(0), c.getLong(1));
                }
            }
        } catch (Exception missing) {
            return null;
        }
    }

    private static synchronized void remember(Context context, String key, Uri uri) {
        try {
            Stamp file = stamp(context, uri);
            if (file != null && file.bytes > 0) db(context).execSQL("INSERT OR REPLACE INTO saved VALUES (?,?,?,?)",
                    new Object[]{key, uri.toString(), file.bytes, file.modified});
        } catch (RuntimeException unavailable) {
            // A published file is still a success if the index is unavailable.
        }
    }
}
