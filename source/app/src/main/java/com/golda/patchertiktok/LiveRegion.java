package com.golda.patchertiktok;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Country flags in LIVE: after the name of everyone who writes in the chat, and after the nickname
 * in the profile card that opens from it.
 *
 * <p>TikTok's LIVE user carries no country, so each person is looked up once in the background:
 * the region of one of their public videos (its author's region, else the video's), the way a
 * profile shows it. One request at a time, newest commenters first; opening someone's card puts
 * them first. A failed request pauses lookups for a while. People without public videos get no
 * flag. Flags already known from the feed or profiles are used without a request.
 *
 * <p>Chat rows: the row's name comes from the text model's display-name method, found by the log
 * key it reports when a name is missing; the rows are the ViewHolders whose bind calls it. The
 * flag goes into the row's name label only, never into the name itself, which TikTok also uses
 * for "@name" replies. The card: HeaderCell binds a (User, data) pair and writes the nickname into
 * a label; the flag follows the nickname there.
 */
final class LiveRegion {
    private static final String NAME_LOG_KEY = "ttlive_text_message_not_display_name";
    private static final String LIVE_USER = "com.bytedance.android.live.base.model.user.User";
    private static final String HOLDER = "androidx.recyclerview.widget.RecyclerView$ViewHolder";
    private static final String HEADER = "com.bytedance.android.livesdk.profile.cell.HeaderCell";
    private static final String POSTS = "/aweme/v1/aweme/post/";
    /** Commenters waiting; older ones fall off in a busy LIVE and are asked again if they write again. */
    private static final int QUEUE = 40;
    private static final long GAP_MS = 500;
    private static final long PAUSE_MS = 120_000;
    private static volatile Handler main;

    private static Class<?> userType;
    private static Class<?> modelType;
    private static Method displayName;
    private static final Map<Class<?>, Field> MODEL_FIELDS = new HashMap<>();
    private static final Map<Class<?>, Field> ITEM_VIEWS = new HashMap<>();

