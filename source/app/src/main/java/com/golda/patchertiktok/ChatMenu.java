package com.golda.patchertiktok;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Rows added to TikTok's chat message long-press menu:
 * "Download sticker", "Save photo / video / voice" (received media), and "Mark as read".
 */
final class ChatMenu {
    private static final String PRESS = "com.ss.android.ugc.aweme.im.sdk.chat.ui.adapter.MessageListLongPressAssem";
    private static final String STICKER_SLOT = "com.ss.android.ugc.aweme.im.sdk.chat.ui.gif.StoreStickerCardReusedUISlot";
    private static final String STICKER_TEMPLATE = "com.ss.android.ugc.aweme.im.message.template.card.StickerTemplate";
    private static final String BASE_TEMPLATE = "com.ss.android.ugc.aweme.im.message.template.card.BaseTemplate";
    private static final String[] MEDIA_SLOTS = {
            "com.ss.android.ugc.aweme.im.sdk.chat.ui.viewholder.template.media.protocol.DMCameraPhotoCardAssem",
            "com.ss.android.ugc.aweme.im.sdk.chat.ui.viewholder.template.media.protocol.DMCameraVideoCardAssem",
            "com.ss.android.ugc.aweme.im.sdk.chat.ui.viewholder.template.media.protocol.SocialBlinkCardContentAssem"
    };
    private static final String ROW = "tpx_chat_menu_rows";

    private static final Map<View, Object> SLOTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Object> MEDIA_TEMPLATES = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile WeakReference<PopupWindow> lastPopup = new WeakReference<>(null);
    private static volatile WeakReference<Dialog> lastDialog = new WeakReference<>(null);
    private static volatile long lastPopupAt, lastDialogAt;
    private static WeakReference<View> lastBlock = new WeakReference<>(null);
    private static WeakReference<ViewGroup> lastMenu = new WeakReference<>(null);
    private static WeakReference<View> lastWatcherRoot = new WeakReference<>(null);
    private static ViewTreeObserver.OnPreDrawListener lastWatcher;
    private static int lastMenuOrigBottomPad = -1;
    private static Method templateGetter;
    private static Class<?> baseTemplateType;

    private ChatMenu() { }

    private static boolean anyEnabled() {
        return Prefs.on(Prefs.CHAT_STICKER) || Prefs.on(Prefs.CHAT_MEDIA) || Prefs.on(Prefs.GHOST_READ);
    }

