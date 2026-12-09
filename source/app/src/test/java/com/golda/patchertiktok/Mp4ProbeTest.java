package com.golda.patchertiktok;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class Mp4ProbeTest {
    @Test public void parsesResolutionFpsCodecAndAudioFromFaststartProgressiveMp4() {
        byte[] mp4 = concat(
                box("ftyp", new byte[]{'i', 's', 'o', 'm', 0, 0, 2, 0}),
                progressiveMoov(1080, 1920, 60000, 1800, 1001 * 1800L, "avc1", true));
        Mp4Probe.Result result = Mp4Probe.parseBytes(mp4, 16_900_000L);
        assertNotNull(result);
        assertEquals(1080, result.width);
        assertEquals(1920, result.height);
        assertEquals(60, result.fps);
        assertEquals(16_900_000L, result.totalBytes);
        assertEquals("avc1", result.codec);
        assertTrue(result.hasAudio);
        assertFalse(result.fragmented);
    }

    @Test public void ignoresFragmentedVideoOnlyFileAudioFlagAndReadsMoofFps() {
        byte[] hdlr = fullBox("hdlr", 0, 0, new byte[]{0, 0, 0, 0, 'v', 'i', 'd', 'e', 0, 0, 0, 0});
        byte[] mdhd = mdhdBox(15360);
        byte[] stsd = stsdVideo("bvc2", 720, 1280);
        byte[] stts = fullBox("stts", 0, 0, u32(0));
        byte[] stbl = box("stbl", concat(stsd, stts));
        byte[] minf = box("minf", stbl);
        byte[] mdia = box("mdia", concat(hdlr, mdhd, minf));
        byte[] tkhd = tkhdBox(1, 720, 1280);
        byte[] trak = box("trak", concat(tkhd, mdia));
        byte[] trex = fullBox("trex", 0, 0, concat(u32(1), u32(1), u32(512), u32(0), u32(0)));
        byte[] mvex = box("mvex", trex);
        byte[] moov = box("moov", concat(trak, mvex));

        byte[] tfhd = fullBox("tfhd", 0, 0x08, concat(u32(1), u32(512)));
        byte[] trun = fullBox("trun", 0, 0, u32(10));
        byte[] moof = box("moof", box("traf", concat(tfhd, trun)));

        Mp4Probe.Result result = Mp4Probe.parseBytes(concat(moov, moof), 13_638_425L);
        assertNotNull(result);
        assertEquals(720, result.width);
        assertEquals(1280, result.height);
        assertEquals(30, result.fps);
        assertEquals("bvc2", result.codec);
        assertFalse(result.hasAudio);
        assertTrue(result.fragmented);
    }

    @Test public void rejectsEmptyOrNonMp4Data() {
        assertNull(Mp4Probe.parseBytes(new byte[0], 0));
        assertNull(Mp4Probe.parseBytes("not-an-mp4".getBytes(StandardCharsets.US_ASCII), 10));
    }

    @Test public void completenessRequiresResolutionFpsAndTotalBytes() {
        assertFalse(Mp4Probe.isComplete(null));
        assertFalse(Mp4Probe.isComplete(new Mp4Probe.Result(1080, 1920, 0, 1000L, "avc1", true, true)));
        assertFalse(Mp4Probe.isComplete(new Mp4Probe.Result(1080, 1920, 60, 0L, "avc1", true, false)));
        assertFalse(Mp4Probe.isComplete(new Mp4Probe.Result(0, 0, 60, 1000L, "avc1", true, false)));
        assertTrue(Mp4Probe.isComplete(new Mp4Probe.Result(1080, 1920, 60, 1000L, "avc1", true, false)));
    }

    private static byte[] progressiveMoov(int width, int height, int timescale, int samples, long totalDelta,
            String codec, boolean withAudio) {
        byte[] hdlr = fullBox("hdlr", 0, 0, new byte[]{0, 0, 0, 0, 'v', 'i', 'd', 'e', 0, 0, 0, 0});
        byte[] mdhd = mdhdBox(timescale);
        byte[] stsd = stsdVideo(codec, width, height);
        long deltaPerSample = totalDelta / samples;
        byte[] stts = fullBox("stts", 0, 0, concat(u32(1), u32(samples), u32(deltaPerSample)));
        byte[] stbl = box("stbl", concat(stsd, stts));
        byte[] mdia = box("mdia", concat(hdlr, mdhd, box("minf", stbl)));
        byte[] videoTrak = box("trak", concat(tkhdBox(1, width, height), mdia));
        if (!withAudio) return box("moov", videoTrak);
        byte[] audioHdlr = fullBox("hdlr", 0, 0, new byte[]{0, 0, 0, 0, 's', 'o', 'u', 'n', 0, 0, 0, 0});
        byte[] audioTrak = box("trak", box("mdia", concat(audioHdlr, mdhdBox(44100))));
        return box("moov", concat(videoTrak, audioTrak));
    }

    private static byte[] tkhdBox(int trackId, int width, int height) {
        byte[] body = new byte[84];
        writeU32(body, 8, trackId);
        writeU16(body, 72, width);
        writeU16(body, 76, height);
        return fullBox("tkhd", 0, 3, body);
    }

    private static byte[] mdhdBox(int timescale) {
        byte[] body = new byte[20];
        writeU32(body, 8, timescale);
        return fullBox("mdhd", 0, 0, body);
    }

    private static byte[] stsdVideo(String codec, int width, int height) {
        byte[] entry = new byte[40];
        writeU32(entry, 0, entry.length);
        byte[] c = codec.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(c, 0, entry, 4, 4);
        writeU16(entry, 32, width);
        writeU16(entry, 34, height);
        return fullBox("stsd", 0, 0, concat(u32(1), entry));
    }

    private static byte[] box(String type, byte[] payload) {
        byte[] out = new byte[8 + payload.length];
        writeU32(out, 0, out.length);
        System.arraycopy(type.getBytes(StandardCharsets.US_ASCII), 0, out, 4, 4);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] fullBox(String type, int version, int flags, byte[] body) {
        byte[] payload = new byte[4 + body.length];
        payload[0] = (byte) version;
        payload[1] = (byte) ((flags >> 16) & 0xFF);
        payload[2] = (byte) ((flags >> 8) & 0xFF);
        payload[3] = (byte) (flags & 0xFF);
        System.arraycopy(body, 0, payload, 4, body.length);
        return box(type, payload);
    }

    private static byte[] u32(long value) {
        byte[] out = new byte[4];
        writeU32(out, 0, value);
        return out;
    }

    private static void writeU16(byte[] dst, int off, int value) {
        dst[off] = (byte) ((value >> 8) & 0xFF);
        dst[off + 1] = (byte) (value & 0xFF);
    }

    private static void writeU32(byte[] dst, int off, long value) {
        dst[off] = (byte) ((value >> 24) & 0xFF);
        dst[off + 1] = (byte) ((value >> 16) & 0xFF);
        dst[off + 2] = (byte) ((value >> 8) & 0xFF);
        dst[off + 3] = (byte) (value & 0xFF);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }
}
