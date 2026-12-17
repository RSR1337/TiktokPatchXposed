package com.golda.patchertiktok;

import android.util.SparseArray;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Extracts downloadable chat photos, videos, GIFs and voice messages received from friends
 * (templates, attachments and legacy JSON) and decrypts AES-encrypted IM media.
 */
final class ChatMedia {
    static final class Asset {
        final DownloadFormat.Kind kind;
        final File localFile;
        final List<String> urls;
        final String decryptKey;
        final int width;
        final int height;

        Asset(DownloadFormat.Kind kind, File localFile, List<String> urls, String decryptKey, int width, int height) {
            this.kind = kind;
            this.localFile = localFile;
            this.urls = urls == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(urls));
            this.decryptKey = decryptKey == null ? "" : decryptKey.trim();
            this.width = Math.max(0, width);
            this.height = Math.max(0, height);
        }

        boolean isLocal() { return localFile != null && localFile.isFile() && localFile.length() > 0; }
        boolean isEncrypted() { return !decryptKey.isEmpty(); }
        boolean hasSource() { return isLocal() || !urls.isEmpty(); }
        DownloadModels.Item toDownloadItem() { return new DownloadModels.Item(kind, urls, width, height, 0, 0, false); }
    }

    static final class Result {
        final DownloadFormat.Kind kind;
        final List<Asset> assets;
        final String messageId;
        final long createdMillis;

        Result(DownloadFormat.Kind kind, List<Asset> assets, String messageId, long createdMillis) {
            this.kind = kind;
            this.assets = Collections.unmodifiableList(new ArrayList<>(assets));
            this.messageId = messageId == null ? "" : messageId;
            this.createdMillis = createdMillis <= 0L ? 0L
                    : createdMillis > 100_000_000_000L ? createdMillis : createdMillis * 1000L;
        }

        boolean isEmpty() { return assets.isEmpty(); }
    }

    private ChatMedia() { }

    /** Extracts savable chat media received from a friend, or null when nothing can be saved. */
    static Result extract(Object message, Object template, Object payload) {
        if ((message == null && template == null) || isSentByMe(message)) return null;
        int msgType = asInt(Reflect.call(message, "getMsgType"), -1);
        Object tpl = template != null ? template : findTemplate(message, payload);
        if (tpl != null ? isExcludedTemplate(tpl) : (msgType == 8 || msgType == 104 || msgType == 1805)) return null;

        DownloadFormat.Kind hint = kindFromTemplate(tpl);
        if (hint == null) hint = kindFromMsgType(msgType);

        List<Asset> raw = new ArrayList<>();
        boolean multiPhoto = tpl != null && readTemplate(tpl, hint, raw);
        Object attachments = Reflect.call(message, "getAttachments");
        if (attachments instanceof List) readAttachments((List<?>) attachments, hint, raw);
        // Only parse JSON when template + attachments found nothing (avoids JSON allocation on modern template messages).
        if (raw.isEmpty()) {
            JSONObject json = parseJson(text(Reflect.call(message, "getContent")));
            if (json != null && !isExcludedJson(json, hint)) readJson(json, hint, raw);
        }

        List<Asset> merged = merge(raw, hint, multiPhoto);
        if (merged.isEmpty()) return null;
        String uuid = text(Reflect.call(message, "getUuid"));
        if (uuid.isEmpty()) uuid = text(Reflect.call(message, "getMsgId"));
        Object created = Reflect.call(message, "getCreatedAt");
        return new Result(merged.get(0).kind, merged, uuid, created instanceof Number ? ((Number) created).longValue() : 0L);
    }

    static Result extractFromJsonString(String jsonText, int msgType, String uuid, long createdMillis) {
        if (msgType == 8 || msgType == 104 || msgType == 1805) return null;
        DownloadFormat.Kind hint = kindFromMsgType(msgType);
        JSONObject json = parseJson(jsonText);
        if (json == null || isExcludedJson(json, hint)) return null;
        List<Asset> raw = new ArrayList<>();
        readJson(json, hint, raw);
        List<Asset> merged = merge(raw, hint, false);
        return merged.isEmpty() ? null : new Result(merged.get(0).kind, merged, uuid, createdMillis);
    }

    static boolean isSentByMe(Object message) {
        return message != null && (Boolean.TRUE.equals(Reflect.call(message, "isSelf")) || UnsentMessages.mine(message));
    }

    static boolean isTemplate(Object value, Class<?> baseType) {
        if (value == null) return false;
        if (baseType != null && baseType.isInstance(value)) return true;
        String name = value.getClass().getName();
        return name.contains(".im.message.template.card.") || name.endsWith("Template");
    }

    static boolean isExcludedTemplate(Object tpl) {
        return tpl != null && hasAny(tpl.getClass().getSimpleName().toLowerCase(Locale.ROOT),
                "sticker", "emoji", "shareuser", "sharelive", "calllog", "poll", "redpacket");
    }

    private static DownloadFormat.Kind kindFromTemplate(Object tpl) {
        if (tpl == null) return null;
        String n = tpl.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (hasAny(n, "video", "aweme", "quicklivereact")) return DownloadFormat.Kind.VIDEO;
        if (hasAny(n, "voice", "audio")) return DownloadFormat.Kind.AUDIO;
        if (hasAny(n, "picture", "photo", "image", "portrait", "groupshot", "visualpoet", "blink")) {
            return DownloadFormat.Kind.PHOTO;
        }
        return null;
    }

    private static DownloadFormat.Kind kindFromMsgType(int t) {
        if (t == 2 || t == 1801 || t == 1804 || t == 1816) return DownloadFormat.Kind.PHOTO;
        if (t == 30 || t == 31 || t == 1802 || t == 1803 || t == 1806) return DownloadFormat.Kind.VIDEO;
        if (t == 17 || t == 109 || t == 1813 || t == 1817 || t == 1818) return DownloadFormat.Kind.AUDIO;
        return null;
    }

    private static boolean isExcludedJson(JSONObject json, DownloadFormat.Kind hint) {
        if (hint != null) return false;
        boolean sticker = json.has("sticker_id") || json.has("package_id") || json.has("sticker_type");
        boolean share = json.has("itemId") || json.has("item_id") || json.has("aweme_id");
        boolean media = json.has("video_url") || json.has("play_addr") || json.has("audio_url")
                || json.has("resource_url") || json.has("origin_url") || json.has("image_url") || json.has("gif_url");
        return (sticker && !media) || (share && !json.has("audio_url") && !json.has("origin_url"));
    }

    private static Object findTemplate(Object message, Object payload) {
        Object direct = Reflect.call(message, "getTemplate");
        if (direct != null) return direct;
        Object cache = Reflect.call(message, "getAllLocalCache");
        if (cache instanceof SparseArray) {
            SparseArray<?> sparse = (SparseArray<?>) cache;
            for (int i = 0; i < sparse.size(); i++) {
                if (isTemplate(sparse.valueAt(i), null)) return sparse.valueAt(i);
            }
        }
        if (payload == null) return null;
        for (Field f : Reflect.fields(payload.getClass())) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(payload);
                if (isTemplate(v, null)) return v;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static boolean readTemplate(Object tpl, DownloadFormat.Kind hint, List<Asset> out) {
        Object covers = Reflect.get(tpl, "videoCoversComponentList");
        if (covers instanceof List && !((List<?>) covers).isEmpty()) {
            int added = 0;
            for (Object entry : (List<?>) covers) {
                Asset a = readVideoComponent(entry);
                if (a == null) a = readImageComponent(Reflect.get(entry, "coverImage"));
                if (a != null) { out.add(a); added++; }
            }
            if (added > 0) return added > 1;
        }
        DownloadFormat.Kind kind = hint != null ? hint : kindFromTemplate(tpl);
        if (kind == DownloadFormat.Kind.PHOTO) {
            Asset img = readImageComponent(Reflect.get(tpl, "imageComponent"));
            if (img == null) img = readImageComponent(Reflect.get(tpl, "thumbnailComponent"));
            if (img != null) out.add(img);
        } else if (kind == DownloadFormat.Kind.VIDEO) {
            Asset vid = readVideoComponent(Reflect.get(tpl, "baseVideoComponent"));
            if (vid != null) out.add(vid);
        }
        return false;
    }

    private static Asset readImageComponent(Object comp) {
        if (comp == null) return null;
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        addListUrls(Reflect.get(comp, "urls"), urls);
        addListUrls(Reflect.get(comp, "urlList"), urls);
        if (urls.isEmpty()) return null;
        Object res = Reflect.get(comp, "resolution");
        return new Asset(DownloadFormat.Kind.PHOTO, null, new ArrayList<>(urls), text(Reflect.get(comp, "decryptKey")),
                asInt(Reflect.get(res, "width"), 0), asInt(Reflect.get(res, "height"), 0));
    }

    private static Asset readVideoComponent(Object comp) {
        if (comp == null) return null;
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        String[] key = {""};
        int[] size = {0, 0};
        Object vm = Reflect.get(comp, "videoModel");
        if (vm instanceof String) parseVideoModel((String) vm, urls, key, size);
        addWebUrl(text(Reflect.get(comp, "playUrl")), urls);
        addWebUrl(text(Reflect.get(comp, "videoUrl")), urls);
        if (key[0].isEmpty()) key[0] = text(Reflect.get(comp, "decryptKey"));
        if (urls.isEmpty()) return null;
        Object res = Reflect.get(comp, "resolutionComponent");
        if (size[0] == 0 && res != null) {
            size[0] = asInt(Reflect.get(res, "width"), 0);
            size[1] = asInt(Reflect.get(res, "height"), 0);
        }
        return new Asset(DownloadFormat.Kind.VIDEO, null, new ArrayList<>(urls), key[0], size[0], size[1]);
    }

    private static void readAttachments(List<?> attachments, DownloadFormat.Kind hint, List<Asset> out) {
        for (Object att : attachments) {
            if (att == null) continue;
            String mime = text(fieldOrCall(att, "mimeType", "getMimeType"));
            String type = text(fieldOrCall(att, "type", "getType"));
            String disp = text(fieldOrCall(att, "displayType", "getDisplayType"));
            Object urlStruct = fieldOrCall(att, "mediaUrlStruct", "getMediaUrlStruct");
            if (disp.isEmpty() && urlStruct != null) disp = text(Reflect.get(urlStruct, "display_type"));
            if (hasAny((type + " " + disp).toLowerCase(Locale.ROOT), "cover", "thumb", "poster") && !out.isEmpty()) continue;

            DownloadFormat.Kind kind = kindFromMedia(fieldOrCall(att, "mediaType", "getMediaType"), mime, type);
            if ((hint == DownloadFormat.Kind.VIDEO || hint == DownloadFormat.Kind.AUDIO)
                    && (kind == DownloadFormat.Kind.PHOTO || mime.toLowerCase(Locale.ROOT).startsWith("image/"))) continue;
            if (kind == null) kind = hint;

            File local = verifyLocalFile(text(fieldOrCall(att, "localPath", "getLocalPath")), kind);
            if (local != null && kind == null) kind = sniffAnyKind(local);

            LinkedHashSet<String> urls = new LinkedHashSet<>();
            String[] key = {text(Reflect.call(att, "getSecretKey"))};
            int[] size = {asInt(Reflect.call(att, "getOriginalWidth"), 0), asInt(Reflect.call(att, "getOriginalHeight"), 0)};
            if (urlStruct != null) {
                addListUrls(Reflect.get(urlStruct, "url_list"), urls);
                parseVideoModel(text(Reflect.get(urlStruct, "video_model")), urls, key, size);
            }
            for (String m : new String[]{"getOrigUrl", "getDisplayUrl", "getUrl", "getEncryptUrl"}) {
                addWebUrl(text(Reflect.call(att, m)), urls);
            }
            addWebUrl(text(fieldOrCall(att, "remoteUrl", "getRemoteUrl")), urls);
            if (kind != null && (local != null || !urls.isEmpty())) {
                out.add(new Asset(kind, local, new ArrayList<>(urls), key[0], size[0], size[1]));
            }
        }
    }

    private static void readJson(JSONObject json, DownloadFormat.Kind hint, List<Asset> out) {
        DownloadFormat.Kind kind = hint != null ? hint : inferJsonKind(json);
        if (kind == null) return;
        File local = verifyLocalFile(json.optString("local_path", json.optString("localPath", "")), kind);
        String key = json.optString("secret_key", json.optString("decrypt_key", ""));
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        String[] fields = kind == DownloadFormat.Kind.AUDIO
                ? new String[]{"resource_url", "audio_url", "voice_url", "url", "url_list"}
                : kind == DownloadFormat.Kind.VIDEO
                ? new String[]{"video_url", "play_addr", "download_addr", "url"}
                : new String[]{"origin_url", "display_url", "image_url", "photo_url", "gif_url", "url"};
        for (String f : fields) collectJsonUrls(json.opt(f), urls);
        if (kind == DownloadFormat.Kind.PHOTO && urls.isEmpty()) collectJsonUrls(json.opt("thumb_url"), urls);
        if (local != null || !urls.isEmpty()) {
            out.add(new Asset(kind, local, new ArrayList<>(urls), key, json.optInt("width", 0), json.optInt("height", 0)));
        }
    }

    private static DownloadFormat.Kind inferJsonKind(JSONObject json) {
        if (json.has("audio_url") || json.has("voice_url") || json.has("resource_url")
                || (json.has("duration") && json.has("md5") && !json.has("video_url"))) return DownloadFormat.Kind.AUDIO;
        if (json.has("video_url") || json.has("play_addr") || json.has("download_addr")) return DownloadFormat.Kind.VIDEO;
        if (json.has("origin_url") || json.has("display_url") || json.has("image_url") || json.has("gif_url")
                || "gif".equalsIgnoreCase(json.optString("image_type", ""))
                || (json.has("giphy_id") && json.has("url"))) return DownloadFormat.Kind.PHOTO;
        return null;
    }

    private static void parseVideoModel(String raw, LinkedHashSet<String> urls, String[] key, int[] size) {
        JSONObject root = parseJson(raw);
        if (root == null) return;
        JSONObject list = root.optJSONObject("video_list");
        if (list == null && root.optJSONObject("data") != null) list = root.optJSONObject("data").optJSONObject("video_list");
        JSONArray names = list == null ? null : list.names();
        if (names == null) return;
        List<JSONObject> entries = new ArrayList<>(names.length());
        for (int i = 0; i < names.length(); i++) {
            JSONObject e = list.optJSONObject(names.optString(i));
            if (e != null) entries.add(e);
        }
        entries.sort((a, b) -> {
            long areaDiff = (long) b.optInt("vwidth", 0) * b.optInt("vheight", 0)
                    - (long) a.optInt("vwidth", 0) * a.optInt("vheight", 0);
            return areaDiff != 0 ? Long.signum(areaDiff) : Long.compare(b.optLong("bitrate", 0), a.optLong("bitrate", 0));
        });
        for (JSONObject e : entries) {
            addWebUrl(decodeUrl(e.optString("main_url", "")), urls);
            addWebUrl(decodeUrl(e.optString("backup_url_1", "")), urls);
            if (key[0].isEmpty()) key[0] = e.optString("secret_key", e.optString("decrypt_key", ""));
            if (size[0] == 0 && e.optInt("vwidth", 0) > 0 && e.optInt("vheight", 0) > 0) {
                size[0] = e.optInt("vwidth", 0);
                size[1] = e.optInt("vheight", 0);
            }
        }
    }

    private static List<Asset> merge(List<Asset> raw, DownloadFormat.Kind hint, boolean multiPhoto) {
        if (raw.isEmpty()) return Collections.emptyList();
        DownloadFormat.Kind chosen = hint;
        if (chosen == null) {
            for (Asset a : raw) if (a.kind == DownloadFormat.Kind.VIDEO) { chosen = a.kind; break; }
            if (chosen == null) for (Asset a : raw) if (a.kind == DownloadFormat.Kind.AUDIO) { chosen = a.kind; break; }
            if (chosen == null) chosen = raw.get(0).kind;
        }
        if (chosen == DownloadFormat.Kind.PHOTO && multiPhoto) {
            List<Asset> photos = new ArrayList<>();
            for (Asset a : raw) if (a.kind == DownloadFormat.Kind.PHOTO && a.hasSource()) photos.add(a);
            return photos;
        }
        File local = null;
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        String key = "";
        int w = 0, h = 0;
        for (Asset a : raw) {
            if (a.kind != chosen || !a.hasSource()) continue;
            if (local == null && a.isLocal()) local = a.localFile;
            urls.addAll(a.urls);
            if (key.isEmpty() && a.isEncrypted()) key = a.decryptKey;
            if (w == 0 && a.width > 0 && a.height > 0) { w = a.width; h = a.height; }
        }
        Asset single = new Asset(chosen, local, new ArrayList<>(urls), key, w, h);
        return single.hasSource() ? Collections.singletonList(single) : Collections.emptyList();
    }

    /** Decrypts an AES-encrypted IM media file into {@code dest}, or copies plaintext directly. */
    static DownloadFormat.Format decrypt(File src, File dest, DownloadFormat.Kind kind, String rawKey) {
        if (src == null || dest == null || kind == null || !src.isFile() || src.length() <= 0) return null;
        DownloadFormat.Format plain = MediaDownload.sniffFile(src, kind);
        if (plain != null) return copyFile(src, dest) ? plain : null;
        byte[] key = decodeKey(rawKey);
        byte[] sample = readHead(src, 64);
        if (key == null || sample.length < 16) return null;

        byte[] zeros = new byte[16], keyIv = Arrays.copyOf(key, 16), headIv = Arrays.copyOf(sample, 16);
        Object[][] specs = {
                {"AES/CBC/PKCS5Padding", "AES/CBC/NoPadding", zeros, 0},
                {"AES/CBC/PKCS5Padding", "AES/CBC/NoPadding", keyIv, 0},
                {"AES/CBC/PKCS5Padding", "AES/CBC/NoPadding", headIv, 16},
                {"AES/CTR/NoPadding", "AES/CTR/NoPadding", zeros, 0},
                {"AES/CTR/NoPadding", "AES/CTR/NoPadding", headIv, 16}
        };
        for (Object[] spec : specs) {
            String fullMode = (String) spec[0], probeMode = (String) spec[1];
            byte[] iv = (byte[]) spec[2];
            int offset = (Integer) spec[3];
            int len = probeMode.contains("/CBC/") ? ((sample.length - offset) / 16) * 16 : sample.length - offset;
            if (len < 12) continue;
            try {
                Cipher p = Cipher.getInstance(probeMode);
                p.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
                byte[] head = p.doFinal(sample, offset, len);
                DownloadFormat.Format fmt = DownloadFormat.detect(kind, head, head.length);
                if (fmt != null && streamDecrypt(src, dest, key, fullMode, iv, offset)
                        && MediaDownload.sniffFile(dest, kind) != null) return fmt;
            } catch (Exception ignored) { dest.delete(); }
        }
        dest.delete();
        return null;
    }

    private static boolean streamDecrypt(File src, File dest, byte[] key, String mode, byte[] iv, int offset) {
        try (InputStream raw = new FileInputStream(src)) {
            for (long skip = offset; skip > 0;) {
                long n = raw.skip(skip);
                if (n <= 0) return false;
                skip -= n;
            }
            Cipher c = Cipher.getInstance(mode);
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            try (CipherInputStream in = new CipherInputStream(raw, c); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                long total = 0;
                for (int n; (n = in.read(buf)) >= 0;) { out.write(buf, 0, n); total += n; }
                return total > 0;
            }
        } catch (Exception ignored) { dest.delete(); return false; }
    }

    static DownloadFormat.Kind sniffAnyKind(File file) {
        if (file == null || !file.isFile() || file.length() <= 0) return null;
        if (MediaDownload.sniffFile(file, DownloadFormat.Kind.PHOTO) != null) return DownloadFormat.Kind.PHOTO;
        byte[] h = readHead(file, 16);
        boolean m4a = h.length >= 12 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p'
                && Character.toUpperCase((char) (h[8] & 0xFF)) == 'M' && h[9] == '4';
        if (m4a && MediaDownload.sniffFile(file, DownloadFormat.Kind.AUDIO) != null) return DownloadFormat.Kind.AUDIO;
        if (MediaDownload.sniffFile(file, DownloadFormat.Kind.VIDEO) != null) return DownloadFormat.Kind.VIDEO;
        return MediaDownload.sniffFile(file, DownloadFormat.Kind.AUDIO) != null ? DownloadFormat.Kind.AUDIO : null;
    }

    private static DownloadFormat.Kind kindFromMedia(Object mediaType, String mime, String type) {
        if (mediaType != null) {
            String u = (mediaType instanceof Enum ? ((Enum<?>) mediaType).name() : String.valueOf(mediaType)).toUpperCase(Locale.ROOT);
            if (u.contains("VIDEO")) return DownloadFormat.Kind.VIDEO;
            if (u.contains("AUDIO") || u.contains("VOICE")) return DownloadFormat.Kind.AUDIO;
            if (u.contains("IMG") || u.contains("IMAGE") || u.contains("PHOTO")) return DownloadFormat.Kind.PHOTO;
        }
        String m = mime.toLowerCase(Locale.ROOT), t = type.toLowerCase(Locale.ROOT);
        if (m.startsWith("video/") || t.contains("video")) return DownloadFormat.Kind.VIDEO;
        if (m.startsWith("audio/") || hasAny(t, "audio", "voice")) return DownloadFormat.Kind.AUDIO;
        if (m.startsWith("image/") || hasAny(t, "image", "photo", "pic")) return DownloadFormat.Kind.PHOTO;
        return null;
    }

    private static byte[] decodeKey(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 32 || s.length() == 64) {
            byte[] out = new byte[s.length() / 2];
            boolean ok = true;
            for (int i = 0; i < out.length && ok; i++) {
                int hi = Character.digit(s.charAt(i * 2), 16), lo = Character.digit(s.charAt(i * 2 + 1), 16);
                ok = hi >= 0 && lo >= 0;
                out[i] = (byte) ((hi << 4) | lo);
            }
            if (ok) return out;
        }
        byte[] b64 = decodeBase64(s);
        if (b64 != null && (b64.length == 16 || b64.length == 32)) return b64;
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        return utf8.length == 16 || utf8.length == 32 ? utf8 : null;
    }

    private static String decodeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (DownloadFormat.webUrl(s)) return s;
        byte[] b = decodeBase64(s);
        if (b == null) return "";
        String u = new String(b, StandardCharsets.UTF_8).trim();
        return DownloadFormat.webUrl(u) ? u : "";
    }

    private static byte[] decodeBase64(String s) {
        if (s.isEmpty()) return null;
        try {
            return s.indexOf('-') >= 0 || s.indexOf('_') >= 0
                    ? Base64.getUrlDecoder().decode(s) : Base64.getDecoder().decode(s);
        } catch (IllegalArgumentException ignored) { return null; }
    }

    private static File verifyLocalFile(String path, DownloadFormat.Kind kind) {
        if (path == null || path.trim().isEmpty()) return null;
        String p = path.trim().startsWith("file://") ? path.trim().substring(7) : path.trim();
        File f = new File(p);
        if (!f.isFile() || !f.canRead() || f.length() <= 0) return null;
        return kind != null ? (MediaDownload.sniffFile(f, kind) != null ? f : null)
                : (sniffAnyKind(f) != null ? f : null);
    }

    private static byte[] readHead(File file, int max) {
        byte[] buf = new byte[max];
        try (InputStream in = new FileInputStream(file)) {
            int read = 0;
            for (int n; read < max && (n = in.read(buf, read, max - read)) >= 0;) read += n;
            return read == max ? buf : Arrays.copyOf(buf, read);
        } catch (IOException ignored) { return new byte[0]; }
    }

    private static boolean copyFile(File src, File dest) {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) >= 0;) out.write(buf, 0, n);
            return dest.length() > 0;
        } catch (IOException ignored) { dest.delete(); return false; }
    }

    private static void collectJsonUrls(Object v, LinkedHashSet<String> out) {
        if (v instanceof String) addWebUrl((String) v, out);
        else if (v instanceof JSONArray) for (int i = 0; i < ((JSONArray) v).length(); i++) collectJsonUrls(((JSONArray) v).opt(i), out);
        else if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            for (String k : new String[]{"url_list", "urlList", "urls", "url"}) collectJsonUrls(o.opt(k), out);
        }
    }

    private static void addListUrls(Object list, LinkedHashSet<String> out) {
        if (list instanceof List) for (Object item : (List<?>) list) if (item instanceof String) addWebUrl((String) item, out);
    }

    private static void addWebUrl(String url, LinkedHashSet<String> out) {
        if (url != null && DownloadFormat.webUrl(url.trim())) out.add(url.trim());
    }

    private static Object fieldOrCall(Object o, String field, String method) {
        Object v = Reflect.get(o, field);
        return v != null ? v : Reflect.call(o, method);
    }

    private static JSONObject parseJson(String raw) {
        if (raw == null || !raw.trim().startsWith("{")) return null;
        try { return new JSONObject(raw.trim()); } catch (Exception ignored) { return null; }
    }

    private static boolean hasAny(String s, String... parts) {
        for (String p : parts) if (s.contains(p)) return true;
        return false;
    }

    private static int asInt(Object v, int fallback) { return v instanceof Number ? ((Number) v).intValue() : fallback; }

    private static String text(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return "null".equals(s) ? "" : s;
    }
}
