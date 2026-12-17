package com.golda.patchertiktok;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.graphics.drawable.shapes.Shape;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Records a LIVE. The room on screen keeps its streams in a "stream_data" JSON; the newest one
 * TikTok's LIVE model hands to the player is kept in case the room can't be read. A REC button in
 * the LIVE room copies the chosen stream's FLV until it is tapped again, the LIVE ends or the room
 * is left, then saves it as MP4 in Movies/TikTok (the FLV stays if that fails). Nothing is sent to
 * TikTok: the stream is the one the player already pulls from TikTok's CDN. Needs Android 10 for
 * the Movies folder; recording stops early when the phone runs low on space.
 * Idea and first version by RSR1337 (PR #16).
 */
final class LiveRecord {
    private static final String[] PULL_DATA = {
            "com.bytedance.android.livesdkapi.depend.model.live.LiveCoreSDKData$PullData",
            "com.ss.android.ugc.aweme.feed.model.live.LiveCoreSDKData$PullData",
    };
    /** The LIVE room; it lives in TikTok's LIVE add-on, so it is matched by name. */
    private static final String ROOM = "com.ss.android.ugc.aweme.live.LivePlayActivity";
    private static final String ROOM_MODEL = "com.bytedance.android.livesdkapi.depend.model.live.Room";
    private static final String TAG = "tiktokpatchxposed.liveRecord";
    /** A stream read longer ago than this belongs to a LIVE that is no longer on screen. */
    private static final long FRESH_MS = 15 * 60_000L;
    private static final long MAX_BYTES = 4L << 30;
    private static final long MAX_MS = 6 * 3600_000L;
    /** Recording stops when less than this is free; the MP4 copy needs as much room again. */
    private static final long MIN_FREE = 1L << 30;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String POSITION = "tpx_live_record";
    private static final long FADE_MS = 3000;
    private static final float FADED = 0.72f;
    private static final long SAVE_FEEDBACK_MS = 350;

    private static volatile String stream;
    private static volatile long streamAt;
    /** Every LIVE room TikTok has made, weakly: the one on screen and the ones loaded around it. */
    private static final java.util.Map<Object, Boolean> ROOMS = new java.util.WeakHashMap<>();
    private static volatile Recorder recorder;
    private static volatile WeakReference<RecordButton> button = new WeakReference<>(null);
    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            try {
                watch();
                refresh();
            } catch (Throwable error) {
                Safe.log("LIVE record timer", error);
            }
            if (recorder != null) MAIN.postDelayed(this, 1000);
        }
    };

    private LiveRecord() { }

    static void install(ClassLoader loader) {
        int hooks = 0;
        for (String name : PULL_DATA) {
            Class<?> type = Hooks.findClass(name, loader);
            if (type == null) continue;
            hooks += Hooks.hookAll(type, "getStreamData", new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (Prefs.on(Prefs.LIVE_RECORD)) seen(param.getResult());
                }
            });
            hooks += Hooks.hookAll(type, "setStreamData", new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) {
                    if (Prefs.on(Prefs.LIVE_RECORD) && param.args.length == 1) seen(param.args[0]);
                }
            });
        }
        if (hooks == 0) RuntimeLog.log("LIVE record: stream model not found, reading rooms only");
        Class<?> room = Hooks.findClass(ROOM_MODEL, loader);
        int rooms = room == null ? 0 : Hooks.hookConstructors(room, new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (!Prefs.on(Prefs.LIVE_RECORD)) return;
                synchronized (ROOMS) {
                    ROOMS.put(param.thisObject, Boolean.TRUE);
                }
            }
        });
        Hooks.findAndHook(Activity.class, "onResume", new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                Activity activity = (Activity) param.thisObject;
                if (!ROOM.equals(activity.getClass().getName())) return;
                Recorder active = recorder;
                if (active != null && active.owner.get() != activity) left(active, "another LIVE room opened");
                if (Build.VERSION.SDK_INT >= 29) attach(activity);
            }
        });
        Hooks.findAndHook(Activity.class, "onPause", new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                Recorder active = recorder;
                if (active != null && active.owner.get() == param.thisObject && ((Activity) param.thisObject).isFinishing()) {
                    left(active, "LIVE room left");
                }
            }
        });
        Hooks.findAndHook(Activity.class, "onDestroy", new Hooks.Hook() {
            @Override protected void before(Hooks.Call param) {
                Recorder active = recorder;
                if (active != null && active.owner.get() == param.thisObject) active.stop();
            }
        });
        RuntimeLog.log("LIVE record: hooks=" + hooks + " rooms=" + rooms);
    }

    /** Keeps the newest stream; the player reads it often, so an unchanged one costs a compare. */
    private static void seen(Object value) {
        if (!(value instanceof String)) return;
        String data = (String) value;
        streamAt = SystemClock.elapsedRealtime();
        if (data == stream || data.isEmpty() || !data.contains("flv")) return;
        if (!data.equals(stream)) RuntimeLog.log("LIVE record: stream seen (" + data.length() + " chars)");
        stream = data;
    }

    private static void watch() {
        Recorder active = recorder;
        if (active == null || active.stoppedAt > 0) return;
        Activity owner = active.owner.get();
        if (owner == null || owner.isFinishing() || owner.isDestroyed()) {
            left(active, "LIVE room closed");
            return;
        }
        String shown = roomId(currentRoom(owner));
        if (active.room != null && shown != null && !shown.equals(active.room)) {
            if (++active.moved >= 2) left(active, "another LIVE on screen");
        } else {
            active.moved = 0;
        }
    }

    private static void left(Recorder active, String why) {
        if (active.stoppedAt > 0) return;
        RuntimeLog.log("LIVE record: stopped, " + why);
        active.stop();
    }

    private static String roomId(Object room) {
        if (room == null) return null;
        Object id = Reflect.call(room, "getIdStr");
        if (id instanceof String && !((String) id).isEmpty()) return (String) id;
        id = Reflect.call(room, "getId");
        return id instanceof Number && ((Number) id).longValue() != 0 ? String.valueOf(id) : null;
    }

    private static String freshStream() {
        String data = stream;
        return data != null && SystemClock.elapsedRealtime() - streamAt < FRESH_MS ? data : null;
    }

    // ---- The REC button ------------------------------------------------------------------

    private static void attach(Activity activity) {
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) return;
        ViewGroup root = (ViewGroup) decor;
        View existing = root.findViewWithTag(TAG);
        if (!Prefs.on(Prefs.LIVE_RECORD)) {
            if (existing != null) root.removeView(existing);
            return;
        }
        RecordButton view = existing instanceof RecordButton ? (RecordButton) existing : create(activity, root);
        button = new WeakReference<>(view);
        refresh();
    }

    private static RecordButton create(Activity activity, ViewGroup root) {
        RecordButton view = new RecordButton(activity);
        view.setTag(TAG);
        view.setOnClickListener(Safe.click("LIVE record button", clicked -> tapped(activity)));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        params.setMarginStart(dp(activity, 8));
        root.addView(view, params);
        SharedPreferences saved = positions(activity);
        view.setTranslationX(saved.getFloat("x", 0));
        view.setTranslationY(saved.getFloat("y", 0));
        view.addOnLayoutChangeListener((moved, l, t, r, b, oldL, oldT, oldR, oldB) ->
                Safe.run("LIVE record layout", () -> place(moved, moved.getTranslationX(), moved.getTranslationY())).run());
        return view;
    }

    private static void refresh() {
        RecordButton view = button.get();
        if (view == null) return;
        Recorder active = recorder;
        long stoppedAt = active == null ? 0 : active.stoppedAt;
        long end = stoppedAt > 0 ? stoppedAt : SystemClock.elapsedRealtime();
        view.showTime(active == null ? null : LiveStreams.elapsed(end - active.startedAt), stoppedAt > 0);
        view.setFaded(active != null && stoppedAt == 0 && end - Math.max(active.startedAt, view.touchedAt) > FADE_MS);
    }

    private static void place(View view, float x, float y) {
        if (!(view.getParent() instanceof View)) return;
        View parent = (View) view.getParent();
        view.setTranslationX(clamp(x, -view.getLeft(), parent.getWidth() - view.getRight()));
        view.setTranslationY(clamp(y, -view.getTop(), parent.getHeight() - view.getBottom()));
    }

    private static float clamp(float value, float min, float max) {
        return max < min ? min : Math.max(min, Math.min(max, value));
    }

    private static SharedPreferences positions(Context context) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        return app.getSharedPreferences(POSITION, Context.MODE_PRIVATE);
    }

    /** Fixed geometry keeps the symbol centred across fonts and during timer updates. */
    private static final class RecordIcon extends ShapeDrawable {
        enum Mode { READY, RECORDING, SAVING }
        private Mode mode;

        RecordIcon(int size) {
            super(new RectShape());
            setBounds(0, 0, size, size);
        }

        @Override public ConstantState getConstantState() { return null; }

        @Override protected void onDraw(Shape shape, Canvas canvas, Paint paint) {
            canvas.scale(shape.getWidth() / 20f, shape.getHeight() / 20f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f);
            paint.setColor(0xFFF9FAFC);
            canvas.drawCircle(10, 10, 9, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFF395C);
            if (mode == Mode.SAVING) {
                for (int x = 6; x <= 14; x += 4) canvas.drawCircle(x, 10, 1.35f, paint);
            } else if (mode == Mode.RECORDING) {
                canvas.drawRoundRect(5.5f, 5.5f, 14.5f, 14.5f, 1.7f, 1.7f, paint);
            } else {
                canvas.drawCircle(10, 10, 5.6f, paint);
            }
        }
    }

    static final class RecordButton extends TextView {
        private final int slop;
        private final RecordIcon icon;
        private float downX, downY, fromX, fromY;
        private boolean moving;
        private long touchedAt;
        private boolean faded;

        RecordButton(Context context) {
            super(context);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            setTextColor(0xFFFFFFFF);
            setTypeface(Typeface.DEFAULT_BOLD);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            setTextDirection(TEXT_DIRECTION_LTR);
            setFontFeatureSettings("'tnum' 1");
            setIncludeFontPadding(false);
            setGravity(Gravity.CENTER);
            icon = new RecordIcon(dp(context, 19));
            setCompoundDrawables(icon, null, null, null);
            setCompoundDrawablePadding(dp(context, 6));

            GradientDrawable pill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xDA23252C, 0xE4101116});
            pill.setCornerRadius(dp(context, 48));
            pill.setStroke(Math.max(1, dp(context, 1)), 0x42FFFFFF);
            RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), pill, null);
            // Keep the visible pill compact and the touch area tall enough for dragging.
            int inset = dp(context, 7);
            setBackground(new InsetDrawable(ripple, 0, inset, 0, inset));
            setMinHeight(dp(context, 48));
            setPadding(dp(context, 8), dp(context, 12), dp(context, 12), dp(context, 12));
            setElevation(dp(context, 3));
        }

        private void setFaded(boolean fade) {
            if (faded == fade) return;
            faded = fade;
            animate().alpha(fade ? FADED : 1f).setDuration(fade ? 600 : 150);
        }

        private void touched() {
            touchedAt = SystemClock.elapsedRealtime();
            faded = false;
            animate().cancel();
            setAlpha(1f);
        }

        void showTime(String elapsed, boolean saving) {
            RecordIcon.Mode mode = elapsed == null ? RecordIcon.Mode.READY
                    : saving ? RecordIcon.Mode.SAVING : RecordIcon.Mode.RECORDING;
            if (icon.mode != mode) {
                icon.mode = mode;
                icon.invalidateSelf();
                setLetterSpacing(elapsed == null ? 0.055f : 0.015f);
                setContentDescription(elapsed == null ? I18n.get(I18n.S.LIVE_REC_TITLE) : null);
            }
            setText(elapsed == null ? "REC" : elapsed);
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        private void dragTo(MotionEvent event) {
            float dx = event.getRawX() - downX;
            float dy = event.getRawY() - downY;
            if (!moving && Math.hypot(dx, dy) > slop) {
                moving = true;
                setPressed(false);
            }
            if (moving) place(this, fromX + dx, fromY + dy);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            try {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        fromX = getTranslationX();
                        fromY = getTranslationY();
                        moving = false;
                        touched();
                        drawableHotspotChanged(event.getX(), event.getY());
                        setPressed(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        dragTo(event);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        // The last movement may arrive with UP, especially on a quick swipe.
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) dragTo(event);
                        setPressed(false);
                        if (moving) {
                            positions(getContext()).edit()
                                    .putFloat("x", getTranslationX()).putFloat("y", getTranslationY()).apply();
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            performClick();
                        }
                        touched();
                        return true;
                    default:
                        return true;
                }
            } catch (Throwable error) {
                setPressed(false);
                Safe.log("LIVE record drag", error);
                return false;
            }
        }
    }

    private static void tapped(Activity activity) {
        Recorder active = recorder;
        if (active != null) {
            active.stop();
            return;
        }
        List<LiveStreams.Option> fromRoom = choices(roomStream(activity));
        List<LiveStreams.Option> choices = fromRoom.isEmpty() ? choices(freshStream()) : fromRoom;
        RuntimeLog.log("LIVE record: " + (fromRoom.isEmpty() ? "room on screen not found, newest stream" : "stream of the room on screen"));
        if (choices.isEmpty()) {
            toast(activity, I18n.get(I18n.S.LIVE_REC_NONE));
            return;
        }
        LiveStreams.Option best = LiveStreams.best(choices);
        List<DownloadSheet.Row> rows = new ArrayList<>();
        for (LiveStreams.Option option : choices) {
            rows.add(option.audioOnly()
                    ? new DownloadSheet.Row(I18n.get(I18n.S.DL_AUDIO), LiveStreams.detail(option),
                            Glyph.Kind.NOTE, DownloadSheet.AUDIO_TILE, false)
                    : new DownloadSheet.Row(LiveStreams.label(option), LiveStreams.detail(option),
                            Glyph.Kind.PLAY, DownloadSheet.VIDEO_TILE, option == best && choices.size() > 1));
        }
        DownloadSheet.Row copy = new DownloadSheet.Row(I18n.get(I18n.S.LIVE_REC_COPY), I18n.get(I18n.S.LIVE_REC_COPY_DESC),
                Glyph.Kind.GLOBE, DownloadSheet.APP_TILE, false);
        copy.arrow = false;
        rows.add(copy);
        String link = (best != null ? best : choices.get(0)).flv;
        String[] host = host(activity);
        DownloadSheet.show(activity, I18n.get(I18n.S.LIVE_REC_TITLE), I18n.get(I18n.S.LIVE_REC_PICK), rows, which -> {
            if (which >= 0 && which < choices.size()) start(activity, choices.get(which), host);
            else if (which == choices.size()) copyLink(activity, link);
        }, null);
    }

    private static List<LiveStreams.Option> choices(String data) {
        return data == null ? new ArrayList<>() : LiveStreams.choices(options(data));
    }

    /**
     * The stream of the LIVE on screen. TikTok keeps the next and previous LIVEs loaded for
     * swiping (#34), so the newest stream the player read may belong to a neighbour. Of the rooms
     * TikTok has made, the one whose host's name is shown on screen right now is the one to record.
     */
    static String roomStream(Activity activity) {
        try {
            Object room = currentRoom(activity);
            return room == null ? null : streamOf(room);
        } catch (Throwable error) {
            RuntimeLog.log("LIVE record: room stream unreadable: " + error);
            return null;
        }
    }

    private static Object currentRoom(Activity activity) {
        List<String> shown = new ArrayList<>();
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor != null) shownTexts(decor, shown);
        Object[] rooms;
        synchronized (ROOMS) {
            rooms = ROOMS.keySet().toArray();
        }
        for (Object room : rooms) {
            String name = hostName(room);
            if (name != null && shown.contains(name) && streamOf(room) != null) return room;
        }
        Object fragment = activity;
        for (int depth = 0; depth < 4; depth++) {
            Object next = Reflect.call(fragment, "getCurrentFragment");
            if (next == null || next == fragment) break;
            fragment = next;
        }
        Object room = fragment == activity ? null : room(fragment);
        return room != null ? room : resumedRoom(Reflect.call(activity, "getSupportFragmentManager"), 0);
    }

    /** The texts of every TextView that is at least partly on screen. */
    private static void shownTexts(View view, List<String> out) {
        if (!view.isShown()) return;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0 && view.getGlobalVisibleRect(new android.graphics.Rect())) {
                out.add(text.toString().trim());
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) shownTexts(group.getChildAt(i), out);
        }
    }

    private static String hostName(Object room) {
        Object owner = Reflect.call(room, "getOwner");
        for (String getter : new String[]{"getNickName", "getNickname"}) {
            Object name = Reflect.call(owner, getter);
            if (name instanceof String && !((String) name).trim().isEmpty()) return ((String) name).trim();
        }
        return null;
    }

    private static String streamOf(Object room) {
        Object data = Reflect.call(room, "getMultiStreamData");
        if (!(data instanceof String)) {
            Object pull = Reflect.get(Reflect.get(Reflect.get(room, "streamUrl"), "liveCoreSDKData"), "pullData");
            data = Reflect.get(pull, "streamData");
        }
        return data instanceof String && ((String) data).contains("flv") ? (String) data : null;
    }

    private static Object resumedRoom(Object manager, int depth) {
        Object store = Reflect.get(manager, "mFragmentStore");
        if (store == null || depth > 6) return null;
        List<?> added = null;
        for (Field field : Reflect.fields(store.getClass())) {
            if (field.getType() != ArrayList.class || Modifier.isStatic(field.getModifiers())) continue;
            try {
                field.setAccessible(true);
                added = new ArrayList<>((List<?>) field.get(store));
            } catch (Throwable ignored) { }
            break;
        }
        if (added == null) return null;
        for (Object fragment : added) {
            if (!Reflect.callBoolean(fragment, "isResumed") || !Reflect.callBoolean(fragment, "getUserVisibleHint")) continue;
            Object deeper = resumedRoom(Reflect.get(fragment, "mChildFragmentManager"), depth + 1);
            if (deeper != null) return deeper;
            Object room = room(fragment);
            if (room != null) return room;
        }
        return null;
    }

    private static String[] host(Activity activity) {
        try {
            Object owner = Reflect.call(currentRoom(activity), "getOwner");
            Object handle = Reflect.call(owner, "getDisplayId");
            if (handle == null || String.valueOf(handle).isEmpty()) handle = Reflect.call(owner, "getUniqueId");
            Object name = Reflect.call(owner, "getNickName");
            if (name == null) name = Reflect.call(owner, "getNickname");
            return new String[]{DownloadsPlus.text(handle), DownloadsPlus.text(name)};
        } catch (Throwable error) {
            return new String[]{null, null};
        }
    }

    private static Object room(Object fragment) {
        for (Class<?> type = fragment.getClass(); type != null && !type.getName().startsWith("android"); type = type.getSuperclass()) {
            for (Field field : Reflect.fields(type)) {
                if (Modifier.isStatic(field.getModifiers()) || !ROOM_MODEL.equals(field.getType().getName())) continue;
                try {
                    field.setAccessible(true);
                    Object room = field.get(fragment);
                    if (room != null) return room;
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    static void copyLink(Context context, String url) {
        boolean copied = ClipboardText.copy(context, "LIVE", url);
        toast(context, I18n.get(copied ? I18n.S.LIVE_REC_COPIED : I18n.S.COPY_FAILED));
    }

    private static synchronized void start(Activity activity, LiveStreams.Option option, String[] host) {
        if (recorder != null) return;
        Recorder next = new Recorder(activity, option, host);
        recorder = next;
        Thread thread = new Thread(next, "tpx-live-record");
        thread.setDaemon(true);
        thread.start();
        toast(activity, I18n.get(I18n.S.LIVE_REC_STARTED));
        MAIN.removeCallbacks(TICK);
        MAIN.post(TICK);
    }

    /** Every quality of a stream_data JSON, or its first FLV link if the JSON is not as expected. */
    static List<LiveStreams.Option> options(String data) {
        List<LiveStreams.Option> options = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(data);
            JSONObject qualities = root.optJSONObject("data");
            if (qualities == null) qualities = root;
            for (Iterator<String> keys = qualities.keys(); keys.hasNext();) {
                String key = keys.next();
                JSONObject quality = qualities.optJSONObject(key);
                if (quality == null) continue;
                JSONObject main = quality.optJSONObject("main");
                if (main == null) main = quality;
                String flv = main.optString("flv", null);
                JSONObject params = params(main.opt("sdk_params"));
                int[] size = LiveStreams.resolution(params == null ? null : params.optString("resolution", null));
                String codec = params == null ? null : params.optString("VCodec", null);
                options.add(new LiveStreams.Option(key, flv, size[0], size[1], codec));
            }
        } catch (Throwable error) {
            RuntimeLog.log("LIVE record: stream_data not JSON: " + error.getClass().getSimpleName());
        }
        if (LiveStreams.best(options) == null) {
            String flv = LiveStreams.firstFlv(data);
            if (flv != null) options.add(new LiveStreams.Option("", flv, 0, 0, null));
        }
        return options;
    }

    private static JSONObject params(Object value) {
        if (value instanceof JSONObject) return (JSONObject) value;
        if (!(value instanceof String) || ((String) value).isEmpty()) return null;
        try {
            return new JSONObject((String) value);
        } catch (Throwable error) {
            return null;
        }
    }

    private static void finished(Recorder done, Context app, I18n.S failure) {
        // Only hold the indicator for fast saves. Storage and failure reporting never wait.
        long delay = failure == null ? Math.max(0, done.stoppedAt + SAVE_FEEDBACK_MS - SystemClock.elapsedRealtime()) : 0;
        MAIN.postDelayed(Safe.run("LIVE record finished", () -> {
            synchronized (LiveRecord.class) {
                if (recorder == done) recorder = null;
            }
            refresh();
            toast(app, failure == null ? String.format(Locale.ROOT, I18n.get(I18n.S.LIVE_REC_SAVED), done.path)
                    : I18n.get(failure));
        }), delay);
    }

    private static void toast(Context context, String message) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        MAIN.post(Safe.run("LIVE record toast", () -> Toast.makeText(app, message, Toast.LENGTH_LONG).show()));
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    // ---- Recording -----------------------------------------------------------------------

    /** Copies the FLV stream into a pending MediaStore row, then publishes it as MP4, or as FLV if that fails. */
    private static final class Recorder implements Runnable {
        final WeakReference<Activity> owner;
        final Context app;
        final String url;
        final int width;
        final int height;
        final String[] host;
        final String room;
        int moved;
        volatile String path = "";
        final long startedAt = SystemClock.elapsedRealtime();
        volatile long stoppedAt;
        private volatile HttpURLConnection connection;

        Recorder(Activity activity, LiveStreams.Option option, String[] host) {
            this.owner = new WeakReference<>(activity);
            this.app = activity.getApplicationContext();
            this.url = option.flv;
            this.width = option.width;
            this.height = option.height;
            this.host = host;
            this.room = roomId(currentRoom(activity));
        }

        private synchronized boolean markStopped() {
            if (stoppedAt != 0) return false;
            stoppedAt = SystemClock.elapsedRealtime();
            // A short recording can be published before the next one-second timer tick.
            MAIN.post(Safe.run("LIVE record saving", LiveRecord::refresh));
            return true;
        }

        void stop() {
            if (!markStopped()) return;
            HttpURLConnection open = connection;
            // A blocked read ends at once when the connection goes away.
            if (open != null) new Thread(() -> {
                try { open.disconnect(); } catch (Throwable ignored) { }
            }).start();
        }

        @Override public void run() {
            ContentResolver resolver = app.getContentResolver();
            Uri row = null;
            long total = 0;
            boolean saved = false;
            I18n.S failure = I18n.S.LIVE_REC_FAILED;
            long now = System.currentTimeMillis();
            String time = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date(now));
            DownloadName.Info info = new DownloadName.Info(host[0], host[1], "LIVE_" + time, now);
            try {
                MediaDownload.Target target = MediaDownload.target(DownloadFormat.Kind.VIDEO, info, now);
                path = target.path;
                connection = open(url);
                if (stoppedAt != 0) throw new IOException("stopped before start");
                failure = I18n.S.LIVE_REC_SAVE_FAILED;
                row = MediaDownload.pending(resolver, target, name(info, time, now, "flv", width, height), "video/x-flv");
                if (row == null) throw new IOException("MediaStore insert failed");
                try (OutputStream output = resolver.openOutputStream(row, "w")) {
                    if (output == null) throw new IOException("MediaStore stream unavailable");
                    failure = I18n.S.LIVE_REC_FAILED;
                    try (InputStream input = connection.getInputStream()) {
                        byte[] buffer = new byte[64 * 1024];
                        while (stoppedAt == 0) {
                            int read;
                            try {
                                read = total == 0 ? FlvRemux.firstChunk(input, buffer) : input.read(buffer);
                            } catch (IOException error) {
                                // Stop disconnects a pending read. Keep the data already written.
                                if (stoppedAt != 0 && total > 0) break;
                                throw error;
                            }
                            if (read < 0) break;
                            try {
                                output.write(buffer, 0, read);
                            } catch (IOException | SecurityException error) {
                                failure = I18n.S.LIVE_REC_SAVE_FAILED;
                                throw error;
                            }
                            total += read;
                            if (total > MAX_BYTES || SystemClock.elapsedRealtime() - startedAt > MAX_MS) break;
                            // Checked every ~16 MB: a full phone would stop TikTok and the gallery from working.
                            if ((total & 0xFFFFFF) < read && lowOnSpace()) {
                                RuntimeLog.log("LIVE record: stopped, little free space");
                                break;
                            }
                        }
                    }
                    failure = I18n.S.LIVE_REC_SAVE_FAILED;
                }
                markStopped();
                disconnect();
                if (total < 64 * 1024) {
                    failure = I18n.S.LIVE_REC_TOO_SHORT;
                    throw new IOException("stream ended at once");
                }
                Uri mp4 = mp4(resolver, row, target, info, time, now, total);
                if (mp4 != null) {
                    try { resolver.delete(row, null, null); } catch (RuntimeException ignored) { }
                    row = mp4;
                }
                ContentValues publish = new ContentValues();
                publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                saved = resolver.update(row, publish, null, null) == 1;
            } catch (Throwable error) {
                RuntimeLog.log("LIVE record failed after " + total + " bytes: " + error);
            } finally {
                if (row != null && !saved) {
                    try { resolver.delete(row, null, null); } catch (RuntimeException ignored) { }
                }
                disconnect();
                RuntimeLog.log("LIVE record: " + (saved ? "saved " : "dropped ") + total + " bytes");
                finished(this, app, saved ? null : failure);
            }
        }

        private String name(DownloadName.Info info, String time, long now, String extension, int width, int height) {
            String template = Prefs.text(Prefs.DOWNLOAD_NAME);
            if (template.trim().isEmpty()) return "TikTok_LIVE_" + time + "." + extension;
            String quality = width > 0 || height > 0 ? DownloadFormat.resolution(width, height) : "";
            return DownloadName.file(template, info, DownloadFormat.Kind.VIDEO, quality, 1, 1, time, extension, now,
                    java.util.TimeZone.getDefault());
        }

        private Uri mp4(ContentResolver resolver, Uri flv, MediaDownload.Target target,
                        DownloadName.Info info, String time, long now, long total) {
            Uri row = null;
            boolean done = false;
            long started = SystemClock.elapsedRealtime();
            try {
                FlvRemux.Source source = () -> resolver.openInputStream(flv);
                FlvRemux.Probe probe = FlvRemux.probe(source, width, height);
                String name = name(info, time, now, "mp4", probe.width, probe.height);
                row = MediaDownload.pending(resolver, target, name, "video/mp4");
                if (row == null) return null;
                try (ParcelFileDescriptor out = resolver.openFileDescriptor(row, "rw")) {
                    if (out == null) return null;
                    FlvRemux.remux(source, out.getFileDescriptor(), probe, total);
                }
                done = true;
                RuntimeLog.log("LIVE record: MP4 written in " + (SystemClock.elapsedRealtime() - started) + " ms");
                return row;
            } catch (Throwable error) {
                RuntimeLog.log("LIVE record: kept FLV, MP4 failed: " + error);
                return null;
            } finally {
                if (!done && row != null) {
                    try { resolver.delete(row, null, null); } catch (RuntimeException ignored) { }
                }
            }
        }

        private void disconnect() {
            HttpURLConnection open = connection;
            if (open != null) {
                try { open.disconnect(); } catch (Throwable ignored) { }
            }
        }

        private boolean lowOnSpace() {
            java.io.File volume = Environment.getExternalStorageDirectory();
            try {
                android.os.storage.StorageManager storage = app.getSystemService(android.os.storage.StorageManager.class);
                if (storage != null) return storage.getAllocatableBytes(storage.getUuidForPath(volume)) < MIN_FREE;
            } catch (IOException | RuntimeException unavailable) {
                // Some external volumes do not expose allocation quotas.
            }
            try {
                return new android.os.StatFs(volume.getPath()).getAvailableBytes() < MIN_FREE;
            } catch (IllegalArgumentException unavailable) {
                return false;
            }
        }

        private static HttpURLConnection open(String address) throws IOException {
            String current = address;
            for (int hop = 0; hop <= 5; hop++) {
                if (!DownloadFormat.webUrl(current)) throw new IOException("Unsupported URL");
                HttpURLConnection connection = (HttpURLConnection) new URL(current).openConnection();
                boolean accepted = false;
                try {
                    connection.setInstanceFollowRedirects(false);
                    connection.setConnectTimeout(12_000);
                    connection.setReadTimeout(30_000);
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
    }
}
