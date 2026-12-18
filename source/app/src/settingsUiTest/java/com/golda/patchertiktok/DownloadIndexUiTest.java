package com.golda.patchertiktok;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import org.robolectric.Robolectric;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {27, 36})
public class DownloadIndexUiTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private final AtomicInteger publishes = new AtomicInteger();
    private final Context app = RuntimeEnvironment.getApplication();

    @After public void closeDatabase() { DownloadIndex.close(); }

    private File asset() throws IOException {
        File file = files.newFile();
        Files.write(file.toPath(), new byte[]{1, 2, 3});
        return file;
    }

    private MediaDownload.SaveResult save(File file) {
        try {
            return DownloadIndex.publish(app, Uri.parse(file.toURI().toASCIIString()), "image/png",
                    "bytes", publishes::incrementAndGet);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test public void skipBeforeTransferAcrossSourcesAndRedownloadMissingFile() throws Exception {
        File first = asset(), second = asset();
        assertFalse(DownloadIndex.once(app, "story", () -> save(first)).duplicate);
        DownloadIndex.close();
        assertTrue(DownloadIndex.once(app, "chat", () -> save(second)).duplicate);
        assertTrue(DownloadIndex.once(app, "chat", () -> { throw new AssertionError("network"); }).duplicate);
        assertEquals(1, publishes.get());
        assertTrue(first.delete());
        assertFalse(DownloadIndex.once(app, "chat", () -> save(second)).duplicate);
        assertEquals(2, publishes.get());
        Files.write(second.toPath(), new byte[]{1});
        assertFalse(save(asset()).duplicate);
    }

    @Test public void failedPublicationAndCancellationDoNotPoisonTheIndex() throws Exception {
        File file = asset();
        try {
            DownloadIndex.publish(app, Uri.parse(file.toURI().toASCIIString()), "image/png", "bytes", () -> { throw new IOException(); });
            fail();
        } catch (IOException expected) { }
        assertTrue(DownloadIndex.once(app, "photo",
                () -> new MediaDownload.SaveResult(false, null, null, true)).cancelled);
        assertFalse(DownloadIndex.once(app, "photo", () -> save(file)).duplicate);
        assertEquals(1, publishes.get());
    }

    @Test public void simultaneousPublicationsKeepOneFile() throws Exception {
        File a = asset(), b = asset();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MediaDownload.SaveResult> left = pool.submit(() -> save(a));
            Future<MediaDownload.SaveResult> right = pool.submit(() -> save(b));
            assertNotEquals(left.get().duplicate, right.get().duplicate);
            assertEquals(1, publishes.get());
        } finally {
            pool.shutdownNow();
        }
    }

    public static class Gallery extends ContentProvider {
        int rows, visible;
        boolean trashed;
        File directory;
        File file(Uri uri) { return new File(directory, uri.getLastPathSegment()); }
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return "image/png"; }
        @Override public Uri insert(Uri uri, ContentValues values) {
            return Uri.withAppendedPath(uri, String.valueOf(++rows));
        }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode));
        }
        @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
            MatrixCursor result = new MatrixCursor(projection);
            result.addRow(new Object[]{file(uri).length(), file(uri).lastModified(), trashed ? 1 : 0});
            return result;
        }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
            visible++;
            return 1;
        }
        @Override public int delete(Uri uri, String where, String[] args) {
            return file(uri).delete() ? 1 : 0;
        }
    }

    private MediaDownload.SaveResult photo(File source, String batch) {
        return MediaDownload.saveFileWithResult(app, source, DownloadFormat.Kind.PHOTO, "image/png",
                "png", "", new DownloadName.Info("author", "", batch, 0), batch, 1, 1, 1, null, null);
    }

    @Test @Config(sdk = 36)
    public void identicalBytesFromDifferentPostsDiscardOnlyPendingCopy() throws Exception {
        Gallery gallery = Robolectric.buildContentProvider(Gallery.class).create("media").get();
        gallery.directory = files.newFolder();
        MediaDownload.SaveResult original = photo(asset(), "story");
        assertTrue(original.ok);
        assertTrue(photo(asset(), "chat").duplicate);
        assertEquals(1, gallery.visible);
        assertEquals(1, gallery.directory.list().length);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(gallery.file(original.uri).toPath()));
        gallery.trashed = true;
        assertFalse(photo(asset(), "again").duplicate);
        assertEquals(2, gallery.visible);
    }
}
