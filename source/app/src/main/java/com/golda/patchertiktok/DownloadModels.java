package com.golda.patchertiktok;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Snapshots readable TikTok models without changing playback or download addresses. */
final class DownloadModels {
    static final class Item {
        final DownloadFormat.Kind kind;
        final List<String> urls;
        final int width;
        final int height;
        final long bytes;
        final long bitrate;
        final boolean estimated;
        final int fps;
        final String codec;

        Item(DownloadFormat.Kind kind, List<String> urls, int width, int height,
                long bytes, long bitrate, boolean estimated) {
            this(kind, urls, width, height, bytes, bitrate, estimated, 0, "");
        }

        Item(DownloadFormat.Kind kind, List<String> urls, int width, int height,
                long bytes, long bitrate, boolean estimated, int fps) {
            this(kind, urls, width, height, bytes, bitrate, estimated, fps, "");
        }

        Item(DownloadFormat.Kind kind, List<String> urls, int width, int height,
                long bytes, long bitrate, boolean estimated, int fps, String codec) {
            this.kind = kind;
            this.urls = Collections.unmodifiableList(new ArrayList<>(urls));
            this.width = width;
            this.height = height;
            this.bytes = bytes;
            this.bitrate = bitrate;
            this.estimated = estimated;
            this.fps = fps;
            this.codec = codec == null ? "" : codec;
        }

        String label() { return DownloadFormat.qualityLabel(width, height, bytes, estimated); }
    }

    private static final int CODEC_H264 = 0;
    private static final int CODEC_HEVC = 1;
    private static final int CODEC_UNSUPPORTED = 2;
    private static final Pattern DASH_EXTRA_FORMAT = Pattern.compile("\"format\"\\s*:\\s*\"dash\"", Pattern.CASE_INSENSITIVE);
    static final Comparator<Item> PROBED_VIDEO_ORDER = (a, b) -> {
        int pixels = Long.compare((long) b.width * b.height, (long) a.width * a.height);
        if (pixels != 0) return pixels;
        return Integer.compare(b.fps, a.fps);
    };

    /** Index of the highest-resolution, highest-fps video item; ties keep existing codec preference order. */
    static int bestVideoIndex(List<Item> videos) {
        if (videos == null || videos.isEmpty()) return -1;
        int best = 0;
        for (int i = 1; i < videos.size(); i++) {
            if (PROBED_VIDEO_ORDER.compare(videos.get(i), videos.get(best)) < 0) best = i;
        }
        return best;
    }

    private static final class Candidate {
        final Item item;
        final boolean dash;
        final int codec;

        Candidate(Item item, boolean dash, int codec) {
            this.item = item;
            this.dash = dash;
            this.codec = codec;
        }
    }

    private DownloadModels() { }

    /** Respect the watermark preference even for one-tap saves. */
    static Item downloadVideo(Object aweme) {
        Object video = Reflect.call(aweme, "getVideo");
        if (video == null) return null;
        if (Prefs.on(Prefs.NO_WATERMARK)) {
            List<Item> playable = videos(aweme);
            return playable.isEmpty() ? null : playable.get(0);
        }
        return item(DownloadFormat.Kind.VIDEO, Reflect.call(video, "getDownloadAddr"), 0, 0, 0, 0, false);
    }

    static List<Item> videos(Object aweme) {
        Object video = Reflect.call(aweme, "getVideo");
        Map<String, Candidate> choices = new LinkedHashMap<>();
        long duration = number(Reflect.call(video, "getDuration"));
        Object rates = Reflect.call(video, "getRawBitRate");
        if (!(rates instanceof List) || ((List<?>) rates).isEmpty()) rates = Reflect.call(video, "getBitRate");
        for (Object rate : list(rates)) {
            Object address = Reflect.call(rate, "getPlayAddr");
            long bitrate = number(Reflect.call(rate, "getBitRate"));
            long size = number(Reflect.call(rate, "getSize"));
            if (size <= 0) size = number(Reflect.call(address, "getSize"));
            boolean estimated = size <= 0;
            if (estimated) size = DownloadFormat.estimatedBytes(bitrate, duration);
            add(choices, item(DownloadFormat.Kind.VIDEO, address,
                    number(Reflect.call(rate, "getVideoWidth")), number(Reflect.call(rate, "getVideoHeight")),
                    size, bitrate, estimated, rateFps(rate)), isDashRate(rate), rateCodec(rate, address));
        }
        long baseWidth = number(Reflect.call(video, "getWidth"));
        long baseHeight = number(Reflect.call(video, "getHeight"));
        // The base and codec alternatives can contain a variant absent from bitRateList; try H.264 first.
        addFallback(choices, video, "getPlayAddrH264", baseWidth, baseHeight, CODEC_H264);
        addFallback(choices, video, "getH264PlayAddr", baseWidth, baseHeight, CODEC_H264);
        addFallback(choices, video, "getPlayAddr", baseWidth, baseHeight, -1);
        addFallback(choices, video, "getPlayAddrBytevc1", baseWidth, baseHeight, CODEC_HEVC);

        List<Candidate> sorted = filterPlayable(choices.values());
        sorted.sort(Comparator.comparingInt((Candidate c) -> c.dash ? 1 : 0)
                .thenComparingInt(c -> c.codec >= CODEC_UNSUPPORTED ? 1 : 0)
                .thenComparing(Comparator.comparingLong((Candidate c) -> (long) c.item.width * c.item.height).reversed())
                .thenComparingInt(c -> c.codec)
                .thenComparing(Comparator.comparingInt((Candidate c) -> c.item.fps).reversed())
                .thenComparing(Comparator.comparingLong((Candidate c) -> c.item.bitrate).reversed())
                .thenComparing(Comparator.comparingLong((Candidate c) -> c.item.bytes).reversed()));
        List<Item> result = new ArrayList<>(sorted.size());
        for (Candidate candidate : sorted) {
            Item it = candidate.item;
            result.add(new Item(it.kind, it.urls, it.width, it.height, it.bytes,
                    it.bitrate, it.estimated, it.fps, codecName(candidate.codec)));
        }
        return result;
    }

