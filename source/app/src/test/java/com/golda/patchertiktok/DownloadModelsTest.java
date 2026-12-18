package com.golda.patchertiktok;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DownloadModelsTest {
    @Test public void bestQualityUsesResolutionThenBitrateRatherThanServerListOrder() {
        Post post = new Post();
        post.video.rates = Arrays.asList(new Rate("720", 1280, 720, 3_000_000),
                new Rate("1080-low", 1080, 1920, 2_000_000), new Rate("1080-high", 1920, 1080, 4_000_000));
        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals("https://cdn.example/1080-high", choices.get(0).urls.get(0));
        assertEquals("https://cdn.example/1080-low", choices.get(1).urls.get(0));
        assertEquals("https://cdn.example/720", choices.get(2).urls.get(0));
        assertEquals("1080p / ~15.0 MB", choices.get(0).label());
    }

    @Test public void baseCodecDuplicateDoesNotAddAnotherQualityRow() {
        Post post = new Post();
        Rate rate = new Rate("video", 1920, 1080, 4_000_000);
        rate.address.size = 4_200_000;
        post.video.rates = Collections.singletonList(rate);
        post.video.address = rate.address;
        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(1, choices.size());
        assertEquals("1080p / 4.2 MB", choices.get(0).label());
    }

    @Test public void carouselKeepsOriginalUrlsEvenWhenAnAdaptiveGetterReturnsAThumbnail() {
        List<DownloadModels.Item> photos = DownloadModels.photos(Arrays.asList(new Address("photo1"), new Address("photo2")));
        assertEquals(2, photos.size());
        assertEquals("https://cdn.example/photo1", photos.get(0).urls.get(0));
        assertEquals("https://cdn.example/photo2", photos.get(1).urls.get(0));
        assertEquals(DownloadFormat.Kind.PHOTO, photos.get(0).kind);
    }

    @Test public void incompleteCarouselIsLeftToTikTokInsteadOfSilentlySavingOnlySomeImages() {
        Address absent = new Address("absent");
        absent.urlList = Collections.singletonList("file:///not-a-cdn-image");
        assertTrue(DownloadModels.photos(Arrays.asList(new Address("first"), absent)).isEmpty());
    }

    @Test public void audioUsesTheMusicAddressAndAbsentMusicDoesNotInventAnOption() {
        Post post = new Post();
        assertNull(DownloadModels.audio(post));
        post.music = new Music();
        DownloadModels.Item audio = DownloadModels.audio(post);
        assertEquals(DownloadFormat.Kind.AUDIO, audio.kind);
        assertEquals("https://cdn.example/sound", audio.urls.get(0));
        assertEquals(18_000L, DownloadModels.musicDurationMs(post));
    }

    @Test public void emptyRawBitRateFallsBackToBitRate() {
        Post post = new Post();
        post.video.rates = Collections.emptyList();
        post.video.bitRates = Arrays.asList(new Rate("720", 1280, 720, 3_000_000),
                new Rate("1080", 1920, 1080, 4_000_000));
        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(2, choices.size());
        assertEquals("https://cdn.example/1080", choices.get(0).urls.get(0));
        assertEquals("https://cdn.example/720", choices.get(1).urls.get(0));
    }

    @Test public void skipsDashAndBytevc2StreamsWhenProgressivePlayableStreamExists() {
        Post post = new Post();
        post.video.width = 720;
        post.video.height = 1280;
        post.video.h264Address = new Address("h264-fallback");
        post.video.h264Address.size = 4_000_000;
        Rate dashBvc2 = new Rate("dash-bvc2", 720, 1280, 1_136_930);
        dashBvc2.dash = true;
        dashBvc2.format = "dash";
        dashBvc2.bytevc1 = 2;
        dashBvc2.gearName = "bvc2_720";
        Rate progressiveBvc2 = new Rate("mp4-bvc2", 1080, 1920, 2_000_000);
        progressiveBvc2.format = "mp4";
        progressiveBvc2.bytevc1 = 2;
        Rate dashH264 = new Rate("dash-h264", 1080, 1920, 3_000_000);
        dashH264.videoExtra = "{\"real_bitrate\":3000000,\"format\":\"dash\"}";
        dashH264.bytevc1 = 0;
        post.video.rates = Arrays.asList(dashBvc2, progressiveBvc2, dashH264);

        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(1, choices.size());
        assertEquals("https://cdn.example/h264-fallback", choices.get(0).urls.get(0));
    }

    @Test public void prefersH264OverBytevc1AtEqualResolutionRegardlessOfBitrate() {
        Post post = new Post();
        Rate hevc = new Rate("hevc-1080", 1080, 1920, 3_500_000);
        hevc.bytevc1 = 1;
        Rate h264 = new Rate("h264-1080", 1080, 1920, 2_500_000);
        h264.bytevc1 = 0;
        post.video.rates = Arrays.asList(hevc, h264);

        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(2, choices.size());
        assertEquals("https://cdn.example/h264-1080", choices.get(0).urls.get(0));
        assertEquals("H.264", choices.get(0).codec);
        assertEquals("https://cdn.example/hevc-1080", choices.get(1).urls.get(0));
        assertEquals("HEVC", choices.get(1).codec);
    }

    @Test public void fallsBackToStandardCodecDashWhenNoProgressiveStreamExists() {
        Post post = new Post();
        Rate dashBvc2 = new Rate("dash-bvc2", 1080, 1920, 2_500_000);
        dashBvc2.dash = true;
        dashBvc2.bytevc1 = 2;
        Rate dashH264 = new Rate("dash-h264", 720, 1280, 1_500_000);
        dashH264.dash = true;
        dashH264.bytevc1 = 0;
        post.video.rates = Arrays.asList(dashBvc2, dashH264);

        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(1, choices.size());
        assertEquals("https://cdn.example/dash-h264", choices.get(0).urls.get(0));
    }

    @Test public void capturesFrameRateAndOrdersHigherFpsFirstAtEqualResolution() {
        Post post = new Post();
        Rate fps30 = new Rate("h264-30", 1080, 1920, 3_000_000);
        fps30.fps = "30";
        fps30.address.size = 4_000_000;
        Rate fps60 = new Rate("h264-60", 1080, 1920, 2_800_000);
        fps60.fps = "59.94";
        post.video.rates = Arrays.asList(fps30, fps60);
        post.video.h264Address = fps30.address;

        List<DownloadModels.Item> choices = DownloadModels.videos(post);
        assertEquals(2, choices.size());
        assertEquals(60, choices.get(0).fps);
        assertEquals(30, choices.get(1).fps);
        assertEquals("https://cdn.example/h264-60", choices.get(0).urls.get(0));
    }

    @Test public void probedBestVideoIndexPrefersHigherResolutionAndFpsWhileKeepingTiesInOrder() {
        DownloadModels.Item low = new DownloadModels.Item(DownloadFormat.Kind.VIDEO,
                Collections.singletonList("https://cdn.example/low"), 720, 1280, 1_000_000, 1_000_000, false, 30);
        DownloadModels.Item h264Best = new DownloadModels.Item(DownloadFormat.Kind.VIDEO,
                Collections.singletonList("https://cdn.example/h264"), 1080, 1920, 2_000_000, 2_000_000, false, 60);
        DownloadModels.Item hevcTie = new DownloadModels.Item(DownloadFormat.Kind.VIDEO,
                Collections.singletonList("https://cdn.example/hevc"), 1080, 1920, 3_000_000, 3_000_000, false, 60);
        assertEquals(1, DownloadModels.bestVideoIndex(Arrays.asList(low, h264Best, hevcTie)));
    }

    @Test public void coverPrefersOriginCoverThenCover() {
        Post post = new Post();
        assertNull(DownloadModels.cover(post));
        post.video.cover = new Address("cover");
        assertEquals("https://cdn.example/cover", DownloadModels.cover(post).urls.get(0));
        post.video.originCover = new Address("origin");
        assertEquals("https://cdn.example/origin", DownloadModels.cover(post).urls.get(0));
        assertEquals("https://cdn.example/cover", DownloadModels.cover(post).urls.get(1));
    }

    public static final class Post {
        final Video video = new Video();
        Music music;
        public Video getVideo() { return video; }
        public Music getMusic() { return music; }
    }

    public static final class Video {
        List<Rate> rates = Collections.emptyList();
        List<Rate> bitRates = Collections.emptyList();
        Address address;
        Address h264Address;
        Address originCover;
        Address cover;
        int width = 1920;
        int height = 1080;
        public List<Rate> getRawBitRate() { return rates; }
        public List<Rate> getBitRate() { return bitRates; }
        public Address getPlayAddr() { return address; }
        public Address getPlayAddrH264() { return h264Address != null ? h264Address : address; }
        public Address getOriginCover() { return originCover; }
        public Address getCover() { return cover; }
        public int getWidth() { return width; }
        public int getHeight() { return height; }
        public int getDuration() { return 30_000; }
    }

    public static final class Rate {
        final Address address;
        final int width;
        final int height;
        final int bitrate;
        boolean dash;
        String format;
        String videoExtra;
        String gearName;
        String fps;
        int bytevc1;
        Rate(String name, int width, int height, int bitrate) {
            this.address = new Address(name);
            this.width = width;
            this.height = height;
            this.bitrate = bitrate;
        }
        public Address getPlayAddr() { return address; }
        public int getVideoWidth() { return width; }
        public int getVideoHeight() { return height; }
        public int getBitRate() { return bitrate; }
        public int getSize() { return 0; }
        public boolean isDash() { return dash; }
        public String getFormat() { return format; }
        public String getVideoExtra() { return videoExtra; }
        public String getGearName() { return gearName; }
        public int isBytevc1() { return bytevc1; }
        public long getFps() {
            try { return fps == null ? 0 : Long.parseLong(fps); } catch (NumberFormatException ignored) { return 0; }
        }
    }

    public static final class Address {
        List<String> urlList;
        long size;
        Address(String name) { urlList = Collections.singletonList("https://cdn.example/" + name); }
        public long getSize() { return size; }
        public List<String> getUrlList() { return Collections.singletonList("https://cdn.example/thumbnail"); }
    }

    public static final class Music {
        public Address getPlayUrl() { return new Address("sound"); }
        public int getDuration() { return 18; }
    }
}
