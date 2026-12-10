package com.golda.patchertiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.reflect.Method;

/**
 * Applies the active {@link ThemeEngine.Profile} (custom full theme, AMOLED, or accent color)
 * across TikTok's resources, views, drawables, icons, text, and system window bars.
 */
final class AccentColor {
    static final int BRAND = ThemeEngine.BRAND_PRIMARY;
    private static final String TUX_ICON = "com.bytedance.tux.drawable.TuxIconDrawable";
    private static final String TUX_ICON_VIEW = "com.bytedance.tux.icon.TuxIconView";
    private static final String TUX_TEXT_VIEW = "com.bytedance.tux.input.TuxTextView";
    private static final String TUX_TAG = "com.bytedance.tux.tag.TuxTag";
    private static final ThreadLocal<Boolean> REENTERING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static volatile ThemeEngine.Profile profile;
    private static volatile int accent;
    private static volatile boolean recolor;
    private static volatile boolean fullTheme;
    private static volatile boolean amoled;
    private static int hooks;

    private AccentColor() { }

    static void install() {
        profile = ThemeEngine.fromPrefs();
        accent = profile.accent;
        recolor = profile.recolorAccent();
        fullTheme = profile.customTheme;
        amoled = profile.legacyAmoled;
        if (!profile.active()) return;

        hookColors(Resources.class);
        hookColors(TypedArray.class);
        hooks += Hooks.hookAll(Color.class, "parseColor", ROLE_HOOK(ThemeEngine.ROLE_GENERAL));
        hooks += Hooks.hookAll(TypedArray.class, "getComplexColor", LIST);
        hooks += Hooks.hookAll(Resources.Theme.class, "resolveAttribute", THEME);
        hooks += Hooks.hookAll(GradientDrawable.class, "setColor", ARG_HOOK(ThemeEngine.ROLE_SURFACE));
        hooks += Hooks.hookAll(GradientDrawable.class, "setColors", GRADIENT_COLORS);
        hooks += Hooks.hookAll(GradientDrawable.class, "setStroke", OUTLINE_ARGUMENT);
        hooks += Hooks.hookAll(GradientDrawable.class, "updateGradientDrawableStroke", OUTLINE);
        hooks += Hooks.hookAll(ColorDrawable.class, "setColor", ARG_HOOK(ThemeEngine.ROLE_SURFACE));
        hooks += Hooks.hookConstructors(ColorDrawable.class, ARG_HOOK(ThemeEngine.ROLE_SURFACE));
        hooks += Hooks.hookAll(View.class, "setBackgroundColor", ARG_HOOK(ThemeEngine.ROLE_SURFACE));
        hooks += Hooks.hookAll(View.class, "setBackgroundTintList", ARG_HOOK(ThemeEngine.ROLE_SURFACE));
        hooks += Hooks.hookAll(TextView.class, "setTextColor", ARG_HOOK(ThemeEngine.ROLE_TEXT));
        hooks += Hooks.hookAll(TextView.class, "setLinkTextColor", ARG_HOOK(ThemeEngine.ROLE_TEXT));

        if (fullTheme || amoled) {
            hooks += Hooks.hookAll(Window.class, "setStatusBarColor", ARG_HOOK(ThemeEngine.ROLE_BAR));
            hooks += Hooks.hookAll(Window.class, "setNavigationBarColor", ARG_HOOK(ThemeEngine.ROLE_BAR));
            if (Build.VERSION.SDK_INT >= 28) {
                hooks += Hooks.hookAll(Window.class, "setNavigationBarDividerColor", ARG_HOOK(ThemeEngine.ROLE_BAR));
            }
            hooks += Hooks.hookAll(Activity.class, "onResume", WINDOW_BARS);
            hooks += Hooks.hookAll(Dialog.class, "show", DIALOG_BARS);
        }

        if (recolor || fullTheme) {
            hooks += Hooks.hookAll(Color.class, "argb", ROLE_HOOK(ThemeEngine.ROLE_GENERAL));
            hooks += Hooks.hookAll(Color.class, "rgb", ROLE_HOOK(ThemeEngine.ROLE_GENERAL));
            hooks += Hooks.hookConstructors(TextView.class, TEXT_SYNC);
            hooks += Hooks.hookAll(TextView.class, "setTextAppearance", TEXT_SYNC);
            hooks += Hooks.hookAll(TextView.class, "setText", TEXT_FAST_SYNC);
            hooks += Hooks.hookAll(View.class, "onAttachedToWindow", ATTACH_SYNC);
            hooks += Hooks.hookAll(android.graphics.Paint.class, "setColor", PAINT_COLOR);
            hooks += Hooks.hookAll(ImageView.class, "onDraw", IMAGE_ON_DRAW);
            hooks += Hooks.hookConstructors(android.text.style.ForegroundColorSpan.class, ARG_HOOK(ThemeEngine.ROLE_TEXT));
            hooks += Hooks.hookAll(TextView.class, "setCompoundDrawableTintList", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(TextView.class, "setCompoundDrawables", COMPOUND_PICTURES);
            hooks += Hooks.hookAll(TextView.class, "setCompoundDrawablesRelative", COMPOUND_PICTURES);
            hooks += Hooks.hookAll(TextView.class, "setCompoundDrawablesWithIntrinsicBounds", COMPOUND_PICTURES);
            hooks += Hooks.hookAll(TextView.class, "setCompoundDrawablesRelativeWithIntrinsicBounds", COMPOUND_PICTURES);
            hooks += Hooks.hookAll(ImageView.class, "setImageTintList", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(ImageView.class, "setColorFilter", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(ImageView.class, "setImageResource", ICON_VIEW_SYNC);
            hooks += Hooks.hookAll(CompoundButton.class, "setButtonTintList", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(Drawable.class, "setTint", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(Drawable.class, "setTintList", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(Drawable.class, "setColorFilter", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookConstructors(android.graphics.PorterDuffColorFilter.class, ARG_HOOK(ThemeEngine.ROLE_TINT));
            if (Build.VERSION.SDK_INT >= 29) {
                hooks += Hooks.hookConstructors(android.graphics.BlendModeColorFilter.class, ARG_HOOK(ThemeEngine.ROLE_TINT));
            }
            hooks += Hooks.hookAll(ImageView.class, "setImageDrawable", PICTURE);
        }
        if (recolor) {
            hooks += Hooks.hookConstructors(android.graphics.ColorMatrixColorFilter.class, MATRIX);
        }
        RuntimeLog.log("colors: hooks=" + hooks + " accent=" + recolor + " full=" + fullTheme + " amoled=" + amoled);
    }

    static void installIcons(ClassLoader loader) {
        if (!recolor && !fullTheme) return;

        Class<?> tuxText = Hooks.findClass(TUX_TEXT_VIEW, loader);
        if (tuxText != null) {
            hooks += Hooks.hookConstructors(tuxText, TEXT_SYNC);
            hooks += Hooks.hookAll(tuxText, "setTextColorRes", TEXT_SYNC);
            hooks += Hooks.hookAll(tuxText, "setTuxFont", TEXT_SYNC);
        }

        Class<?> tuxTag = Hooks.findClass(TUX_TAG, loader);
        if (tuxTag != null) {
            hooks += Hooks.hookAll(tuxTag, "setTagBackgroundColor", ARG_HOOK(ThemeEngine.ROLE_SURFACE));
            hooks += Hooks.hookAll(tuxTag, "setTagTextColor", ARG_HOOK(ThemeEngine.ROLE_TEXT));
            hooks += Hooks.hookAll(tuxTag, "setIconTintColor", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookConstructors(tuxTag, TEXT_SYNC);
        }

        Class<?> tuxIconView = Hooks.findClass(TUX_ICON_VIEW, loader);
        if (tuxIconView != null) {
            hooks += Hooks.hookAll(tuxIconView, "setTintColor", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(tuxIconView, "setTintColorStateList$tux_theme_release", ARG_HOOK(ThemeEngine.ROLE_TINT));
            hooks += Hooks.hookAll(tuxIconView, "setTintColorRes", ICON_VIEW_SYNC);
            hooks += Hooks.hookAll(tuxIconView, "setTuxIcon", ICON_VIEW_SYNC);
            hooks += Hooks.hookAll(tuxIconView, "setIconRes", ICON_VIEW_SYNC);
            hooks += Hooks.hookConstructors(tuxIconView, ICON_VIEW_SYNC);
        }

        Class<?> icon = Hooks.findClass(TUX_ICON, loader);
        if (icon == null) {
            RuntimeLog.log("accent color: picture icons not found");
            return;
        }
        for (Method method : Reflect.methods(icon)) {
            Class<?>[] p = method.getParameterTypes();
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class
                    && p.length == 2 && p[0] == Drawable.class && p[1] == int.class) {
                Hooks.hook(method, ARG_HOOK(ThemeEngine.ROLE_TINT));
                hooks++;
            }
        }
        java.util.List<java.lang.reflect.Field> dFields = new java.util.ArrayList<>();
        java.util.List<java.lang.reflect.Field> cslFields = new java.util.ArrayList<>();
        java.util.List<java.lang.reflect.Field> intFields = new java.util.ArrayList<>();
        for (java.lang.reflect.Field field : Reflect.fields(icon)) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            Class<?> ft = field.getType();
            if (ft == Drawable.class) {
                field.setAccessible(true);
                dFields.add(field);
            } else if (ft == ColorStateList.class) {
                field.setAccessible(true);
                cslFields.add(field);
            } else if (ft == Integer.class) {
                field.setAccessible(true);
                intFields.add(field);
            }
        }
        iconFields = dFields;
        iconCslFields = cslFields;
        iconIntFields = intFields;
        iconClass = icon;
        hooks += Hooks.hookAll(icon, "draw", new Hooks.Hook() {
            @Override protected void before(Hooks.Call param) {
                syncTuxIconDrawable(param.thisObject);
            }
        });
        Hooks.hookConstructors(icon, new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                syncTuxIconDrawable(param.thisObject);
            }
        });
    }

    private static void syncTuxIconDrawable(Object target) {
        if (target == null) return;
        for (java.lang.reflect.Field field : iconIntFields) {
            try {
                Object val = field.get(target);
                if (val instanceof Integer) {
                    int color = (Integer) val;
                    int alpha = (color >>> 24) & 0xFF;
                    // Real ARGB tint colors have non-zero alpha and are never Android 0x7F resIds.
                    if (alpha != 0 && alpha != 0x7F) {
                        int mapped = swap(color, ThemeEngine.ROLE_TINT);
                        if (mapped != color) field.set(target, mapped);
                    }
                }
            } catch (IllegalAccessException ignored) { }
        }
        for (java.lang.reflect.Field field : iconCslFields) {
            try {
                Object val = field.get(target);
                if (val instanceof ColorStateList) {
                    ColorStateList list = (ColorStateList) val;
                    ColorStateList swapped = swap(list, ThemeEngine.ROLE_TINT);
                    if (swapped != list) field.set(target, swapped);
                }
            } catch (IllegalAccessException ignored) { }
        }
        for (java.lang.reflect.Field field : iconFields) {
            try {
                Object picture = field.get(target);
                if (picture instanceof Drawable) swapFilter((Drawable) picture);
            } catch (IllegalAccessException ignored) { }
        }
    }

    private static final Hooks.Hook MATRIX = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            if (param.args.length != 1) return;
            float[] matrix = param.args[0] instanceof float[] ? (float[]) param.args[0]
                    : param.args[0] instanceof android.graphics.ColorMatrix ? ((android.graphics.ColorMatrix) param.args[0]).getArray() : null;
            if (matrix == null || matrix.length != 20) return;
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 4; column++) if (matrix[row * 5 + column] != 0f) return;
            }
            int rgb = (Math.round(matrix[4]) << 16) | (Math.round(matrix[9]) << 8) | Math.round(matrix[14]);
            if (!isBrand(rgb)) return;
            float[] swapped = matrix.clone();
            swapped[4] = (accent >> 16) & 0xFF;
            swapped[9] = (accent >> 8) & 0xFF;
            swapped[14] = accent & 0xFF;
            param.args[0] = param.args[0] instanceof float[] ? swapped : new android.graphics.ColorMatrix(swapped);
        }
    };

    private static void syncTextView(TextView tv) {
        if (Boolean.TRUE.equals(REENTERING.get())) return;
        REENTERING.set(Boolean.TRUE);
        try {
            ColorStateList colors = tv.getTextColors();
            if (colors != null) {
                ColorStateList swapped = swap(colors, ThemeEngine.ROLE_TEXT);
                if (swapped != colors) tv.setTextColor(swapped);
            }
            ColorStateList links = tv.getLinkTextColors();
            if (links != null) {
                ColorStateList swappedLinks = swap(links, ThemeEngine.ROLE_TEXT);
                if (swappedLinks != links) tv.setLinkTextColor(swappedLinks);
            }
            for (Drawable d : tv.getCompoundDrawablesRelative()) if (d != null) recolorTree(d, 0);
            for (Drawable d : tv.getCompoundDrawables()) if (d != null) recolorTree(d, 0);
        } finally {
            REENTERING.set(Boolean.FALSE);
        }
    }

    private static void syncImageView(ImageView iv) {
        if (Boolean.TRUE.equals(REENTERING.get())) return;
        REENTERING.set(Boolean.TRUE);
        try {
            ColorStateList tint = iv.getImageTintList();
            if (tint != null) {
                ColorStateList swapped = swap(tint, ThemeEngine.ROLE_TINT);
                if (swapped != tint) iv.setImageTintList(swapped);
            }
            Drawable d = iv.getDrawable();
            if (d != null) {
                if (iconClass != null && iconClass.isInstance(d)) syncTuxIconDrawable(d);
                else recolorTree(d, 0, iv);
            }
        } finally {
            REENTERING.set(Boolean.FALSE);
        }
    }

    private static final Hooks.Hook TEXT_SYNC = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (param.thisObject instanceof TextView) syncTextView((TextView) param.thisObject);
        }
    };

    private static final Hooks.Hook TEXT_FAST_SYNC = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (Boolean.TRUE.equals(REENTERING.get()) || !(param.thisObject instanceof TextView)) return;
            TextView tv = (TextView) param.thisObject;
            int cur = tv.getCurrentTextColor();
            if (swap(cur, ThemeEngine.ROLE_TEXT) != cur) {
                syncTextView(tv);
                return;
            }
            for (Drawable d : tv.getCompoundDrawablesRelative()) {
                if (d != null) { syncTextView(tv); return; }
            }
            for (Drawable d : tv.getCompoundDrawables()) {
                if (d != null) { syncTextView(tv); return; }
            }
        }
    };

    private static final java.util.Set<Class<?>> TAB_STRIP_CHECKED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static final Hooks.Hook ATTACH_SYNC = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (param.thisObject instanceof TextView) {
                syncTextView((TextView) param.thisObject);
            } else if (param.thisObject instanceof ImageView) {
                syncImageView((ImageView) param.thisObject);
            } else if (param.thisObject instanceof android.widget.LinearLayout
                    || param.thisObject instanceof android.widget.HorizontalScrollView) {
                syncTabIndicator((View) param.thisObject);
            }
        }
    };

    private static final Hooks.Hook PAINT_COLOR = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            if (param.args.length != 1 || !(param.args[0] instanceof Integer)) return;
            int c = (Integer) param.args[0];
            if (param.thisObject instanceof android.text.TextPaint) {
                int mapped = swap(c, ThemeEngine.ROLE_TEXT);
                if (mapped != c) param.args[0] = mapped;
                return;
            }
            if (!(param.thisObject instanceof android.graphics.Paint)) return;
            ThemeEngine.Profile p = profile;
            if (p == null || !p.active() || (c >>> 24) == 0) return;
            int rgb = c & 0xFFFFFF;
            if (p.recolorAccent() && ThemeEngine.nearAny(rgb, ThemeEngine.BRAND_REDS, 3)) {
                param.args[0] = (c & 0xFF000000) | p.accent;
            } else if (p.customTheme && p.secondary != 0x20D5EC && ThemeEngine.nearAny(rgb, ThemeEngine.BRAND_CYANS, 5)) {
                param.args[0] = (c & 0xFF000000) | p.secondary;
            }
        }
    };

    private static final Hooks.Hook IMAGE_ON_DRAW = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            if (Boolean.TRUE.equals(REENTERING.get()) || !(param.thisObject instanceof ImageView)) return;
            ImageView iv = (ImageView) param.thisObject;
            Drawable d = iv.getDrawable();
            if (d == null) return;
            if (iconClass != null && iconClass.isInstance(d)) return; // Already synced in TuxIconDrawable.draw
            int w = iv.getWidth();
            int h = iv.getHeight();
            if (w <= 0 || h <= 0 || w > 288 || h > 288) return;
            REENTERING.set(Boolean.TRUE);
            try {
                recolorTree(d, 0, iv);
            } finally {
                REENTERING.set(Boolean.FALSE);
            }
        }
    };

    private static void syncTabIndicator(View v) {
        Class<?> cls = v.getClass();
        String name = cls.getName();
        if (name.startsWith("android.") || name.startsWith("androidx.")) return;
        if (TAB_STRIP_CHECKED.add(cls)) {
            for (Method m : Reflect.methods(cls)) {
                String mn = m.getName();
                Class<?>[] p = m.getParameterTypes();
                if ((mn.equals("setSelectedIndicatorColor") || mn.equals("setSelectedTabIndicatorColor"))
                        && p.length == 1 && p[0] == int.class) {
                    Hooks.hook(m, ARG_HOOK(ThemeEngine.ROLE_TEXT));
                }
            }
        }
        try {
            Method getPaint = cls.getMethod("getMSelectedIndicatorPaint");
            Object paint = getPaint.invoke(v);
            if (paint instanceof android.graphics.Paint) {
                android.graphics.Paint mp = (android.graphics.Paint) paint;
                int c = mp.getColor();
                int mapped = swap(c, ThemeEngine.ROLE_TEXT);
                if (mapped != c) mp.setColor(mapped);
            }
        } catch (Throwable ignored) { }
    }

    private static final Hooks.Hook ICON_VIEW_SYNC = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (param.thisObject instanceof ImageView) syncImageView((ImageView) param.thisObject);
        }
    };

    private static final Hooks.Hook COMPOUND_PICTURES = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            for (Object arg : param.args) if (arg instanceof Drawable) recolorTree(arg, 0);
        }
    };

    private static final Hooks.Hook PICTURE = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            if (param.args.length > 0) {
                View host = param.thisObject instanceof View ? (View) param.thisObject : null;
                recolorTree(param.args[0], 0, host);
            }
        }
    };

    private static void recolorTree(Object drawable, int depth) {
        recolorTree(drawable, depth, null);
    }

    private static void recolorTree(Object drawable, int depth, View host) {
        if (depth > 4 || drawable == null) return;
        if (drawable instanceof android.graphics.drawable.BitmapDrawable) {
            recolor((android.graphics.drawable.BitmapDrawable) drawable);
        } else if (Build.VERSION.SDK_INT >= 23 && drawable instanceof android.graphics.drawable.DrawableWrapper) {
            recolorTree(((android.graphics.drawable.DrawableWrapper) drawable).getDrawable(), depth + 1, host);
        } else if (drawable instanceof android.graphics.drawable.DrawableContainer) {
            Drawable.ConstantState state = ((Drawable) drawable).getConstantState();
            if (state instanceof android.graphics.drawable.DrawableContainer.DrawableContainerState) {
                Drawable[] children = ((android.graphics.drawable.DrawableContainer.DrawableContainerState) state).getChildren();
                if (children != null) for (Drawable child : children) recolorTree(child, depth + 1, host);
            }
        } else if (drawable instanceof android.graphics.drawable.LayerDrawable) {
            android.graphics.drawable.LayerDrawable layers = (android.graphics.drawable.LayerDrawable) drawable;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) recolorTree(layers.getDrawable(i), depth + 1, host);
        } else if (iconClass != null && iconClass.isInstance(drawable)) {
            syncTuxIconDrawable(drawable);
        } else if (drawable instanceof Drawable) {
            recolorDrawable((Drawable) drawable, host);
        }
    }

    /** A bitmap or vector icon with TikTok's brand red, cyan, or monochrome tint is recolored to the active theme. */
    private static void swapFilter(Drawable picture) {
        recolorTree(picture, 0);
    }

    private static final byte BITMAP_NONE = 0;
    private static final byte BITMAP_RED = 1;
    private static final byte BITMAP_CYAN = 2;
    private static final byte BITMAP_MONO_WHITE = 3;
    private static final byte BITMAP_MONO_GREY = 4;
    private static final byte BITMAP_SHADOW_WHITE = 5;
    private static final byte BITMAP_MONO_DARK = 6;

    private static volatile Class<?> iconClass;
    private static volatile java.util.List<java.lang.reflect.Field> iconFields = java.util.Collections.emptyList();
    private static volatile java.util.List<java.lang.reflect.Field> iconCslFields = java.util.Collections.emptyList();
    private static volatile java.util.List<java.lang.reflect.Field> iconIntFields = java.util.Collections.emptyList();

    private static final class ProbeRecord {
        long lastMs;
        byte kind;
        android.graphics.ColorFilter applied;
    }

    private static final java.util.Map<android.graphics.Bitmap, Byte> CHECKED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<Drawable.ConstantState, Byte> VECTOR_CHECKED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<Drawable, ProbeRecord> DYNAMIC_PROBED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<View, android.graphics.ColorFilter> HOST_LAYER_FILTER =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final ThreadLocal<android.graphics.Bitmap> PROBE_BMP =
            ThreadLocal.withInitial(() -> android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888));
    private static volatile android.graphics.ColorMatrixColorFilter brandFilter;
    private static volatile android.graphics.ColorMatrixColorFilter cyanFilter;
    private static volatile android.graphics.ColorFilter monoPrimaryFilter;
    private static volatile android.graphics.ColorFilter monoMultiplyFilter;
    private static volatile android.graphics.ColorFilter monoSecondaryFilter;

    private static android.graphics.ColorMatrixColorFilter brandFilter() {
        if (!recolor) return null;
        if (brandFilter == null) brandFilter = new android.graphics.ColorMatrixColorFilter(brandMatrix(BRAND, accent));
        return brandFilter;
    }

    private static android.graphics.ColorMatrixColorFilter cyanFilter() {
        ThemeEngine.Profile p = profile;
        if (p == null || !p.customTheme || p.secondary == 0x20D5EC) return null;
        if (cyanFilter == null) cyanFilter = new android.graphics.ColorMatrixColorFilter(brandMatrix(0x20D5EC, p.secondary));
        return cyanFilter;
    }

    private static android.graphics.ColorFilter monoPrimaryFilter() {
        ThemeEngine.Profile p = profile;
        if (p == null || !p.customTheme) return null;
        boolean ok = p.darkTheme()
                ? ThemeEngine.relativeLuminance(p.textPrimary) >= 0.40
                : ThemeEngine.relativeLuminance(p.textPrimary) <= 0.45;
        if (!ok) return null;
        if (monoPrimaryFilter == null) {
            monoPrimaryFilter = new android.graphics.PorterDuffColorFilter(0xFF000000 | p.textPrimary, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        return monoPrimaryFilter;
    }

    private static android.graphics.ColorFilter monoMultiplyFilter() {
        ThemeEngine.Profile p = profile;
        if (p == null || !p.customTheme || !p.darkTheme() || ThemeEngine.relativeLuminance(p.textPrimary) < 0.40) return null;
        if (monoMultiplyFilter == null) {
            float r = ((p.textPrimary >> 16) & 0xFF) / 255f;
            float g = ((p.textPrimary >> 8) & 0xFF) / 255f;
            float b = (p.textPrimary & 0xFF) / 255f;
            monoMultiplyFilter = new android.graphics.ColorMatrixColorFilter(new float[]{
                    r, 0, 0, 0, 0,
                    0, g, 0, 0, 0,
                    0, 0, b, 0, 0,
                    0, 0, 0, 1, 0
            });
        }
        return monoMultiplyFilter;
    }

    private static android.graphics.ColorFilter monoSecondaryFilter() {
        ThemeEngine.Profile p = profile;
        if (p == null || !p.customTheme) return null;
        if (monoSecondaryFilter == null) {
            monoSecondaryFilter = new android.graphics.PorterDuffColorFilter(0xFF000000 | p.textSecondary, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        return monoSecondaryFilter;
    }

    private static android.graphics.ColorFilter filterFor(byte kind, boolean allowMono, boolean noExistingFilter) {
        if (kind == BITMAP_RED) return brandFilter();
        if (kind == BITMAP_CYAN) return cyanFilter();
        if (!allowMono || !noExistingFilter) return null;
        ThemeEngine.Profile p = profile;
        if (kind == BITMAP_MONO_WHITE && p != null && p.darkTheme()) return monoPrimaryFilter();
        if (kind == BITMAP_SHADOW_WHITE && p != null && p.darkTheme()) return monoMultiplyFilter();
        if (kind == BITMAP_MONO_DARK && p != null && !p.darkTheme()) return monoPrimaryFilter();
        if (kind == BITMAP_MONO_GREY) return monoSecondaryFilter();
        return null;
    }

    private static boolean isThemeFilter(android.graphics.ColorFilter f) {
        return f == brandFilter || f == cyanFilter || f == monoPrimaryFilter || f == monoMultiplyFilter || f == monoSecondaryFilter;
    }

    private static void applyFilterOrLayer(Drawable drawable, View host, android.graphics.ColorFilter filter) {
        android.graphics.ColorFilter current = drawable.getColorFilter();
        if (filter == null) {
            if (current != null && isThemeFilter(current)) {
                try { drawable.setColorFilter(null); } catch (RuntimeException ignored) { }
            }
            if (host != null && HOST_LAYER_FILTER.remove(host) != null) {
                host.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            return;
        }
        if (current == filter) return;
        try {
            drawable.setColorFilter(filter);
        } catch (RuntimeException ignored) { }
        // Drawables whose setColorFilter is a stub/unsupported (e.g. LottieDrawable) get compositor-level tinting.
        if (drawable.getColorFilter() == filter) {
            if (host != null && HOST_LAYER_FILTER.remove(host) != null) {
                host.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        } else if (host != null && HOST_LAYER_FILTER.get(host) != filter) {
            HOST_LAYER_FILTER.put(host, filter);
            android.graphics.Paint lp = new android.graphics.Paint();
            lp.setColorFilter(filter);
            host.setLayerType(View.LAYER_TYPE_HARDWARE, lp);
        }
    }

    private static void recolorDrawable(Drawable drawable, View host) {
        if (drawable instanceof android.graphics.drawable.ColorDrawable
                || drawable instanceof android.graphics.drawable.GradientDrawable
                || drawable instanceof android.graphics.drawable.InsetDrawable) {
            return;
        }
        int hostW = host != null ? host.getWidth() : 0;
        int hostH = host != null ? host.getHeight() : 0;
        int intrinsicW = drawable.getIntrinsicWidth();
        int intrinsicH = drawable.getIntrinsicHeight();
        int effW = hostW > 0 ? hostW : intrinsicW;
        int effH = hostH > 0 ? hostH : intrinsicH;
        if (effW <= 0 || effH <= 0 || effW > 288 || effH > 288) return;
        int drawW = intrinsicW > 0 ? intrinsicW : effW;
        int drawH = intrinsicH > 0 ? intrinsicH : effH;

        android.graphics.ColorFilter existing = drawable.getColorFilter();
        if (existing != null && !isThemeFilter(existing)) return;

        Drawable.ConstantState state = drawable.getConstantState();
        if (state != null) {
            Byte kind = VECTOR_CHECKED.get(state);
            if (kind == null) {
                kind = probeDrawableKind(drawable, drawW, drawH);
                VECTOR_CHECKED.put(state, kind);
            }
            if (kind == BITMAP_NONE) return;
            android.graphics.ColorFilter filter = filterFor(kind, true, existing == null || isThemeFilter(existing));
            if (filter != null) applyFilterOrLayer(drawable, host, filter);
            return;
        }

        // Dynamic drawables (LottieDrawable, Fresco RootDrawable) load/animate asynchronously.
        long now = android.os.SystemClock.uptimeMillis();
        ProbeRecord rec = DYNAMIC_PROBED.get(drawable);
        if (rec != null && now - rec.lastMs < 550) {
            if (rec.kind != BITMAP_NONE) {
                applyFilterOrLayer(drawable, host, filterFor(rec.kind, true, true));
            }
            return;
        }
        if (existing != null) {
            try { drawable.setColorFilter(null); } catch (RuntimeException ignored) { }
        }
        byte kind = probeDrawableKind(drawable, drawW, drawH);
        if (rec == null) {
            rec = new ProbeRecord();
            DYNAMIC_PROBED.put(drawable, rec);
        }
        rec.lastMs = now;
        rec.kind = kind;
        android.graphics.ColorFilter filter = filterFor(kind, true, true);
        rec.applied = filter;
        applyFilterOrLayer(drawable, host, filter);
    }

    private static byte probeDrawableKind(Drawable drawable, int effW, int effH) {
        android.graphics.Rect prevBounds = new android.graphics.Rect(drawable.getBounds());
        android.graphics.Bitmap probe = PROBE_BMP.get();
        probe.eraseColor(0);
        try {
            int bw = effW > 0 ? effW : 32;
            int bh = effH > 0 ? effH : 32;
            drawable.setBounds(0, 0, bw, bh);
            android.graphics.Canvas canvas = new android.graphics.Canvas(probe);
            canvas.scale(32f / bw, 32f / bh);
            drawable.draw(canvas);
            return detectBitmapKind(probe);
        } catch (RuntimeException ignored) {
            return BITMAP_NONE;
        } finally {
            drawable.setBounds(prevBounds);
        }
    }

    private static void recolor(android.graphics.drawable.BitmapDrawable drawable) {
        android.graphics.Bitmap bitmap = drawable.getBitmap();
        if (bitmap == null) return;
        Byte kind = CHECKED.get(bitmap);
        if (kind == null) {
            android.graphics.Bitmap readable = bitmap;
            if (Build.VERSION.SDK_INT >= 26 && bitmap.getConfig() == android.graphics.Bitmap.Config.HARDWARE) {
                try {
                    readable = bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                } catch (RuntimeException unreadable) {
                    readable = null;
                }
            }
            kind = readable != null ? detectBitmapKind(readable) : BITMAP_NONE;
            if (readable != null && readable != bitmap) readable.recycle();
            CHECKED.put(bitmap, kind);
        }
        if (kind == BITMAP_NONE) return;
        boolean smallIcon = bitmap.getWidth() <= 288 && bitmap.getHeight() <= 288;
        android.graphics.ColorFilter filter = filterFor(kind, smallIcon, drawable.getColorFilter() == null);
        if (filter != null && drawable.getColorFilter() != filter) drawable.setColorFilter(filter);
    }

    private static byte detectBitmapKind(android.graphics.Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int step = Math.max(1, Math.max(width, height) / 48);
        int totalSamples = 0;
        int transparentCount = 0;
        int opaqueCount = 0;
        int highAlphaCount = 0;
        int whiteHighAlpha = 0;
        int opaqueDarkCount = 0;
        int coloredCount = 0;
        boolean hasRed = false;
        boolean hasCyan = false;
        boolean allWhite = true;
        boolean allGrey = true;
        boolean allDark = true;
        for (int y = 0; y < height; y += step) {
            for (int x = 0; x < width; x += step) {
                totalSamples++;
                int pixel = bitmap.getPixel(x, y);
                int a = (pixel >>> 24) & 0xFF;
                if (a < 0x40) {
                    transparentCount++;
                    continue;
                }
                opaqueCount++;
                int rgb = pixel & 0xFFFFFF;
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                int spread = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                if (spread > 28) coloredCount++;
                if (a >= 0xD0 && isBrandPicture(rgb)) hasRed = true;
                if (a >= 0xD0 && (ThemeEngine.near(rgb, 0x24B2F9, 10) || ThemeEngine.near(rgb, 0x20D5EC, 8)
                        || ThemeEngine.near(rgb, 0x13BFE5, 10) || ThemeEngine.near(rgb, 0x0FACE0, 8))) hasCyan = true;
                if (!ThemeEngine.isNeutralLight(rgb)) allWhite = false;
                if (!ThemeEngine.isNeutralMidGrey(rgb)) allGrey = false;
                if (!ThemeEngine.isNeutralDark(rgb)) allDark = false;
                if (a >= 0xC0) {
                    highAlphaCount++;
                    if (ThemeEngine.isNeutralLight(rgb)) whiteHighAlpha++;
                    if (a >= 0xD8 && Math.max(r, Math.max(g, b)) < 0xA8) opaqueDarkCount++;
                }
            }
        }
        if (opaqueCount == 0) return BITMAP_NONE;
        if (hasRed && !hasCyan) return BITMAP_RED;
        if (hasCyan && !hasRed) return BITMAP_CYAN;
        if (hasRed && hasCyan) return BITMAP_NONE;
        if (allWhite) return BITMAP_MONO_WHITE;
        if (allGrey) return BITMAP_MONO_GREY;
        if (allDark) return BITMAP_MONO_DARK;
        if (coloredCount == 0 && opaqueDarkCount == 0 && whiteHighAlpha >= 6
                && whiteHighAlpha * 10 >= highAlphaCount * 7
                && transparentCount * 6 >= totalSamples) {
            return BITMAP_SHADOW_WHITE;
        }
        return BITMAP_NONE;
    }

    private static float[] brandMatrix(int fromColor, int toColor) {
        float red = (fromColor >> 16) & 0xFF;
        float rest = (((fromColor >> 8) & 0xFF) + (fromColor & 0xFF)) / 2f;
        float[] matrix = new float[20];
        int[] target = {(toColor >> 16) & 0xFF, (toColor >> 8) & 0xFF, toColor & 0xFF};
        float denom = red - rest;
        if (Math.abs(denom) < 1f) denom = denom < 0f ? -1f : 1f;
        for (int channel = 0; channel < 3; channel++) {
            float a = (target[channel] - rest) / denom;
            float b = (1 - a) / 2f;
            matrix[channel * 5] = a;
            matrix[channel * 5 + 1] = b;
            matrix[channel * 5 + 2] = b;
        }
        matrix[18] = 1f;
        return matrix;
    }

    /** TikTok serves resources through its own Resources subclass, which overrides the getters. */
    static void installFor(Context context) {
        if (profile == null || !profile.active() || context == null) return;
        Class<?> type = context.getResources().getClass();
        while (type != null && type != Resources.class) {
            hookColors(type);
            type = type.getSuperclass();
        }
    }

    private static void hookColors(Class<?> type) {
        Hooks.Hook colorHook = ROLE_HOOK(ThemeEngine.ROLE_GENERAL);
        for (Method method : Reflect.methods(type)) {
            if (method.isSynthetic() || java.lang.reflect.Modifier.isAbstract(method.getModifiers())) continue;
            if (method.getName().equals("getColor") && method.getReturnType() == int.class) {
                Hooks.hook(method, colorHook);
                hooks++;
            } else if (method.getName().equals("getColorStateList") && method.getReturnType() == ColorStateList.class) {
                Hooks.hook(method, LIST);
                hooks++;
            }
        }
    }

    private static Hooks.Hook ROLE_HOOK(int role) {
        return new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                Object value = param.getResult();
                if (value instanceof Integer) param.setResult(swap((Integer) value, role));
            }
        };
    }

    private static Hooks.Hook ARG_HOOK(int role) {
        return new Hooks.Hook() {
            @Override protected void before(Hooks.Call param) {
                swapArguments(param, role);
            }
        };
    }

    private static final Hooks.Hook GRADIENT_COLORS = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            if (param.args.length != 1 || !(param.args[0] instanceof int[])) return;
            int[] src = (int[]) param.args[0];
            int[] out = null;
            for (int i = 0; i < src.length; i++) {
                int mapped = swap(src[i], ThemeEngine.ROLE_SURFACE);
                if (mapped != src[i]) {
                    if (out == null) out = src.clone();
                    out[i] = mapped;
                }
            }
            if (out != null) param.args[0] = out;
        }
    };

    private static final Hooks.Hook LIST = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            Object value = param.getResult();
            if (!(value instanceof ColorStateList)) return;
            ColorStateList list = (ColorStateList) value;
            ColorStateList swapped = swap(list, ThemeEngine.ROLE_GENERAL);
            if (swapped != list) param.setResult(swapped);
        }
    };

    private static void swapArguments(Hooks.Call param, int role) {
        Object[] args = param.args;
        Class<?>[] types = param.method instanceof java.lang.reflect.Executable
                ? ((java.lang.reflect.Executable) param.method).getParameterTypes() : null;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Integer && types != null && i < types.length && types[i] == int.class) {
                int color = (Integer) args[i];
                int mapped = swap(color, role);
                if (mapped != color) args[i] = mapped;
            } else if (args[i] instanceof ColorStateList) {
                args[i] = swap((ColorStateList) args[i], role);
            }
        }
    }

    private static final ThreadLocal<int[]> OUTLINES = ThreadLocal.withInitial(() -> new int[1]);

    private static final Hooks.Hook OUTLINE = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) { OUTLINES.get()[0]++; }
        @Override protected void after(Hooks.Call param) { OUTLINES.get()[0]--; }
    };

    private static final Hooks.Hook OUTLINE_ARGUMENT = new Hooks.Hook() {
        @Override protected void before(Hooks.Call param) {
            OUTLINES.get()[0]++;
            swapArguments(param, ThemeEngine.ROLE_OUTLINE);
        }
        @Override protected void after(Hooks.Call param) { OUTLINES.get()[0]--; }
    };

    private static boolean outline() {
        return OUTLINES.get()[0] > 0;
    }

    private static final Hooks.Hook WINDOW_BARS = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (param.thisObject instanceof Activity) {
                applyWindowBars(((Activity) param.thisObject).getWindow());
            }
        }
    };

    private static final Hooks.Hook DIALOG_BARS = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (param.thisObject instanceof Dialog) {
                applyWindowBars(((Dialog) param.thisObject).getWindow());
            }
        }
    };

    private static void applyWindowBars(Window window) {
        if (window == null || profile == null) return;
        if (!profile.customTheme && !profile.legacyAmoled) return;
        int currentNav = window.getNavigationBarColor();
        if (currentNav != 0) window.setNavigationBarColor(swap(currentNav, ThemeEngine.ROLE_BAR));
        int currentStatus = window.getStatusBarColor();
        if (currentStatus != 0) window.setStatusBarColor(swap(currentStatus, ThemeEngine.ROLE_BAR));
        if (profile.customTheme && !profile.darkTheme() && Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                int want = ThemeEngine.isDarkColor(profile.bar) ? 0 : mask;
                controller.setSystemBarsAppearance(want, mask);
            }
        }
    }

    /** Synchronizes TikTok's underlying light/dark preference with active AMOLED or custom theme base. */
    static void applyDarkMode(Context context) {
        if (context == null) return;
        ThemeEngine.Profile p = ThemeEngine.fromPrefs();
        android.content.SharedPreferences modes = context.getSharedPreferences("sp_dark_mode", Context.MODE_PRIVATE);
        String saved = "tpx_saved_dark_mode";
        int target = ThemeEngine.wantsDarkMode(p) ? 2 : (ThemeEngine.wantsLightMode(p) ? 1 : 0);
        if (target != 0) {
            int current = modes.getInt("dark_mode", 1);
            if (current == target) return;
            android.content.SharedPreferences.Editor editor = modes.edit().putInt("dark_mode", target);
            if (!modes.contains(saved)) editor.putInt(saved, current);
            editor.commit();
        } else if (modes.contains(saved)) {
            modes.edit().putInt("dark_mode", modes.getInt(saved, 1)).remove(saved).commit();
        }
    }

    private static final Hooks.Hook THEME = new Hooks.Hook() {
        @Override protected void after(Hooks.Call param) {
            if (!Boolean.TRUE.equals(param.getResult()) || !(param.args[1] instanceof android.util.TypedValue)) return;
            android.util.TypedValue value = (android.util.TypedValue) param.args[1];
            if (value.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT
                    && value.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT) {
                value.data = swap(value.data, ThemeEngine.ROLE_GENERAL);
            }
        }
    };

    static ColorStateList swap(ColorStateList list) {
        return swap(list, ThemeEngine.ROLE_GENERAL);
    }

    static ColorStateList swap(ColorStateList list, int role) {
        int effective = outline() ? ThemeEngine.ROLE_OUTLINE : role;
        if (!list.isStateful()) {
            int color = list.getDefaultColor();
            int mapped = swap(color, effective);
            return mapped == color ? list : ColorStateList.valueOf(mapped);
        }
        if (effective != ThemeEngine.ROLE_GENERAL) return rebuild(list, effective);
        ColorStateList known = SWAPPED.get(list);
        if (known != null) return known == UNCHANGED ? list : known;
        ColorStateList swapped = rebuild(list, effective);
        SWAPPED.put(list, swapped == list ? UNCHANGED : swapped);
        return swapped;
    }

    private static final ColorStateList UNCHANGED = ColorStateList.valueOf(0);
    private static final java.util.Map<ColorStateList, ColorStateList> SWAPPED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static ColorStateList rebuild(ColorStateList list, int role) {
        android.os.Parcel parcel = android.os.Parcel.obtain();
        try {
            list.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            int count = parcel.readInt();
            int[][] states = new int[count][];
            for (int i = 0; i < count; i++) states[i] = parcel.createIntArray();
            int[] colors = parcel.createIntArray();
            if (colors == null || colors.length != count) return list;
            boolean changed = false;
            for (int i = 0; i < count; i++) {
                int swapped = swap(colors[i], role);
                changed |= swapped != colors[i];
                colors[i] = swapped;
            }
            return changed ? new ColorStateList(states, colors) : list;
        } catch (RuntimeException unreadable) {
            return list;
        } finally {
            parcel.recycle();
        }
    }

    private static boolean isBrandPicture(int rgb) {
        return ThemeEngine.near(rgb, BRAND, 3);
    }

    private static boolean isBrand(int rgb) {
        return ThemeEngine.nearAny(rgb, ThemeEngine.BRAND_REDS, 3);
    }

    static int swap(int color) {
        return swap(color, outline() ? ThemeEngine.ROLE_OUTLINE : ThemeEngine.ROLE_GENERAL);
    }

    static int swap(int color, int role) {
        ThemeEngine.Profile p = profile;
        if (p == null) return color;
        int effective = outline() ? ThemeEngine.ROLE_OUTLINE : role;
        return ThemeEngine.mapColor(color, effective, p);
    }
}