    static String codecName(int codec) {
        if (codec == CODEC_H264) return "H.264";
        if (codec == CODEC_HEVC) return "HEVC";
        return "";
    }

    /** Highest-resolution cover / thumbnail image of a video post, or null if absent. */
    static Item cover(Object aweme) {
        Object video = Reflect.call(aweme, "getVideo");
        if (video == null) return null;
        Item preferred = null;
        List<String> mirrors = new ArrayList<>();
        for (String getter : new String[]{"getOriginCover", "getCover", "getDynamicCover", "getAiCover"}) {
            Item cover = item(DownloadFormat.Kind.PHOTO, Reflect.call(video, getter), 0, 0, 0, 0, false);
            if (cover == null) continue;
            if (preferred == null) preferred = cover;
            for (String url : cover.urls) if (!mirrors.contains(url)) mirrors.add(url);
        }
        return preferred == null ? null : new Item(preferred.kind, mirrors, preferred.width, preferred.height,
                preferred.bytes, 0, false);
    }

    private static void addFallback(Map<String, Candidate> choices, Object video, String getter,
            long width, long height, int minCodec) {
        Object address = Reflect.call(video, getter);
        if (address == null) return;
        int codec = addressCodec(address, Math.max(CODEC_H264, minCodec));
        if (minCodec >= 0) codec = Math.max(minCodec, codec);
        add(choices, item(DownloadFormat.Kind.VIDEO, address, width, height,
                number(Reflect.call(address, "getSize")), 0, false), false, codec);
    }

