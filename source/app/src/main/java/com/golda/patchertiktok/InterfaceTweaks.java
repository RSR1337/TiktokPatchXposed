package com.golda.patchertiktok;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    static void installTabs(ClassLoader loader) {
        int found = 0;
        for (String[] tab : TABS) {
            Class<?> type = Hooks.findClass(tab[0], loader);
            if (type == null) {
                RuntimeLog.log("bottom tab " + tab[0].substring(tab[0].lastIndexOf('.') + 1) + " not found");
                continue;
            }
            String key = tab[1];
            if (Hooks.hookAll(type, "enable", new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (Prefs.on(key) && param.getResult() instanceof Boolean) param.setResult(false);
                }
            }) > 0) found++;
        }
        RuntimeLog.log("bottom tabs: " + found + " of " + TABS.length + " switches");
    }

    private static final String TAB_BAR_FINGERPRINT = "collectBottomTabsV2: ";

    // TikTok's usual bar path never calls enable(); this filter is what actually hides the tabs.
    static void installTabBar(ClassLoader loader) {
        Class<?> builder = Discovery.firstClass(loader, TAB_BAR_FINGERPRINT);
        if (builder == null) {
            RuntimeLog.log("bottom bar builder not found");
            return;
        }
        int hooked = 0;
        for (java.lang.reflect.Method method : Reflect.methods(builder)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!"kotlin.Pair".equals(method.getReturnType().getName()) || parameters.length != 3
                    || !android.app.Activity.class.isAssignableFrom(parameters[0]) || parameters[2] != int.class) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (param.hasThrowable() || param.getResult() == null) return;
                    Object filtered = withoutHiddenTabs(param.getResult());
                    if (filtered != null) param.setResult(filtered);
                }
            })) hooked++;
        }
        RuntimeLog.log("bottom bar builder: " + hooked + " in " + builder.getName());
    }

    private static Object withoutHiddenTabs(Object pair) {
        try {
            Object first = pair.getClass().getMethod("getFirst").invoke(pair);
            Object second = pair.getClass().getMethod("getSecond").invoke(pair);
            if (!(first instanceof List<?>) || !(second instanceof List<?>)) return null;
            Set<String> hiddenTags = new HashSet<>();
            List<Object> protocols = new ArrayList<>();
            for (Object protocol : (List<?>) second) {
                if (protocol != null && hidden(protocol.getClass().getName())) {
                    hiddenTags.add(String.valueOf(call(protocol, "getTag")));
                } else {
                    protocols.add(protocol);
                }
            }
            if (hiddenTags.isEmpty()) return null;
            List<Object> nodes = new ArrayList<>();
            for (Object node : (List<?>) first) {
                if (node == null || !hiddenTags.contains(String.valueOf(call(node, "tag")))) nodes.add(node);
            }
            RuntimeLog.log("bottom bar: hid " + hiddenTags + ", " + nodes.size() + " tabs left");
            return pair.getClass().getConstructor(Object.class, Object.class).newInstance(nodes, protocols);
        } catch (ReflectiveOperationException | RuntimeException error) {
            RuntimeLog.log("bottom bar not filtered: " + error);
            return null;
        }
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        java.lang.reflect.Method method = target.getClass().getMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static boolean hidden(String className) {
        for (String[] tab : TABS) {
            if (tab[0].equals(className) && Prefs.on(tab[1])) return true;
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
