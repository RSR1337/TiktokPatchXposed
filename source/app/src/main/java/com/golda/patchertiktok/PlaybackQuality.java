package com.golda.patchertiktok;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Which stream a video plays. TikTok hands the player its list of renditions through
 * SimVideo.setBitRate / SimVideoUrlModel.setBitRate before it picks one by bandwidth; a filtered
 * copy goes in instead: H.264 only (when the video has it), SDR only, and per network either the
 * best rendition alone or the smallest. "Auto" leaves the list as TikTok sent it. HDR is also
 * turned off at TikTok's own "force HDR off" switch. If a filter leaves nothing, the full list stays.
 * Streams TikTok sends as one packed DASH model are not reached here.
 */
final class PlaybackQuality {
    private static final String[] MODELS = {
            "com.ss.android.ugc.playerkit.simapicommon.model.SimVideo",
            "com.ss.android.ugc.playerkit.simapicommon.model.SimVideoUrlModel"};
    private static final String PLAYER_CONFIG = "com.ss.android.ugc.aweme.video.simplayer.PlayerConfigImpl";
    static final int AUTO = 0;
    static final int BEST = 1;
    static final int SAVER = 2;
    static final int CAP_1080P = 3;
    static final int CAP_720P = 4;
    static final int CAP_576P = 5;

    private static volatile Boolean metered;
    private static volatile long checkedAt;

    private PlaybackQuality() { }

    static void install(Context app, ClassLoader loader) {
        int hooks = 0;
        for (String name : MODELS) {
            Class<?> model = Hooks.findClass(name, loader);
            if (model == null) continue;
            for (Method method : Reflect.methods(model)) {
                Class<?>[] p = method.getParameterTypes();
                if (!method.getName().equals("setBitRate") || p.length != 1 || p[0] != List.class) continue;
                Hooks.hook(method, new Hooks.Hook() {
                    @Override protected void before(Hooks.Call param) {
                        if (param.args[0] instanceof List) param.args[0] = choose(app, (List<?>) param.args[0]);
                    }
                });
                hooks++;
            }
        }
        Class<?> config = Hooks.findClass(PLAYER_CONFIG, loader);
        int hdr = 0;
        if (config != null) {
            for (Method method : Reflect.methods(config)) {
                if (!method.getName().equals("isForceHdrOff") || method.getReturnType() != boolean.class) continue;
                Hooks.hook(method, new Hooks.Hook() {
                    @Override protected void after(Hooks.Call param) {
                        if (Prefs.on(Prefs.NO_HDR)) param.setResult(true);
                    }
                });
                hdr++;
            }
        }
        RuntimeLog.log("playback quality: lists=" + hooks + " hdr=" + hdr);
    }

    private static List<?> choose(Context app, List<?> gears) {
        boolean h264 = Prefs.on(Prefs.PREFER_H264);
        boolean sdr = Prefs.on(Prefs.NO_HDR);
        boolean highFps = Prefs.on(Prefs.PREFER_60FPS);
        int wifi = (int) Prefs.number(Prefs.QUALITY_WIFI);
        int mobile = (int) Prefs.number(Prefs.QUALITY_MOBILE);
        Boolean cellular = metered(app);
        int mode = cellular == null ? AUTO : (cellular ? mobile : wifi);
        return choose(gears, h264, sdr, highFps, mode);
    }

    static List<?> choose(List<?> gears, boolean h264, boolean sdr, boolean highFps, int mode) {
        if (gears == null || gears.size() < 2 || (!h264 && !sdr && !highFps && mode == AUTO)) return gears;
        List<Object> kept = new ArrayList<>(gears);
        if (h264) kept = keep(kept, gear -> number(gear, "getCodecType") == 0);
        if (sdr) kept = keep(kept, gear -> number(gear, "getHdrType") == 0);
        if (highFps) kept = keep(kept, gear -> number(gear, "getFps") >= 50);
        int cap = capPixels(mode);
        if (cap > 0) {
            List<Object> underCap = new ArrayList<>();
            for (Object gear : kept) {
                long shortSide = shortSide(gear);
                if (shortSide > 0 && shortSide <= cap) underCap.add(gear);
            }
            if (!underCap.isEmpty()) {
                kept = underCap;
            } else {
                Object smallest = extreme(kept, false);
                if (smallest != null) {
                    kept = new ArrayList<>(1);
                    kept.add(smallest);
                }
            }
        } else if (mode == BEST || mode == SAVER) {
            Object chosen = extreme(kept, mode == BEST);
            if (chosen != null) {
                kept = new ArrayList<>(1);
                kept.add(chosen);
            }
        }
        return kept.isEmpty() ? gears : kept;
    }

    private static int capPixels(int mode) {
        if (mode == CAP_1080P) return 1080;
        if (mode == CAP_720P) return 720;
        if (mode == CAP_576P) return 576;
        return 0;
    }

    private static Object extreme(List<Object> kept, boolean best) {
        Object chosen = null;
        for (Object gear : kept) {
            if (chosen == null) {
                chosen = gear;
                continue;
            }
            int compared = Long.compare(size(gear), size(chosen));
            if (compared == 0) compared = Long.compare(number(gear, "getBitRate"), number(chosen, "getBitRate"));
            if (best ? compared > 0 : compared < 0) chosen = gear;
        }
        return chosen;
    }

    private static long shortSide(Object gear) {
        long w = number(gear, "getVideoWidth");
        long h = number(gear, "getVideoHeight");
        return w > 0 && h > 0 ? Math.min(w, h) : Math.max(w, h);
    }

    private static List<Object> keep(List<Object> gears, java.util.function.Predicate<Object> wanted) {
        List<Object> kept = new ArrayList<>();
        for (Object gear : gears) if (wanted.test(gear)) kept.add(gear);
        return kept.isEmpty() ? gears : kept;
    }

    /** Pixels of a rendition; its bitrate breaks ties between equal sizes. */
    private static long size(Object gear) {
        return number(gear, "getVideoWidth") * number(gear, "getVideoHeight");
    }

    private static long number(Object gear, String getter) {
        Object value = Reflect.call(gear, getter);
        return value instanceof Number ? ((Number) value).longValue() : -1;
    }

    /** Unknown network means automatic quality, never an assumption that Wi-Fi is available. */
    @android.annotation.SuppressLint("MissingPermission") // Runs under the host UID. Check its grant below.
    private static Boolean metered(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (checkedAt != 0 && now - checkedAt < 5_000L) return metered;
        Boolean result = null;
        try {
            if (context != null && context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
                if (connectivity != null) result = connectivity.isActiveNetworkMetered();
            }
        } catch (RuntimeException error) {
            // Host context or network information unavailable. Keep automatic quality.
        }
        metered = result;
        checkedAt = now;
        return result;
    }
}
