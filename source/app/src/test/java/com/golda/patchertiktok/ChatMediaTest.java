package com.golda.patchertiktok;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChatMediaTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void extractsVoiceMessageFromAudioJson() {
        String json = "{\"url\":{\"url_list\":[\"https://cdn.example.org/voice.m4a\"]},\"duration\":4200,\"md5\":\"abc\"}";
        ChatMedia.Result result = ChatMedia.extractFromJsonString(json, 17, "msg-voice-1", 1_700_000_000_000L);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.AUDIO, result.kind);
        assertEquals("msg-voice-1", result.messageId);
        assertEquals(1, result.assets.size());
        assertEquals(Collections.singletonList("https://cdn.example.org/voice.m4a"), result.assets.get(0).urls);
        assertFalse(result.assets.get(0).isEncrypted());
    }

    @Test public void extractsChatPhotoAndPrefersOriginUrl() {
        String json = "{\"origin_url\":{\"url_list\":[\"https://cdn.example.org/full.jpg\"]},"
                + "\"thumb_url\":{\"url_list\":[\"https://cdn.example.org/thumb.jpg\"]},"
                + "\"width\":1080,\"height\":1440}";
        ChatMedia.Result result = ChatMedia.extractFromJsonString(json, 2, "msg-photo-1", 1_700_000_000L);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.PHOTO, result.kind);
        assertEquals(1_700_000_000_000L, result.createdMillis);
        assertEquals(Collections.singletonList("https://cdn.example.org/full.jpg"), result.assets.get(0).urls);
        assertEquals(1080, result.assets.get(0).width);
        assertEquals(1440, result.assets.get(0).height);
    }

    @Test public void extractsChatVideoAndDecryptKeyFromJson() {
        String json = "{\"video_url\":{\"url_list\":[\"https://cdn.example.org/chat.mp4\"]},"
                + "\"secret_key\":\"00112233445566778899aabbccddeeff\"}";
        ChatMedia.Result result = ChatMedia.extractFromJsonString(json, 1802, "msg-vid-1", 0L);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.VIDEO, result.kind);
        assertTrue(result.assets.get(0).isEncrypted());
        assertEquals("00112233445566778899aabbccddeeff", result.assets.get(0).decryptKey);
    }

    @Test public void excludesStickersAndCoverOnlyAwemePosts() {
        String stickerJson = "{\"sticker_id\":\"123\",\"package_id\":\"9\",\"url\":{\"url_list\":[\"https://cdn.example.org/s.webp\"]}}";
        assertNull(ChatMedia.extractFromJsonString(stickerJson, 1805, "s2", 0L));
        assertNull(ChatMedia.extractFromJsonString(stickerJson, -1, "s3", 0L));

        String sharedAwemeJson = "{\"itemId\":\"730000000\",\"cover_url\":{\"url_list\":[\"https://cdn.example.org/cover.jpg\"]}}";
        assertNull(ChatMedia.extractFromJsonString(sharedAwemeJson, 8, "a1", 0L));
        assertNull(ChatMedia.extractFromJsonString(sharedAwemeJson, -1, "a3", 0L));
        // Cover-only AwemeCardTemplate (no videoModel) must NOT falsely save a cover thumbnail.
        AwemeCardTemplate coverOnly = new AwemeCardTemplate();
        coverOnly.baseVideoComponent = new FakeCoverOnlyComponent(new FakeImageComponent(Collections.singletonList("https://cdn.example.org/cover.jpg"), ""));
        FakeMessage awemeCard = new FakeMessage(1809, "a4", 0L, null, null, null, null);
        assertNull(ChatMedia.extract(awemeCard, coverOnly, null));

        // AwemeCardTemplate WITH an embedded playable videoModel IS savable as video.
        String mp4B64 = Base64.getEncoder().encodeToString("https://cdn.example.org/shared_play.mp4".getBytes(StandardCharsets.UTF_8));
        AwemeCardTemplate playableAweme = new AwemeCardTemplate();
        playableAweme.baseVideoComponent = new FakeVideoCoverComponent("{\"video_list\":{\"video_1\":{\"main_url\":\"" + mp4B64 + "\"}}}");
        ChatMedia.Result sharedRes = ChatMedia.extract(awemeCard, playableAweme, null);
        assertNotNull(sharedRes);
        assertEquals(DownloadFormat.Kind.VIDEO, sharedRes.kind);
        assertEquals(Collections.singletonList("https://cdn.example.org/shared_play.mp4"), sharedRes.assets.get(0).urls);

        VideoCardTemplate vid48 = new VideoCardTemplate();
        vid48.baseVideoComponent = new FakeVideoComponent("https://cdn.example.org/chat48.mp4", "");
        FakeMessage vidMsg48 = new FakeMessage(1803, "v48", 0L, null, null, null, null);
        ChatMedia.Result vidRes48 = ChatMedia.extract(vidMsg48, vid48, null);
        assertNotNull(vidRes48);
        assertEquals(DownloadFormat.Kind.VIDEO, vidRes48.kind);

        assertTrue(ChatMedia.isExcludedTemplate(new StickerTemplate()));
        assertFalse(ChatMedia.isExcludedTemplate(new PictureCardTemplate()));
    }

    @Test public void supportsGifsMultiPhotoImageCardsAndAiPhotoTemplates() {
        // GIPHY GIF message (msgType=5 without sticker_id).
        String gifJson = "{\"giphy_id\":\"g123\",\"image_type\":\"gif\",\"url\":{\"url_list\":[\"https://media.giphy.com/anim.gif\"]}}";
        ChatMedia.Result gifRes = ChatMedia.extractFromJsonString(gifJson, 5, "gif-1", 0L);
        assertNotNull(gifRes);
        assertEquals(DownloadFormat.Kind.PHOTO, gifRes.kind);
        assertEquals(Collections.singletonList("https://media.giphy.com/anim.gif"), gifRes.assets.get(0).urls);

        // Multi-photo ImageCardTemplate keeps all distinct photos.
        ImageCardTemplate card = new ImageCardTemplate();
        card.videoCoversComponentList = Arrays.asList(
                new FakeCoverOnlyComponent(new FakeImageComponent(Collections.singletonList("https://cdn.example.org/p1.jpg"), "")),
                new FakeCoverOnlyComponent(new FakeImageComponent(Collections.singletonList("https://cdn.example.org/p2.jpg"), ""))
        );
        ChatMedia.Result multi = ChatMedia.extract(new FakeMessage(1801, "multi-1", 0L, null, null, null, null), card, null);
        assertNotNull(multi);
        assertEquals(DownloadFormat.Kind.PHOTO, multi.kind);
        assertEquals(2, multi.assets.size());
        assertEquals("https://cdn.example.org/p1.jpg", multi.assets.get(0).urls.get(0));
        assertEquals("https://cdn.example.org/p2.jpg", multi.assets.get(1).urls.get(0));

        // AI Group Shot / Portrait photo template.
        AIGroupShotCardTemplate groupShot = new AIGroupShotCardTemplate();
        groupShot.imageComponent = new FakeImageComponent(Collections.singletonList("https://cdn.example.org/ai.webp"), "");
        ChatMedia.Result aiRes = ChatMedia.extract(new FakeMessage(1820, "ai-1", 0L, null, null, null, null), groupShot, null);
        assertNotNull(aiRes);
        assertEquals(DownloadFormat.Kind.PHOTO, aiRes.kind);
        assertEquals("https://cdn.example.org/ai.webp", aiRes.assets.get(0).urls.get(0));
    }

    @Test public void ignoresMessagesSentByCurrentUser() {
        PictureCardTemplate pic = new PictureCardTemplate();
        pic.imageComponent = new FakeImageComponent(Collections.singletonList("https://cdn.example.org/own.jpg"), "");
        FakeMessage ownMsg = new FakeMessage(1801, "own-1", 0L, null, null, null, null, true);
        FakeMessage friendMsg = new FakeMessage(1801, "friend-1", 0L, null, null, null, null, false);

        assertTrue(ChatMedia.isSentByMe(ownMsg));
        assertFalse(ChatMedia.isSentByMe(friendMsg));
        assertNull(ChatMedia.extract(ownMsg, pic, null));
        assertNotNull(ChatMedia.extract(friendMsg, pic, null));
    }

    @Test public void singlePhotoTemplateAndAttachmentMergeIntoOnePhotoWithDecryptKey() {
        PictureCardTemplate pic = new PictureCardTemplate();
        pic.imageComponent = new FakeImageComponent(Collections.singletonList("https://cdn.example.org/tpl_full.jpg"), "00112233445566778899aabbccddeeff");
        FakeAttachment att = new FakeAttachment("image/jpeg", "origin", null, "https://cdn.example.org/att_mirror.jpg", null);
        FakeAttachment thumb = new FakeAttachment("image/jpeg", "thumb", null, "https://cdn.example.org/att_thumb.jpg", null);
        FakeMessage msg = new FakeMessage(1801, "single-pic-1", 0L, Arrays.asList(att, thumb), null, null, null);

        ChatMedia.Result res = ChatMedia.extract(msg, pic, null);
        assertNotNull(res);
        assertEquals(DownloadFormat.Kind.PHOTO, res.kind);
        assertEquals(1, res.assets.size());
        assertEquals("00112233445566778899aabbccddeeff", res.assets.get(0).decryptKey);
        assertEquals("https://cdn.example.org/tpl_full.jpg", res.assets.get(0).urls.get(0));
        assertEquals("https://cdn.example.org/att_mirror.jpg", res.assets.get(0).urls.get(1));
        assertFalse(res.assets.get(0).urls.contains("https://cdn.example.org/att_thumb.jpg"));
    }

    @Test public void extractsFromMessageAttachmentsAndSkipsVideoCover() throws Exception {
        File mp4 = writeFile("clip.mp4", concat(new byte[]{0, 0, 0, 20}, "ftypisom00000000".getBytes(StandardCharsets.US_ASCII)));
        FakeAttachment cover = new FakeAttachment("image/jpeg", "cover", null, "https://cdn.example.org/cover.jpg", null);
        FakeAttachment video = new FakeAttachment("video/mp4", "video", mp4.getAbsolutePath(), "https://cdn.example.org/clip.mp4", null);
        FakeMessage message = new FakeMessage(1802, "u-vid", 1_700_000_000_000L, Arrays.asList(cover, video), null, null, null);

        ChatMedia.Result result = ChatMedia.extract(message, null, null);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.VIDEO, result.kind);
        assertTrue(result.assets.get(0).isLocal());
        assertEquals(mp4, result.assets.get(0).localFile);
        assertEquals(Collections.singletonList("https://cdn.example.org/clip.mp4"), result.assets.get(0).urls);
    }

    @Test public void extractsFromPictureAndVideoTemplates() {
        PictureCardTemplate pic = new PictureCardTemplate();
        pic.imageComponent = new FakeImageComponent(Collections.singletonList("https://cdn.example.org/pic.webp"), "00112233445566778899aabbccddeeff");
        FakeMessage picMsg = new FakeMessage(1801, "u-pic", 0L, null, null);
        ChatMedia.Result picResult = ChatMedia.extract(picMsg, pic, null);
        assertNotNull(picResult);
        assertEquals(DownloadFormat.Kind.PHOTO, picResult.kind);
        assertEquals(Collections.singletonList("https://cdn.example.org/pic.webp"), picResult.assets.get(0).urls);
        assertTrue(picResult.assets.get(0).isEncrypted());

        VideoCardTemplate vid = new VideoCardTemplate();
        vid.baseVideoComponent = new FakeVideoComponent("https://cdn.example.org/v.mp4", "");
        FakeMessage vidMsg = new FakeMessage(1802, "u-vid2", 0L, null, null);
        ChatMedia.Result vidResult = ChatMedia.extract(vidMsg, vid, null);
        assertNotNull(vidResult);
        assertEquals(DownloadFormat.Kind.VIDEO, vidResult.kind);
        assertEquals(Collections.singletonList("https://cdn.example.org/v.mp4"), vidResult.assets.get(0).urls);
    }

    @Test public void decryptsAesCbcAndCtrChatMediaAndRejectsWrongKey() throws Exception {
        byte[] jpeg = concat(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0},
                "JFIF_PAYLOAD_DATA_1234567890_ABCDEF".getBytes(StandardCharsets.US_ASCII));
        byte[] key16 = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        String hexKey16 = toHex(key16);

        // 1. AES-128-CBC with zero IV (hex key).
        byte[] cbcZero = encrypt("AES/CBC/PKCS5Padding", key16, new byte[16], jpeg);
        verifyDecrypt(cbcZero, jpeg, DownloadFormat.Kind.PHOTO, hexKey16, "jpg");

        // 2. AES-128-CBC with key-as-IV.
        byte[] cbcKeyIv = encrypt("AES/CBC/PKCS5Padding", key16, key16, jpeg);
        verifyDecrypt(cbcKeyIv, jpeg, DownloadFormat.Kind.PHOTO, hexKey16, "jpg");

        // 3. AES-128-CBC with prepended 16-byte IV.
        byte[] customIv = "fedcba9876543210".getBytes(StandardCharsets.US_ASCII);
        byte[] cbcPrepended = concat(customIv, encrypt("AES/CBC/PKCS5Padding", key16, customIv, jpeg));
        verifyDecrypt(cbcPrepended, jpeg, DownloadFormat.Kind.PHOTO, hexKey16, "jpg");

        // 4. AES-256-CBC with Base64 key.
        byte[] key32 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        String b64Key32 = Base64.getEncoder().encodeToString(key32);
        byte[] cbc256 = encrypt("AES/CBC/PKCS5Padding", key32, new byte[16], jpeg);
        verifyDecrypt(cbc256, jpeg, DownloadFormat.Kind.PHOTO, b64Key32, "jpg");

        // 5. AES-128-CTR with zero IV for MP4 video.
        byte[] mp4 = concat(new byte[]{0, 0, 0, 20}, "ftypisom00000000mp4_body_bytes".getBytes(StandardCharsets.US_ASCII));
        byte[] ctr = encrypt("AES/CTR/NoPadding", key16, new byte[16], mp4);
        verifyDecrypt(ctr, mp4, DownloadFormat.Kind.VIDEO, hexKey16, "mp4");

        // 6. Plaintext passthrough.
        verifyDecrypt(jpeg, jpeg, DownloadFormat.Kind.PHOTO, hexKey16, "jpg");

        // 7. Wrong key must cleanly fail and not leave a corrupt output file behind.
        File enc = writeFile("wrong.bin", cbcZero);
        File out = new File(temp.getRoot(), "wrong_out.bin");
        assertNull(ChatMedia.decrypt(enc, out, DownloadFormat.Kind.PHOTO, "ffffffffffffffffffffffffffffffff"));
        assertFalse(out.exists());
    }

    @Test public void sniffAnyKindDistinguishesHeicPhotoM4aVoiceAndMp4Video() throws Exception {
        File heic = writeFile("photo.bin", "0000ftypmif10000heic".getBytes(StandardCharsets.US_ASCII));
        File m4a = writeFile("voice.bin", "0000ftypM4A 00000000".getBytes(StandardCharsets.US_ASCII));
        File mp4 = writeFile("video.bin", "0000ftypisom00000000".getBytes(StandardCharsets.US_ASCII));
        File amr = writeFile("note.bin", "#!AMR\n00000000".getBytes(StandardCharsets.US_ASCII));

        assertEquals(DownloadFormat.Kind.PHOTO, ChatMedia.sniffAnyKind(heic));
        assertEquals(DownloadFormat.Kind.AUDIO, ChatMedia.sniffAnyKind(m4a));
        assertEquals(DownloadFormat.Kind.VIDEO, ChatMedia.sniffAnyKind(mp4));
        assertEquals(DownloadFormat.Kind.AUDIO, ChatMedia.sniffAnyKind(amr));
    }

    @Test public void extractsFromMinifiedTikTok48AttachmentFieldsAndMediaUrlStruct() throws Exception {
        File voice = writeFile("cached_voice.m4a", concat(new byte[]{0, 0, 0, 20}, "ftypM4A 00000000".getBytes(StandardCharsets.US_ASCII)));
        MinifiedAttachment att = new MinifiedAttachment();
        att.mediaType = FakeMediaType.AUDIO;
        att.localPath = voice.getAbsolutePath();
        att.remoteUrl = "https://cdn.example.org/voice_remote.m4a";
        att.mediaUrlStruct = new FakeMediaUrlStruct(Collections.singletonList("https://cdn.example.org/voice_struct.m4a"), null);

        FakeMessage message = new FakeMessage(1817, "u-att-48", 1_700_000_000_000L,
                Collections.singletonList(att), null, null, null);
        ChatMedia.Result result = ChatMedia.extract(message, null, null);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.AUDIO, result.kind);
        assertEquals(voice, result.assets.get(0).localFile);
        assertEquals(Arrays.asList("https://cdn.example.org/voice_struct.m4a", "https://cdn.example.org/voice_remote.m4a"),
                result.assets.get(0).urls);
    }

    @Test public void parsesVideoCoverComponentVideoModelBase64UrlsAndPicksBestResolution() {
        String lowUrl = Base64.getEncoder().encodeToString("https://cdn.example.org/360p.mp4".getBytes(StandardCharsets.UTF_8));
        String hdMain = Base64.getEncoder().encodeToString("https://cdn.example.org/1080p.mp4".getBytes(StandardCharsets.UTF_8));
        String hdBackup = Base64.getEncoder().encodeToString("https://cdn.example.org/1080p_backup.mp4".getBytes(StandardCharsets.UTF_8));
        String videoModelJson = "{\"video_list\":{"
                + "\"video_1\":{\"main_url\":\"" + lowUrl + "\",\"vwidth\":360,\"vheight\":640,\"bitrate\":500000},"
                + "\"video_2\":{\"main_url\":\"" + hdMain + "\",\"backup_url_1\":\"" + hdBackup + "\",\"vwidth\":1080,\"vheight\":1920,\"bitrate\":4000000}"
                + "}}";
        VideoCardTemplate tpl = new VideoCardTemplate();
        tpl.baseVideoComponent = new FakeVideoCoverComponent(videoModelJson);

        FakeMessage message = new FakeMessage(1802, "u-vm-1", 0L, null, null, null, null);
        ChatMedia.Result result = ChatMedia.extract(message, tpl, null);
        assertNotNull(result);
        assertEquals(DownloadFormat.Kind.VIDEO, result.kind);
        assertEquals(1080, result.assets.get(0).width);
        assertEquals(1920, result.assets.get(0).height);
        assertEquals("https://cdn.example.org/1080p.mp4", result.assets.get(0).urls.get(0));
        assertEquals("https://cdn.example.org/1080p_backup.mp4", result.assets.get(0).urls.get(1));
    }

    private void verifyDecrypt(byte[] input, byte[] expected, DownloadFormat.Kind kind, String key, String ext) throws Exception {
        File src = writeFile("in_" + System.nanoTime() + ".bin", input);
        File dst = new File(temp.getRoot(), "out_" + System.nanoTime() + ".bin");
        DownloadFormat.Format fmt = ChatMedia.decrypt(src, dst, kind, key);
        assertNotNull(fmt);
        assertEquals(ext, fmt.extension);
        assertArrayEquals(expected, readAll(dst));
    }

    private File writeFile(String name, byte[] bytes) throws Exception {
        File file = new File(temp.getRoot(), name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        return file;
    }

    private static byte[] readAll(File file) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] encrypt(String mode, byte[] key, byte[] iv, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance(mode);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(plain);
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static byte[] protoString(int field, String value) {
        return protoBytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] protoBytes(int field, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, payload.length);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        while ((value & ~0x7FL) != 0) {
            out.write((int) ((value & 0x7FL) | 0x80L));
            value >>>= 7;
        }
        out.write((int) value);
    }

    private static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, pos, a.length);
            pos += a.length;
        }
        return out;
    }

    // Reflection test doubles matching TikTok IM model signatures.
    static final class StickerTemplate { }
    static final class AwemeCardTemplate {
        Object baseVideoComponent;
    }

    static final class ImageCardTemplate {
        List<?> videoCoversComponentList;
    }

    static final class AIGroupShotCardTemplate {
        FakeImageComponent imageComponent;
    }

    static final class FakeCoverOnlyComponent {
        final FakeImageComponent coverImage;

        FakeCoverOnlyComponent(FakeImageComponent coverImage) {
            this.coverImage = coverImage;
        }
    }

    static final class PictureCardTemplate {
        FakeImageComponent imageComponent;
    }

    static final class VideoCardTemplate {
        Object baseVideoComponent;
    }

    static final class FakeVideoCoverComponent {
        final String videoModel;

        FakeVideoCoverComponent(String videoModel) {
            this.videoModel = videoModel;
        }
    }

    enum FakeMediaType { AUDIO, VIDEO, IMG }

    static final class FakeMediaUrlStruct {
        final List<String> url_list;
        final String video_model;

        FakeMediaUrlStruct(List<String> urlList, String videoModel) {
            this.url_list = urlList;
            this.video_model = videoModel;
        }
    }

    /** Matches TikTok 48.3.2's R8-minified Attachment: fields kept, getters stripped. */
    static final class MinifiedAttachment {
        FakeMediaType mediaType;
        String localPath;
        String remoteUrl;
        FakeMediaUrlStruct mediaUrlStruct;
    }

    static final class FakeImageComponent {
        final List<String> urls;
        final String decryptKey;

        FakeImageComponent(List<String> urls, String decryptKey) {
            this.urls = urls;
            this.decryptKey = decryptKey;
        }
    }

    static final class FakeVideoComponent {
        final String playUrl;
        final String decryptKey;

        FakeVideoComponent(String playUrl, String decryptKey) {
            this.playUrl = playUrl;
            this.decryptKey = decryptKey;
        }
    }

    static final class FakeAttachment {
        private final String mime;
        private final String type;
        private final String localPath;
        private final String origUrl;
        private final String secretKey;

        FakeAttachment(String mime, String type, String localPath, String origUrl, String secretKey) {
            this.mime = mime;
            this.type = type;
            this.localPath = localPath;
            this.origUrl = origUrl;
            this.secretKey = secretKey;
        }

        public String getMimeType() { return mime; }
        public String getType() { return type; }
        public String getLocalPath() { return localPath; }
        public String getOrigUrl() { return origUrl; }
        public String getSecretKey() { return secretKey; }
    }

    static final class FakeMessage {
        private final int msgType;
        private final String uuid;
        private final long createdAt;
        private final List<?> attachments;
        private final String content;
        private final boolean self;

        FakeMessage(int msgType, String uuid, long createdAt, List<?> attachments, String content) {
            this(msgType, uuid, createdAt, attachments, content, false);
        }

        FakeMessage(int msgType, String uuid, long createdAt, List<?> attachments,
                Object ignoredExt, String content, Object ignoredPb) {
            this(msgType, uuid, createdAt, attachments, content, false);
        }

        FakeMessage(int msgType, String uuid, long createdAt, List<?> attachments,
                Object ignoredExt, String content, Object ignoredPb, boolean self) {
            this(msgType, uuid, createdAt, attachments, content, self);
        }

        FakeMessage(int msgType, String uuid, long createdAt, List<?> attachments, String content, boolean self) {
            this.msgType = msgType;
            this.uuid = uuid;
            this.createdAt = createdAt;
            this.attachments = attachments;
            this.content = content;
            this.self = self;
        }

        public int getMsgType() { return msgType; }
        public String getUuid() { return uuid; }
        public long getCreatedAt() { return createdAt; }
        public List<?> getAttachments() { return attachments; }
        public String getContent() { return content; }
        public boolean isSelf() { return self; }
    }
}
