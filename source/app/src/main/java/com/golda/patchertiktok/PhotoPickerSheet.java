package com.golda.patchertiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-select photo picker sheet for carousel posts and stories. Lets the user pick a subset of
 * photos and either save them individually or merge them with the post's audio into an MP4 video.
 */
final class PhotoPickerSheet {
    interface Action {
        void chosen(List<DownloadModels.Item> selected, boolean mergeWithAudio);
    }

    private static final int COLUMNS = 3;
    private static final int THUMB_MAX_PX = 360;
    private static final int[] DURATION_OPTIONS = {0, 2, 3, 5};
    private static final ExecutorService THUMB_POOL = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(Safe.run("photo picker", task), "tiktok-photo-thumbs");
        thread.setDaemon(true);
        return thread;
    });
    private static final LruCache<String, Bitmap> THUMB_CACHE = new LruCache<String, Bitmap>(12 << 20) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private final Activity activity;
    private final Palette palette;
    private final Dialog dialog;
    private final List<DownloadModels.Item> photos;
    private final boolean hasAudio;
    private final List<Integer> selectionOrder;
    private final Runnable[] cellRefreshers;
    private final AtomicReference<Runnable> onDismiss = new AtomicReference<>();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private boolean closing;

    private TextView countView;
    private TextView durationPill;
    private TextView toggleAllView;
    private TextView mergeButton;
    private TextView saveButton;

    private PhotoPickerSheet(Activity activity, List<DownloadModels.Item> photos, boolean hasAudio) {
        this.activity = activity;
        this.photos = photos;
        this.hasAudio = hasAudio;
        this.selectionOrder = new ArrayList<>(photos.size());
        for (int i = 0; i < photos.size(); i++) selectionOrder.add(i);
        this.cellRefreshers = new Runnable[photos.size()];
        int night = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        this.palette = Palette.of(night != Configuration.UI_MODE_NIGHT_NO);
        this.dialog = new Dialog(activity);
        this.dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    }

    static boolean show(Activity activity, String author, List<DownloadModels.Item> photos, boolean hasAudio,
            Action action, Runnable dismissed) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || photos == null || photos.isEmpty()) {
            if (dismissed != null) dismissed.run();
            return false;
        }
        PhotoPickerSheet sheet = new PhotoPickerSheet(activity, photos, hasAudio);
        try {
            sheet.open(author, action, dismissed);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void open(String author, Action action, Runnable dismissed) {
        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(0, dp(8), 0, dp(12));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Prefs.on(Prefs.THEME_ENABLED) ? palette.card : (palette.dark ? 0xFF1A1A1A : palette.card));
        float radius = dp(20);
        background.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        sheet.setBackground(background);

        View handle = new View(activity);
        GradientDrawable bar = new GradientDrawable();
        bar.setColor(palette.dark ? 0xFF4A4A4A : 0xFFD6D6D8);
        bar.setCornerRadius(dp(2));
        handle.setBackground(bar);
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.bottomMargin = dp(10);
        sheet.addView(handle, handleParams);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), 0, dp(16), dp(8));

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(I18n.get(I18n.S.DL_SELECT_PHOTOS), 16, palette.textPrimary, true);
        titles.addView(title);
        countView = text("", 12, palette.textSecondary, false);
        countView.setPadding(0, dp(2), 0, 0);
        titles.addView(countView);
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));

        durationPill = text("", 12, palette.textPrimary, true);
        durationPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable durBg = new GradientDrawable();
        durBg.setColor(palette.field);
        durBg.setCornerRadius(dp(10));
        durationPill.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.pressed), durBg, null));
        durationPill.setOnClickListener(Safe.click("photo picker", v -> cycleDuration()));
        LinearLayout.LayoutParams durParams = new LinearLayout.LayoutParams(-2, -2);
        durParams.setMarginEnd(dp(6));
        header.addView(durationPill, durParams);

        toggleAllView = text("", 13, palette.accent, true);
        toggleAllView.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable toggleBg = new GradientDrawable();
        toggleBg.setColor(palette.field);
        toggleBg.setCornerRadius(dp(10));
        toggleAllView.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.pressed), toggleBg, null));
        toggleAllView.setOnClickListener(Safe.click("photo picker", v -> toggleAll()));
        header.addView(toggleAllView);
        sheet.addView(header);

        LinearLayout grid = buildGrid();
        int maxHeight = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.50f);
        ScrollView scroll = new ScrollView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(grid);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(dp(16), dp(10), dp(16), 0);

        mergeButton = actionButton(palette.accent, 0xFFFFFFFF);
        mergeButton.setOnClickListener(Safe.click("photo picker", v -> submit(action, true)));
        LinearLayout.LayoutParams mergeParams = new LinearLayout.LayoutParams(-1, dp(44));
        mergeParams.bottomMargin = dp(8);
        actions.addView(mergeButton, mergeParams);

        saveButton = actionButton(palette.field, palette.textPrimary);
        saveButton.setOnClickListener(Safe.click("photo picker", v -> submit(action, false)));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-1, dp(44));
        saveParams.bottomMargin = dp(8);
        actions.addView(saveButton, saveParams);

        TextView cancel = actionButton(palette.field, palette.textPrimary);
        cancel.setText(activity.getString(android.R.string.cancel));
        cancel.setOnClickListener(Safe.click("photo picker", v -> close()));
        actions.addView(cancel, new LinearLayout.LayoutParams(-1, dp(42)));
        sheet.addView(actions);

        updateUi(author);

        dialog.setContentView(sheet);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnKeyListener((window, code, event) -> {
            if (code != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) close();
            return true;
        });
        onDismiss.set(dismissed);
        dialog.setOnDismissListener(window -> {
            active.set(false);
            notifyDismiss();
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.55f);
        }
        try {
            dialog.show();
        } catch (RuntimeException error) {
            active.set(false);
            notifyDismiss();
            throw error;
        }
    }

    private LinearLayout buildGrid() {
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(12), dp(2), dp(12), dp(4));

        int cellHeight = dp(148);
        LinearLayout row = null;
        for (int i = 0; i < photos.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            int index = i;
            View cell = buildCell(index, cellHeight);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, cellHeight, 1f);
            params.setMargins(dp(4), dp(4), dp(4), dp(4));
            row.addView(cell, params);
        }
        while (row != null && row.getChildCount() < COLUMNS) {
            LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(0, cellHeight, 1f);
            spacer.setMargins(dp(4), dp(4), dp(4), dp(4));
            row.addView(new View(activity), spacer);
        }
        return grid;
    }

    private View buildCell(int index, int height) {
        FrameLayout cell = new FrameLayout(activity);
        GradientDrawable frame = new GradientDrawable();
        frame.setCornerRadius(dp(10));
        frame.setColor(palette.field);
        cell.setBackground(frame);
        cell.setClipToOutline(true);

        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cell.addView(image, new FrameLayout.LayoutParams(-1, -1));
        loadThumbnail(image, photos.get(index));

        TextView badge = text(String.valueOf(index + 1), 11, 0xFFFFFFFF, true);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0x99000000);
        badgeBg.setCornerRadius(dp(8));
        badge.setBackground(badgeBg);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        badgeParams.setMargins(dp(6), dp(6), 0, 0);
        cell.addView(badge, badgeParams);

        ImageView check = new ImageView(activity);
        check.setScaleType(ImageView.ScaleType.CENTER);
        FrameLayout.LayoutParams checkParams = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END);
        checkParams.setMargins(0, dp(6), dp(6), 0);
        cell.addView(check, checkParams);

        View border = new View(activity);
        GradientDrawable borderDrawable = new GradientDrawable();
        borderDrawable.setCornerRadius(dp(10));
        borderDrawable.setColor(0);
        border.setBackground(borderDrawable);
        cell.addView(border, new FrameLayout.LayoutParams(-1, -1));

        Runnable refresh = () -> {
            int order = selectionOrder.indexOf(index) + 1;
            boolean isSelected = order > 0;
            image.setAlpha(isSelected ? 1f : 0.48f);
            borderDrawable.setStroke(isSelected ? dp(2) : 0, palette.accent);
            badge.setText(isSelected ? String.valueOf(order) : "");
            badge.setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            if (isSelected) {
                dot.setColor(palette.accent);
                check.setImageDrawable(new Glyph(Glyph.Kind.CHECK, 0xFFFFFFFF, dp(13)));
            } else {
                dot.setColor(0x66000000);
                dot.setStroke(dp(1.5f), 0xCCFFFFFF);
                check.setImageDrawable(null);
            }
            check.setBackground(dot);
        };
        cellRefreshers[index] = refresh;
        refresh.run();

        cell.setOnClickListener(Safe.click("photo picker", view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            int existing = selectionOrder.indexOf(index);
            if (existing >= 0) selectionOrder.remove(existing);
            else selectionOrder.add(index);
            refreshAllCells();
            updateUi(lastAuthor);
        }));
        return cell;
    }

    private String lastAuthor;

    private void refreshAllCells() {
        for (Runnable r : cellRefreshers) if (r != null) r.run();
    }

    private void cycleDuration() {
        int current = (int) Prefs.number(Prefs.SLIDESHOW_SECONDS);
        int next = DURATION_OPTIONS[0];
        for (int i = 0; i < DURATION_OPTIONS.length; i++) {
            if (DURATION_OPTIONS[i] == current) {
                next = DURATION_OPTIONS[(i + 1) % DURATION_OPTIONS.length];
                break;
            }
        }
        Prefs.setNumber(Prefs.SLIDESHOW_SECONDS, next);
        updateDurationLabel();
    }

    private void updateDurationLabel() {
        if (durationPill == null) return;
        int sec = (int) Prefs.number(Prefs.SLIDESHOW_SECONDS);
        durationPill.setText(sec <= 0
                ? I18n.get(I18n.S.DL_SLIDE_AUTO)
                : String.format(Locale.ROOT, I18n.get(I18n.S.DL_SLIDE_SEC), sec));
    }

    private void toggleAll() {
        boolean selectAll = selectionOrder.size() < photos.size();
        selectionOrder.clear();
        if (selectAll) {
            for (int i = 0; i < photos.size(); i++) selectionOrder.add(i);
        }
        refreshAllCells();
        updateUi(lastAuthor);
    }

    private void updateUi(String author) {
        lastAuthor = author;
        int total = photos.size();
        int count = selectionOrder.size();
        String progress = String.format(Locale.ROOT, I18n.get(I18n.S.DL_SELECT_COUNT), count, total);
        countView.setText(TextUtils.isEmpty(author) ? progress : author + " · " + progress);
        updateDurationLabel();
        toggleAllView.setText(I18n.get(count == total ? I18n.S.DL_SELECT_NONE : I18n.S.DL_SELECT_ALL));

        boolean enabled = count > 0;
        if (mergeButton != null) {
            I18n.S label = hasAudio ? I18n.S.DL_MERGE_SELECTED : I18n.S.DL_SILENT_VIDEO;
            mergeButton.setText(String.format(Locale.ROOT, I18n.get(label), count));
            mergeButton.setEnabled(enabled);
            mergeButton.setAlpha(enabled ? 1f : 0.45f);
        }
        if (saveButton != null) {
            saveButton.setText(String.format(Locale.ROOT, I18n.get(I18n.S.DL_SAVE_SELECTED), count));
            saveButton.setEnabled(enabled);
            saveButton.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    private void submit(Action action, boolean mergeWithAudio) {
        if (closing) return;
        List<DownloadModels.Item> picked = new ArrayList<>(selectionOrder.size());
        for (int index : selectionOrder) {
            if (index >= 0 && index < photos.size()) picked.add(photos.get(index));
        }
        if (picked.isEmpty()) return;
        if (action != null) action.chosen(picked, mergeWithAudio);
        close();
    }

    private TextView actionButton(int fill, int textColor) {
        TextView view = text("", 14, textColor, true);
        view.setGravity(Gravity.CENTER);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(fill);
        pill.setCornerRadius(dp(12));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.pressed), pill, null));
        return view;
    }

    private void loadThumbnail(ImageView view, DownloadModels.Item item) {
        if (item == null || item.urls.isEmpty()) return;
        String key = item.urls.get(0);
        view.setTag(key);
        Bitmap cached = THUMB_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            view.setImageBitmap(cached);
            return;
        }
        THUMB_POOL.execute(Safe.run("photo picker thumb", () -> {
            if (!active.get()) return;
            Bitmap bitmap = downloadThumbnail(item.urls);
            if (bitmap == null) return;
            THUMB_CACHE.put(key, bitmap);
            view.post(Safe.run("photo picker thumb", () -> {
                if (!active.get() || activity.isFinishing() || activity.isDestroyed()) return;
                if (key.equals(view.getTag())) view.setImageBitmap(bitmap);
            }));
        }));
    }

    private Bitmap downloadThumbnail(List<String> urls) {
        for (String url : urls) {
            if (!active.get()) return null;
            HttpURLConnection connection = null;
            try {
                connection = MediaDownload.open(url);
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16 * 1024];
                    int total = 0;
                    for (int read; (read = input.read(buffer)) > 0; ) {
                        total += read;
                        if (total > (16 << 20)) break;
                        output.write(buffer, 0, read);
                    }
                    if (output.size() == 0) continue;
                    byte[] bytes = output.toByteArray();
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue;
                    int sample = 1;
                    while ((bounds.outWidth / (sample * 2)) >= THUMB_MAX_PX
                            && (bounds.outHeight / (sample * 2)) >= THUMB_MAX_PX) {
                        sample *= 2;
                    }
                    BitmapFactory.Options decode = new BitmapFactory.Options();
                    decode.inSampleSize = sample;
                    Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decode);
                    if (bitmap != null) return bitmap;
                }
            } catch (Exception ignored) {
                // Next mirror.
            } finally {
                if (connection != null) {
                    try { connection.disconnect(); } catch (RuntimeException ignored) { }
                }
            }
        }
        return null;
    }

    private void notifyDismiss() {
        Runnable cb = onDismiss.getAndSet(null);
        if (cb != null) cb.run();
    }

    private void close() {
        if (closing) return;
        closing = true;
        active.set(false);
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            try {
                dialog.dismiss();
            } catch (RuntimeException ignored) {
                notifyDismiss();
            }
        } else {
            notifyDismiss();
        }
    }

    private TextView text(String value, float sp, int color, boolean medium) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        if (medium) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
