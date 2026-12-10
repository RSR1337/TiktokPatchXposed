package com.golda.patchertiktok;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Enables and keeps LIVE picture-in-picture open, allowing the room to resume cleanly.
 *
 * <p>TikTok's LIVE PiP stack checks {@code live_pip_switcher_open} on the LIVE
 * {@code PluginProperty} holder ({@code LX/08o3}, fingerprinted by {@code "random_linkmic_time"})
 * alongside four flags on {@code com.bytedance.android.live_settings.SettingsManager}:
 * {@code live_pip_disable_auto_finish}, {@code live_pip_resume_enable},
 * {@code live_pip_icon_redirect_room_id_enable}, and {@code live_harmony_os_disable_pip}.
 */
final class LivePip {
    private static final String PLUGIN_PROP_FINGERPRINT = "random_linkmic_time";
    private static final String KEY_PIP_SWITCHER_OPEN = "live_pip_switcher_open";
    private static final String KEY_DISABLE_AUTO_FINISH = "live_pip_disable_auto_finish";
    private static final String KEY_RESUME_ENABLE = "live_pip_resume_enable";
    private static final String KEY_ICON_REDIRECT = "live_pip_icon_redirect_room_id_enable";
    private static final String KEY_HARMONY_DISABLE = "live_harmony_os_disable_pip";

    private LivePip() { }

    static void install(ClassLoader loader) {
        int settings = LiveReveal.hookLiveBooleanSettings(loader, true,
                key -> Prefs.on(Prefs.LIVE_PIP) ? overrideFor(key) : null);
        int switcher = hookPluginProperty(loader);
        if (settings + switcher == 0) {
            RuntimeLog.log("LIVE PiP: targets not found");
            return;
        }
        RuntimeLog.log("LIVE PiP: settings=" + settings + ", switcher=" + switcher);
    }

    private static int hookPluginProperty(ClassLoader loader) {
        Class<?> prop = Discovery.firstClass(loader, PLUGIN_PROP_FINGERPRINT);
        if (prop == null) return 0;
        Field[] stringFields = stringFields(prop);
        if (stringFields.length == 0) return 0;
        int count = 0;
        for (Method method : Reflect.methods(prop)) {
            if (method.getReturnType() != Object.class
                    || method.getParameterTypes().length != 0
                    || Modifier.isAbstract(method.getModifiers())) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (!Prefs.on(Prefs.LIVE_PIP) || param.hasThrowable() || param.thisObject == null) return;
                    if (isPipSwitcherProperty(param.thisObject, stringFields)) param.setResult(Boolean.TRUE);
                }
            })) count++;
        }
        return count;
    }

    static Boolean overrideFor(String key) {
        if (key == null) return null;
        switch (key) {
            case KEY_DISABLE_AUTO_FINISH:
            case KEY_RESUME_ENABLE:
            case KEY_ICON_REDIRECT:
                return Boolean.TRUE;
            case KEY_HARMONY_DISABLE:
                return Boolean.FALSE;
            default:
                return null;
        }
    }

    static Field[] stringFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : Reflect.fields(current)) {
                if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    fields.add(field);
                } catch (Throwable ignored) { }
            }
        }
        return fields.toArray(new Field[0]);
    }

    static boolean isPipSwitcherProperty(Object instance, Field[] fields) {
        if (instance == null || fields == null) return false;
        for (Field field : fields) {
            try {
                if (KEY_PIP_SWITCHER_OPEN.equals(field.get(instance))) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }
}
