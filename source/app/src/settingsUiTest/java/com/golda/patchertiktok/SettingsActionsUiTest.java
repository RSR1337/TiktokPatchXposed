package com.golda.patchertiktok;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.golda.patchertiktok.I18n.S;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Exercise the real settings pages with local data. Never tap the repost counting/removal row. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {27, 35, 36}, qualifiers = "ru-rRU-w360dp-h800dp-notnight-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SettingsActionsUiTest {
    private static final S[] OPTIONS = {S.DOUBLE_TAP_LIKE, S.DOUBLE_TAP_COMMENTS, S.DOUBLE_TAP_NONE};
    private ActivityController<ModSettingsActivity> controller;
    private ModSettingsActivity activity;
    private View decor;
    private SharedPreferences store;

    // Robolectric replaces the application between cases while Prefs retains its process cache.
    private static void detachStore() throws Exception {
        Field field = Prefs.class.getDeclaredField("preferences");
        field.setAccessible(true);
        field.set(null, null);
    }

    @Before public void setup() throws Exception {
        detachStore();
        store = RuntimeEnvironment.getApplication().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
        assertTrue(store.edit().clear().commit());
        controller = Robolectric.buildActivity(ModSettingsActivity.class);
        activity = controller.get();
        activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.setup();
        decor = activity.getWindow().getDecorView();
        settle();
        if (!"preview".equals(BuildConfig.BUILD_TYPE)) {
            tap(S.MODE_ALL);
            assertFalse(Prefs.on(Prefs.SETTINGS_SIMPLE));
            assertTrue(label(S.MODE_ALL).isSelected());
        }
        assertNotNull(label(S.SECTION_PLAYBACK));
        assertNotNull(label(S.ACCOUNT_TOOLS));
        assertFalse(Prefs.restartPending());
    }

    @After public void close() throws Exception {
        if (controller != null) controller.close();
        if (Prefs.loaded()) Prefs.reset();
        detachStore();
    }

    private static void settle() {
        shadowOf(Looper.getMainLooper()).idleFor(420, TimeUnit.MILLISECONDS);
    }

    private static View find(View view, Predicate<View> match) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        if (match.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View result = find(group.getChildAt(i), match);
                if (result != null) return result;
            }
        }
        return null;
    }

    private TextView label(S key) {
        String text = I18n.get(key);
        return (TextView) find(decor, v -> v instanceof TextView && text.contentEquals(((TextView) v).getText()));
    }

    private View row(S key) {
        View target = label(key);
        assertNotNull("Missing " + key, target);
        while (!target.isClickable() && target.getParent() instanceof View) target = (View) target.getParent();
        assertTrue("No action for " + key, target.isClickable() && target.isEnabled());
        return target;
    }

    private void tap(S key) {
        assertNotSame("Repost scanning must not start", S.REPOST_PURGE, key);
        View target = row(key);
        assertNotSame(S.REPOST_PURGE, target.getTag());
        assertTrue(key.name(), target.performClick());
        settle();
    }

    private void back() {
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        settle();
        assertFalse(activity.isFinishing());
    }

    @Test public void canceledBackKeepsThePageAndNextBackPopsExactlyOnce() {
        tap(S.SECTION_PLAYBACK);
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        activity.dispatchKeyEvent(KeyEvent.changeFlags(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK),
                KeyEvent.FLAG_CANCELED));
        settle();
        assertNotNull(label(S.EXTRA_GESTURES));
        back();
        assertNull(label(S.EXTRA_GESTURES));
        assertNotNull(label(S.SECTION_PLAYBACK));
    }

    @Test public void backClosesAnOpenSheetBeforeLeavingThePage() {
        tap(S.SECTION_PLAYBACK);
        tap(S.DOUBLE_TAP_ACTION);
        assertNotNull(label(S.DOUBLE_TAP_NONE));
        back();
        assertNull(label(S.DOUBLE_TAP_NONE));
        assertNotNull(label(S.EXTRA_GESTURES));
    }

    @Test public void colorPickerUpdatesOnTouchAndDragAndCommitsOnLift() {
        ColorPanel panel = new ColorPanel(activity);
        new android.widget.FrameLayout(activity).addView(panel);
        panel.layout(0, 0, 400, 360);
        java.util.List<Integer> colors = new java.util.ArrayList<>();
        java.util.List<Boolean> done = new java.util.ArrayList<>();
        panel.setListener((color, complete) -> {
            colors.add(color);
            done.add(complete);
        });
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(0, 10, action, action == MotionEvent.ACTION_DOWN ? 50 : 300, 100, 0);
            try {
                assertTrue(panel.onTouchEvent(event));
            } finally {
                event.recycle();
            }
        }
        assertEquals(java.util.Arrays.asList(false, false, true), done);
        assertNotEquals(colors.get(0), colors.get(1));
        assertEquals(colors.get(1), colors.get(2));
    }

    @Test public void iconsRespectBoundsAndAlphaAndRestoreCanvas() {
        Bitmap bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        for (android.graphics.drawable.Drawable icon : new android.graphics.drawable.Drawable[]{
                new Glyph(Glyph.Kind.CHECK, 0xff00ff00, 48), new FlagDot("A", 48)}) {
            icon.setBounds(24, 24, 72, 72);
            int count = canvas.getSaveCount();
            icon.draw(canvas);
            assertEquals(count, canvas.getSaveCount());
            assertEquals(new Rect(0, 0, 96, 96), canvas.getClipBounds());
            boolean visible = false;
            for (int y = 0; y < 96; y++) for (int x = 0; x < 96; x++) {
                if (bitmap.getPixel(x, y) == 0) continue;
                assertTrue(icon.getBounds().contains(x, y));
                visible = true;
            }
            assertTrue(visible);
            bitmap.eraseColor(0);
            icon.setAlpha(0);
            icon.draw(canvas);
            assertTrue(bitmap.sameAs(Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)));
        }
    }

    @Test public void messageLabelKeepsTheTimeGrayAndOnlyMarksUnsentTextRed() {
        android.widget.FrameLayout row = new android.widget.FrameLayout(activity);
        View bubble = new View(activity);
        row.addView(bubble);
        row.layout(0, 0, 500, 120);
        bubble.layout(240, 0, 490, 70);
        MessageTime.Label label = new MessageTime.Label(row);
        label.setBounds(0, 0, 500, 120);
        label.setText("12:34 · unsent", "unsent");
        Bitmap bitmap = Bitmap.createBitmap(500, 120, Bitmap.Config.ARGB_8888);
        label.draw(new Canvas(bitmap));
        int gray = 0, red = 0;
        for (int y = 0; y < 120; y++) for (int x = 0; x < 500; x++) {
            int pixel = bitmap.getPixel(x, y);
            if (pixel != 0) assertTrue(x >= 240 && x < 490 && y > 70);
            if (pixel == 0xff8a8b91) gray++;
            if (pixel == 0xffe53935) red++;
        }
        assertTrue(gray > 0 && red > 0);
        assertEquals(0xff8a8b91, label.getPaint().getColor());
    }

    private static void checked(View target, boolean expected, String kind) {
        AccessibilityNodeInfo info = target.createAccessibilityNodeInfo();
        assertEquals(kind, info.getClassName().toString());
        assertTrue(info.isCheckable());
        assertEquals(expected ? AccessibilityNodeInfoCompat.CHECKED_STATE_TRUE : AccessibilityNodeInfoCompat.CHECKED_STATE_FALSE,
                AccessibilityNodeInfoCompat.wrap(info).getChecked());
    }

    private void capture(String name) throws Exception {
        File dir = new File(System.getProperty("preview.screens", "build/reports/settings-ui"));
        assertTrue(dir.isDirectory() || dir.mkdirs());
        Bitmap frame = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            decor.draw(new Canvas(frame));
            File output = new File(dir, name + "-api" + Build.VERSION.SDK_INT + ".png");
            try (FileOutputStream stream = new FileOutputStream(output)) {
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, stream));
            }
        } finally {
            frame.recycle();
        }
    }

    private void current(S label, String action) {
        TextView value = (TextView) find(decor, v -> Prefs.DOUBLE_TAP_ACTION.equals(v.getTag()));
        assertNotNull(value);
        assertEquals(I18n.get(label), value.getText().toString());
        assertEquals(action, Prefs.doubleTapAction());
        assertFalse(Prefs.restartPending());
        assertNull(label(S.RESTART));
        assertFalse(Prefs.switches().containsKey(Prefs.DOUBLE_TAP_ACTION));
        assertFalse(Prefs.switches().containsKey(Prefs.NO_DOUBLE_TAP_LIKE));
    }

    private void options(S selected) {
        for (S key : OPTIONS) {
            View option = find(decor, v -> v.getTag() == key);
            assertNotNull(key.name(), option);
            assertTrue(option.isClickable());
            assertEquals(key == selected, option.isSelected());
            checked(option, key == selected, "android.widget.RadioButton");
            assertEquals(I18n.get(key), option.getContentDescription().toString());
            Rect visible = new Rect();
            assertTrue(key.name(), option.getGlobalVisibleRect(visible));
            assertEquals(key.name(), option.getHeight(), visible.height());
        }
    }

    private void choose(S option, String action) {
        View target = find(decor, v -> v.getTag() == option);
        assertNotNull(option.name(), target);
        assertTrue(target.performClick());
        settle();
        assertNull(find(decor, v -> v.getTag() == option));
        current(option, action);
        assertEquals(action, store.getString(Prefs.DOUBLE_TAP_ACTION, null));
    }

    private void inspectPages(String suffix) throws Exception {
        tap(S.SECTION_PLAYBACK);
        assertNull(label(S.NO_DOUBLE_TAP_LIKE));
        assertNotNull(label(S.DOUBLE_TAP_SEEK));
        assertNotNull(label(S.SMART_FILL));
        current(S.DOUBLE_TAP_LIKE, "like");
        tap(S.DOUBLE_TAP_ACTION);
        options(S.DOUBLE_TAP_LIKE);
        choose(S.DOUBLE_TAP_COMMENTS, "comments");
        capture("actions-playback-ru" + suffix);
        tap(S.DOUBLE_TAP_ACTION);
        options(S.DOUBLE_TAP_COMMENTS);
        capture("actions-tap-ru" + suffix);
        back();
        current(S.DOUBLE_TAP_COMMENTS, "comments");
        back();
        tap(S.SECTION_PLAYBACK);
        current(S.DOUBLE_TAP_COMMENTS, "comments");
        tap(S.DOUBLE_TAP_ACTION);
        options(S.DOUBLE_TAP_COMMENTS);
        choose(S.DOUBLE_TAP_NONE, "none");
        tap(S.DOUBLE_TAP_ACTION);
        options(S.DOUBLE_TAP_NONE);
        choose(S.DOUBLE_TAP_LIKE, "like");
        back();
        tap(S.ACCOUNT_TOOLS);
        assertNotNull(label(S.FOLLOWERS_CHECK));
        assertNotNull(label(S.LIKES_PURGE));
        assertNotNull(label(S.FAVORITES_PURGE));
        assertNotNull(label(S.COMMENT_REPOSTS));
        assertNotNull(label(S.SELF_REPOST));
        View purge = row(S.REPOST_PURGE);
        assertSame(S.REPOST_PURGE, purge.getTag());
        assertNotNull(label(S.REPOST_PURGE_HINT));
        assertNull(label(S.REPOST_PURGE_COUNTING));
        capture("actions-account-ru" + suffix);
        isolated(S.BLOCK_HOLD_REPOST, Prefs.BLOCK_HOLD_REPOST);
        assertNull(label(S.REPOST_PURGE_COUNTING));
        back();
        tap(S.MORE);
        assertNotNull(label(S.VERSION));
        assertNull(label(S.REPOST_PURGE));
        assertNull(find(decor, v -> v.getTag() == S.REPOST_PURGE));
        assertNull(label(S.REPOST_PURGE_COUNTING));
    }

    @Test public void unavailableClipboardDoesNotReportSuccessOrPreventPasting() {
        Context unavailable = new ContextWrapper(activity) {
            @Override public Object getSystemService(String name) {
                if (Context.CLIPBOARD_SERVICE.equals(name)) throw new SecurityException("clipboard denied");
                return super.getSystemService(name);
            }
        };
        assertFalse(ClipboardText.copy(unavailable, "report", "sample"));
        assertNull(ClipboardText.read(unavailable));
        LiveRecord.copyLink(unavailable, "sample");
        settle();
        assertEquals(I18n.get(S.COPY_FAILED), ShadowToast.getTextOfLatestToast());
        LiveRecord.copyLink(activity, "live");
        settle();
        assertEquals(I18n.get(S.LIVE_REC_COPIED), ShadowToast.getTextOfLatestToast());
        assertEquals("live", ClipboardText.read(activity).toString());
        assertTrue(ClipboardText.copy(activity, "settings", "sample"));
        assertEquals("sample", ClipboardText.read(activity).toString());
    }

    @Test public void fontReadAndFormatFailuresLeaveNoTemporaryCopy() throws Exception {
        File file = new File(activity.getCacheDir(), "input-font.ttf");
        assertEquals(S.FONT_READ_FAILED, FontSwap.importFont(activity, Uri.fromFile(file)));
        java.nio.file.Files.write(file.toPath(), new byte[]{1, 2, 3, 4});
        assertEquals(S.FONT_FAILED, FontSwap.importFont(activity, Uri.fromFile(file)));
        assertArrayEquals(new String[0], FontSwap.file(activity).getParentFile().list());
    }

    private int saveFile(S action, String mime, String name) {
        tap(action);
        tap(S.BACKUP_SAVE_FILE);
        var picker = shadowOf(activity).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.getAction());
        assertEquals(mime, picker.intent.getType());
        assertEquals(name, picker.intent.getStringExtra(Intent.EXTRA_TITLE));
        return picker.requestCode;
    }

    @Test public void failedFileOperationsReportTheActionAndCancellationIsSilent() throws Exception {
        tap(S.MORE);
        int saveSettings = saveFile(S.BACKUP_EXPORT, "application/json", "TiktokPatchXposed-settings.json");
        int count = ShadowToast.shownToastCount();
        activity.onActivityResult(saveSettings, android.app.Activity.RESULT_CANCELED, null);
        assertEquals(count, ShadowToast.shownToastCount());
        activity.onActivityResult(saveSettings, android.app.Activity.RESULT_OK, null);
        assertEquals(I18n.get(S.FILE_PICKER_FAILED), ShadowToast.getTextOfLatestToast());

        // A directory cannot be used as the destination file.
        Uri directory = Uri.fromFile(activity.getCacheDir());
        fileResult(saveSettings, directory, S.BACKUP_SAVE_FAILED);
        int saveReport = saveFile(S.BUG_REPORT, "text/plain", "TiktokPatchXposed-report.txt");
        fileResult(saveReport, directory, S.REPORT_SAVE_FAILED);

        tap(S.BACKUP_IMPORT);
        tap(S.BACKUP_OPEN_FILE);
        int open = shadowOf(activity).getNextStartedActivityForResult().requestCode;
        File backup = new File(activity.getCacheDir(), "test-settings.json");
        fileResult(open, Uri.fromFile(backup), S.BACKUP_READ_FAILED);
        java.nio.file.Files.write(backup.toPath(), new byte[0]);
        fileResult(open, Uri.fromFile(backup), S.BACKUP_INVALID);
        java.nio.file.Files.write(backup.toPath(), new byte[(1 << 20) + 1]);
        fileResult(open, Uri.fromFile(backup), S.BACKUP_TOO_LARGE);
    }

    private void fileResult(int request, Uri uri, S expected) throws InterruptedException {
        int count = ShadowToast.shownToastCount();
        activity.onActivityResult(request, android.app.Activity.RESULT_OK, new Intent().setData(uri));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (ShadowToast.shownToastCount() == count && System.nanoTime() < deadline) {
            Thread.sleep(10);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals(I18n.get(expected), ShadowToast.getTextOfLatestToast());
    }

    @Test public void choicesPersistAndAccountToolsAreSeparateInLightMode() throws Exception {
        inspectPages("");
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h640dp-night-mdpi")
    public void compactDarkSheetShowsAllOptionsAndKeepsTheSameActions() throws Exception {
        inspectPages("-dark");
    }

    private void isolated(S title, String key) {
        Map<String, Boolean> before = Prefs.switches();
        boolean was = Prefs.on(key);
        assertFalse(Prefs.restartPending());
        checked(row(title), was, "android.widget.Switch");
        tap(title);
        checked(row(title), !was, "android.widget.Switch");
        assertEquals(key, !was, store.getBoolean(key, was));
        Map<String, Boolean> expected = new HashMap<>(before);
        expected.put(key, !was);
        assertEquals(key, expected, Prefs.switches());
        assertTrue(key, Prefs.restartPending());
        assertNotNull(label(S.RESTART));
        tap(title);
        checked(row(title), was, "android.widget.Switch");
        assertEquals(key, before, Prefs.switches());
        assertFalse(key, Prefs.restartPending());
    }

    @Test public void theSeparateTripleSpeedSwitchKeepsTheCustomSpeedList() {
        Prefs.setText(Prefs.SPEEDS, "0.5 1 1.5 2");
        tap(S.SECTION_PLAYBACK);
        assertNotNull(label(S.SPEEDS));
        isolated(S.SPEED_3X, Prefs.SPEED_3X);
        assertEquals("0.5 1 1.5 2", Prefs.text(Prefs.SPEEDS));
        assertEquals("0.5 1 1.5 2", store.getString(Prefs.SPEEDS, null));
    }

    @Test public void allEightFormerExtrasHaveIndependentRowsInTheirOwnSections() {
        assertFalse(Prefs.switches().containsKey(Prefs.EXTRA_FEATURES));
        assertEquals(8, Prefs.EXTRA_GROUPS.length);
        tap(S.SECTION_PLAYBACK);
        isolated(S.EXTRA_GESTURES, Prefs.EXTRA_GESTURES);
        isolated(S.EXTRA_AUTO_SCROLL, Prefs.EXTRA_AUTO_SCROLL);
        isolated(S.EXTRA_BACKGROUND_PLAY, Prefs.EXTRA_BACKGROUND_PLAY);
        isolated(S.EXTRA_FEED_DATE, Prefs.EXTRA_FEED_DATE);
        back();
        tap(S.SECTION_INTERFACE);
        isolated(S.EXTRA_CHAT_ARCHIVE, Prefs.EXTRA_CHAT_ARCHIVE);
        back();
        tap(S.SECTION_SOCIAL);
        isolated(S.EXTRA_FAVORITES, Prefs.EXTRA_FAVORITES);
        isolated(S.EXTRA_COMMENT_MEDIA, Prefs.EXTRA_COMMENT_MEDIA);
        isolated(S.EXTRA_COMMENT_TOOLS, Prefs.EXTRA_COMMENT_TOOLS);
        assertNull(label(S.SELF_REPOST));
        assertNull(label(S.COMMENT_REPOSTS));
    }
}
