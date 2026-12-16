package com.golda.patchertiktok;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewParent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Opens the current post’s native comment sheet, including when Overlay hides its button. */
final class DoubleTapComments {
    private static final String COMPONENT = "com.ss.android.ugc.aweme.feed.assem.videocomment.VideoCommentAssem";
    private static final String ABILITY = "com.ss.android.ugc.aweme.feed.assem.ability.IVideoCommentAbility";
    private static final String ITEM = "com.ss.android.ugc.aweme.feed.model.VideoItemParams";
    static final long DEBOUNCE_MS = 500L;

    // One entry per live comment component, not per post. TikTok reuses the same cell on scroll.
    private final Set<Object> buttons = Collections.newSetFromMap(new WeakHashMap<>());
    private final Class<?> itemType;
    private final Method click;
    private long lastOpened = -DEBOUNCE_MS;

    DoubleTapComments(Class<?> itemType, Method click) {
        this.itemType = itemType;
        this.click = click;
    }

    static DoubleTapComments install(ClassLoader loader) {
        try {
            Class<?> type = Hooks.findClass(COMPONENT, loader);
            Class<?> ability = Hooks.findClass(ABILITY, loader);
            Class<?> item = Hooks.findClass(ITEM, loader);
            if (type == null || item == null || ability == null || !ability.isAssignableFrom(type)) return null;
            Method click = null;
            for (Method entry : Reflect.methods(ability)) {
                if (entry.getReturnType() != void.class || entry.getParameterCount() != 1
                        || entry.getParameterTypes()[0] != int.class || Modifier.isStatic(entry.getModifiers())) continue;
                List<String> calls = Discovery.invokedBy(type.getName(), entry.getName());
                if (!calls.contains(item.getName() + "#getAweme")) continue;
                Method found = clickMethod(type, calls);
                if (found == null) continue;
                if (click != null && !click.equals(found)) return null;
                click = found;
            }
            if (click == null) return null;
            DoubleTapComments result = new DoubleTapComments(item, click);
            // Recycled feed cells may attach without a fresh onViewCreated on the UI thread.
            Hooks.Hook track = new Hooks.Hook() {
                @Override protected void after(Hooks.Call call) {
                    if (!call.hasThrowable()) result.track(call.thisObject);
                }
            };
            boolean installed = false;
            for (Method method : Reflect.methods(type)) {
                if (("onViewCreated".equals(method.getName()) || "onViewAttached".equals(method.getName()))
                        && method.getParameterCount() == 1 && method.getParameterTypes()[0] == View.class) {
                    installed |= Hooks.tryHook(method, track);
                }
            }
            return installed ? result : null;
        } catch (LinkageError | RuntimeException incompatible) {
            return null;
        }
    }

    // Some builds install an empty OnClickListener and handle the icon via touch instead.
    // Use the (View, String) action shared by the icon and the native open-panel ability.
    static Method clickMethod(Class<?> type, List<String> calls) {
        Method click = null;
        for (Method method : Reflect.methods(type)) {
            if (method.getReturnType() != void.class || Modifier.isStatic(method.getModifiers())
                    || !Modifier.isPublic(method.getModifiers()) || method.getParameterCount() != 2
                    || !calls.contains(type.getName() + "#" + method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params[0] != View.class || params[1] != String.class) continue;
            if (click != null) return null;
            click = method;
        }
        return click;
    }

    void track(Object component) {
        // TikTok 48.2.4 can create a cell off the UI thread. Confine the weak set
        // to the same thread that resolves the current post at gesture time.
        if (Looper.myLooper() == Looper.getMainLooper()) buttons.add(component);
        else new android.os.Handler(Looper.getMainLooper()).post(() -> buttons.add(component));
    }

    void open(Object source, Method[] path) {
        if (Looper.myLooper() != Looper.getMainLooper() || buttons.isEmpty()) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastOpened < DEBOUNCE_MS) return;
        Object host = Reflect.call(source, "getActivity");
        if (!(host instanceof Activity)) {
            Object context = Reflect.call(source, "getContext");
            if (!(context instanceof Context)) return;
            host = Views.activity((Context) context);
        }
        Activity activity = (Activity) host;
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) return;
        try {
            Object post = source;
            for (Method getter : path) {
                post = getter.invoke(post);
                if (post == null) return;
            }
            Object selected = null;
            View button = null;
            for (Object component : buttons) {
                Object content = Reflect.call(component, "getContentView");
                if (!(content instanceof View) || !available(activity, (View) content)) continue;
                if (boundPost(component) != post) continue;
                if (selected != null) return;
                selected = component;
                button = (View) content;
            }
            if (selected == null) return;
            lastOpened = now;
            click.invoke(selected, button, null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            // A missing panel or a recycled cell means no action. Never try another control.
        }
    }

    private static boolean available(Activity activity, View view) {
        if (view.getRootView() != activity.getWindow().peekDecorView() || !view.isAttachedToWindow()
                || !view.isEnabled() || !view.isClickable()) return false;
        // Hide buttons keeps the native comment action bound. Never unhide it or
        // accept a rail that TikTok hid, disabled or faded during a page change.
        for (View current = view; current != null; ) {
            if (current.getAlpha() <= 0f) return false;
            if (current.getVisibility() != View.VISIBLE && !Overlay.hiddenSideButton(current)) return false;
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        Rect visible = new Rect();
        return view.getGlobalVisibleRect(visible) && visible.width() * 2 >= view.getWidth()
                && visible.height() * 2 >= view.getHeight();
    }

    /** Read the binding at gesture time, never retain a post or its identifier. */
    private Object boundPost(Object component) throws IllegalAccessException {
        Object proxy = Reflect.get(component, "cellProxy");
        if (proxy == null) return null;
        Object item = null;
        for (Class<?> type = proxy.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : Reflect.fields(type)) {
                if (Modifier.isStatic(field.getModifiers()) || !field.getType().isAssignableFrom(itemType)) continue;
                field.setAccessible(true);
                Object value = field.get(proxy);
                if (!itemType.isInstance(value)) continue;
                if (item != null && item != value) return null;
                item = value;
            }
        }
        return Reflect.call(item, "getAweme");
    }
}
