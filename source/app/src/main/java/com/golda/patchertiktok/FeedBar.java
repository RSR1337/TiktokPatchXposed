package com.golda.patchertiktok;

import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.SurfaceControl;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Let only the playing page draw under the real tab strip. Leave its hit targets intact. */
final class FeedBar {
    private final ArrayList<WeakReference<ViewGroup>> clipped = new ArrayList<>();
    private final WeakReference<View> tabs, spacer, gestureArea, statusArea;
    private final Drawable shade, gestureShade, statusShade;
    private final Drawable previous, previousGesture, previousStatus;
    private final float spacerAlpha;
    private WeakReference<SurfaceView> player = new WeakReference<>(null);
    private WeakReference<View> page = new WeakReference<>(null);
    private float oldZ;
    final int bottom;

    private static final int TAB_TINT = 0x20000000;

    private static final class VideoShade extends ColorDrawable {
        VideoShade(int tint) { super(tint); }

        @Override public void draw(Canvas canvas) {
            // The player is below the window. Clear only the app's backing
            // rectangles, leaving both the tabs and the system handle intact.
            int save = canvas.save();
            canvas.clipRect(getBounds());
            canvas.drawColor(0, PorterDuff.Mode.CLEAR);
            canvas.restoreToCount(save);
            super.draw(canvas);
        }
    }

    // Merge the crop with the window frame that changes the player transform.
    // A post-draw callback alone can leave the bottom of the frame one update behind.
    void syncCrop() {
        SurfaceView view = player.get();
        if (view == null || Build.VERSION.SDK_INT < 33 || !view.isAttachedToWindow()) return;
        SurfaceControl control = view.getSurfaceControl();
        if (control == null || !control.isValid()) return;
        SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
        transaction.setCrop(control, new Rect(0, 0, view.getWidth(), view.getHeight()));
        if (view.getRootSurfaceControl() != null && view.getRootSurfaceControl().applyTransactionOnDraw(transaction)) return;
        try (SurfaceControl.Transaction fallback = transaction) {
            fallback.apply();
        }
    }

    private FeedBar(View tabs, View spacer, int tabBottom, boolean surface) {
        View gesture = surface ? gestureBacking(tabs, tabBottom) : null;
        View status = surface ? statusBacking(tabs) : null;
        statusArea = new WeakReference<>(status);
        statusShade = status == null ? null : new VideoShade(android.graphics.Color.TRANSPARENT);
        previousStatus = status == null ? null : status.getBackground();
        shade = surface ? new VideoShade(TAB_TINT) : new ColorDrawable(TAB_TINT);
        gestureShade = gesture == null ? null : new VideoShade(TAB_TINT);
        this.tabs = new WeakReference<>(tabs);
        this.spacer = new WeakReference<>(spacer);
        gestureArea = new WeakReference<>(gesture);
        previousGesture = gesture == null ? null : gesture.getBackground();
        bottom = tabBottom + (gesture == null ? 0 : gesture.getHeight());
        previous = tabs.getBackground();
        spacerAlpha = spacer.getAlpha();
    }

    // The title container can paint over the status inset even when the
    // video already spans the full display. Leave the system icons alone.
    private static View statusBacking(View tabs) {
        WindowInsets insets = tabs.getRootWindowInsets();
        if (insets == null || Build.VERSION.SDK_INT < 31) return null;
        int inset = insets.getInsets(WindowInsets.Type.statusBars()).top;
        if (inset == 0) return null;
        int id = Views.hostId(tabs, "title_bar_container");
        View title = id == 0 ? null : tabs.getRootView().findViewById(id);
        if (!(title instanceof ViewGroup)) return null;
        View backing = ((ViewGroup) title).getChildAt(0);
        if (backing == null || backing.getClass() != View.class || backing.isClickable()
                || backing.getWidth() != tabs.getWidth() || backing.getHeight() != inset) return null;
        int[] at = new int[2];
        backing.getLocationOnScreen(at);
        return at[1] == 0 ? backing : null;
    }

