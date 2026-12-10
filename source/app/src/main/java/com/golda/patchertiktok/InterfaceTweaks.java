package com.golda.patchertiktok;

import android.os.Bundle;
import android.view.View;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smaller interface switches. The Inbox builds its widgets from injectors that each say whether
 * they are enabled; the stories row above the chats ("skylight") is one of them. Without an account
 * TikTok asks MandatoryLoginService whether to force the sign-in screen.
 */
final class InterfaceTweaks {
    private static final String INBOX_STORIES = "com.ss.android.ugc.aweme.inbox.skylight.InboxSkylightWidgetV2Injector";
    private static final String INBOX_SUGGESTED = "com.ss.android.ugc.aweme.relation.recuser.inbox.RecommendUserWidgetV2Injector";
    private static final String LOGIN_WALL = "com.ss.android.ugc.aweme.services.MandatoryLoginService";

    private InterfaceTweaks() { }

    static void install(ClassLoader loader) {
        Class<?> stories = Hooks.findClass(INBOX_STORIES, loader);
        if (stories == null) {
            RuntimeLog.log("inbox stories switch unavailable");
        } else {
            Hooks.hookAll(stories, "enable", new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (Prefs.on(Prefs.HIDE_INBOX_STORIES)) param.setResult(false);
                }
            });
        }
        Class<?> suggested = Hooks.findClass(INBOX_SUGGESTED, loader);
        if (suggested == null) {
            RuntimeLog.log("inbox suggestions switch unavailable");
        } else {
            Hooks.hookAll(suggested, "enable", new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (Prefs.on(Prefs.HIDE_INBOX_SUGGESTED)) param.setResult(false);
                }
            });
        }
        Class<?> login = Hooks.findClass(LOGIN_WALL, loader);
        if (login == null) {
            RuntimeLog.log("login wall switch unavailable");
            return;
        }
        Hooks.Hook never = new Hooks.Hook() {
            @Override protected void after(Hooks.Call param) {
                if (Prefs.on(Prefs.NO_LOGIN_WALL) && param.getResult() instanceof Boolean) param.setResult(false);
            }
        };
        Hooks.hookAll(login, "enableForcedLogin", never);
        Hooks.hookAll(login, "shouldShowForcedLogin", never);
    }

    static final int STARTUP_DEFAULT = 0;
    static final int STARTUP_FOLLOWING = 1;
    static final int STARTUP_FRIENDS = 2;
    static final int STARTUP_EXPLORE = 3;
    static final int STARTUP_STEM = 4;
    static final int STARTUP_NEARBY = 5;

    /**
     * Each tab of the bottom bar is a BottomTabProtocol whose enable() tells whether TikTok adds it
     * when it builds the bar; Friends and Shop already ask the server there, so a tab left out is a
     * case TikTok handles itself. The bar is built once, so a change applies after a restart.
     */
    private static final String[][] TABS = {
            {"com.ss.android.ugc.aweme.tab.FriendsTabProtocol", Prefs.HIDE_TAB_FRIENDS},
            {"com.ss.android.ugc.aweme.ecommerce.mall.ShopBottomTabProtocol", Prefs.HIDE_TAB_SHOP},
            {"com.ss.android.ugc.aweme.homepage.ui.view.tab.bottom.publishtab.PublishTabProtocol", Prefs.HIDE_TAB_CREATE},
            {"com.ss.android.ugc.aweme.notification.view.NotificationTabProtocol", Prefs.HIDE_TAB_INBOX},
    };

    /**
     * Top bar tabs on Home; "For You" stays enabled so the top bar can never become empty.
     * Rows 0..4 align with {@link #STARTUP_FOLLOWING}..{@link #STARTUP_NEARBY} via their startup
     * Hox tag (3rd column); tabs without a startup tag carry {@code null}.
     */
    private static final String[][] TOP_TABS = {
            {"com.ss.android.ugc.aweme.feed.ui.FollowTabProtocol", Prefs.HIDE_TOP_FOLLOWING, "Following"},
            {"com.ss.android.ugc.aweme.friendstab.tab.FriendTopTabProtocol", Prefs.HIDE_TOP_FRIENDS, "FRIENDS_FEED"},
            {"com.ss.android.ugc.aweme.explore.entrance.ExploreXTabProtocol", Prefs.HIDE_TOP_EXPLORE, "homepage_explore"},
            {"com.ss.android.ugc.aweme.stemfeed.ui.tab.StemTabProtocol", Prefs.HIDE_TOP_STEM, "Stem"},
            {"com.ss.android.ugc.nearby.tab.NearbyTabProtocol", Prefs.HIDE_TOP_NEARBY, "Nearby"},
            {"com.ss.android.ugc.aweme.ecommerce.mall.ShopTopTabProtocol", Prefs.HIDE_TOP_SHOP, null},
            {"com.ss.android.ugc.aweme.toptab.LiveTabProtocol", Prefs.LIVE, null},
    };

    private static final String DEFAULT_TOP_TAG = "For You";
    private static final String HOME_VP_ASSEM = "com.ss.android.ugc.aweme.main.assems.mainfragment.HomeViewPagerAssem";
    private static final String HOME_PAGE_EX = "com.ss.android.ugc.aweme.homepage.HomePageExServiceImpl";
    private static final String HOX = "com.bytedance.hox.Hox";

    private static final Set<String> ACTIVE_TOP_TAGS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final ThreadLocal<Boolean> IN_HOME_STARTUP = new ThreadLocal<>();
    private static final AtomicBoolean STARTUP_APPLIED = new AtomicBoolean();

    static void installTabs(ClassLoader loader) {
        int bottom = hookTabEnable(loader, TABS, false);
        int top = hookTabEnable(loader, TOP_TABS, true);
        RuntimeLog.log("tabs: bottom=" + bottom + "/" + TABS.length + " top=" + top + "/" + TOP_TABS.length);
    }

    private static int hookTabEnable(ClassLoader loader, String[][] table, boolean isTop) {
        int found = 0;
        for (String[] tab : table) {
            Class<?> type = Hooks.findClass(tab[0], loader);
            if (type == null) {
                RuntimeLog.log((isTop ? "top" : "bottom") + " tab " + tab[0].substring(tab[0].lastIndexOf('.') + 1) + " not found");
                continue;
            }
            String className = tab[0];
            String key = tab[1];
            if (Hooks.hookAll(type, "enable", new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (param.getResult() instanceof Boolean
                            && shouldHideTab(className, isTop, startupProtocol(), Prefs.on(key))) {
                        param.setResult(false);
                    }
                }
            }) > 0) found++;
        }
        return found;
    }

    private static final String TAB_BAR_FINGERPRINT = "collectBottomTabsV2: ";

    // TikTok's usual bar path never calls enable(); filtering both Pair builders hides bottom and top tabs reliably.
    static void installTabBar(ClassLoader loader) {
        Class<?> builder = Discovery.firstClass(loader, TAB_BAR_FINGERPRINT);
        if (builder == null) {
            RuntimeLog.log("tab bar builder not found");
            return;
        }
        int bottomHooked = 0;
        int topHooked = 0;
        for (Method method : Reflect.methods(builder)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!"kotlin.Pair".equals(method.getReturnType().getName()) || parameters.length < 2
                    || !android.app.Activity.class.isAssignableFrom(parameters[0])) continue;
            boolean isBottom = parameters.length == 3 && parameters[2] == int.class;
            boolean isTop = parameters.length == 2 && parameters[1] == int.class;
            if (!isBottom && !isTop) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (param.hasThrowable() || param.getResult() == null) return;
                    Object filtered = withoutHiddenTabs(param.getResult(), isTop);
                    if (filtered != null) param.setResult(filtered);
                }
            })) {
                if (isTop) topHooked++;
                else bottomHooked++;
            }
        }
        RuntimeLog.log("tab bar builder: bottom=" + bottomHooked + " top=" + topHooked + " in " + builder.getName());
    }

    static void installStartupTab(ClassLoader loader) {
        Class<?> homeVp = Hooks.findClass(HOME_VP_ASSEM, loader);
        Class<?> homeEx = Hooks.findClass(HOME_PAGE_EX, loader);
        Class<?> hox = Hooks.findClass(HOX, loader);
        if (homeVp == null || hox == null) {
            RuntimeLog.log("startup tab unavailable: home classes not found");
            return;
        }
        int vpHooks = Hooks.hookAll(homeVp, "onViewCreated", new Hooks.Hook() {
            private boolean entered;

            @Override protected void before(Hooks.Call param) {
                entered = false;
                if (startupTag(Prefs.number(Prefs.STARTUP_TAB)) != null && STARTUP_APPLIED.compareAndSet(false, true)) {
                    IN_HOME_STARTUP.set(Boolean.TRUE);
                    entered = true;
                }
            }

            @Override protected void after(Hooks.Call param) {
                if (entered) {
                    entered = false;
                    IN_HOME_STARTUP.remove();
                }
            }
        });
        if (vpHooks == 0) {
            RuntimeLog.log("startup tab unavailable: onViewCreated not found");
            return;
        }
        int exHooks = 0;
        if (homeEx != null) {
            for (Method method : Reflect.methods(homeEx)) {
                if (method.getParameterCount() != 0 || method.getReturnType() != String.class
                        || Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())) continue;
                if (Hooks.tryHook(method, new Hooks.Hook() {
                    @Override protected void after(Hooks.Call param) {
                        String target = resolvedStartupTag(null, null, param.getResult());
                        if (target != null) param.setResult(target);
                    }
                })) exHooks++;
            }
        }
        Method lookupClass = findHoxLookup(hox);
        int hoxHooks = 0;
        for (Method method : Reflect.methods(hox)) {
            Class<?>[] p = method.getParameterTypes();
            if (p.length != 3 || p[0] != Bundle.class || p[1] != String.class || p[2] != boolean.class
                    || method.getReturnType() != void.class || Modifier.isAbstract(method.getModifiers())) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) {
                    String target = resolvedStartupTag(param.thisObject, lookupClass, param.args[1]);
                    if (target != null) param.args[1] = target;
                }
            })) hoxHooks++;
        }
        RuntimeLog.log("startup tab: vp=" + vpHooks + " ex=" + exHooks + " hox=" + hoxHooks);
    }

    private static Method findHoxLookup(Class<?> hox) {
        for (Method method : Reflect.methods(hox)) {
            Class<?>[] p = method.getParameterTypes();
            if (p.length == 1 && p[0] == String.class && method.getReturnType() == Class.class
                    && !Modifier.isStatic(method.getModifiers())) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    private static String resolvedStartupTag(Object hoxInstance, Method lookupClass, Object currentTag) {
        if (!Boolean.TRUE.equals(IN_HOME_STARTUP.get()) || !DEFAULT_TOP_TAG.equals(currentTag)) return null;
        String target = startupTag(Prefs.number(Prefs.STARTUP_TAB));
        if (target == null) return null;
        if (!ACTIVE_TOP_TAGS.isEmpty() && !ACTIVE_TOP_TAGS.contains(target)) return null;
        if (hoxInstance != null && lookupClass != null) {
            try {
                if (lookupClass.invoke(hoxInstance, target) == null) return null;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return target;
    }

    static String startupTag(long choice) {
        return topTabColumn(choice, 2);
    }

    private static String startupProtocol() {
        return topTabColumn(Prefs.number(Prefs.STARTUP_TAB), 0);
    }

    private static String topTabColumn(long choice, int column) {
        int index = (int) choice - 1;
        return index >= 0 && index < STARTUP_NEARBY ? TOP_TABS[index][column] : null;
    }

    private static Object withoutHiddenTabs(Object pair, boolean isTop) {
        try {
            Object first = pair.getClass().getMethod("getFirst").invoke(pair);
            Object second = pair.getClass().getMethod("getSecond").invoke(pair);
            if (!(first instanceof List<?>) || !(second instanceof List<?>)) return null;
            String protectedProtocol = isTop ? startupProtocol() : null;
            Set<String> hiddenTags = new HashSet<>();
            List<Object> protocols = new ArrayList<>();
            List<String> keptTags = isTop ? new ArrayList<>() : null;
            for (Object protocol : (List<?>) second) {
                if (protocol == null) {
                    protocols.add(null);
                } else if (hidden(protocol.getClass().getName(), isTop, protectedProtocol)) {
                    hiddenTags.add(String.valueOf(call(protocol, "getTag")));
                } else {
                    protocols.add(protocol);
                    if (keptTags != null) keptTags.add(String.valueOf(call(protocol, "getTag")));
                }
            }
            if (keptTags != null) {
                ACTIVE_TOP_TAGS.clear();
                ACTIVE_TOP_TAGS.addAll(keptTags);
            }
            if (hiddenTags.isEmpty() || protocols.isEmpty()) return null;
            List<Object> nodes = new ArrayList<>();
            for (Object node : (List<?>) first) {
                if (node == null || !hiddenTags.contains(String.valueOf(call(node, "tag")))) nodes.add(node);
            }
            if (nodes.isEmpty()) return null;
            RuntimeLog.log((isTop ? "top" : "bottom") + " bar: hid " + hiddenTags + ", " + nodes.size() + " tabs left");
            return pair.getClass().getConstructor(Object.class, Object.class).newInstance(nodes, protocols);
        } catch (ReflectiveOperationException | RuntimeException error) {
            RuntimeLog.log((isTop ? "top" : "bottom") + " bar not filtered: " + error);
            return null;
        }
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        Method method = target.getClass().getMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    static boolean shouldHideTab(String className, boolean isTop, String protectedProtocol, boolean prefOn) {
        if (!prefOn) return false;
        return !isTop || !className.equals(protectedProtocol);
    }

    private static boolean hidden(String className, boolean isTop, String protectedProtocol) {
        String[][] table = isTop ? TOP_TABS : TABS;
        for (String[] tab : table) {
            if (tab[0].equals(className)) return shouldHideTab(className, isTop, protectedProtocol, Prefs.on(tab[1]));
        }
        return false;
    }

    /**
     * The "sync your contacts", "find Facebook friends" and suggested-people dialogs ask one
     * frequency service whether they may show, with an enum naming the dialog. The rest of the
     * prompts are TikTok's own server switches, set in {@link AbOverrides}.
     */
    private static final String SOCIAL_DIALOGS = "com.ss.android.ugc.aweme.relation.service.SocialMonoFreqControlService";

    static void installNags(ClassLoader loader) {
        Class<?> type = Hooks.findClass(SOCIAL_DIALOGS, loader);
        if (type == null) {
            RuntimeLog.log("social dialog gate not found");
            return;
        }
        int hooked = 0;
        for (java.lang.reflect.Method method : Reflect.methods(type)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getReturnType() != boolean.class || parameters.length != 1 || !parameters[0].isEnum()
                    || java.lang.reflect.Modifier.isStatic(method.getModifiers())) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (Prefs.on(Prefs.NO_NAGS) && !param.hasThrowable()) param.setResult(false);
                }
            })) hooked++;
        }
        if (hooked == 0) RuntimeLog.log("social dialog gate not recognised");
    }
}
