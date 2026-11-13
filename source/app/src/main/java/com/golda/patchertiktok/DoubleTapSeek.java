package com.golda.patchertiktok;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/**
 * Double-tapping the left or right edge of a feed video rewinds or skips forward by the
 * configured step and suppresses the double-tap like for that edge tap.
 */
final class DoubleTapSeek {
    private static final String PANEL = "com.ss.android.ugc.aweme.feed.panel.BaseListFragmentPanel";
    private static final String ABILITY = "com.ss.android.ugc.feed.platform.panel.player.IPlayerComponentAbility";
    private static final String HANDLER = "com.ss.android.ugc.feed.platform.panel.digg.DiggPanelComponent";
    private static final String PILL_TAG = "tiktokpatchxposed.seekPill";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Method currentAweme;
    private static Method playerAbility;
    private static Class<?> handlerType;
    private static WeakReference<Object> activePanel = new WeakReference<>(null);
    private static long lastTapAt;
    private static Runnable hidePill;

    private DoubleTapSeek() { }

    static void install(ClassLoader loader) {
        Touch.install();
        Class<?> panelType = Hooks.findClass(PANEL, loader);
        Class<?> handler = Hooks.findClass(HANDLER, loader);
        if (panelType == null || handler == null) {
            RuntimeLog.log("double tap seek unavailable: feed panel not found");
            return;
        }
        currentAweme = RenderedAdSkip.currentAweme(panelType);
        for (Method method : Reflect.methods(panelType)) {
            if (method.getParameterTypes().length == 0 && ABILITY.equals(method.getReturnType().getName())) {
                method.setAccessible(true);
                playerAbility = method;
                break;
            }
        }
        if (currentAweme == null || playerAbility == null) {
            RuntimeLog.log("double tap seek unavailable: player not found");
            return;
        }
        currentAweme.setAccessible(true);

        int panelHooks = 0;
        for (Method method : Reflect.methods(panelType)) {
            if (!"onRenderFirstFrame".equals(method.getName()) || method.getReturnType() != void.class) continue;
            Hooks.hook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    activePanel = new WeakReference<>(param.thisObject);
                }
            });
            panelHooks++;
        }

        int tapHooks = Hooks.hookAll(handler, "handleDoubleClick", new Hooks.Hook() {
            @Override protected void before(Hooks.Call param) {
                int direction = direction();
                if (!Prefs.on(Prefs.DOUBLE_TAP_SEEK) || direction == 0) return;
                param.setResult(null);
                long now = SystemClock.uptimeMillis();
                boolean fresh = DoubleTapSeekPolicy.startsNewSeek(now, lastTapAt);
                lastTapAt = now;
                if (fresh) seek(direction);
            }
        });
        if (tapHooks > 0) handlerType = handler;
        RuntimeLog.log("double tap seek: panel=" + panelHooks + " tap=" + tapHooks);
    }

    /** True when this double tap belongs to the seek, so the like hook must let it through. */
    static boolean claims(Object handler) {
        return handlerType != null && handlerType.isInstance(handler) && Prefs.on(Prefs.DOUBLE_TAP_SEEK) && direction() != 0;
    }

    private static int direction() {
        View window = Touch.window();
        return DoubleTapSeekPolicy.edgeDirection(Touch.x(), window == null ? 0 : window.getWidth());
    }

    private static void seek(int direction) {
        Object panel = activePanel.get();
        Object aweme = ResumePosition.invoke(currentAweme, panel);
        long duration = aweme == null ? 0L : ResumePosition.duration(aweme);
        if (duration <= 0L) return;
        Object position = Reflect.call(ResumePosition.invoke(playerAbility, panel), "getCurrentPosition");
        if (!(position instanceof Number) || ((Number) position).longValue() < 0L) return;

        int stepSeconds = DoubleTapSeekPolicy.normalizeStepSeconds(Prefs.number(Prefs.DOUBLE_TAP_SEEK_SECONDS));
        long targetMs = DoubleTapSeekPolicy.targetPositionMs(((Number) position).longValue(), duration, direction, stepSeconds);
        Object manager = Reflect.call(panel, "getPlayerManager");
        Method seek = ResumePosition.seek(manager);
        if (seek == null) return;
        try {
            seek.invoke(manager, DoubleTapSeekPolicy.targetPercent(targetMs, duration));
        } catch (Throwable error) {
            Safe.log("double tap seek", error);
            return;
        }
        showIndicator(Touch.window(), direction, stepSeconds);
    }

    private static void showIndicator(View window, int direction, int seconds) {
        if (!(window instanceof ViewGroup)) return;
        MAIN.post(Safe.run("seek indicator", () -> {
            ViewGroup root = (ViewGroup) window;
            TextView pill = root.findViewWithTag(PILL_TAG);
            if (pill == null) {
                pill = new TextView(root.getContext());
                pill.setTag(PILL_TAG);
                pill.setTextColor(Color.WHITE);
                pill.setTypeface(Typeface.DEFAULT_BOLD);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                int padH = dp(root, 14);
                int padV = dp(root, 8);
                pill.setPadding(padH, padV, padH, padV);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xAA000000);
                bg.setCornerRadius(dp(root, 20));
                pill.setBackground(bg);
                root.addView(pill, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pill.getLayoutParams();
            lp.gravity = (direction < 0 ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
            int margin = dp(root, 28);
            lp.setMarginStart(direction < 0 ? margin : 0);
            lp.setMarginEnd(direction > 0 ? margin : 0);
            pill.setLayoutParams(lp);
            String step = String.format(I18n.get(I18n.S.DOUBLE_TAP_SEEK_SECONDS), seconds);
            pill.setText(direction < 0 ? "\u00AB " + step : step + " \u00BB");
            pill.animate().cancel();
            pill.setAlpha(1f);
            pill.setVisibility(View.VISIBLE);

            if (hidePill != null) MAIN.removeCallbacks(hidePill);
            TextView target = pill;
            hidePill = () -> target.animate().alpha(0f).setDuration(200L)
                    .withEndAction(() -> target.setVisibility(View.GONE)).start();
            MAIN.postDelayed(hidePill, 650L);
        }));
    }

    private static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }
}