    // TikTok draws its own solid view in the gesture inset below the tab strip.
    // Match its exact dimensions and position, avoiding three-button navigation.
    private static View gestureBacking(View tabs, int tabBottom) {
        if (Build.VERSION.SDK_INT < 31) return null;
        WindowInsets insets = tabs.getRootWindowInsets();
        if (insets == null || insets.isVisible(WindowInsets.Type.ime())) return null;
        int inset = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        if (inset <= 0 || inset > 32 * tabs.getResources().getDisplayMetrics().density
                || insets.getInsets(WindowInsets.Type.tappableElement()).bottom != 0) return null;
        int[] at = new int[2];
        View root = tabs.getRootView();
        root.getLocationOnScreen(at);
        if (tabBottom + inset != at[1] + root.getHeight()) return null;
        for (ViewParent p = tabs.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup group = (ViewGroup) p;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getClass() != View.class || !child.isShown() || child.isClickable()
                        || child.getHeight() != inset || child.getWidth() != tabs.getWidth()) continue;
                child.getLocationOnScreen(at);
                if (at[1] == tabBottom) return child;
            }
        }
        return null;
    }

    static FeedBar find(ViewGroup pager, boolean surface) {
        // SurfaceControl.Transaction.setCrop is public from Android 13.
        // Older players keep the regular viewport without changing the bars.
        if (surface && Build.VERSION.SDK_INT < 33) return null;
        if (!(pager.getParent() instanceof ViewGroup)) return null;
        ViewGroup wrapper = (ViewGroup) pager.getParent();
        if (!(wrapper.getParent() instanceof ViewGroup)) return null;
        ViewGroup container = (ViewGroup) wrapper.getParent();
        int index = container.indexOfChild(wrapper) + 1;
        View space = container.getChildAt(index);
        while (space != null && space.getVisibility() == View.GONE) space = container.getChildAt(++index);
        if (space == null || space.getClass() != View.class || space.getTop() != wrapper.getBottom()
                || space.getWidth() != pager.getWidth() || space.getHeight() <= 0
                || space.getHeight() > pager.getHeight() / 6) return null;
        Rect area = new Rect();
        if (!space.getGlobalVisibleRect(area)) return null;
        // Search siblings along this branch, not arbitrary controls in the feed.
        for (View branch = container; branch.getParent() instanceof ViewGroup; ) {
            ViewGroup parent = (ViewGroup) branch.getParent();
            for (int i = 0; i < parent.getChildCount(); i++) {
                View tab = parent.getChildAt(i);
                if (tab == branch || !(tab instanceof ViewGroup) || tab.getHeight() != space.getHeight()
                        || tab.getWidth() != space.getWidth() || ((ViewGroup) tab).getChildCount() < 2) continue;
                Rect rect = new Rect();
                if (tab.getGlobalVisibleRect(rect) && rect.equals(area)) {
                    int[] at = new int[2];
                    tab.getLocationOnScreen(at);
                    int end = at[1] + tab.getHeight();
                    return new FeedBar(tab, space, end, surface);
                }
            }
            branch = parent;
        }
        return null;
    }

    void apply(View video, ViewGroup pager) {
        View strip = tabs.get(), space = spacer.get();
        if (strip == null || space == null) return;
        space.setAlpha(0f);
        strip.setBackground(shade);
        View status = statusArea.get();
        if (status != null) status.setBackground(statusShade);
        View gesture = gestureArea.get();
        if (gesture != null) gesture.setBackground(gestureShade);
        if (video instanceof SurfaceView) {
            player = new WeakReference<>((SurfaceView) video);
            syncCrop();
            video.invalidate();
            return;
        }

        // TextureView draws inside the view hierarchy, unlike SurfaceView.
        View child = video;
        for (ViewParent p = video.getParent(); p instanceof ViewGroup && p != space.getParent(); p = p.getParent()) {
            ViewGroup group = (ViewGroup) p;
            // The next page starts at the top of the tab strip. Draw the
            // current page above its cached neighbor while it overflows.
            if (group == pager) {
                page = new WeakReference<>(child);
                oldZ = child.getTranslationZ();
                child.setTranslationZ(oldZ + 1f);
            }
            child = group;
            if (group.getClipChildren()) {
                clipped.add(new WeakReference<>(group));
                group.setClipChildren(false);
            }
        }
    }

    void restore() {
        View status = statusArea.get();
        if (status != null && status.getBackground() == statusShade) status.setBackground(previousStatus);
        View gesture = gestureArea.get();
        if (gesture != null && gesture.getBackground() == gestureShade)
            gesture.setBackground(previousGesture);
        player.clear();
        View item = page.get();
        if (item != null && item.getTranslationZ() == oldZ + 1f) item.setTranslationZ(oldZ);
        for (WeakReference<ViewGroup> reference : clipped) {
            ViewGroup group = reference.get();
            if (group != null) group.setClipChildren(true);
        }
        View strip = tabs.get(), space = spacer.get();
        if (strip != null && strip.getBackground() == shade) strip.setBackground(previous);
        if (space != null && space.getAlpha() == 0f) space.setAlpha(spacerAlpha);
    }
}