    private static List<Candidate> filterPlayable(Collection<Candidate> candidates) {
        List<Candidate> playable = new ArrayList<>();
        List<Candidate> progressive = new ArrayList<>();
        List<Candidate> supportedCodec = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (!candidate.dash && candidate.codec < CODEC_UNSUPPORTED) playable.add(candidate);
            if (!candidate.dash) progressive.add(candidate);
            if (candidate.codec < CODEC_UNSUPPORTED) supportedCodec.add(candidate);
        }
        if (!playable.isEmpty()) return playable;
        if (!progressive.isEmpty()) return progressive;
        if (!supportedCodec.isEmpty()) return supportedCodec;
        return new ArrayList<>(candidates);
    }

    private static int rateFps(Object rate) {
        int fps = parseFps(Reflect.call(rate, "getFps"));
        if (fps > 0) return fps;
        return parseFps(Reflect.get(rate, "fps"));
    }

    private static int parseFps(Object value) {
        if (value instanceof Number) {
            long rounded = Math.round(((Number) value).doubleValue());
            return rounded > 0 && rounded <= 1000 ? (int) rounded : 0;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.isEmpty()) return 0;
            try {
                long rounded = Math.round(Double.parseDouble(text));
                return rounded > 0 && rounded <= 1000 ? (int) rounded : 0;
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static boolean isDashRate(Object rate) {
        if (Boolean.TRUE.equals(Reflect.call(rate, "isDash"))) return true;
        if (isDashText(Reflect.call(rate, "getFormat"))) return true;
        Object simExtra = Reflect.call(rate, "getSimVideoExtra");
        if (isDashText(Reflect.call(simExtra, "getFormat"))) return true;
        Object videoExtra = Reflect.call(rate, "getVideoExtra");
        return videoExtra instanceof String && DASH_EXTRA_FORMAT.matcher((String) videoExtra).find();
    }

    private static boolean isDashText(Object value) {
        return value instanceof String && "dash".equalsIgnoreCase(((String) value).trim());
    }

    private static int rateCodec(Object rate, Object address) {
        int labelCodec = codecFromLabels(
                Reflect.call(rate, "getGearName"),
                Reflect.call(rate, "getUrlKey"),
                Reflect.call(address, "getUrlKey"),
                Reflect.call(address, "getUri"));
        if (labelCodec >= CODEC_UNSUPPORTED) return CODEC_UNSUPPORTED;

        Object value = Reflect.call(rate, "isBytevc1");
        if (!(value instanceof Number) && !(value instanceof Boolean)) value = Reflect.call(rate, "getCodecType");
        if (value instanceof Number) {
            int numeric = ((Number) value).intValue();
            if (numeric >= CODEC_UNSUPPORTED) return CODEC_UNSUPPORTED;
            if (numeric == CODEC_HEVC) return CODEC_HEVC;
            if (numeric == CODEC_H264) return labelCodec > CODEC_H264 ? labelCodec : CODEC_H264;
        } else if (value instanceof Boolean) {
            return (Boolean) value ? Math.max(CODEC_HEVC, labelCodec) : Math.max(CODEC_H264, labelCodec);
        }
        int addressLevel = addressCodec(address, -1);
        if (addressLevel >= 0) return Math.max(addressLevel, Math.max(0, labelCodec));
        return labelCodec >= 0 ? labelCodec : CODEC_H264;
    }

    private static int addressCodec(Object address, int fallback) {
        int labelCodec = codecFromLabels(Reflect.call(address, "getUrlKey"), Reflect.call(address, "getUri"));
        if (labelCodec >= CODEC_UNSUPPORTED) return CODEC_UNSUPPORTED;
        Object codecType = Reflect.call(address, "getCodecType");
        if (codecType instanceof Number) {
            int value = ((Number) codecType).intValue();
            if (value >= CODEC_UNSUPPORTED) return CODEC_UNSUPPORTED;
            if (value == CODEC_HEVC) return CODEC_HEVC;
            if (value == CODEC_H264) return labelCodec > CODEC_H264 ? labelCodec : CODEC_H264;
        }
        Object bytevc1 = Reflect.call(address, "isBytevc1");
        if (bytevc1 instanceof Number) {
            int value = ((Number) bytevc1).intValue();
            if (value >= CODEC_UNSUPPORTED) return CODEC_UNSUPPORTED;
            if (value == CODEC_HEVC) return CODEC_HEVC;
        } else if (Boolean.TRUE.equals(bytevc1)) {
            return Math.max(CODEC_HEVC, labelCodec);
        }
        if (labelCodec >= 0) return fallback >= 0 ? Math.max(fallback, labelCodec) : labelCodec;
        return fallback;
    }

    private static int codecFromLabels(Object... labels) {
        int found = -1;
        for (Object label : labels) {
            if (!(label instanceof String)) continue;
            String lower = ((String) label).toLowerCase(Locale.ROOT);
            if (lower.contains("bvc2") || lower.contains("bytevc2")) return CODEC_UNSUPPORTED;
            if (lower.contains("bytevc1") || lower.contains("bvc1") || lower.contains("hevc") || lower.contains("h265")) {
                found = Math.max(found, CODEC_HEVC);
            } else if (lower.contains("h264") || lower.contains("avc")) {
                found = Math.max(found, CODEC_H264);
            }
        }
        return found;
    }

    static Item audio(Object aweme) {
        Object address = Reflect.call(Reflect.call(aweme, "getMusic"), "getPlayUrl");
        return item(DownloadFormat.Kind.AUDIO, address, 0, 0,
                number(Reflect.call(address, "getSize")), 0, false);
    }

    static long musicDurationMs(Object aweme) {
        Object seconds = Reflect.call(Reflect.call(aweme, "getMusic"), "getDuration");
        return seconds instanceof Number && ((Number) seconds).longValue() > 0
                ? ((Number) seconds).longValue() * 1_000L
                : 0L;
    }

    static List<?> photoImages(Object aweme) {
        Object info = Reflect.call(aweme, "getPhotoModeImageInfo");
        List<?> images = list(Reflect.call(info, "getImageList"));
        if (images.isEmpty()) images = list(Reflect.call(info, "getPhotoModeImageList"));
        if (images.isEmpty()) images = list(Reflect.call(aweme, "getImageInfos"));
        return images;
    }

    /** All-or-nothing preflight: an absent URL leaves TikTok's original action available. */
    static List<Item> photos(List<?> images) {
        List<Item> result = new ArrayList<>();
        for (Object image : images) {
            Item best = item(DownloadFormat.Kind.PHOTO, photoAddress(image), 0, 0, 0, 0, false);
            if (best == null) return Collections.emptyList();
            result.add(best);
        }
        return result;
    }

    /** One picture at {@code address} (an address model), or null without a usable URL. */
    static Item picture(Object address) {
        return address == null ? null : item(DownloadFormat.Kind.PHOTO, address, 0, 0, 0, 0, false);
    }

    /** Names of the full-size picture in TikTok's photo models, best first; the clean one has no watermark. */
    private static final String[] PHOTO_FIELDS = {"displayImageNoWatermark", "displayImage", "urlModel", "labelLarge"};
    /** Smaller or altered copies that are never the picture itself. */
    private static final String[] NOT_PHOTO = {"thumbnail", "translated", "dynamic", "cover", "preview", "watermark"};

    /**
     * The address of one carousel picture. Named fields come first; when TikTok renames them, the
     * largest address-like field that is not a thumbnail or a translated copy is taken.
     */
    static Object photoAddress(Object image) {
        if (image == null) return null;
        if (!urls(image).isEmpty()) return image;
        for (String name : PHOTO_FIELDS) {
            Object value = Reflect.get(image, name);
            if (!urls(value).isEmpty()) return value;
        }
        Object best = null;
        long bestArea = -1;
        for (Class<?> type = image.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (java.lang.reflect.Field field : Reflect.fields(type)) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || excluded(field.getName())) continue;
                Object value;
                try {
                    field.setAccessible(true);
                    value = field.get(image);
                } catch (Throwable ignored) {
                    continue;
                }
                if (value == null || value instanceof String || value instanceof List || urls(value).isEmpty()) continue;
                long area = number(Reflect.get(value, "width")) * number(Reflect.get(value, "height"));
                if (area > bestArea) {
                    best = value;
                    bestArea = area;
                }
            }
        }
        if (best != null) return best;
        // Watermarked copies are still better than nothing.
        for (String name : new String[]{"ownerWatermarkImage", "userWatermarkImage"}) {
            Object value = Reflect.get(image, name);
            if (!urls(value).isEmpty()) return value;
        }
        return null;
    }

    private static boolean excluded(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String part : NOT_PHOTO) if (lower.contains(part)) return true;
        return false;
    }

    private static Item item(DownloadFormat.Kind kind, Object address, long width, long height,
            long bytes, long bitrate, boolean estimated) {
        return item(kind, address, width, height, bytes, bitrate, estimated, 0);
    }

    private static Item item(DownloadFormat.Kind kind, Object address, long width, long height,
            long bytes, long bitrate, boolean estimated, int fps) {
        List<String> urls = urls(address);
        if (urls.isEmpty()) return null;
        if (width <= 0) width = number(Reflect.get(address, "width"));
        if (height <= 0) height = number(Reflect.get(address, "height"));
        if (bytes <= 0) bytes = number(Reflect.get(address, "size"));
        return new Item(kind, urls, dimension(width), dimension(height), Math.max(0, bytes),
                Math.max(0, bitrate), estimated, Math.max(0, fps));
    }

    private static void add(Map<String, Candidate> choices, Item item, boolean dash, int codec) {
        if (item == null) return;
        String key = item.urls.get(0);
        Candidate previous = choices.get(key);
        if (previous == null) {
            choices.put(key, new Candidate(item, dash, codec));
            return;
        }
        Item mergedItem = (previous.item.bytes == 0 && item.bytes > 0) ? item : previous.item;
        if (mergedItem.fps <= 0 && (previous.item.fps > 0 || item.fps > 0)) {
            int mergedFps = Math.max(previous.item.fps, item.fps);
            mergedItem = new Item(mergedItem.kind, mergedItem.urls, mergedItem.width, mergedItem.height,
                    mergedItem.bytes, mergedItem.bitrate, mergedItem.estimated, mergedFps);
        }
        int mergedCodec = (previous.codec >= CODEC_UNSUPPORTED || codec >= CODEC_UNSUPPORTED)
                ? CODEC_UNSUPPORTED : previous.codec;
        choices.put(key, new Candidate(mergedItem, previous.dash || dash, mergedCodec));
    }

    private static List<String> urls(Object address) {
        Object raw = Reflect.get(address, "urlList");
        if (!(raw instanceof List)) raw = Reflect.call(address, "getUrlList");
        List<String> urls = new ArrayList<>();
        for (Object value : list(raw)) {
            if (value instanceof String && DownloadFormat.webUrl((String) value) && !urls.contains(value))
                urls.add((String) value);
        }
        return urls;
    }

    private static List<?> list(Object value) {
        return value instanceof List ? new ArrayList<>((List<?>) value) : Collections.emptyList();
    }

    private static long number(Object value) { return value instanceof Number ? ((Number) value).longValue() : 0; }

    private static int dimension(long value) { return value > 0 && value <= Integer.MAX_VALUE ? (int) value : 0; }
}
