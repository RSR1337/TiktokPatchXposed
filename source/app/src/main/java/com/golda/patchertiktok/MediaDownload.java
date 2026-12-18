package com.golda.patchertiktok;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/** Background-only streaming into scoped storage; failed attempts remove their pending rows. */
final class MediaDownload {
    static final int PLACE_BY_TYPE = 0;
    static final int PLACE_DOWNLOAD = 1;
    static final int PLACE_DCIM = 2;

    interface Progress {
        void onProgress(long bytesRead, long totalBytes);
    }

    static final class CancelledException extends IOException {
        private static final long serialVersionUID = 1L;

        CancelledException() { super("Download cancelled"); }
    }

    static final class SaveResult {
        final boolean ok;
        final Uri uri;
        final String mime;
        final boolean cancelled;
        final boolean duplicate;
        final Uri location;

        static SaveResult duplicate(Uri previous) {
            return new SaveResult(true, previous, null, false, true);
        }

        SaveResult(boolean ok, Uri uri, String mime, boolean cancelled) {
            this(ok, uri, mime, cancelled, false);
        }

        private SaveResult(boolean ok, Uri uri, String mime, boolean cancelled, boolean duplicate) {
            this(ok, uri, mime, cancelled, duplicate, uri);
        }

        // A fallback file is valid, but should not prevent a later retry of the requested format.
        SaveResult fallback() {
            return new SaveResult(ok, uri, mime, cancelled, duplicate, null);
        }

        private SaveResult(boolean ok, Uri uri, String mime, boolean cancelled, boolean duplicate, Uri location) {
            this.ok = ok;
            this.location = location;
            this.duplicate = duplicate;
            this.uri = !duplicate && uri != null && "content".equals(uri.getScheme()) ? uri : null;
            this.mime = mime;
            this.cancelled = cancelled;
        }
    }

    static final class Target {
        final Uri collection;
        final String path;

        Target(Uri collection, String path) {
            this.collection = collection;
            this.path = path;
        }
    }

    private MediaDownload() { }

    static boolean save(Context context, DownloadModels.Item item, DownloadName.Info info, String batch, int index,
            int count, long now) {
        return saveWithResult(context, item, info, batch, index, count, now, null, null).ok;
    }

    static SaveResult saveWithResult(Context context, DownloadModels.Item item, DownloadName.Info info, String batch,
            int index, int count, long now, Progress progress, AtomicBoolean cancel) {
        return DownloadIndex.once(context, DownloadKey.item(item),
                () -> saveItem(context, item, info, batch, index, count, now, progress, cancel));
    }

    private static SaveResult saveItem(Context context, DownloadModels.Item item, DownloadName.Info info, String batch,
            int index, int count, long now, Progress progress, AtomicBoolean cancel) {
        for (String url : item.urls) {
            if (cancel != null && cancel.get()) return new SaveResult(false, null, null, true);
            try {
                return saveUrl(context, item, url, info, batch, index, count, now, progress, cancel);
            } catch (CancelledException cancelled) {
                return new SaveResult(false, null, null, true);
            } catch (Exception ignored) { }
        }
        return new SaveResult(false, null, null, cancel != null && cancel.get());
    }

    /** Downloads {@code item} into {@code destination} after validating container headers; null if all mirrors fail. */
    static DownloadFormat.Format fetchToFile(DownloadModels.Item item, File destination) {
        return fetchToFile(item, destination, null, null);
    }

    static DownloadFormat.Format fetchToFile(DownloadModels.Item item, File destination,
            Progress progress, AtomicBoolean cancel) {
        if (item == null || destination == null) return null;
        for (String url : item.urls) {
            if (cancel != null && cancel.get()) return null;
            try {
                DownloadFormat.Format format = downloadUrlToFile(item.kind, url, destination, progress, cancel);
                if (format != null) return format;
            } catch (CancelledException cancelled) {
                destination.delete();
                return null;
            } catch (Exception ignored) {
                destination.delete();
            }
        }
        return null;
    }

    /** Publishes an already-prepared local file into MediaStore (or legacy storage) with user naming/folder settings. */
    static boolean saveFile(Context context, File source, DownloadFormat.Kind kind, String mime, String extension,
            String quality, DownloadName.Info info, String batch, int index, int total, long now) {
        return saveFileWithResult(context, source, kind, mime, extension, quality, info, batch, index, total, now, null, null).ok;
    }

    static SaveResult saveFileWithResult(Context context, File source, DownloadFormat.Kind kind, String mime,
            String extension, String quality, DownloadName.Info info, String batch, int index, int total, long now,
            Progress progress, AtomicBoolean cancel) {
        if (context == null || source == null || !source.isFile() || source.length() <= 0) {
            return new SaveResult(false, null, null, false);
        }
        String name = DownloadName.file(Prefs.text(Prefs.DOWNLOAD_NAME), info, kind, quality, index,
                total, batch, extension, now, TimeZone.getDefault());
        Target target = target(kind, info, now);
        try {
            return writeToTarget(context, target, name, mime, output -> {
                try (InputStream input = new FileInputStream(source)) {
                    copy(input, output, source.length(), 2L << 30, progress, cancel);
                }
            });
        } catch (CancelledException cancelled) {
            return new SaveResult(false, null, null, true);
        } catch (Exception ignored) {
            return new SaveResult(false, null, null, false);
        }
    }

