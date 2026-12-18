package com.golda.patchertiktok;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class DownloadKeyTest {
    private static DownloadModels.Item media(DownloadFormat.Kind kind, String url, int width) {
        return new DownloadModels.Item(kind, Collections.singletonList(url), width, 0, 0, 0, false);
    }

    @Test public void renewedSignaturesDoNotChangeTheKeyButSelectorsAndQualityDo() {
        String url = "https://cdn.example/video?video_id=41&x-expires=10&x-signature=secret";
        String key = DownloadKey.item(media(DownloadFormat.Kind.VIDEO, url, 720));
        assertEquals(64, key.length());
        assertEquals(key, DownloadKey.item(media(DownloadFormat.Kind.VIDEO, url.replace("10&", "20&")
                .replace("secret", "other"), 720)));
        assertNotEquals(key, DownloadKey.item(media(DownloadFormat.Kind.VIDEO, url.replace("41", "42"), 720)));
        assertNotEquals(key, DownloadKey.item(media(DownloadFormat.Kind.VIDEO, url, 1080)));
        assertNotEquals(key, DownloadKey.item(media(DownloadFormat.Kind.AUDIO, url, 720)));
    }

    @Test public void carouselOrderSelectionSoundAndTimingAreIndependent() {
        DownloadModels.Item first = media(DownloadFormat.Kind.PHOTO, "https://cdn.example/a", 0);
        DownloadModels.Item second = media(DownloadFormat.Kind.PHOTO, "https://cdn.example/b", 0);
        DownloadModels.Item audio = media(DownloadFormat.Kind.AUDIO, "https://cdn.example/c", 0);
        String both = DownloadKey.slideshow(Arrays.asList(first, second), audio, 8000, 3);
        assertNotEquals(both, DownloadKey.slideshow(Arrays.asList(second, first), audio, 8000, 3));
        assertNotEquals(both, DownloadKey.slideshow(Collections.singletonList(first), audio, 8000, 3));
        assertNotEquals(both, DownloadKey.slideshow(Arrays.asList(first, second), null, 8000, 3));
        assertNotEquals(both, DownloadKey.slideshow(Arrays.asList(first, second), audio, 8000, 4));
    }
}
