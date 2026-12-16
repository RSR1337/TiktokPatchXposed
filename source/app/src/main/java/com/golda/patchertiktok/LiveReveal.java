package com.golda.patchertiktok;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Unblurs LIVE match scores and requests Enigma role recognition.
 *
 * <p>Match score blurring is controlled locally by {@code HighScoreControlCfg} and the
 * {@code hit_high_score_modifications} live setting, while the rival smoke debuff hides the
 * opponent bar through {@code setRivalSmoke(boolean)}. Turning both off restores the raw score
 * view when the server sends it.
 *
 * <p>Enigma identity masking happens on TikTok's server; the module sets
 * {@code can_recognize_enigma_role} to {@code true} on user and room profile-card requests, which
 * only reveals real accounts if TikTok's server permits it for the session.
 */
final class LiveReveal {
    private static final String LIVE_SETTINGS = "com.bytedance.android.live_settings.SettingsManager";
    private static final String HIGH_SCORE_CFG =
            "com.bytedance.android.livesdkapi.depend.model.live.match.HighScoreControlCfg";
    private static final String HIGH_SCORE_KEY = "hit_high_score_modifications";
    private static final String VAGUE_EVENT = "livesdk_match_blood_vague";
    private static final String SCORE_COMPONENT = "LiveMatchBasicScoreComponent";
    private static final String INTERCEPTOR = "com.bytedance.retrofit2.CallServerInterceptor";
    private static final String REQUEST = "com.bytedance.retrofit2.client.Request";
    private static final String[] ENIGMA_REQUESTS = {
            "webcast.api.user.UserRequestParams",
            "webcast.api.room.GetRoomProfileCardRequest",
    };
    private static final Pattern ENIGMA_PARAM =
            Pattern.compile("([?&])can_recognize_enigma_role=(?:false|0)(?=&|$)");
    private static final String CHECKED = "com.golda.patchertiktok.liveRevealChecked";

    private LiveReveal() { }

    static void install(ClassLoader loader) {
        int settings = hookLiveSettings(loader);
        int fuzzy = hookFuzzyConfig(loader);
        int smoke = hookSmokeDebuff(loader);
        int enigma = hookEnigmaRequests(loader);
        if (settings + fuzzy + smoke + enigma == 0) {
            RuntimeLog.log("LIVE reveal: targets not found");
            return;
        }
        if (settings == 0 || fuzzy == 0 || smoke == 0 || enigma == 0) {
            RuntimeLog.log("LIVE reveal: partial targets missing (settings=" + settings
                    + ", fuzzy=" + fuzzy + ", smoke=" + smoke + ", enigma=" + enigma + ")");
            return;
        }
        RuntimeLog.log("LIVE reveal: settings=" + settings + ", fuzzy=" + fuzzy
                + ", smoke=" + smoke + ", enigma=" + enigma);
    }

    static boolean shouldOverrideLiveSetting(String key) {
        return HIGH_SCORE_KEY.equals(key);
    }

    static String rewriteEnigmaUrl(String url) {
        if (url == null || !url.contains("can_recognize_enigma_role=")) return url;
        return ENIGMA_PARAM.matcher(url).replaceAll("$1can_recognize_enigma_role=true");
    }

    interface BooleanOverride {
        Boolean get(String key);
    }

