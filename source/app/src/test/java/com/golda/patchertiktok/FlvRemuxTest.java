package com.golda.patchertiktok;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FlvRemuxTest {
    private static byte[] flv(byte[]... tags) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{'F', 'L', 'V', 1, 5, 0, 0, 0, 9, 0, 0, 0, 0});
        for (byte[] tag : tags) out.write(tag);
        return out.toByteArray();
    }

    private static byte[] tag(int type, byte[] payload) {
        byte[] tag = new byte[11 + payload.length + 4];
        tag[0] = (byte) type;
        tag[3] = (byte) payload.length;
        tag[6] = 40;
        System.arraycopy(payload, 0, tag, 11, payload.length);
        return tag;
    }

    @Test public void recordingRetainsSignatureAndPayloadAcrossShortReads() throws IOException {
        byte[] source = {'F', 'L', 'V', 1, 5, 0, 0, 0, 9};
        for (int chunk : new int[]{1, 2, 3, 4, 64}) {
            ByteArrayInputStream stream = new ByteArrayInputStream(source) {
                @Override public synchronized int read(byte[] b, int offset, int length) {
                    return super.read(b, offset, Math.min(chunk, length));
                }
            };
            byte[] result = new byte[source.length];
            int count = FlvRemux.firstChunk(stream, result);
            assertTrue(count >= 3);
            for (int next; (next = stream.read()) != -1; ) result[count++] = (byte) next;
            assertEquals(source.length, count);
            assertArrayEquals(source, result);
        }
    }

    @Test(expected = IOException.class) public void recordingRejectsTruncatedSignature() throws IOException {
        FlvRemux.firstChunk(new ByteArrayInputStream(new byte[]{'F', 'L'}), new byte[16]);
    }

    @Test(expected = IOException.class) public void recordingRejectsInvalidSignature() throws IOException {
        FlvRemux.firstChunk(new ByteArrayInputStream(new byte[]{'F', 'L', 'X'}), new byte[16]);
    }

    @Test public void readsTagsAndStopsAtACutOffOne() throws IOException {
        byte[] data = flv(tag(9, new byte[]{1, 2, 3}), tag(9, new byte[]{4, 5}));
        FlvRemux.Tag tag = new FlvRemux.Tag();
        try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(data))) {
            assertTrue(reader.next(tag));
            assertEquals(3, tag.size);
            assertEquals(40, tag.timestamp);
            assertTrue(reader.next(tag));
            assertEquals(5, tag.data[1]);
            assertFalse(reader.next(tag));
        }
        byte[] cut = java.util.Arrays.copyOf(data, data.length - 6);
        try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(cut))) {
            assertTrue(reader.next(tag));
            assertFalse(reader.next(tag));
        }
    }

    @Test(expected = IOException.class) public void refusesWhatIsNotFlv() throws IOException {
        new FlvRemux.Reader(new ByteArrayInputStream(new byte[32])).close();
    }

    private static byte[] picture(int offset) {
        return tag(9, new byte[]{0x27, 1, 0, (byte) (offset >> 8), (byte) offset, 0, 0, 0, 1, 1});
    }

    private static byte[] audio() {
        return tag(8, new byte[]{(byte) 0xaf, 1, 0});
    }

    @Test public void stoppingBetweenBFramesKeepsTheDecodablePrefixAndAllAudio() throws IOException {
        // All tags have DTS 40. The last AAC packet covers 40..83 ms.
        byte[] data = flv(picture(0), picture(120), picture(20), picture(240), audio(), picture(204));
        try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(data))) {
            long end = reader.videoEnd(24000);
            // The frame at 160 is required to decode the one at 60. Only the final two are unpaired.
            assertEquals(flv(picture(0), picture(120), picture(20)).length, end);
            FlvRemux.Tag tag = new FlvRemux.Tag();
            int count = 0;
            while (reader.next(tag)) {
                if (++count == 5) assertEquals(8, tag.type);
            }
            assertEquals(6, count);
        }
    }

    @Test public void tailStillTrimsAfterTheFrameBufferWraps() throws IOException {
        byte[][] tags = new byte[12][];
        for (int i = 0; i < 10; i++) tags[i] = picture(i * 4);
        tags[10] = audio();
        tags[11] = picture(80);
        byte[] data = flv(tags);
        try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(data))) {
            assertEquals(data.length - tags[10].length - tags[11].length, reader.videoEnd(24000));
        }
    }

    @Test public void noHoleBeforeARetainedReferenceFrame() throws IOException {
        byte[] data = flv(picture(0), picture(120), picture(20), audio(), picture(80));
        try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(data))) {
            assertEquals(Long.MAX_VALUE, reader.videoEnd(24000));
        }
    }

    @Test public void videoTailIsPreservedWithoutNearbyAudio() throws IOException {
        for (byte[] data : new byte[][]{flv(picture(0), audio(), picture(800)), flv(picture(0), picture(80))}) {
            try (FlvRemux.Reader reader = new FlvRemux.Reader(new ByteArrayInputStream(data))) {
                assertEquals(Long.MAX_VALUE, reader.videoEnd(48000));
            }
        }
    }

    @Test public void startCodesReplaceLengths() {
        byte[] in = {0, 0, 0, 2, 7, 8, 0, 0, 0, 1, 9};
        byte[] out = new byte[64];
        int size = FlvRemux.annexB(in, 0, in.length, 4, out);
        assertArrayEquals(new byte[]{0, 0, 0, 1, 7, 8, 0, 0, 0, 1, 9}, java.util.Arrays.copyOf(out, size));
    }

    /** The frame buffer in remux() is length * 3 + 16; the worst stream must fit it. */
    @Test public void tinyUnitsFitTheFrameBuffer() {
        byte[] in = new byte[60_000];
        for (int i = 0; i < in.length; i += 2) in[i] = 1;
        byte[] out = new byte[in.length * 3 + 16];
        assertEquals(in.length / 2 * 5, FlvRemux.annexB(in, 0, in.length, 1, out));
    }

    @Test public void readsAvcAndAudioConfig() throws IOException {
        byte[] avc = {1, 100, 0, 31, (byte) 0xff, (byte) 0xe1, 0, 2, 0x67, 1, 1, 0, 1, 0x68};
        FlvRemux.VideoConfig video = FlvRemux.avcConfig(avc, 0, avc.length);
        assertEquals(4, video.lengthSize);
        assertArrayEquals(new byte[]{0, 0, 0, 1, 0x67, 1}, video.csd0);
        assertArrayEquals(new byte[]{0, 0, 0, 1, 0x68}, video.csd1);
        FlvRemux.AudioConfig audio = FlvRemux.audioConfig(new byte[]{0x12, 0x10}, 0, 2);
        assertEquals(44100, audio.sampleRate);
        assertEquals(2, audio.channels);
    }

    private static void number(ByteArrayOutputStream out, String key, double value) {
        out.write(0);
        out.write(key.length());
        for (char c : key.toCharArray()) out.write(c);
        out.write(0);
        long bits = Double.doubleToLongBits(value);
        for (int i = 7; i >= 0; i--) out.write((int) (bits >> (i * 8)) & 0xff);
    }

    @Test public void metadataNumbers() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        number(out, "width", 720);
        byte[] data = out.toByteArray();
        assertEquals(720, FlvRemux.metaNumber(data, data.length, "width"), 0);
        assertEquals(0, FlvRemux.metaNumber(data, data.length - 1, "width"), 0);
        assertEquals(0, FlvRemux.metaNumber(data, data.length, "height"), 0);
    }

    private static FlvRemux.Probe probe(double width, double height) throws IOException {
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        number(meta, "width", width);
        if (height > 0) number(meta, "height", height);
        byte[] config = {0x17, 0, 0, 0, 0, 1, 100, 0, 31, (byte) 0xff, (byte) 0xe1,
                0, 2, 0x67, 1, 1, 0, 1, 0x68};
        byte[] data = flv(tag(18, meta.toByteArray()), tag(9, config));
        return FlvRemux.probe(() -> new ByteArrayInputStream(data), 1080, 1920);
    }

    @Test public void liveUsesActualStreamDimensionsInsteadOfQualityMenu() throws IOException {
        FlvRemux.Probe portrait = probe(640, 1280);
        assertEquals(640, portrait.width);
        assertEquals(1280, portrait.height);
        FlvRemux.Probe landscape = probe(1280, 720);
        assertEquals(1280, landscape.width);
        assertEquals(720, landscape.height);
    }

    @Test public void invalidOrPartialDimensionsKeepTheAdvertisedPair() throws IOException {
        for (FlvRemux.Probe p : new FlvRemux.Probe[]{
                probe(640, 0), probe(0, 1280), probe(65536, 720), probe(640.5, 1280)}) {
            assertEquals(1080, p.width);
            assertEquals(1920, p.height);
        }
    }

    /** Broken streams may end in IOException, never in anything else. */
    @Test public void randomStreamsOnlyEverThrowIoException() {
        Random random = new Random(5);
        for (int round = 0; round < 300_000; round++) {
            byte[] data = new byte[random.nextInt(80)];
            random.nextBytes(data);
            int size = data.length == 0 ? 0 : random.nextInt(data.length + 1);
            FlvRemux.parseVideo(data, size, new FlvRemux.Video());
            try { FlvRemux.avcConfig(data, 0, size); } catch (IOException expected) { continue; }
            try { FlvRemux.hevcConfig(data, 0, size); } catch (IOException expected) { continue; }
            try { FlvRemux.audioConfig(data, 0, size); } catch (IOException expected) { continue; }
            FlvRemux.metaNumber(data, size, "width");
            FlvRemux.annexB(data, 0, size, 1 + random.nextInt(4), new byte[size * 3 + 16]);
        }
    }
}