    /** Downloads raw bytes from {@code url} without container sniffing (e.g. encrypted chat media). */
    static boolean downloadRawToFile(DownloadFormat.Kind kind, String url, File destination,
            Progress progress, AtomicBoolean cancel) throws IOException {
        if (destination == null) return false;
        HttpURLConnection connection = open(url);
        try {
            long length = connection.getContentLengthLong();
            long limit = limitFor(kind);
            if (length > limit) throw new IOException("Media too large");
            try (InputStream input = new BufferedInputStream(connection.getInputStream(), 64 * 1024);
                 OutputStream output = new FileOutputStream(destination)) {
                copy(input, output, length, limit, progress, cancel);
            }
            return destination.isFile() && destination.length() > 0;
        } finally {
            disconnectQuietly(connection);
        }
    }

    /** Sniffs the container format of a local file by its leading magic bytes, or null if unrecognized. */
    static DownloadFormat.Format sniffFile(File file, DownloadFormat.Kind kind) {
        if (file == null || kind == null || !file.isFile() || file.length() <= 0) return null;
        byte[] head = new byte[32];
        try (InputStream input = new FileInputStream(file)) {
            int read = 0;
            while (read < head.length) {
                int n = input.read(head, read, head.length - read);
                if (n < 0) break;
                read += n;
            }
            return read > 0 ? DownloadFormat.detect(kind, head, read) : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static DownloadFormat.Format downloadUrlToFile(DownloadFormat.Kind kind, String url, File destination,
            Progress progress, AtomicBoolean cancel) throws IOException {
        HttpURLConnection connection = open(url);
        try {
            long length = connection.getContentLengthLong();
            long limit = limitFor(kind);
            if (length > limit) throw new IOException("Media too large");
            try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream(), 64 * 1024)) {
                DownloadFormat.Format format = sniffFormat(input, kind);
                if (format == null) throw new IOException("Unknown media container");
                try (OutputStream output = new FileOutputStream(destination)) {
                    copy(input, output, length, limit, progress, cancel);
                }
                return format;
            }
        } finally {
            disconnectQuietly(connection);
        }
    }

