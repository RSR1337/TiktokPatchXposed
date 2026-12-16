package com.golda.patchertiktok;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Dates as a date and time instead of "2d ago": under feed videos and in story headers, on
 * comments and on reposts. TikTok formats each of these with small static helpers that take
 * milliseconds; while one of the named screens binds, those helpers answer with the absolute time
 * instead. The feed row formats inline and then prefixes "· " either in a static (String) -> String
 * helper of its view model or directly inside {@code paramSync2StateAccept}; there the post's own
 * time replaces the text. Model times are not touched.
 */
final class ExactTime {
    private static final String FEED_VM = "com.ss.android.ugc.aweme.feed.assem.videoauthorinfo.VideoAuthorInfoVM";
    private static final String ITEM = "com.ss.android.ugc.aweme.feed.model.VideoItemParams";
    private static final String BD_DATE_FORMAT = "com.bytedance.bddatefmt.BDDateFormat";
    private static final String CELL = "com.ss.android.ugc.aweme.commentv2.commentlist.powercell.BaseCommentCell";
    private static final String COMMENT = "com.ss.android.ugc.aweme.comment.model.Comment";
    /** Repost panels and the profile repost tab: their dates go through the same helpers. */
    private static final String[] REPOSTS = {
            "com.ss.android.ugc.aweme.upvote.detail.panel.UpvotePanelListCell",
            "com.ss.android.ugc.aweme.upvote.detail.replypanel.list.BaseRepostCell",
            "com.ss.android.ugc.aweme.upvote.detail.reposttab.RepostListCell"};
    /** Times TikTok can show: after 2014, before tomorrow. Anything else is a count, not a time. */
    private static final long EARLIEST = 1_400_000_000_000L;

    /** Nesting depth of the screens whose date helpers answer with absolute times. */
    private static final ThreadLocal<int[]> SCOPE = ThreadLocal.withInitial(() -> new int[1]);
    /** The feed post's time in seconds while its row state is built, else 0. */
    private static final ThreadLocal<long[]> POST = ThreadLocal.withInitial(() -> new long[1]);
    /** A nested row build must not overwrite the outer row's formatter result. */
    private static final ThreadLocal<FeedDate> FEED_DATE = new ThreadLocal<>();
    private static volatile Field postTimeField;

    private ExactTime() { }

