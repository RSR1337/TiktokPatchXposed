package com.golda.patchertiktok;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Download action replacements discovered from literals and readable model signatures, never stacks. */
public final class DownloadsPlus {
    /** Video replacement is opt-in; disabling the picker automatically saves the best available video. */
    public static volatile boolean videoDownloads;
    public static volatile boolean qualityPicker = true;
    public static volatile boolean saveAllPhotos;

    private static final String AWEME = "com.ss.android.ugc.aweme.feed.model.Aweme";
    private static final String VIDEO = "com.ss.android.ugc.aweme.feed.model.Video";
    private static final String URL_MODEL = "com.ss.android.ugc.aweme.base.model.UrlModel";
    private static final AtomicBoolean INSTALLED = new AtomicBoolean();
    private static final Set<String> ACTIVE = Collections.synchronizedSet(new HashSet<>());
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> {
                Thread thread = new Thread(Safe.run("downloads", task), "tiktok-downloads-plus");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private static final ThreadPoolExecutor PROBE_POOL = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), task -> {
                Thread thread = new Thread(Safe.run("mp4 probe", task), "tiktok-mp4-probe");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private static final ThreadLocal<Boolean> ORIGINAL = new ThreadLocal<>();
    private static volatile boolean videoAvailable;
    private static volatile boolean photosAvailable;
    private static volatile String status = "Not installed";

    private DownloadsPlus() { }

    /** Call once in TikTok's main process while {@link Discovery} is open, even when toggles are off. */
    static void install(ClassLoader loader) {
        if (loader == null || !INSTALLED.compareAndSet(false, true)) return;
        discover(loader);
    }

    public static boolean videoAvailable() { return videoAvailable; }
    public static boolean photosAvailable() { return photosAvailable; }
    public static String status() { return status; }

    private static void discover(ClassLoader loader) {
        String video = "missing model or unique download action";
        String photos = "missing model or unique photo action";
        try {
            if (Build.VERSION.SDK_INT < 29) {
                video = photos = "scoped storage requires Android 10";
            } else {
                Class<?> aweme = Hooks.findClass(AWEME, loader);
                Class<?> address = Hooks.findClass(URL_MODEL, loader);
                if (aweme != null && address != null && Reflect.method(address, "getUrlList") != null) {
                    Class<?> model = Hooks.findClass(VIDEO, loader);
                    if (model != null && Reflect.method(model, "getBitRate") != null
                            && Reflect.method(model, "getPlayAddr") != null) {
                        try {
                            videoAvailable = hookAction(loader, aweme, "download_method", "single_song", false);
                        } catch (Throwable ignored) { }
                        if (videoAvailable) video = "ready";
                    }
                    Class<?> info = Hooks.findClass("com.ss.android.ugc.aweme.feed.model.PhotoModeImageInfo", loader);
                    if (info != null && Reflect.method(info, "getImageList") != null) {
                        try {
                            photosAvailable = hookAction(loader, aweme, "download_popup_show",
                                    "single_image_mode_download", true);
                        } catch (Throwable ignored) { }
                        if (photosAvailable) photos = "ready";
                    }
                }
            }
        } catch (Throwable ignored) {
            if (!videoAvailable) video = "discovery unavailable";
            if (!photosAvailable) photos = "discovery unavailable";
        }
        status = "downloads: video " + video + ", photos " + photos;
        if (!videoAvailable || !photosAvailable) RuntimeLog.log(status);
    }

    private static boolean hookAction(ClassLoader loader, Class<?> aweme, String first, String second, boolean photo) {
        Set<String> other = new HashSet<>(Discovery.methodsUsing(second));
        Set<Method> matches = new HashSet<>();
        for (String entry : Discovery.methodsUsing(first)) {
            if (!other.contains(entry)) continue;
            int separator = entry.lastIndexOf('#');
            if (separator <= 0) continue;
            Class<?> owner = Hooks.findClass(entry.substring(0, separator), loader);
            if (owner == null || modelField(owner, aweme) == null || !hasActivity(owner)) continue;
            for (Method method : Reflect.methods(owner)) {
                if (!method.getName().equals(entry.substring(separator + 1)) || method.getReturnType() != void.class
                        || Modifier.isAbstract(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] args = method.getParameterTypes();
                boolean context = false;
                boolean model = false;
                for (Class<?> arg : args) {
                    context |= Context.class.isAssignableFrom(arg);
                    model |= arg == aweme;
                }
                if (context && (photo ? args.length == 2 && !model : model)) matches.add(method);
            }
        }
        // A changed or ambiguous fingerprint must never intercept unrelated share actions.
        if (matches.size() != 1) return false;
        Method action = matches.iterator().next();
        Field model = modelField(action.getDeclaringClass(), aweme);
        try {
            Hooks.hook(action, new Hooks.Hook() {
                @Override protected void before(Hooks.Call call) {
                    if (!videoDownloads && !saveAllPhotos || ORIGINAL.get() != null) return;
                    try {
                        if (Looper.myLooper() != Looper.getMainLooper()) return;
                        Object post = null;
                        Context context = null;
                        for (Object arg : call.args) {
                            if (aweme.isInstance(arg)) post = arg;
                            if (arg instanceof Context) context = (Context) arg;
                        }
                        if (post == null) post = model.get(call.thisObject);
                        if (post == null) return;
                        Activity activity = Views.activity(context);
                        if (activity == null) activity = ownerActivity(call.thisObject);
                        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                        handle(call, activity, post);
                    } catch (Throwable ignored) { }
                }
            });
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class Job {
        final List<DownloadModels.Item> items;
        final DownloadModels.Item audio;
        final long audioDurationMs;
        final boolean merge;
        final boolean pickPhotos;

        private Job(List<DownloadModels.Item> items, DownloadModels.Item audio, long audioDurationMs,
                boolean merge, boolean pickPhotos) {
            this.items = items;
            this.audio = audio;
            this.audioDurationMs = audioDurationMs;
            this.merge = merge;
            this.pickPhotos = pickPhotos;
        }

        static Job save(List<DownloadModels.Item> items) {
            return new Job(items, null, 0, false, false);
        }

        static Job slideshow(List<DownloadModels.Item> photos, DownloadModels.Item audio, long durationMs) {
            return new Job(photos, audio, durationMs, true, false);
        }

        static Job picker(List<DownloadModels.Item> photos, DownloadModels.Item audio, long durationMs) {
            return new Job(photos, audio, durationMs, false, true);
        }
    }

    private static void handle(Hooks.Call call, Activity activity, Object post) {
        List<?> images = DownloadModels.photoImages(post);
        boolean photo = !images.isEmpty();
        if (photo ? !saveAllPhotos : !videoDownloads) return;
        String id = String.valueOf(Reflect.call(post, "getAid"));
        if (id.isEmpty() || "null".equals(id)) return;
        String key = id;
        if (ACTIVE.contains(key)) {
            toast(activity, I18n.get(I18n.S.DL_BUSY));
            call.setResult(null);
            return;
        }
        List<DownloadSheet.Row> rows = new ArrayList<>();
        List<Job> jobs = new ArrayList<>();
        if (!options(post, photo, rows, jobs)) return;
        // TikTok's own download stays one tap away: its photo picker, slideshow video and watermark.
        rows.add(new DownloadSheet.Row(I18n.get(photo ? I18n.S.DL_PICK_PHOTOS : I18n.S.DL_ORIGINAL),
                I18n.get(photo ? I18n.S.DL_PICK_PHOTOS_DESC : I18n.S.DL_ORIGINAL_DESC),
                Glyph.Kind.DOWNLOAD, DownloadSheet.APP_TILE, false));
        jobs.add(null);
        Method action = call.method instanceof Method ? (Method) call.method : null;
        Object owner = call.thisObject;
        Object[] args = call.args.clone();
        DownloadName.Info info = info(post, id);
        String subheading = info.author.isEmpty() ? null : "@" + info.author;
        AtomicBoolean submitted = new AtomicBoolean();
        AtomicBoolean handedOff = new AtomicBoolean();
        ACTIVE.add(key);
        try {
            DownloadSheet sheet = DownloadSheet.open(activity, I18n.get(photo ? I18n.S.DL_TITLE_PHOTOS : I18n.S.DL_TITLE),
                    subheading, rows,
                    which -> {
                        if (which < 0 || which >= jobs.size()) return;
                        Job job = jobs.get(which);
                        if (job == null) {
                            original(action, owner, args);
                        } else {
                            runJob(activity, info, subheading, key, job, submitted, handedOff, null);
                        }
                    },
                    () -> { if (!submitted.get() && !handedOff.get()) ACTIVE.remove(key); });
            if (!photo) probeVideoRows(sheet, jobs, submitted);
            call.setResult(null);
        } catch (RuntimeException ignored) {
            ACTIVE.remove(key);
        }
    }

    /** The photos, or each video quality, then the sound, as sheet rows with their jobs. False without media. */
    private static boolean options(Object post, boolean photo, List<DownloadSheet.Row> rows, List<Job> jobs) {
        DownloadModels.Item audio = DownloadModels.audio(post);
        long audioMs = audio != null ? DownloadModels.musicDurationMs(post) : 0L;
        if (photo) {
            List<DownloadModels.Item> pictures = DownloadModels.photos(DownloadModels.photoImages(post));
            if (pictures.isEmpty()) return false;
            rows.add(new DownloadSheet.Row(I18n.get(pictures.size() > 1 ? I18n.S.DL_ALL_PHOTOS : I18n.S.DL_PHOTO),
                    pictures.size() > 1
                            ? String.format(Locale.ROOT, I18n.get(I18n.S.DL_PHOTO_COUNT), pictures.size())
                            : DownloadFormat.dimensions(pictures.get(0).width, pictures.get(0).height),
                    Glyph.Kind.IMAGE, DownloadSheet.PHOTO_TILE, false));
            jobs.add(Job.save(pictures));
            if (audio != null) {
                String desc = pictures.size() > 1
                        ? String.format(Locale.ROOT, I18n.get(I18n.S.DL_SLIDESHOW_DESC), pictures.size())
                        : I18n.get(I18n.S.DL_SLIDESHOW_ONE_DESC);
                rows.add(new DownloadSheet.Row(I18n.get(I18n.S.DL_SLIDESHOW), desc,
                        Glyph.Kind.PLAY, DownloadSheet.VIDEO_TILE, false));
                jobs.add(Job.slideshow(pictures, audio, audioMs));
            }
            if (pictures.size() > 1) {
                DownloadSheet.Row pickRow = new DownloadSheet.Row(I18n.get(I18n.S.DL_SELECT_PHOTOS),
                        String.format(Locale.ROOT, I18n.get(I18n.S.DL_SELECT_PHOTOS_DESC), pictures.size()),
                        Glyph.Kind.IMAGE, DownloadSheet.PHOTO_TILE, false);
                pickRow.arrow = false;
                rows.add(pickRow);
                jobs.add(Job.picker(pictures, audio, audioMs));
            }
        } else {
            List<DownloadModels.Item> rawVideos = DownloadModels.videos(post);
            if (rawVideos.isEmpty()) return false;
            List<DownloadModels.Item> videos = new ArrayList<>(rawVideos.size());
            for (DownloadModels.Item video : rawVideos) {
                Mp4Probe.Result cached = Mp4Probe.cached(video.urls);
                videos.add(cached != null ? mergeProbe(video, cached) : video);
            }
            videos.sort(DownloadModels.PROBED_VIDEO_ORDER);
            for (int i = 0; i < videos.size(); i++) {
                DownloadModels.Item video = videos.get(i);
                rows.add(new DownloadSheet.Row(DownloadFormat.resolution(video.width, video.height),
                        DownloadFormat.videoDetail(video.bytes, video.estimated, video.fps), Glyph.Kind.PLAY,
                        DownloadSheet.VIDEO_TILE, i == 0 && videos.size() > 1));
                jobs.add(Job.save(Collections.singletonList(video)));
            }
        }
        if (audio != null) {
            rows.add(new DownloadSheet.Row(I18n.get(I18n.S.DL_AUDIO), DownloadFormat.size(audio.bytes, false),
                    Glyph.Kind.NOTE, DownloadSheet.AUDIO_TILE, false));
            jobs.add(Job.save(Collections.singletonList(audio)));
        }
        return true;
    }

    /**
     * The download sheet for a post that has no TikTok download action, such as a story. Returns
     * false when the post has nothing to save; {@code dismissed} runs when the sheet closes.
     */
    static boolean offer(Activity activity, Object post, Runnable dismissed) {
        String id = String.valueOf(Reflect.call(post, "getAid"));
        if (id.isEmpty() || "null".equals(id) || ACTIVE.contains(id)) return false;
        List<DownloadSheet.Row> rows = new ArrayList<>();
        List<Job> jobs = new ArrayList<>();
        boolean photo = !DownloadModels.photoImages(post).isEmpty();
        if (!options(post, photo, rows, jobs)) return false;
        DownloadName.Info info = info(post, id);
        String subheading = info.author.isEmpty() ? null : "@" + info.author;
        AtomicBoolean submitted = new AtomicBoolean();
        AtomicBoolean handedOff = new AtomicBoolean();
        ACTIVE.add(id);
        try {
            DownloadSheet sheet = DownloadSheet.open(activity, I18n.get(photo ? I18n.S.DL_TITLE_PHOTOS : I18n.S.DL_TITLE),
                    subheading, rows,
                    which -> {
                        if (which >= 0 && which < jobs.size()) {
                            runJob(activity, info, subheading, id, jobs.get(which), submitted, handedOff, dismissed);
                        }
                    },
                    () -> {
                        if (!submitted.get() && !handedOff.get()) {
                            ACTIVE.remove(id);
                            if (dismissed != null) dismissed.run();
                        } else if (submitted.get() && dismissed != null) {
                            dismissed.run();
                        }
                    });
            if (!photo) probeVideoRows(sheet, jobs, submitted);
            return true;
        } catch (RuntimeException ignored) {
            ACTIVE.remove(id);
            return false;
        }
    }

    private static void runJob(Activity activity, DownloadName.Info info, String subheading, String key, Job job,
            AtomicBoolean submitted, AtomicBoolean handedOff, Runnable dismissed) {
        if (job == null) return;
        if (job.pickPhotos) {
            handedOff.set(true);
            PhotoPickerSheet.show(activity, subheading, job.items, job.audio != null,
                    (picked, mergeWithAudio) -> {
                        if (mergeWithAudio && job.audio != null) {
                            submitted.set(downloadSlideshow(activity, info, key, picked, job.audio, job.audioDurationMs));
                        } else {
                            submitted.set(download(activity, info, key, picked));
                        }
                    },
                    () -> {
                        if (!submitted.get()) ACTIVE.remove(key);
                        if (dismissed != null) dismissed.run();
                    });
            return;
        }
        if (job.merge) {
            submitted.set(downloadSlideshow(activity, info, key, job.items, job.audio, job.audioDurationMs));
        } else {
            submitted.set(download(activity, info, key, job.items));
        }
    }

    private static void probeVideoRows(DownloadSheet sheet, List<Job> jobs,
            AtomicBoolean submitted) {
        if (sheet == null) return;
        List<Integer> videoRowIndices = new ArrayList<>();
        for (int i = 0; i < jobs.size(); i++) {
            Job job = jobs.get(i);
            if (job != null && job.items != null && job.items.size() == 1
                    && job.items.get(0).kind == DownloadFormat.Kind.VIDEO) {
                videoRowIndices.add(i);
            }
        }
        for (int rowIndex : videoRowIndices) {
            DownloadModels.Item item = jobs.get(rowIndex).items.get(0);
            if (item.urls.isEmpty()) continue;
            if (Mp4Probe.isComplete(Mp4Probe.cached(item.urls))) continue;
            PROBE_POOL.execute(Safe.run("mp4 probe", () -> {
                Mp4Probe.Result probe = Mp4Probe.probe(item.urls);
                if (probe == null || (probe.fps <= 0 && (probe.width <= 0 || probe.height <= 0) && probe.totalBytes <= 0)) {
                    return;
                }
                sheet.postIfOpen(() -> {
                    if (submitted.get()) return;
                    DownloadModels.Item updated = mergeProbe(item, probe);
                    jobs.set(rowIndex, Job.save(Collections.singletonList(updated)));
                    sheet.updateRow(rowIndex, DownloadFormat.resolution(updated.width, updated.height),
                            DownloadFormat.videoDetail(updated.bytes, updated.estimated, updated.fps));
                    if (videoRowIndices.size() > 1) {
                        List<DownloadModels.Item> currentVideos = new ArrayList<>(videoRowIndices.size());
                        for (int idx : videoRowIndices) currentVideos.add(jobs.get(idx).items.get(0));
                        int bestIdx = DownloadModels.bestVideoIndex(currentVideos);
                        for (int v = 0; v < videoRowIndices.size(); v++) {
                            sheet.setBest(videoRowIndices.get(v), v == bestIdx);
                        }
                    }
                });
            }));
        }
    }

    private static DownloadModels.Item mergeProbe(DownloadModels.Item item, Mp4Probe.Result probe) {
        int width = probe.width > 0 ? probe.width : item.width;
        int height = probe.height > 0 ? probe.height : item.height;
        long bytes = probe.totalBytes > 0 ? probe.totalBytes : item.bytes;
        boolean estimated = probe.totalBytes > 0 ? false : item.estimated;
        int fps = probe.fps > 0 ? probe.fps : item.fps;
        return new DownloadModels.Item(item.kind, item.urls, width, height, bytes, item.bitrate, estimated, fps);
    }

    /** Runs TikTok's own download action, past this hook. */
    private static void original(Method action, Object owner, Object[] args) {
        if (action == null) return;
        ORIGINAL.set(true);
        try {
            action.setAccessible(true);
            action.invoke(owner, args);
        } catch (Throwable ignored) {
            // TikTok's action failed by itself; nothing was saved.
        } finally {
            ORIGINAL.remove();
        }
    }

    /** Saves media found elsewhere (comment stickers and photos) through the same queue. */
    static boolean save(Context context, String id, List<DownloadModels.Item> items) {
        return save(context, new DownloadName.Info(null, null, id, 0), items);
    }

    static boolean save(Context context, DownloadName.Info info, List<DownloadModels.Item> items) {
        return !items.isEmpty() && download(context, info, "media:" + info.id, items);
    }

    static DownloadName.Info info(Object post, String id) {
        Object author = Reflect.call(post, "getAuthor");
        Object created = Reflect.call(post, "getCreateTime");
        return new DownloadName.Info(text(Reflect.call(author, "getUniqueId")), text(Reflect.call(author, "getNickname")),
                id, millis(created));
    }

    static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static long millis(Object created) {
        if (!(created instanceof Number)) return 0;
        long value = ((Number) created).longValue();
        return value > 100_000_000_000L ? value : value * 1000L;
    }

    /** Returns false before consuming TikTok's action if the bounded job queue is full. */
    private static boolean download(Context context, DownloadName.Info info, String key, List<DownloadModels.Item> choices) {
        List<DownloadModels.Item> items = new ArrayList<>(choices);
        return submitWorker(context, key, I18n.S.DL_STARTED, (app, batch, now) -> {
            int saved = 0;
            try {
                for (int i = 0; i < items.size(); i++) {
                    if (MediaDownload.save(app, items.get(i), info, batch, i + 1, items.size(), now)) saved++;
                }
            } catch (Throwable ignored) {
            } finally {
                ACTIVE.remove(key);
                String message;
                if (saved == items.size()) {
                    message = I18n.get(I18n.S.DL_SAVED) + " " + MediaDownload.target(items.get(0).kind, info, now).path;
                } else if (saved == 0) {
                    message = I18n.get(I18n.S.DL_FAILED);
                } else {
                    message = String.format(Locale.ROOT, I18n.get(I18n.S.DL_PARTIAL), saved, items.size());
                }
                toast(app, message);
            }
        });
    }

    private static boolean downloadSlideshow(Context context, DownloadName.Info info, String key,
            List<DownloadModels.Item> choices, DownloadModels.Item audio, long audioDurationMs) {
        List<DownloadModels.Item> items = new ArrayList<>(choices);
        return submitWorker(context, key, I18n.S.DL_MERGING, (app, batch, now) -> {
            boolean saved = false;
            try {
                saved = SlideshowMuxer.downloadAndSave(app, items, audio, audioDurationMs, info, batch, now);
            } catch (Throwable error) {
                RuntimeLog.log("slideshow download failed: " + error);
            } finally {
                ACTIVE.remove(key);
                String message = saved
                        ? I18n.get(I18n.S.DL_SAVED) + " " + MediaDownload.target(DownloadFormat.Kind.VIDEO, info, now).path
                        : I18n.get(I18n.S.DL_FAILED);
                toast(app, message);
            }
        });
    }

    private interface WorkerTask {
        void run(Context app, String batch, long now);
    }

    private static boolean submitWorker(Context context, String key, I18n.S startNotice, WorkerTask task) {
        Context app = context.getApplicationContext();
        if (app == null) return false;
        long now = System.currentTimeMillis();
        String batch = Long.toString(now) + '_' + UUID.randomUUID().toString().substring(0, 8);
        try {
            WORKER.execute(Safe.run("downloads", () -> task.run(app, batch, now)));
            toast(app, I18n.get(startNotice));
            return true;
        } catch (RuntimeException ignored) {
            toast(app, I18n.get(I18n.S.DL_BUSY));
            return false;
        }
    }

    private static void toast(Context app, String message) {
        try {
            new Handler(Looper.getMainLooper()).post(Safe.run("downloads", () -> {
                try { Toast.makeText(app, message, Toast.LENGTH_SHORT).show(); } catch (RuntimeException ignored) { }
            }));
        } catch (RuntimeException ignored) { }
    }

    private static Field modelField(Class<?> owner, Class<?> aweme) {
        Field found = null;
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            for (Field field : Reflect.fields(type)) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != aweme) continue;
                if (found != null) return null;
                field.setAccessible(true);
                found = field;
            }
        }
        return found;
    }

    private static boolean hasActivity(Class<?> owner) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            for (Field field : Reflect.fields(type)) {
                if (!Modifier.isStatic(field.getModifiers()) && Activity.class.isAssignableFrom(field.getType())) return true;
            }
        }
        return false;
    }

    private static Activity ownerActivity(Object owner) throws IllegalAccessException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : Reflect.fields(type)) {
                if (Modifier.isStatic(field.getModifiers()) || !Activity.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                Activity value = (Activity) field.get(owner);
                if (value != null) return value;
            }
        }
        return null;
    }
}