    private static SaveResult saveUrl(Context context, DownloadModels.Item item, String url,
            DownloadName.Info info, String batch, int index, int total, long now,
            Progress progress, AtomicBoolean cancel) throws IOException {
        DownloadFormat.Kind kind = item.kind;
        HttpURLConnection connection = open(url);
        try {
            long length = connection.getContentLengthLong();
            long limit = limitFor(kind);
            if (length > limit) throw new IOException("Media too large");
            try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream(), 64 * 1024)) {
                DownloadFormat.Format format = sniffFormat(input, kind);
                if (format == null) throw new IOException("Unknown media container");
                String name = DownloadName.file(Prefs.text(Prefs.DOWNLOAD_NAME), info, kind, quality(item), index,
                        total, batch, format.extension, now, TimeZone.getDefault());
                Target target = target(kind, info, now);
                return writeToTarget(context, target, name, format.mime,
                        output -> copy(input, output, length, limit, progress, cancel));
            }
        } finally {
            disconnectQuietly(connection);
        }
    }

    private interface StreamWriter {
        void write(OutputStream output) throws IOException;
    }

    private static SaveResult publishPending(Context context, Uri row, String mime, String digest) throws IOException {
        return DownloadIndex.publish(context, row, mime, digest, () -> {
            if (Build.VERSION.SDK_INT < 29) throw new IOException("Pending media unavailable");
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (context.getContentResolver().update(row, publish, null, null) != 1)
                throw new IOException("MediaStore publish failed");
        });
    }

    private static SaveResult writeToTarget(Context context, Target target, String name, String mime, StreamWriter writer)
            throws IOException {
        ContentResolver resolver = context.getContentResolver();
        MessageDigest hash = DownloadKey.digest();
        Uri row = null;
        File legacyFile = null;
        boolean published = false;
        try {
            SaveResult result;
            if (Build.VERSION.SDK_INT >= 29) {
                row = pending(resolver, target, name, mime);
                if (row == null) throw new IOException("MediaStore insert failed");
                try (OutputStream output = resolver.openOutputStream(row, "w")) {
                    if (output == null) throw new IOException("MediaStore stream unavailable");
                    writer.write(new DigestOutputStream(output, hash));
                }
                result = publishPending(context, row, mime, DownloadKey.hex(hash));
            } else {
                File dir = new File(Environment.getExternalStorageDirectory(), target.path);
                if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
                    throw new IOException("Storage directory unavailable");
                File file = uniqueFile(dir, name);
                if (!file.createNewFile()) throw new IOException("File already exists");
                legacyFile = file;
                try (OutputStream output = new FileOutputStream(file)) {
                    writer.write(new DigestOutputStream(output, hash));
                }
                result = DownloadIndex.publish(context, Uri.parse(file.toURI().toASCIIString()), mime,
                        DownloadKey.hex(hash),
                        () -> MediaScannerConnection.scanFile(context, new String[]{file.getAbsolutePath()},
                                new String[]{mime}, null));
            }
            published = !result.duplicate;
            return result;
        } finally {
            if (row != null && !published) {
                try { resolver.delete(row, null, null); } catch (RuntimeException ignored) { }
            }
            if (legacyFile != null && !published) legacyFile.delete();
        }
    }

    private static long limitFor(DownloadFormat.Kind kind) {
        return kind == DownloadFormat.Kind.PHOTO ? 64L << 20 : 2L << 30;
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        if (connection != null) {
            try { connection.disconnect(); } catch (RuntimeException ignored) { }
        }
    }

    private static DownloadFormat.Format sniffFormat(BufferedInputStream input, DownloadFormat.Kind kind)
            throws IOException {
        input.mark(64);
        byte[] head = new byte[64];
        int count = 0;
        while (count < head.length) {
            int read = input.read(head, count, head.length - count);
            if (read < 0) break;
            count += read;
        }
        input.reset();
        return DownloadFormat.detect(kind, head, count);
    }

    private static File uniqueFile(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int n = 1; n < 1000; n++) {
            File next = new File(dir, stem + '_' + n + ext);
            if (!next.exists()) return next;
        }
        return new File(dir, stem + '_' + System.currentTimeMillis() + ext);
    }

    static HttpURLConnection open(String address) throws IOException {
        String current = address;
        for (int hop = 0; hop <= 5; hop++) {
            if (!DownloadFormat.webUrl(current)) throw new IOException("Unsupported URL");
            HttpURLConnection connection = (HttpURLConnection) new URL(current).openConnection();
            boolean accepted = false;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(12_000);
                connection.setReadTimeout(20_000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_OK) {
                    accepted = true;
                    return connection;
                }
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308)
                    throw new IOException("HTTP " + status);
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("Redirect without location");
                current = new URL(new URL(current), location).toExternalForm();
            } finally {
                if (!accepted) connection.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static void copy(InputStream input, OutputStream output, long expected, long limit,
            Progress progress, AtomicBoolean cancel) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        long nextReport = 128L * 1024L;
        long deadline = SystemClock.elapsedRealtime() + 10 * 60_000;
        for (int read; (read = input.read(buffer)) >= 0;) {
            if (cancel != null && cancel.get()) throw new CancelledException();
            if (Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime() > deadline)
                throw new IOException("Download interrupted");
            total += read;
            if (total > limit) throw new IOException("Media too large");
            output.write(buffer, 0, read);
            if (progress != null && total >= nextReport) {
                progress.onProgress(total, expected);
                nextReport = total + 128L * 1024L;
            }
        }
        if (progress != null) progress.onProgress(total, expected);
        if (total == 0 || (expected >= 0 && total != expected)) throw new IOException("Incomplete media");
    }

    private static String quality(DownloadModels.Item item) {
        if (item.width <= 0 && item.height <= 0 || item.kind == DownloadFormat.Kind.AUDIO) return "";
        if (item.kind == DownloadFormat.Kind.PHOTO) return item.width > 0 && item.height > 0 ? item.width + "x" + item.height : "";
        return DownloadFormat.resolution(item.width, item.height);
    }

    static Target target(DownloadFormat.Kind kind, DownloadName.Info info, long now) {
        long place = Prefs.number(Prefs.DOWNLOAD_PLACE);
        String folder = DownloadName.folder(Prefs.text(Prefs.DOWNLOAD_FOLDER), info, now, TimeZone.getDefault());
        if (place == PLACE_DOWNLOAD) {
            Uri uri = Build.VERSION.SDK_INT >= 29
                    ? MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : null;
            return new Target(uri, Environment.DIRECTORY_DOWNLOADS + "/" + folder);
        }
        String base = place == PLACE_DCIM && kind != DownloadFormat.Kind.AUDIO ? Environment.DIRECTORY_DCIM : directory(kind);
        return new Target(collection(kind), base + "/" + folder);
    }

    static Uri pending(ContentResolver resolver, Target target, String name, String mime) {
        if (Build.VERSION.SDK_INT < 29) return null;
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, target.path);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return resolver.insert(target.collection, values);
    }

    static String directory(DownloadFormat.Kind kind) {
        if (kind == DownloadFormat.Kind.PHOTO) return Environment.DIRECTORY_PICTURES;
        if (kind == DownloadFormat.Kind.AUDIO) return Environment.DIRECTORY_MUSIC;
        return Environment.DIRECTORY_MOVIES;
    }

    private static Uri collection(DownloadFormat.Kind kind) {
        // Settings can still render the path example on Android 8.1 and 9.
        if (Build.VERSION.SDK_INT < 29) {
            if (kind == DownloadFormat.Kind.PHOTO) return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            if (kind == DownloadFormat.Kind.AUDIO) return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        }
        if (kind == DownloadFormat.Kind.PHOTO) return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        if (kind == DownloadFormat.Kind.AUDIO) return MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        return MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }
}
