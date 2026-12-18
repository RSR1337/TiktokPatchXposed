package com.golda.patchertiktok;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;

/** Request keys avoid a second transfer. The final byte digest also catches unrelated URLs. */
final class DownloadKey {
    private DownloadKey() { }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String hex(MessageDigest digest) {
        String digits = "0123456789abcdef";
        StringBuilder text = new StringBuilder(64);
        for (byte b : digest.digest()) text.append(digits.charAt((b & 255) >>> 4)).append(digits.charAt(b & 15));
        return text.toString();
    }

    static String hash(String value) {
        MessageDigest digest = digest();
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        return hex(digest);
    }

    static String item(DownloadModels.Item item) {
        if (item == null || item.urls.isEmpty()) return null;
        String url = item.urls.get(0);
        if (url == null || url.isEmpty()) return null;
        // Retain the host, path and media selectors. Some endpoints identify the entire file by query.
        StringBuilder source = new StringBuilder();
        try {
            URI uri = URI.create(url);
            source.append(uri.getRawAuthority()).append(uri.getRawPath());
            source.append('?');
            if (uri.getRawQuery() != null) {
                for (String part : uri.getRawQuery().split("&")) {
                    String key = part.split("=", 2)[0].toLowerCase(Locale.ROOT);
                    if (!key.equals("expires") && !key.equals("x-expires") && !key.equals("x-signature")
                            && !key.equals("signature") && !key.equals("x-oss-signature")) source.append('&').append(part);
                }
            }
        } catch (IllegalArgumentException malformed) {
            return hash(item.kind + ":" + url);
        }
        return hash(item.kind + ":" + item.width + ":" + item.height + ":" + item.codec + ":"
                + item.fps + ":" + item.bitrate + ":" + source);
    }

    static String chat(ChatMedia.Asset asset, boolean m4a) {
        String source = item(asset.toDownloadItem());
        if (asset.isLocal()) {
            // The cache may replace an attachment without changing its path.
            source = hash(asset.localFile.getAbsolutePath() + ":" + asset.localFile.length()
                    + ":" + asset.localFile.lastModified() + ":" + source);
        }
        if (source == null) return null;
        return hash("chat:" + asset.kind + ":" + (m4a && asset.kind == DownloadFormat.Kind.AUDIO)
                + ":" + source + ":" + asset.decryptKey);
    }

    static String slideshow(List<DownloadModels.Item> images, DownloadModels.Item audio, long duration, int seconds) {
        StringBuilder recipe = new StringBuilder("slides:").append(seconds).append(':').append(duration);
        for (DownloadModels.Item image : images) {
            String key = item(image);
            if (key == null) return null;
            recipe.append(':').append(key);
        }
        String sound = item(audio);
        if (audio != null && sound == null) return null;
        return hash(recipe.append(':').append(sound).toString());
    }
}
