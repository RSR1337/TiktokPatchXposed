package com.golda.patchertiktok;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {35, 36}, qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LiveRecordButtonUiTest {
    private static LiveRecord.RecordButton button() {
        LiveRecord.RecordButton view = new LiveRecord.RecordButton(RuntimeEnvironment.getApplication());
        FrameLayout room = new FrameLayout(view.getContext());
        room.addView(view, FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        room.layout(0, 0, 1080, 1920);
        view.showTime(null, false);
        return view;
    }

    private static Bitmap icon(LiveRecord.RecordButton view) {
        Drawable mark = view.getCompoundDrawables()[0];
        Bitmap image = Bitmap.createBitmap(mark.getBounds().width(), mark.getBounds().height(), Bitmap.Config.ARGB_8888);
        mark.draw(new Canvas(image));
        return image;
    }

    @Test public void recordStopAndSaveHaveDistinctMarksAndStableTimerWidth() {
        LiveRecord.RecordButton view = button();
        view.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        view.measure(0, 0);
        assertEquals("REC", view.getText().toString());
        assertEquals(I18n.get(I18n.S.LIVE_REC_TITLE), view.getContentDescription());
        assertTrue(view.getMeasuredHeight() >= 48 * view.getResources().getDisplayMetrics().density);
        Bitmap ready = icon(view);
        assertEquals(0xFFFF395C, ready.getPixel(ready.getWidth() / 2, ready.getHeight() / 2));
        view.showTime("01:11", false);
        view.measure(0, 0);
        int width = view.getMeasuredWidth();
        Bitmap recording = icon(view);
        assertFalse(ready.sameAs(recording));
        view.showTime("58:08", false);
        view.measure(0, 0);
        assertEquals(width, view.getMeasuredWidth());
        view.showTime("58:08", true);
        assertEquals("58:08", view.getText().toString());
        assertFalse(recording.sameAs(icon(view)));
        view.showTime("1:00:01", false);
        view.measure(0, 0);
        assertTrue(view.getMeasuredWidth() > width);
        view.showTime(null, false);
        assertTrue(ready.sameAs(icon(view)));
    }

    @Test public void pressFeedbackEndsOnReleaseDragAndCancel() {
        LiveRecord.RecordButton view = button();
        int[] taps = {0};
        view.setOnClickListener(v -> taps[0]++);
        touch(view, MotionEvent.ACTION_DOWN, 20);
        assertTrue(view.isPressed());
        touch(view, MotionEvent.ACTION_UP, 20);
        assertFalse(view.isPressed());
        touch(view, MotionEvent.ACTION_DOWN, 20);
        touch(view, MotionEvent.ACTION_MOVE, 320);
        assertFalse(view.isPressed());
        assertEquals(300f, view.getTranslationX(), 0f);
        touch(view, MotionEvent.ACTION_UP, 326);
        assertEquals(306f, view.getTranslationX(), 0f);
        touch(view, MotionEvent.ACTION_DOWN, 20);
        touch(view, MotionEvent.ACTION_CANCEL, 20);
        assertFalse(view.isPressed());
        assertEquals(1, taps[0]);
    }

    @Test public void fastSwipeOnTimerDoesNotTriggerStopEvenWithoutMoveEvent() {
        LiveRecord.RecordButton view = button();
        view.showTime("00:09", false);
        view.setOnClickListener(v -> fail("Swipe triggered a click"));
        touch(view, MotionEvent.ACTION_DOWN, 24);
        touch(view, MotionEvent.ACTION_UP, 228);
        assertEquals(204f, view.getTranslationX(), 0f);
        assertFalse(view.isPressed());
        assertEquals("00:09", view.getText().toString());
    }

    @Test public void aFastSaveShowsFeedbackBeforeTheNextTimerTick() throws Exception {
        LiveRecord.RecordButton view = button();
        Field button = LiveRecord.class.getDeclaredField("button");
        Field recorder = LiveRecord.class.getDeclaredField("recorder");
        button.setAccessible(true);
        recorder.setAccessible(true);
        Object oldButton = button.get(null);
        Object oldRecorder = recorder.get(null);
        Class<?> type = recorder.getType();
        Constructor<?> create = type.getDeclaredConstructor(Activity.class, LiveStreams.Option.class, String[].class);
        Method stop = type.getDeclaredMethod("stop");
        Method finish = LiveRecord.class.getDeclaredMethod("finished", type, Context.class, I18n.S.class);
        create.setAccessible(true);
        stop.setAccessible(true);
        finish.setAccessible(true);
        try (ActivityController<Activity> room = Robolectric.buildActivity(Activity.class).setup()) {
            LiveStreams.Option option = new LiveStreams.Option("hd", "", 720, 1280, "h264");
            Object active = create.newInstance(room.get(), option, new String[]{"", ""});
            button.set(null, new WeakReference<>(view));
            recorder.set(null, active);
            view.showTime("00:00", false);
            Bitmap recording = icon(view);
            stop.invoke(active);
            finish.invoke(null, active, room.get().getApplicationContext(), null);
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
            assertFalse(recording.sameAs(icon(view)));
            assertEquals("00:00", view.getText().toString());
            stop.invoke(active);
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS);
            assertNull(recorder.get(null));
            assertEquals("REC", view.getText().toString());
        } finally {
            recorder.set(null, oldRecorder);
            button.set(null, oldButton);
        }
    }

    private static void touch(View view, int action, float x) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, 20, 0);
        try {
            assertTrue(view.onTouchEvent(event));
        } finally {
            event.recycle();
        }
    }
}