    static void install(ClassLoader loader) {
        Class<?> press = Hooks.findClass(PRESS, loader);
        if (press == null) {
            RuntimeLog.log("chat menu unavailable: long-press handler not found");
            return;
        }
        baseTemplateType = Hooks.findClass(BASE_TEMPLATE, loader);
        Hooks.Hook rememberPopup = new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (anyEnabled() && param.thisObject instanceof PopupWindow) {
                    lastPopup = new WeakReference<>((PopupWindow) param.thisObject);
                    lastPopupAt = SystemClock.uptimeMillis();
                }
            }
        };
        Hooks.hookAll(PopupWindow.class, "showAtLocation", rememberPopup);
        Hooks.hookAll(PopupWindow.class, "showAsDropDown", rememberPopup);
        Hooks.findAndHook(Dialog.class, "show", new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (anyEnabled() && param.thisObject instanceof Dialog) {
                    lastDialog = new WeakReference<>((Dialog) param.thisObject);
                    lastDialogAt = SystemClock.uptimeMillis();
                }
            }
        });
        int binds = hookStickerSlot(loader);
        int mediaBinds = hookMediaSlots(loader);
        int menus = 0;
        for (Method m : Reflect.methods(press)) {
            if (m.getParameterTypes().length != 1 || m.getReturnType() != void.class || m.isBridge()) continue;
            Hooks.hook(m, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (anyEnabled()) pressed(param.args[0]);
                }
            });
            menus++;
        }
        RuntimeLog.log("chat menu: binds=" + binds + " mediaBinds=" + mediaBinds + " menus=" + menus);
    }

    private static int hookStickerSlot(ClassLoader loader) {
        Class<?> slot = Hooks.findClass(STICKER_SLOT, loader);
        Class<?> tpl = Hooks.findClass(STICKER_TEMPLATE, loader);
        if (slot == null || tpl == null) return 0;
        Method getter = null;
        for (Method m : Reflect.methods(slot)) {
            if (m.getParameterTypes().length == 0 && m.getReturnType() == tpl && !Modifier.isStatic(m.getModifiers())) {
                if (getter != null) return 0;
                getter = m;
            }
        }
        if (getter == null) return 0;
        getter.setAccessible(true);
        templateGetter = getter;
        Hooks.Hook remember = new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (!Prefs.on(Prefs.CHAT_STICKER)) return;
                Object v = Reflect.call(param.thisObject, "getContainerView");
                if (v instanceof View) SLOTS.put((View) v, param.thisObject);
            }
        };
        int binds = 0;
        for (Method m : Reflect.methods(slot)) {
            if (m.getParameterTypes().length == 1 && m.getReturnType() == void.class
                    && !Modifier.isStatic(m.getModifiers()) && !Modifier.isAbstract(m.getModifiers())
                    && !View.class.isAssignableFrom(m.getParameterTypes()[0])) {
                Hooks.hook(m, remember);
                binds++;
            }
        }
        return binds;
    }

    private static int hookMediaSlots(ClassLoader loader) {
        int total = 0;
        Hooks.Hook remember = new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (!Prefs.on(Prefs.CHAT_MEDIA) || param.args.length == 0 || param.args[0] == null) return;
                Object content = Reflect.call(param.args[0], "getContent");
                if (!ChatMedia.isTemplate(content, baseTemplateType)) return;
                Object v = Reflect.call(param.thisObject, "getContainerView");
                if (v instanceof View) MEDIA_TEMPLATES.put((View) v, content);
            }
        };
        for (String name : MEDIA_SLOTS) {
            Class<?> slot = Hooks.findClass(name, loader);
            if (slot == null) continue;
            for (Method m : Reflect.methods(slot)) {
                if (m.isBridge() || m.isSynthetic() || Modifier.isStatic(m.getModifiers())
                        || Modifier.isAbstract(m.getModifiers()) || m.getReturnType() != void.class) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 && !(p.length == 2 && p[1] == List.class)) continue;
                if (p[0].isPrimitive() || p[0] == Object.class || p[0] == String.class
                        || View.class.isAssignableFrom(p[0]) || p[0].getName().startsWith("java.")) continue;
                Hooks.hook(m, remember);
                total++;
            }
        }
        return total;
    }

    private static void pressed(Object payload) {
        clearAddedRows();
        if (payload == null) return;
        View bubble = null;
        List<?> actions = null;
        String chat = null;
        Object message = null, payloadTemplate = null;
        for (Field f : Reflect.fields(payload.getClass())) {
            try {
                f.setAccessible(true);
                Object v = f.get(payload);
                if (v instanceof View && bubble == null) bubble = (View) v;
                if (v instanceof List && actions == null) actions = (List<?>) v;
                Object id = v == null ? null : Reflect.call(v, "getConversationId");
                if (id instanceof String && chat == null) { chat = (String) id; message = v; }
                if (payloadTemplate == null && ChatMedia.isTemplate(v, baseTemplateType)) payloadTemplate = v;
            } catch (Throwable ignored) { }
        }
        if (bubble == null || actions == null || actions.isEmpty()) return;
        Activity activity = Views.activity(bubble.getContext());
        if (activity == null) return;

        List<Row> rows = new ArrayList<>(2);
        View targetBubble = bubble;
        ChatMedia.Asset sticker = Prefs.on(Prefs.CHAT_STICKER) ? stickerAsset(bubble) : null;
        if (sticker != null) {
            rows.add(new Row(I18n.get(I18n.S.CM_SAVE_STICKER), Glyph.Kind.DOWNLOAD, () -> {
                if (sticker.isEncrypted()) {
                    ChatMedia.Result res = new ChatMedia.Result(DownloadFormat.Kind.PHOTO,
                            Collections.singletonList(sticker), "sticker_" + System.currentTimeMillis(), 0L);
                    DownloadsPlus.saveChatMedia(activity, res, snapshotBubblePhoto(targetBubble));
                } else {
                    DownloadsPlus.save(activity, "chat_sticker_" + System.currentTimeMillis(),
                            Collections.singletonList(sticker.toDownloadItem()));
                }
            }));
        } else if (Prefs.on(Prefs.CHAT_MEDIA)) {
            Object tpl = mediaTemplate(bubble);
            ChatMedia.Result media = ChatMedia.extract(message, tpl != null ? tpl : payloadTemplate, payload);
            if (media != null && !media.isEmpty()) {
                rows.add(new Row(mediaTitle(media), Glyph.Kind.DOWNLOAD, () ->
                        DownloadsPlus.saveChatMedia(activity, media,
                                media.kind == DownloadFormat.Kind.PHOTO ? snapshotBubblePhoto(targetBubble) : null)));
            }
        }
        String conversation = chat;
        if (Prefs.on(Prefs.GHOST_READ) && ReadReceipts.unsent(conversation)) {
            rows.add(new Row(I18n.get(I18n.S.READ_NOW), Glyph.Kind.CHECK, () -> ReadReceipts.markRead(conversation)));
        }
        if (rows.isEmpty()) return;

        View decor = activity.getWindow().getDecorView();
        int count = actions.size();
        ViewTreeObserver observer = decor.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            private int frames;
            @Override public boolean onPreDraw() {
                try {
                    MenuMatch match = findMenu(decor, count, frames >= 12);
                    if (match == null && ++frames < 40) return true;
                    ViewTreeObserver live = observer.isAlive() ? observer : decor.getViewTreeObserver();
                    if (live.isAlive()) live.removeOnPreDrawListener(this);
                    if (match == null) return true;
                    clearAddedRows();
                    View stale = match.host.findViewWithTag(ROW);
                    if (stale != null && stale.getParent() instanceof ViewGroup) ((ViewGroup) stale.getParent()).removeView(stale);
                    addRows(activity, match, rows);
                    return false;
                } catch (Throwable error) {
                    Safe.log("chat menu", error);
                    return true;
                }
            }
        });
    }

    private static ChatMedia.Asset stickerAsset(View bubble) {
        if (templateGetter == null || SLOTS.isEmpty()) return null;
        List<View> views = new ArrayList<>();
        collect(bubble, views, 0);
        for (View v : views) {
            Object slot = SLOTS.get(v);
            if (slot == null) continue;
            try {
                Object img = Reflect.get(templateGetter.invoke(slot), "imageComponent");
                Object urls = Reflect.get(img, "urls");
                if (!(urls instanceof List)) continue;
                List<String> list = new ArrayList<>();
                for (Object u : (List<?>) urls) if (u instanceof String) list.add((String) u);
                if (!list.isEmpty()) {
                    Object key = Reflect.get(img, "decryptKey");
                    return new ChatMedia.Asset(DownloadFormat.Kind.PHOTO, null, list, key instanceof String ? (String) key : "", 0, 0);
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static Object mediaTemplate(View bubble) {
        if (MEDIA_TEMPLATES.isEmpty() || bubble == null) return null;
        View cur = bubble;
        for (int up = 0; cur != null && up < 6; up++) {
            Object tpl = MEDIA_TEMPLATES.get(cur);
            if (tpl != null) return tpl;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        List<View> views = new ArrayList<>();
        collect(bubble, views, 0);
        for (View v : views) {
            Object tpl = MEDIA_TEMPLATES.get(v);
            if (tpl != null) return tpl;
        }
        return null;
    }

    private static String mediaTitle(ChatMedia.Result media) {
        if (media.kind == DownloadFormat.Kind.VIDEO) return I18n.get(I18n.S.CM_SAVE_VIDEO);
        if (media.kind == DownloadFormat.Kind.AUDIO) return I18n.get(I18n.S.CM_SAVE_VOICE);
        return media.assets.size() > 1
                ? String.format(Locale.ROOT, I18n.get(I18n.S.CM_SAVE_PHOTOS), media.assets.size())
                : I18n.get(I18n.S.CM_SAVE_PHOTO);
    }

    private static Bitmap snapshotBubblePhoto(View bubble) {
        if (bubble == null) return null;
        ImageView best = findPhotoView(bubble);
        if (best == null && bubble.getParent() instanceof View) best = findPhotoView((View) bubble.getParent());
        if (best == null) return null;
        try {
            Drawable d = best.getDrawable();
            if (d instanceof BitmapDrawable) {
                Bitmap raw = ((BitmapDrawable) d).getBitmap();
                if (raw != null && !raw.isRecycled() && raw.getWidth() >= 120 && raw.getHeight() >= 120) {
                    return raw.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
            int w = Math.min(best.getWidth(), 2048), h = Math.min(best.getHeight(), 2048);
            if (w < 120 || h < 120) return null;
            Bitmap copy = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            best.draw(new Canvas(copy));
            return copy;
        } catch (Throwable ignored) { return null; }
    }

    private static ImageView findPhotoView(View root) {
        List<View> views = new ArrayList<>();
        collect(root, views, 0);
        ImageView best = null;
        long maxArea = 0;
        for (View v : views) {
            if (v instanceof ImageView && v.getVisibility() == View.VISIBLE
                    && v.getWidth() >= 120 && v.getHeight() >= 120 && ((ImageView) v).getDrawable() != null) {
                long area = (long) v.getWidth() * v.getHeight();
                if (area > maxArea) { maxArea = area; best = (ImageView) v; }
            }
        }
        return best;
    }

    private static void collect(View view, List<View> out, int depth) {
        out.add(view);
        if (depth > 12 || !(view instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) view;
        for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out, depth + 1);
    }

    private static final class MenuMatch {
        final ViewGroup menu, host;
        final Runnable dismiss;
        MenuMatch(ViewGroup menu, ViewGroup host, Runnable dismiss) {
            this.menu = menu; this.host = host; this.dismiss = dismiss;
        }
    }

    private static MenuMatch findMenu(View decor, int rows, boolean relaxed) {
        long now = SystemClock.uptimeMillis();
        PopupWindow popup = now - lastPopupAt < 2_500L ? lastPopup.get() : null;
        if (popup != null && popup.isShowing() && popup.getContentView() != null) {
            View r = popup.getContentView().getRootView();
            MenuMatch m = matchInRoot(r != null ? r : popup.getContentView(), rows, relaxed, popup::dismiss);
            if (m != null) return m;
        }
        Dialog dialog = now - lastDialogAt < 2_500L ? lastDialog.get() : null;
        if (dialog != null && dialog.isShowing() && dialog.getWindow() != null) {
            MenuMatch m = matchInRoot(dialog.getWindow().getDecorView(), rows, relaxed, dialog::dismiss);
            if (m != null) return m;
        }
        return matchInRoot(decor, rows, relaxed, null);
    }

    private static MenuMatch matchInRoot(View root, int rows, boolean relaxed, Runnable dismiss) {
        if (root == null) return null;
        ViewGroup list = findList(root, rows, false, root.getWidth(), root.getHeight());
        if (list == null && relaxed) list = findList(root, rows, true, root.getWidth(), root.getHeight());
        if (list == null) return null;
        if (list.getParent() instanceof FrameLayout) return new MenuMatch(list, (FrameLayout) list.getParent(), dismiss);
        if (isVerticalLinear(list.getParent())) return new MenuMatch(list, (LinearLayout) list.getParent(), dismiss);
        return isVerticalLinear(list) ? new MenuMatch(list, list, dismiss) : null;
    }

    private static ViewGroup findList(View root, int rows, boolean relaxed, int rootW, int rootH) {
        if (root.getVisibility() != View.VISIBLE || !(root instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) root;
        int n = g.getChildCount();
        if ((Views.isRecycler(root) || isVerticalLinear(root)) && root.getWidth() > 0 && root.getHeight() > 0) {
            boolean countOk = relaxed
                    ? n >= 2 && n <= Math.max(rows + 3, 12) && Math.abs(n - rows) <= 2
                    && (rootW <= 0 || root.getWidth() < rootW * 9 / 10) && (rootH <= 0 || root.getHeight() < rootH * 7 / 10)
                    : n == rows;
            if (countOk) {
                int labelled = 0;
                for (int i = 0; i < n; i++) {
                    View c = g.getChildAt(i);
                    if (c.getVisibility() == View.VISIBLE && Views.firstText(c) != null && c.getHeight() > 0) labelled++;
                }
                if (relaxed ? labelled >= 2 && labelled >= n - 1 : labelled == rows) return g;
            }
        }
        for (int i = n - 1; i >= 0; i--) {
            ViewGroup found = findList(g.getChildAt(i), rows, relaxed, rootW, rootH);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean isVerticalLinear(Object v) {
        return v instanceof LinearLayout && ((LinearLayout) v).getOrientation() == LinearLayout.VERTICAL;
    }

    private static final class Row {
        final String title;
        final Glyph.Kind icon;
        final Runnable action;
        Row(String title, Glyph.Kind icon, Runnable action) {
            this.title = title; this.icon = icon; this.action = action;
        }
    }

    private static void clearAddedRows() {
        View root = lastWatcherRoot.get();
        if (root != null && lastWatcher != null && root.getViewTreeObserver().isAlive()) {
            root.getViewTreeObserver().removeOnPreDrawListener(lastWatcher);
        }
        lastWatcherRoot = new WeakReference<>(null);
        lastWatcher = null;
        View block = lastBlock.get();
        if (block != null && block.getParent() instanceof ViewGroup) ((ViewGroup) block.getParent()).removeView(block);
        ViewGroup menu = lastMenu.get();
        if (menu != null && lastMenuOrigBottomPad >= 0) {
            menu.setPadding(menu.getPaddingLeft(), menu.getPaddingTop(), menu.getPaddingRight(), lastMenuOrigBottomPad);
        }
        lastBlock = new WeakReference<>(null);
        lastMenu = new WeakReference<>(null);
        lastMenuOrigBottomPad = -1;
    }

    private static void watchMenuClose(ViewGroup holder, ViewGroup menu, View block) {
        menu.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) {
                v.removeOnAttachStateChangeListener(this);
                if (lastBlock.get() == block) clearAddedRows();
            }
        });
        ViewTreeObserver.OnPreDrawListener listener = () -> {
            if (lastBlock.get() == block && (!menu.isAttachedToWindow() || menu.getVisibility() != View.VISIBLE
                    || !menu.isShown() || menu.getAlpha() < 0.05f || menu.getHeight() == 0)) {
                clearAddedRows();
            }
            return true;
        };
        if (holder.getViewTreeObserver().isAlive()) {
            holder.getViewTreeObserver().addOnPreDrawListener(listener);
            lastWatcherRoot = new WeakReference<>(holder);
            lastWatcher = listener;
        }
    }

    private static void addRows(Activity activity, MenuMatch match, List<Row> rows) {
        ViewGroup menu = match.menu, holder = match.host;
        View sample = null;
        for (int i = 0; i < menu.getChildCount(); i++) {
            View c = menu.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && Views.firstText(c) != null && c.getHeight() > 0) { sample = c; break; }
        }
        TextView label = sample == null ? null : Views.firstText(sample);
        if (label == null) return;

        View theirIcon = label.getParent() instanceof ViewGroup && ((ViewGroup) label.getParent()).getChildCount() > 1
                ? ((ViewGroup) label.getParent()).getChildAt(0) : null;
        float density = menu.getResources().getDisplayMetrics().density;
        int labelX = offset(label, sample);
        int size = theirIcon != null && theirIcon.getWidth() > 0 ? theirIcon.getWidth() : Math.round(24 * density);
        int iconLeft = theirIcon != null ? offset(theirIcon, sample) : Math.max(0, labelX - size - Math.round(12 * density));
        int height = sample.getHeight();
        int endPad = Math.max(label.getTotalPaddingRight(), Math.round(12 * density));
        TypedValue ripple = new TypedValue();
        boolean hasRipple = activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);

        LinearLayout block = new LinearLayout(holder.getContext());
        block.setTag(ROW);
        block.setOrientation(LinearLayout.VERTICAL);
        for (Row item : rows) {
            LinearLayout row = new LinearLayout(holder.getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            ImageView icon = new ImageView(holder.getContext());
            icon.setImageDrawable(new Glyph(item.icon, label.getCurrentTextColor(), size));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(size, size);
            ip.leftMargin = iconLeft;
            ip.rightMargin = Math.max(0, labelX - iconLeft - size);
            row.addView(icon, ip);
            TextView title = new TextView(holder.getContext());
            title.setText(item.title);
            title.setTextColor(label.getCurrentTextColor());
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, label.getTextSize());
            title.setTypeface(label.getTypeface());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(label.getTotalPaddingLeft(), 0, endPad, 0);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
            if (hasRipple) row.setBackgroundResource(ripple.resourceId);
            row.setOnClickListener(Safe.click("chat menu", v -> {
                clearAddedRows();
                item.action.run();
                if (match.dismiss != null) match.dismiss.run();
                else {
                    activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
                    activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
                }
            }));
            block.addView(row, new LinearLayout.LayoutParams(-1, height));
        }

        int total = height * rows.size();
        if (holder instanceof FrameLayout) {
            lastMenu = new WeakReference<>(menu);
            lastMenuOrigBottomPad = menu.getPaddingBottom();
            menu.setClipToPadding(false);
            menu.setPadding(menu.getPaddingLeft(), menu.getPaddingTop(), menu.getPaddingRight(), lastMenuOrigBottomPad + total);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(sample.getWidth(), total, Gravity.BOTTOM | Gravity.START);
            p.leftMargin = offset(sample, holder) - holder.getPaddingLeft();
            p.bottomMargin = Math.max(0, holder.getHeight() - menu.getBottom());
            holder.addView(block, p);
        } else {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(sample.getWidth() > 0 ? sample.getWidth() : -1, total);
            holder.addView(block, holder == menu ? holder.getChildCount() : Math.max(0, holder.indexOfChild(menu) + 1), p);
        }
        lastBlock = new WeakReference<>(block);
        watchMenuClose(holder, menu, block);
    }

    private static int offset(View view, View ancestor) {
        int x = 0;
        for (View v = view; v != null && v != ancestor; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            x += v.getLeft() - (v.getParent() instanceof View ? ((View) v.getParent()).getScrollX() : 0);
        }
        return x;
    }
}