    /** Labels showing a name whose flag may still arrive: label → (user id, name as TikTok wrote it). */
    private static final Map<TextView, Mark> MARKS = new WeakHashMap<>();
    /** Found regions by user id; "" when the person has no public video to read one from. */
    private static final Map<String, String> FOUND = new LinkedHashMap<String, String>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) { return size() > 4000; }
    };
    /** Commenters waiting, newest first; guards every queue field. */
    private static final ArrayDeque<Ask> PENDING = new ArrayDeque<>();
    /** People whose card was opened, served before any commenter. */
    private static final ArrayDeque<Ask> OPENED = new ArrayDeque<>();
    private static final Set<String> QUEUED = new HashSet<>();
    private static ClassLoader loader;
    /** Lookups done and how many found a country; the worker thread only, for the log. */
    private static int lookups;
    private static int flagged;
    private static boolean running;
    private static long pausedUntil;

    private LiveRegion() { }

    private static final class Mark {
        final String id;
        final String base;

        Mark(String id, String base) {
            this.id = id;
            this.base = base;
        }
    }

    private static final class Ask {
        final String id;
        final String secUid;
        final String handle;

        Ask(String id, String secUid, String handle) {
            this.id = id;
            this.secUid = secUid;
            this.handle = handle;
        }
    }

    static void install(ClassLoader classLoader) {
        loader = classLoader;
        userType = Hooks.findClass(LIVE_USER, classLoader);
        Class<?> holder = Hooks.findClass(HOLDER, classLoader);
        if (userType == null || holder == null) {
            RuntimeLog.log("LIVE flags unavailable: user or list classes not found");
            return;
        }
        int rows = installRows(classLoader, holder);
        int cards = installCard(classLoader);
        if (rows == 0 && cards == 0) {
            RuntimeLog.log("LIVE flags unavailable: rows=0 card=0");
            return;
        }
        RuntimeLog.log("LIVE flags: rows=" + rows + " card=" + cards);
    }

    // ---- Chat rows ----

    private static int installRows(ClassLoader classLoader, Class<?> holder) {
        for (String hit : Discovery.methodsUsing(NAME_LOG_KEY)) {
            String[] parts = hit.split("#", 2);
            Class<?> type = Hooks.findClass(parts[0], classLoader);
            if (type == null) continue;
            for (Method method : Reflect.methods(type)) {
                if (method.getName().equals(parts[1]) && method.getParameterCount() == 0
                        && CharSequence.class.isAssignableFrom(method.getReturnType())) {
                    method.setAccessible(true);
                    displayName = method;
                    modelType = type;
                }
            }
        }
        if (displayName == null) return 0;
        Hooks.Hook bound = new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (Prefs.on(Prefs.LIVE_REGION) && !param.hasThrowable()) row(param.thisObject);
            }
        };
        int hooks = 0;
        Set<String> done = new HashSet<>();
        for (String hit : Discovery.methodsCalling(modelType.getName(), displayName.getName())) {
            if (!done.add(hit)) continue;
            String[] parts = hit.split("#", 2);
            Class<?> type = Hooks.findClass(parts[0], classLoader);
            if (type == null || !holder.isAssignableFrom(type)) continue;
            for (Method method : Reflect.methods(type)) {
                if (!method.getName().equals(parts[1]) || method.getReturnType() != void.class
                        || Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())) continue;
                if (Hooks.tryHook(method, bound)) hooks++;
            }
        }
        return hooks;
    }

    private static void row(Object holder) {
        Object model = model(holder);
        View item = itemView(holder);
        if (model == null || !(item instanceof ViewGroup)) return;
        Object user = Reflect.call(model, "getUser");
        String id = id(user);
        if (id == null) return;
        CharSequence name;
        try {
            name = (CharSequence) displayName.invoke(model);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return;
        }
        if (name == null || name.length() == 0) return;
        TextView label = label((ViewGroup) item, name.toString(), 3);
        if (label == null) return;
        String region = region(id, user);
        mark(label, id, name.toString(), region);
        if (region == null) ask(id, user, false);
    }

    /** The holder's text model, by the field that holds one (remembered per holder class). */
    private static Object model(Object holder) {
        Class<?> type = holder.getClass();
        Field field;
        synchronized (MODEL_FIELDS) {
            field = MODEL_FIELDS.get(type);
        }
        if (field != null) return value(field, holder);
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field candidate : Reflect.fields(c)) {
                if (candidate.getType().isPrimitive() || Modifier.isStatic(candidate.getModifiers())) continue;
                candidate.setAccessible(true);
                Object value = value(candidate, holder);
                if (modelType.isInstance(value)) {
                    synchronized (MODEL_FIELDS) {
                        MODEL_FIELDS.put(type, candidate);
                    }
                    return value;
                }
            }
        }
        return null;
    }

    private static View itemView(Object holder) {
        Class<?> type = holder.getClass();
        Field field;
        synchronized (ITEM_VIEWS) {
            field = ITEM_VIEWS.get(type);
            if (field == null && !ITEM_VIEWS.containsKey(type)) {
                field = Reflect.field(type, "itemView");
                if (field != null) field.setAccessible(true);
                ITEM_VIEWS.put(type, field);
            }
        }
        Object view = field == null ? null : value(field, holder);
        return view instanceof View ? (View) view : null;
    }

    private static Object value(Field field, Object owner) {
        try {
            return field.get(owner);
        } catch (IllegalAccessException | RuntimeException error) {
            return null;
        }
    }

    /** The label in the row that shows exactly the name (our flag aside); the content label never does. */
    private static TextView label(ViewGroup group, String name, int depth) {
        for (int index = 0; index < group.getChildCount(); index++) {
            View child = group.getChildAt(index);
            if (child instanceof TextView) {
                CharSequence text = ((TextView) child).getText();
                if (text != null && RegionFlag.without(text.toString()).equals(name)) return (TextView) child;
            } else if (child instanceof ViewGroup && depth > 0) {
                TextView found = label((ViewGroup) child, name, depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    // ---- Profile card ----

    private static int installCard(ClassLoader classLoader) {
        Class<?> header = Hooks.findClass(HEADER, classLoader);
        if (header == null) return 0;
        int hooks = 0;
        for (Method method : Reflect.methods(header)) {
            Class<?>[] p = method.getParameterTypes();
            if (p.length != 2 || p[0] != userType || method.getReturnType() != boolean.class
                    || Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (!Prefs.on(Prefs.LIVE_REGION) || param.hasThrowable()) return;
                    Object cell = param.thisObject;
                    Object user = param.args[0];
                    // TikTok fits the nickname to the card in a post of its own; ours comes after it.
                    main().post(Safe.run("LIVE flags", () -> card(cell, user)));
                }
            })) hooks++;
        }
        return hooks;
    }

    private static void card(Object cell, Object user) {
        String id = id(user);
        Object nickname = Reflect.call(user, "getNickName");
        if (id == null || !(nickname instanceof String) || ((String) nickname).isEmpty()) return;
        // The nickname label is sized to the nickname and would cut a flag off; the handle line has room.
        Object handle = Reflect.call(user, "getDisplayId");
        TextView label = handle instanceof String && !((String) handle).isEmpty() ? cardLabel(cell, (String) handle) : null;
        if (label != null) {
            String region = region(id, user);
            mark(label, id, RegionFlag.without(label.getText().toString()), region);
            if (region == null) ask(id, user, true);
            return;
        }
        for (Class<?> c = cell.getClass(); c != null && c != Object.class && label == null; c = c.getSuperclass()) {
            for (Field field : Reflect.fields(c)) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                field.setAccessible(true);
                Object value = value(field, cell);
                if (!(value instanceof TextView)) continue;
                CharSequence text = ((TextView) value).getText();
                if (text != null && shows(RegionFlag.without(text.toString()), (String) nickname)) {
                    label = (TextView) value;
                    break;
                }
            }
        }
        String region = region(id, user);
        if (label != null) mark(label, id, RegionFlag.without(label.getText().toString()), region);
        if (region == null) ask(id, user, true);
    }

    /** The card's label showing the handle, with or without "@". */
    private static TextView cardLabel(Object cell, String handle) {
        for (Class<?> c = cell.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : Reflect.fields(c)) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                field.setAccessible(true);
                Object value = value(field, cell);
                if (!(value instanceof TextView)) continue;
                CharSequence text = ((TextView) value).getText();
                String plain = text == null ? "" : RegionFlag.without(text.toString());
                if (plain.equals(handle) || plain.equals("@" + handle)) return (TextView) value;
            }
        }
        return null;
    }

    /** The card's label shows the nickname, whole or shortened by TikTok to "Nickna…". */
    static boolean shows(String text, String nickname) {
        if (text.equals(nickname)) return true;
        if (text.length() < 2 || !(text.endsWith("…") || text.endsWith("..."))) return false;
        String start = text.endsWith("…") ? text.substring(0, text.length() - 1) : text.substring(0, text.length() - 3);
        return !start.isEmpty() && nickname.startsWith(start);
    }

    // ---- Labels ----

    /** Writes "name 🇩🇪" when the region is known, else remembers the label for when it arrives. */
    private static void mark(TextView label, String id, String base, String region) {
        String flag = region == null ? null : RegionFlag.of(region);
        // Many put their country's flag in the name already; a second one adds nothing.
        if (flag != null && base.contains(flag)) flag = "";
        synchronized (MARKS) {
            if (flag == null && region == null) MARKS.put(label, new Mark(id, base));
            else MARKS.remove(label);
        }
        CharSequence text = label.getText();
        if (text == null) return;
        String plain = RegionFlag.without(text.toString());
        if (!plain.equals(base)) return;
        SpannableStringBuilder result = new SpannableStringBuilder(text);
        int at = RegionFlag.at(text.toString());
        if (at > 0) result.delete(at - 1, result.length());
        if (flag != null && !flag.isEmpty()) result.append(' ').append(flag);
        if (!result.toString().equals(text.toString())) label.setText(result);
    }

    private static void arrived(String id, String region) {
        List<Map.Entry<TextView, Mark>> waiting = new ArrayList<>();
        synchronized (MARKS) {
            for (Map.Entry<TextView, Mark> entry : MARKS.entrySet()) {
                if (entry.getValue().id.equals(id)) waiting.add(entry);
            }
        }
        for (Map.Entry<TextView, Mark> entry : waiting) {
            TextView label = entry.getKey();
            if (label != null && label.isAttachedToWindow()) mark(label, id, entry.getValue().base, region);
        }
    }

    // ---- Regions ----

    private static String id(Object user) {
        if (user == null || !userType.isInstance(user)) return null;
        Object id = Reflect.call(user, "getId");
        return id instanceof Long && (Long) id > 0 ? String.valueOf(id) : null;
    }

    /** A known region (possibly "" for none), or null when it still has to be looked up. */
    private static String region(String id, Object user) {
        synchronized (FOUND) {
            String found = FOUND.get(id);
            if (found != null) return found;
        }
        Object handle = Reflect.call(user, "getDisplayId");
        String seen = handle instanceof String ? AuthorRegion.seen((String) handle) : null;
        if (seen != null) {
            synchronized (FOUND) {
                FOUND.put(id, seen);
            }
        }
        return seen;
    }

    /**
     * Queues a lookup. Chat commenters go to the front of {@link #PENDING} (the newest message is the
     * one on screen) and the oldest fall off the back; an opened card goes to {@link #OPENED}, which
     * is always served first.
     */
    private static void ask(String id, Object user, boolean opened) {
        Object secUid = Reflect.call(user, "getSecUid");
        Object handle = Reflect.call(user, "getDisplayId");
        if (!(secUid instanceof String) || ((String) secUid).isEmpty()) return;
        synchronized (PENDING) {
            if (SystemClock.uptimeMillis() < pausedUntil) return;
            Ask ask = new Ask(id, (String) secUid, handle instanceof String ? (String) handle : null);
            if (!QUEUED.add(id)) {
                if (!opened) return;
                // Already waiting as a commenter: the card moves them ahead.
                PENDING.removeIf(waiting -> waiting.id.equals(id));
            }
            if (opened) {
                OPENED.addFirst(ask);
            } else {
                PENDING.addFirst(ask);
                while (PENDING.size() > QUEUE) {
                    // Busy LIVE: the oldest commenters wait no longer; they come back if they write again.
                    QUEUED.remove(PENDING.pollLast().id);
                }
            }
            if (running) return;
            running = true;
        }
        Thread worker = new Thread(Safe.run("LIVE flags", LiveRegion::drain), "patcher-live-region");
        worker.setDaemon(true);
        worker.start();
    }

    private static void drain() {
        while (true) {
            Ask ask;
            synchronized (PENDING) {
                ask = OPENED.pollFirst();
                if (ask == null) ask = PENDING.pollFirst();
                if (ask == null) {
                    running = false;
                    return;
                }
            }
            try {
                String region = fetch(ask);
                synchronized (FOUND) {
                    FOUND.put(ask.id, region);
                }
                lookups++;
                if (!region.isEmpty()) flagged++;
                if (lookups % 10 == 0) RuntimeLog.log("LIVE flags: " + lookups + " looked up, " + flagged + " with a flag");
                synchronized (PENDING) {
                    QUEUED.remove(ask.id);
                }
                String id = ask.id;
                if (!region.isEmpty()) main().post(Safe.run("LIVE flags", () -> arrived(id, region)));
                Thread.sleep(GAP_MS);
            } catch (Throwable error) {
                Throwable cause = error instanceof java.lang.reflect.InvocationTargetException && error.getCause() != null ? error.getCause() : error;
                RuntimeLog.log("LIVE flags: lookups paused: " + cause.getClass().getSimpleName() + " " + cause.getMessage());
                synchronized (PENDING) {
                    pausedUntil = SystemClock.uptimeMillis() + PAUSE_MS;
                    PENDING.clear();
                    OPENED.clear();
                    QUEUED.clear();
                    running = false;
                }
                return;
            }
        }
    }

    private static Handler main() {
        Handler handler = main;
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
            main = handler;
        }
        return handler;
    }

    /** The region of one public video of the user: its author's region, else the video's; "" if none. */
    private static String fetch(Ask ask) throws Exception {
        JSONObject json = ApiCalls.get(loader, POSTS + "?sec_user_id=" + ApiCalls.encode(ask.secUid)
                + "&user_id=" + ApiCalls.encode(ask.id) + "&count=1&max_cursor=0");
        JSONArray videos = json.optJSONArray("aweme_list");
        JSONObject first = videos == null ? null : videos.optJSONObject(0);
        JSONObject author = first == null ? null : first.optJSONObject("author");
        if (author == null) return "";
        return pickRegion(author.optString("region", ""), first.optString("region", ""),
                ask.handle, author.optString("unique_id", ask.handle));
    }

    static String pickRegion(String authorRegion, String videoRegion, String expectedHandle, String actualHandle) {
        if (expectedHandle != null && !expectedHandle.isEmpty() && !expectedHandle.equals(actualHandle)) return "";
        String region = authorRegion == null ? "" : authorRegion.trim();
        if (RegionFlag.of(region) == null) region = videoRegion == null ? "" : videoRegion.trim();
        region = region.toUpperCase(Locale.ROOT);
        return RegionFlag.of(region) == null ? "" : region;
    }
}
