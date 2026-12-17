package com.golda.patchertiktok;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;

import java.lang.ref.WeakReference;

/** Follows the active feed pager. Only the video surface is scaled. */
final class SmartFill {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable APPLY = Safe.run("smart fill", SmartFill::apply);
    private static final Runnable RETRY = Safe.run("smart fill", SmartFill::update);
    private static final Choreographer.FrameCallback NEXT_FRAME = time -> RETRY.run();
    private static final View.OnLayoutChangeListener LAYOUT = (v, l, t, r, b, ol, ot, or, ob) -> refresh();
    private static final ViewTreeObserver.OnPreDrawListener DRAW =
            Safe.preDraw("smart fill draw", SmartFill::beforeDraw);
    private static final View.OnAttachStateChangeListener ATTACH = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) { }
        @Override public void onViewDetachedFromWindow(View v) {
            if (v == pager.get()) {
                watch(null);
                restore();
            } else if (v == video.get()) {
                restore();
                refresh();
            }
        }
    };

    private static WeakReference<ViewGroup> pager = new WeakReference<>(null);
    private static WeakReference<View> video = new WeakReference<>(null);
    private static volatile boolean enabled;
    private static long retryUntil;
    private static int lastScroll;
    private static int pendingDraws;
    private static int targetTop;
    private static float centeredY;
    private static boolean incoming;
    private static FeedBar bar;
    private static float zoom = 1f, originalY, appliedY;

    private SmartFill() { }

    static void settingsChanged() {
        if (enabled != Prefs.on(Prefs.SMART_FILL)) refresh();
    }

    static void refresh() {
        if (!enabled && !Prefs.on(Prefs.SMART_FILL)) return;
        MAIN.removeCallbacks(APPLY);
        MAIN.post(APPLY);
    }

    private static void apply() {
        Choreographer.getInstance().removeFrameCallback(NEXT_FRAME);
        enabled = Prefs.on(Prefs.SMART_FILL);
        retryUntil = SystemClock.uptimeMillis() + 300;
        update();
    }

    private static void watch(ViewGroup next) {
        ViewGroup old = pager.get();
        if (old == next) return;
        if (old != null) {
            old.removeOnLayoutChangeListener(LAYOUT);
            old.removeOnAttachStateChangeListener(ATTACH);
            old.getViewTreeObserver().removeOnPreDrawListener(DRAW);
        }
        pager = new WeakReference<>(next);
        if (next != null) {
            lastScroll = next.getScrollY();
            next.addOnLayoutChangeListener(LAYOUT);
            next.addOnAttachStateChangeListener(ATTACH);
            next.getViewTreeObserver().addOnPreDrawListener(DRAW);
        }
    }

    // Run after layout, before either edge is drawn. Android can recompute
    // the surface crop again on the final layout after a fling.
    private static boolean beforeDraw() {
        ViewGroup feed = pager.get();
        if (feed == null) return true;
        int y = feed.getScrollY(), height = feed.getHeight();
        if (y != lastScroll && height > 0) {
            boolean changed = Math.round((float) lastScroll / height) != Math.round((float) y / height);
            lastScroll = y;
            pendingDraws = 3;
            if (changed || y % height == 0) {
                MAIN.removeCallbacks(APPLY);
                apply();
            }
            alignIncoming(feed);
        }
        if (pendingDraws > 0) {
            pendingDraws--;
            if (bar != null) bar.syncCrop();
        }
        return true;
    }

    private static void alignIncoming(ViewGroup feed) {
        View view = video.get();
        if (!incoming || bar == null || view == null || view.getTranslationY() != appliedY) return;
        int remaining = feed.getScrollY() - targetTop;
        appliedY = centeredY + SmartFillPolicy.settleOffset(remaining, feed.getHeight());
        view.setTranslationY(appliedY);
        if (remaining == 0) incoming = false;
    }

    private static void update() {
        ViewGroup feed = enabled ? AutoScroll.videoPager() : null;
        watch(feed != null && feed.isAttachedToWindow() ? feed : null);
        Rect bounds = new Rect();
        if (pager.get() == null || !feed.getGlobalVisibleRect(bounds)) {
            restore();
            return;
        }

        // The first frame can arrive before the selected page finishes layout.
        Rect page = new Rect();
        for (int i = 0; i < feed.getChildCount(); i++) {
            View child = feed.getChildAt(i);
            if (!child.getGlobalVisibleRect(page) || !page.contains(bounds.centerX(), bounds.centerY())) continue;
            SurfaceSearch search = new SurfaceSearch();
            search.find(child, bounds);
            if (search.best != null && fit(feed, search.best, child.getTop() - feed.getScrollY())) return;
            break;
        }
        if (SystemClock.uptimeMillis() < retryUntil) {
            Choreographer.getInstance().postFrameCallback(NEXT_FRAME);
        } else restore();
    }

    /** Return false only while waiting for the surface to settle. */
    private static boolean fit(ViewGroup feed, View view, int pageOffset) {
        if (view == video.get() && bar != null && view.getScaleX() == zoom && view.getScaleY() == zoom
                && view.getTranslationY() == appliedY && view.getClipBounds() == null
                && view.getHeight() * zoom >= bar.bottom - 1f
                && view.getWidth() == feed.getWidth()) {
            pendingDraws = 3;
            view.invalidate();
            return true;
        }
        restore();
        if (view.getClipBounds() != null || view.getScaleX() != 1f || view.getScaleY() != 1f) return true;
        int w = view.getWidth(), h = view.getHeight(), width = feed.getWidth();
        int[] at = new int[2];
        feed.getLocationOnScreen(at);
        int top = at[1];
        FeedBar tabs = h > w ? FeedBar.find(feed, view instanceof SurfaceView) : null;
        int height = tabs == null ? 0 : tabs.bottom - top;
        float scale = SmartFillPolicy.fullScreen(w, h, width, height);
        if (scale == 1f && !SmartFillPolicy.alreadyCovers(w, h, width, height)) {
            // The regular viewport can extend behind the status bar.
            tabs = null;
            WindowInsets insets = feed.getRootWindowInsets();
            int inset = insets == null ? 0 : Math.max(0, Views.bars(feed, insets, false).top - top);
            top += inset;
            height = feed.getHeight() - inset;
            scale = SmartFillPolicy.scale(w, h, width, height);
        }
        view.getLocationOnScreen(at);
        float offset = top + pageOffset - at[1] + (height - h) / 2f;
        if (scale > 1f && Math.abs(offset) > height * 0.10f) return false;

        video = new WeakReference<>(view);
        view.addOnAttachStateChangeListener(ATTACH);
        view.addOnLayoutChangeListener(LAYOUT);
        if (scale == 1f && tabs == null) return true;
        originalY = view.getTranslationY();
        centeredY = appliedY = originalY + offset;
        targetTop = feed.getScrollY() + pageOffset;
        incoming = pageOffset != 0;
        zoom = scale;
        bar = tabs;
        view.setTranslationY(appliedY);
        view.setScaleX(scale);
        view.setScaleY(scale);
        if (bar != null) {
            alignIncoming(feed);
            pendingDraws = 3;
            bar.apply(view, feed);
        }
        return true;
    }

    private static void restore() {
        incoming = false;
        boolean transformed = bar != null || zoom != 1f;
        if (bar != null) bar.restore();
        bar = null;
        View view = video.get();
        video.clear();
        if (view != null) {
            view.removeOnLayoutChangeListener(LAYOUT);
            view.removeOnAttachStateChangeListener(ATTACH);
            if (transformed && view.getTranslationY() == appliedY) view.setTranslationY(originalY);
            if (zoom != 1f && view.getScaleX() == zoom && view.getScaleY() == zoom) {
                view.setScaleX(1f);
                view.setScaleY(1f);
            }
        }
        zoom = 1f;
    }

    /** Largest centered surface on the visible page, excluding small previews. */
    private static final class SurfaceSearch {
        View best;
        long area;

        void find(View view, Rect bounds) {
            if (view.getVisibility() != View.VISIBLE || view.getAlpha() == 0f) return;
            if (view instanceof TextureView || view instanceof SurfaceView) {
                Rect rect = new Rect();
                if (!view.getGlobalVisibleRect(rect) || !rect.intersect(bounds)
                        || !rect.contains(bounds.centerX(), bounds.centerY())) return;
                long size = (long) rect.width() * rect.height();
                if (size > area && size * 6 >= (long) bounds.width() * bounds.height()) {
                    best = view;
                    area = size;
                }
            } else if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) find(group.getChildAt(i), bounds);
            }
        }
    }
}