    static void install(ClassLoader loader) {
        Set<Method> helpers = new LinkedHashSet<>();
        int scopes = 0;
        Class<?> cell = Hooks.findClass(CELL, loader);
        if (cell != null) {
            for (Method method : Reflect.methods(cell)) {
                Class<?>[] p = method.getParameterTypes();
                if (p.length != 2 || p[0] != int.class || p[1] != boolean.class || method.getReturnType() != void.class) continue;
                List<String> calls = Discovery.invokedBy(cell.getName(), method.getName());
                if (!calls.contains(COMMENT + "#getCreateTime")) continue;
                scopes += scope(method);
                helpers.addAll(dateHelpers(loader, calls));
            }
        }
        for (String name : REPOSTS) {
            Class<?> owner = Hooks.findClass(name, loader);
            if (owner == null) continue;
            for (Method method : Reflect.methods(owner)) {
                if (Modifier.isAbstract(method.getModifiers())) continue;
                Set<Method> found = dateHelpers(loader, Discovery.invokedBy(owner.getName(), method.getName()));
                if (found.isEmpty()) continue;
                scopes += scope(method);
                helpers.addAll(found);
            }
        }
        for (Method helper : helpers) {
            Hooks.tryHook(helper, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (SCOPE.get()[0] == 0 || !Prefs.on(Prefs.EXACT_TIME) || !(param.args[0] instanceof Long)) return;
                    long millis = (Long) param.args[0];
                    if (millis >= EARLIEST && millis < System.currentTimeMillis() + 86_400_000L) param.setResult(format(millis));
                }
            });
        }
        int feed = installFeed(loader);
        RuntimeLog.log("exact time: scopes=" + scopes + " helpers=" + helpers.size() + " feed=" + feed);
    }

    /** Static (long) or (long, Context) -> String methods a screen calls: TikTok's date helpers. */
    private static Set<Method> dateHelpers(ClassLoader loader, List<String> calls) {
        Set<Method> found = new LinkedHashSet<>();
        for (String call : calls) {
            String[] parts = call.split("#", 2);
            if (parts.length != 2 || parts[1].startsWith("<")) continue;
            Class<?> type = Hooks.findClass(parts[0], loader);
            if (type == null || type.getName().startsWith("java.") || type.getName().startsWith("android.")) continue;
            for (Method method : Reflect.methods(type)) {
                Class<?>[] p = method.getParameterTypes();
                if (!method.getName().equals(parts[1]) || !Modifier.isStatic(method.getModifiers())
                        || method.getReturnType() != String.class || p.length == 0 || p[0] != long.class) continue;
                if (p.length == 1 || (p.length == 2 && p[1] == Context.class)) found.add(method);
            }
        }
        return found;
    }

    private static int scope(Method method) {
        return Hooks.tryHook(method, new Hooks.Hook() {
            @Override protected void before(Hooks.Call param) { SCOPE.get()[0]++; }
            @Override protected void after(Hooks.Call param) { SCOPE.get()[0]--; }
        }) ? 1 : 0;
    }

    /** Feed and story header: the state builder and its "· " + date helper (or inlined state field on 48.1.4+). */
    private static int installFeed(ClassLoader loader) {
        Class<?> vm = Hooks.findClass(FEED_VM, loader);
        Class<?> item = Hooks.findClass(ITEM, loader);
        if (vm == null || item == null) return 0;
        Method prefix = null;
        int prefixes = 0;
        for (Method method : Reflect.methods(vm)) {
            Class<?>[] p = method.getParameterTypes();
            if (Modifier.isStatic(method.getModifiers()) && method.getReturnType() == String.class && p.length == 1 && p[0] == String.class) {
                prefix = method;
                prefixes++;
            }
        }
        if (prefixes > 1) return 0;
        if (prefixes == 1) return installFeedPrefix(vm, item, prefix);
        return installFeedInlined(loader, vm, item);
    }

    private static int installFeedPrefix(Class<?> vm, Class<?> item, Method prefix) {
        int hooks = 0;
        for (Method method : Reflect.methods(vm)) {
            Class<?>[] p = method.getParameterTypes();
            if (!method.getName().equals("paramSync2StateAccept") || p.length != 2 || p[1] != item) continue;
            Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) {
                    Object seconds = Reflect.call(Reflect.call(param.args[1], "getAweme"), "getCreateTime");
                    POST.get()[0] = seconds instanceof Long ? (Long) seconds : 0;
                }
                @Override protected void after(Hooks.Call param) { POST.get()[0] = 0; }
            });
            hooks++;
        }
        if (hooks == 0) return 0;
        Hooks.tryHook(prefix, new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                long seconds = POST.get()[0];
                Object shown = param.getResult();
                if (seconds <= 0 || !Prefs.on(Prefs.EXACT_TIME) || !(shown instanceof String) || ((String) shown).isEmpty()) return;
                long millis = seconds * 1000L;
                if (millis < EARLIEST) return;
                // TikTok's prefix stays; only the date after it changes.
                String text = (String) shown;
                String date = (String) param.args[0];
                int at = date == null || date.isEmpty() ? -1 : text.lastIndexOf(date);
                param.setResult((at >= 0 ? text.substring(0, at) : "· ") + format(millis));
            }
        });
        return hooks + 1;
    }

    private static int installFeedInlined(ClassLoader loader, Class<?> vm, Class<?> item) {
        List<Method> stateBuilders = new ArrayList<>();
        Set<Method> formatters = new LinkedHashSet<>();
        for (Method method : Reflect.methods(vm)) {
            Class<?>[] p = method.getParameterTypes();
            if (!method.getName().equals("paramSync2StateAccept") || p.length != 2 || p[1] != item) continue;
            stateBuilders.add(method);
            formatters.addAll(feedDateFormatters(loader, Discovery.invokedBy(vm.getName(), method.getName())));
        }
        if (stateBuilders.isEmpty() || formatters.isEmpty()) return 0;
        int watched = 0;
        for (Method formatter : formatters) {
            if (Hooks.tryHook(formatter, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    FeedDate date = FEED_DATE.get();
                    if (date != null && !param.hasThrowable()) date.record(param.args[0], param.getResult());
                }
            })) watched++;
        }
        if (watched == 0) return 0;
        int hooks = 0;
        for (Method method : stateBuilders) {
            if (!Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) {
                    FeedDate outer = FEED_DATE.get();
                    if (outer != null || Prefs.on(Prefs.EXACT_TIME)) FEED_DATE.set(new FeedDate(outer));
                }

                @Override protected void after(Hooks.Call param) {
                    FeedDate date = FEED_DATE.get();
                    if (date == null) return;
                    if (date.outer == null) FEED_DATE.remove();
                    else FEED_DATE.set(date.outer);
                    if (date.text == null || param.hasThrowable() || !Prefs.on(Prefs.EXACT_TIME)) return;
                    replaceFeedStateTime(param.getResult(), date, param.args[1]);
                }
            })) continue;
            hooks++;
        }
        return hooks == 0 ? 0 : hooks + watched;
    }

    /** Candidate formatters. The play count has the same (long) -> String signature as a date. */
    private static Set<Method> feedDateFormatters(ClassLoader loader, List<String> calls) {
        Set<Method> found = new LinkedHashSet<>(dateHelpers(loader, calls));
        for (String call : calls) {
            String[] parts = call.split("#", 2);
            if (parts.length != 2 || parts[1].startsWith("<")) continue;
            Class<?> type = Hooks.findClass(parts[0], loader);
            if (type == null || type.getName().startsWith("java.") || type.getName().startsWith("android.")) continue;
            boolean isBdDate = BD_DATE_FORMAT.equals(type.getName());
            for (Method method : Reflect.methods(type)) {
                if (!method.getName().equals(parts[1]) || Modifier.isAbstract(method.getModifiers())
                        || method.getReturnType() != String.class) continue;
                Class<?>[] p = method.getParameterTypes();
                if (isBdDate && p.length >= 1 && p[0] == long.class) {
                    found.add(method);
                } else if (Modifier.isStatic(method.getModifiers()) && p.length == 2
                        && p[0] == int.class && p[1].isEnum()) {
                    found.add(method);
                }
            }
        }
        return found;
    }

    static final class FeedDate {
        private final FeedDate outer;
        private String text;
        private long timestamp;

        FeedDate(FeedDate outer) { this.outer = outer; }

        void record(Object input, Object result) {
            if (!(result instanceof String) || ((String) result).isEmpty()) return;
            // A highlight passes its repost time in milliseconds. Relative dates pass an int and a unit.
            if (input instanceof Long) {
                long millis = (Long) input;
                if (millis < EARLIEST || millis >= System.currentTimeMillis() + 86_400_000L) return;
                timestamp = millis;
            } else if (input instanceof Integer) {
                timestamp = 0;
            } else return;
            text = (String) result;
        }

        long timeFor(String shown, Object item) {
            if (text == null || !shown.endsWith(text)) return 0;
            String prefix = shown.substring(0, shown.length() - text.length()).trim();
            if (!prefix.isEmpty() && !"·".equals(prefix)) return 0;
            if (timestamp != 0) return timestamp;
            Object seconds = Reflect.call(Reflect.call(item, "getAweme"), "getCreateTime");
            if (!(seconds instanceof Long)) return 0;
            long value = (Long) seconds;
            return value >= EARLIEST / 1000L && value < System.currentTimeMillis() / 1000L + 86_400L
                    ? value * 1000L : 0;
        }
    }

    private static void replaceFeedStateTime(Object state, FeedDate date, Object item) {
        Field field = feedTimeField(state);
        if (field == null) return;
        try {
            Object current = field.get(state);
            if (!(current instanceof String) || ((String) current).isEmpty()) return;
            long millis = date.timeFor((String) current, item);
            if (millis > 0) field.set(state, feedPrefix((String) current) + format(millis));
        } catch (IllegalAccessException ignored) { }
    }

    static Field feedTimeField(Object state) {
        if (state == null) return null;
        Field cached = postTimeField;
        if (cached != null && cached.getDeclaringClass() == state.getClass()) return cached;
        List<Field> stringFields = new ArrayList<>();
        for (Field field : Reflect.fields(state.getClass())) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                field.setAccessible(true);
                stringFields.add(field);
            }
        }
        if (stringFields.isEmpty()) return null;
        if (stringFields.size() == 1) {
            postTimeField = stringFields.get(0);
            return postTimeField;
        }
        Field matched = matchPostTimeByToString(state, stringFields);
        if (matched == null) matched = matchPostTimeByBullet(state, stringFields);
        if (matched != null) postTimeField = matched;
        return matched;
    }

    private static Field matchPostTimeByToString(Object state, List<Field> stringFields) {
        String text;
        try {
            text = String.valueOf(state);
        } catch (Throwable error) {
            return null;
        }
        String marker = "postTimeText=";
        int at = text.indexOf(marker);
        if (at < 0) return null;
        int start = at + marker.length();
        int end = text.indexOf(", ", start);
        int close = text.indexOf(')', start);
        if (end < 0 || (close >= 0 && close < end)) end = close;
        if (end <= start) return null;
        String value = text.substring(start, end);
        if (value.isEmpty() || "null".equals(value)) return null;
        Field match = null;
        for (Field field : stringFields) {
            try {
                if (!value.equals(field.get(state))) continue;
                if (match != null) return null;
                match = field;
            } catch (IllegalAccessException ignored) { }
        }
        return match;
    }

    private static Field matchPostTimeByBullet(Object state, List<Field> stringFields) {
        Field match = null;
        for (Field field : stringFields) {
            try {
                Object value = field.get(state);
                if (!(value instanceof String)) continue;
                String s = (String) value;
                if (!s.startsWith("·") && !s.startsWith(" ·")) continue;
                if (match != null) return null;
                match = field;
            } catch (IllegalAccessException ignored) { }
        }
        return match;
    }

    static String feedPrefix(String current) {
        if (current == null || current.isEmpty()) return "· ";
        int dot = current.indexOf('·');
        if (dot < 0 || dot > 2) return "· ";
        int end = dot + 1;
        while (end < current.length() && Character.isWhitespace(current.charAt(end))) end++;
        return end > dot + 1 ? current.substring(0, end) : current.substring(0, dot + 1) + " ";
    }

    private static final ThreadLocal<java.text.SimpleDateFormat[]> FORMATS = ThreadLocal.withInitial(() -> new java.text.SimpleDateFormat[4]);
    private static final ThreadLocal<Locale[]> FORMAT_LOCALE = ThreadLocal.withInitial(() -> new Locale[1]);

    /** "21 Oct, 14:05" this year, "21 Oct 2025, 14:05" before; seconds when chosen. In the phone's language and clock style. */
    static String format(long millis) {
        Locale locale = Locale.getDefault();
        java.text.SimpleDateFormat[] cache = FORMATS.get();
        if (!locale.equals(FORMAT_LOCALE.get()[0])) {
            java.util.Arrays.fill(cache, null);
            FORMAT_LOCALE.get()[0] = locale;
        }
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(millis);
        boolean thisYear = then.get(java.util.Calendar.YEAR) == java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        boolean seconds = Prefs.on(Prefs.EXACT_TIME_SECONDS);
        int slot = (thisYear ? 0 : 1) + (seconds ? 2 : 0);
        if (cache[slot] == null) {
            String skeleton = (thisYear ? "dMMM" : "dMMMy") + (seconds ? "jms" : "jm");
            cache[slot] = new java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale);
        }
        return cache[slot].format(new java.util.Date(millis));
    }
}