    static int hookLiveBooleanSettings(ClassLoader loader, boolean skipExposureCheck, BooleanOverride lookup) {
        Class<?> manager = Hooks.findClass(LIVE_SETTINGS, loader);
        if (manager == null) return 0;
        int count = 0;
        for (Method method : Reflect.methods(manager)) {
            Class<?> result = method.getReturnType();
            if ((result != boolean.class && result != Boolean.class)
                    || Modifier.isAbstract(method.getModifiers())
                    || (skipExposureCheck && "isRealPreciseExposure".equals(method.getName()))) continue;
            int keyIndex = firstStringArg(method.getParameterTypes());
            if (keyIndex < 0) continue;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (param.hasThrowable()) return;
                    Object key = param.args[keyIndex];
                    if (!(key instanceof String)) return;
                    Boolean override = lookup.get((String) key);
                    if (override != null) param.setResult(override);
                }
            })) count++;
        }
        return count;
    }

    private static int hookLiveSettings(ClassLoader loader) {
        return hookLiveBooleanSettings(loader, false,
                key -> Prefs.on(Prefs.LIVE_UNBLUR) && shouldOverrideLiveSetting(key) ? Boolean.FALSE : null);
    }

    private static int hookFuzzyConfig(ClassLoader loader) {
        Class<?> cfg = Hooks.findClass(HIGH_SCORE_CFG, loader);
        if (cfg == null) return 0;
        Field applied = Reflect.field(cfg, "normalControlApplied");
        if (applied == null || applied.getType() != boolean.class || Modifier.isStatic(applied.getModifiers())) return 0;
        int count = 0;
        for (Method method : scoreConfigMethods(loader, cfg, Discovery::classesUsing)) {
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) throws IllegalAccessException {
                    if (Prefs.on(Prefs.LIVE_UNBLUR) && param.args[0] != null) {
                        applied.setBoolean(param.args[0], false);
                    }
                }
            })) count++;
        }
        return count;
    }

    // In 48.2.4 the event moved to a separate logger. The score component still reads the setting.
    static Set<Method> scoreConfigMethods(ClassLoader loader, Class<?> cfg, Function<String, List<String>> classesUsing) {
        Set<Method> matches = new LinkedHashSet<>();
        for (String literal : new String[]{HIGH_SCORE_KEY, VAGUE_EVENT}) {
            for (String name : classesUsing.apply(literal)) {
                Class<?> owner = Hooks.findClass(name, loader);
                if (owner == null) continue;
                for (Method method : Reflect.methods(owner)) {
                    Class<?>[] p = method.getParameterTypes();
                    if (p.length == 1 && p[0] == cfg && method.getReturnType() == void.class
                            && !Modifier.isAbstract(method.getModifiers())) matches.add(method);
                }
            }
            if (!matches.isEmpty()) break;
        }
        return matches;
    }

    private static int hookSmokeDebuff(ClassLoader loader) {
        int count = 0;
        Set<Class<?>> hookedTypes = new HashSet<>();
        for (String name : Discovery.classesUsing(SCORE_COMPONENT)) {
            Class<?> component = Hooks.findClass(name, loader);
            if (component == null) continue;
            for (Field field : Reflect.fields(component)) {
                Class<?> fieldType = field.getType();
                if (fieldType.isPrimitive() || !hookedTypes.add(fieldType)) continue;
                for (Method method : Reflect.methods(fieldType)) {
                    Class<?>[] p = method.getParameterTypes();
                    if (!"setRivalSmoke".equals(method.getName()) || p.length != 1
                            || (p[0] != boolean.class && p[0] != Boolean.class)
                            || Modifier.isAbstract(method.getModifiers())) continue;
                    if (Hooks.tryHook(method, new Hooks.Hook() {
                        @Override protected void before(Hooks.Call param) {
                            if (Prefs.on(Prefs.LIVE_UNBLUR)) param.args[0] = false;
                        }
                    })) count++;
                }
            }
        }
        return count;
    }

    private static int hookEnigmaRequests(ClassLoader loader) {
        int count = 0;
        for (String name : ENIGMA_REQUESTS) {
            Class<?> params = Hooks.findClass(name, loader);
            if (params == null) continue;
            count += Hooks.hookConstructors(params, new Hooks.Hook() {
                @Override protected void after(Hooks.Call param) {
                    if (!Prefs.on(Prefs.LIVE_ENIGMA) || param.thisObject == null) return;
                    try {
                        Hooks.setField(param.thisObject, "canRecognizeEnigmaRole", true);
                    } catch (Throwable ignored) { }
                }
            });
        }
        Class<?> interceptor = Hooks.findClass(INTERCEPTOR, loader);
        Class<?> requestType = Hooks.findClass(REQUEST, loader);
        if (interceptor == null || requestType == null) return count;
        for (Method method : Reflect.methods(interceptor)) {
            int reqIndex = -1;
            Class<?>[] p = method.getParameterTypes();
            for (int i = 0; i < p.length; i++) {
                if (p[i] == requestType) { reqIndex = i; break; }
            }
            if (reqIndex < 0 || Modifier.isAbstract(method.getModifiers())) continue;
            int at = reqIndex;
            if (Hooks.tryHook(method, new Hooks.Hook() {
                @Override protected void before(Hooks.Call param) {
                    if (!Prefs.on(Prefs.LIVE_ENIGMA)) return;
                    Object request = param.args[at];
                    if (request == null || Hooks.getExtra(request, CHECKED) != null) return;
                    Hooks.setExtra(request, CHECKED, Boolean.TRUE);
                    Object rawUrl = Reflect.get(request, "url");
                    if (!(rawUrl instanceof String)) return;
                    String url = (String) rawUrl;
                    String rewritten = rewriteEnigmaUrl(url);
                    if (rewritten.equals(url)) return;
                    try {
                        Field urlField = Reflect.field(request.getClass(), "url");
                        if (urlField != null) urlField.set(request, rewritten);
                        Field uriField = Reflect.field(request.getClass(), "uri");
                        if (uriField != null) uriField.set(request, null);
                    } catch (Throwable ignored) { }
                }
            })) count++;
        }
        return count;
    }

    private static int firstStringArg(Class<?>[] parameters) {
        for (int i = 0; i < parameters.length; i++) {
            if (parameters[i] == String.class) return i;
        }
        return -1;
    }
}
