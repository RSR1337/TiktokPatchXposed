package com.golda.patchertiktok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reads resolution, frame rate, codec and size from an MP4 container header via HTTP Range requests. */
final class Mp4Probe {
    static final class Result {
        final int width;
        final int height;
        final int fps;
        final long totalBytes;
        final String codec;
        final boolean hasAudio;
        final boolean fragmented;

        Result(int width, int height, int fps, long totalBytes, String codec, boolean hasAudio, boolean fragmented) {
            this.width = width;
            this.height = height;
            this.fps = fps;
            this.totalBytes = totalBytes;
            this.codec = codec == null ? "" : codec;
            this.hasAudio = hasAudio;
            this.fragmented = fragmented;
        }
    }

    private static final int HEAD_CHUNK = 64 * 1024;
    private static final int MAX_MOOV_CHUNK = 512 * 1024;
    private static final int TAIL_CHUNK = 128 * 1024;
    private static final int CACHE_LIMIT = 512;
    private static final Map<String, Result> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Result>(CACHE_LIMIT, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
                    return size() > CACHE_LIMIT;
                }
            });

    private Mp4Probe() { }

    static Result cached(List<String> urls) {
        if (urls == null) return null;
        for (String url : urls) {
            Result result = CACHE.get(url);
            if (result != null) return result;
        }
        return null;
    }

    static boolean isComplete(Result result) {
        return result != null && result.width > 0 && result.height > 0 && result.fps > 0 && result.totalBytes > 0;
    }

    static Result probe(List<String> urls) {
        if (urls == null) return null;
        Result hit = cached(urls);
        if (isComplete(hit)) return hit;
        Result best = hit;
        for (String url : urls) {
            Result result = probeUrl(url);
            if (result != null && (result.fps > 0 || (result.width > 0 && result.height > 0))) {
                Result merged = mergeBetter(best, result);
                CACHE.put(url, merged);
                best = merged;
                if (isComplete(best)) return best;
            }
        }
        return best;
    }

    private static Result mergeBetter(Result previous, Result next) {
        if (previous == null) return next;
        if (next == null) return previous;
        int w = next.width > 0 ? next.width : previous.width;
        int h = next.height > 0 ? next.height : previous.height;
        int fps = next.fps > 0 ? next.fps : previous.fps;
        long bytes = next.totalBytes > 0 ? next.totalBytes : previous.totalBytes;
        String codec = !next.codec.isEmpty() ? next.codec : previous.codec;
        boolean hasAudio = next.hasAudio || previous.hasAudio;
        boolean fragmented = next.fragmented || previous.fragmented;
        return new Result(w, h, fps, bytes, codec, hasAudio, fragmented);
    }

    private static Result probeUrl(String url) {
        try {
            Fetch head = fetch(url, 0, HEAD_CHUNK - 1, HEAD_CHUNK);
            if (head == null || head.bytes.length < 16) return null;
            Result direct = parseBytes(head.bytes, head.totalBytes);
            if (direct != null && direct.fps > 0) return direct;
            long[] layout = locateMoov(head.bytes);
            long moovStart = layout[0];
            long moovSize = layout[1];
            long afterMdat = layout[2];
            Result best = direct;
            byte[] moovBytes = (moovStart >= 0 && moovSize > 0 && moovStart + moovSize <= head.bytes.length)
                    ? copyRange(head.bytes, (int) moovStart, (int) moovSize)
                    : null;
            if (moovBytes == null && moovStart >= 0 && moovSize > 0 && moovSize <= MAX_MOOV_CHUNK
                    && moovStart + moovSize > head.bytes.length) {
                Fetch moovFetch = fetch(url, moovStart, moovStart + moovSize - 1, (int) moovSize);
                if (moovFetch != null) {
                    moovBytes = moovFetch.bytes;
                    Result parsed = parseBytes(moovFetch.bytes, head.totalBytes > 0 ? head.totalBytes : moovFetch.totalBytes);
                    if (parsed != null && parsed.fps > 0) return parsed;
                    best = mergeBetter(best, parsed);
                }
            }
            if ((best == null || best.fps <= 0) && moovBytes != null && moovStart >= 0 && moovSize > 0) {
                long afterMoov = moovStart + moovSize;
                if (head.totalBytes <= 0 || afterMoov < head.totalBytes) {
                    Fetch moofFetch = fetch(url, afterMoov, afterMoov + HEAD_CHUNK - 1, HEAD_CHUNK);
                    if (moofFetch != null && moofFetch.bytes.length > 0) {
                        Result parsed = parseBytes(concat(moovBytes, moofFetch.bytes),
                                head.totalBytes > 0 ? head.totalBytes : moofFetch.totalBytes);
                        if (parsed != null && parsed.fps > 0) return parsed;
                        best = mergeBetter(best, parsed);
                    }
                }
            }
            if (afterMdat > 0 && head.totalBytes > afterMdat) {
                long span = Math.min(TAIL_CHUNK, head.totalBytes - afterMdat);
                Fetch tailFetch = fetch(url, afterMdat, afterMdat + span - 1, (int) span);
                if (tailFetch != null) {
                    Result parsed = parseBytes(tailFetch.bytes, head.totalBytes);
                    if (parsed != null && parsed.fps > 0) return parsed;
                    best = mergeBetter(best, parsed);
                }
            }
            if (head.totalBytes > HEAD_CHUNK) {
                long tailStart = Math.max(0, head.totalBytes - TAIL_CHUNK);
                Fetch tailFetch = fetch(url, tailStart, head.totalBytes - 1, TAIL_CHUNK);
                if (tailFetch != null) {
                    Result parsed = parseBytes(tailFetch.bytes, head.totalBytes);
                    if (parsed != null && parsed.fps > 0) return parsed;
                    best = mergeBetter(best, parsed);
                }
            }
            return best;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static byte[] copyRange(byte[] src, int offset, int length) {
        byte[] copy = new byte[length];
        System.arraycopy(src, offset, copy, 0, length);
        return copy;
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] combined = new byte[first.length + second.length];
        System.arraycopy(first, 0, combined, 0, first.length);
        System.arraycopy(second, 0, combined, first.length, second.length);
        return combined;
    }

    /** Returns {@code [moovStart, moovSize, firstOffsetAfterMdat]} from top-level boxes in {@code data}. */
    private static long[] locateMoov(byte[] data) {
        long moovStart = -1;
        long moovSize = -1;
        long afterMdat = -1;
        int pos = 0;
        while (pos + 8 <= data.length) {
            long size = u32(data, pos);
            int hdr = 8;
            if (size == 1 && pos + 16 <= data.length) {
                size = u64(data, pos + 8);
                hdr = 16;
            } else if (size == 0) {
                size = data.length - pos;
            }
            if (size < hdr) break;
            String type = ascii(data, pos + 4, 4);
            if ("moov".equals(type)) {
                moovStart = pos;
                moovSize = size;
                break;
            }
            if ("mdat".equals(type) && size > data.length - pos) {
                afterMdat = pos + size;
                break;
            }
            if (size > data.length - pos) break;
            pos += (int) size;
        }
        return new long[]{moovStart, moovSize, afterMdat};
    }

    /** Parses MP4 boxes already loaded in memory; returns null without a video track. */
    static Result parseBytes(byte[] data, long totalBytes) {
        if (data == null || data.length < 8) return null;
        int width = 0;
        int height = 0;
        int fps = 0;
        String codec = "";
        boolean hasAudio = false;
        boolean fragmented = false;
        long videoTrackId = -1;
        long videoTimescale = 0;
        long trexDefaultDuration = 0;

        int pos = 0;
        int limit = data.length;
        while (pos + 8 <= limit) {
            Box box = readBox(data, pos, limit);
            if (box == null) break;
            if ("moov".equals(box.type)) {
                int cpos = box.payload;
                while (cpos + 8 <= box.end) {
                    Box child = readBox(data, cpos, box.end);
                    if (child == null) break;
                    if ("mvex".equals(child.type)) {
                        fragmented = true;
                        long trexDur = parseMvex(data, child.payload, child.end, videoTrackId);
                        if (trexDur > 0) trexDefaultDuration = trexDur;
                    } else if ("trak".equals(child.type)) {
                        Track track = parseTrack(data, child.payload, child.end);
                        if ("soun".equals(track.handler)) {
                            hasAudio = true;
                        } else if ("vide".equals(track.handler)) {
                            width = track.stsdWidth > 0 ? track.stsdWidth : track.tkhdWidth;
                            height = track.stsdHeight > 0 ? track.stsdHeight : track.tkhdHeight;
                            fps = track.sttsFps;
                            codec = track.codec;
                            videoTrackId = track.trackId;
                            videoTimescale = track.timescale;
                        }
                    }
                    cpos = child.end;
                }
            } else if ("moof".equals(box.type) && fps <= 0 && videoTimescale > 0) {
                long sampleDur = parseMoofSampleDuration(data, box.payload, box.end, videoTrackId, trexDefaultDuration);
                if (sampleDur > 0) fps = roundedFps(videoTimescale, sampleDur);
            }
            pos = box.end;
        }
        if (width <= 0 && height <= 0 && fps <= 0 && codec.isEmpty()) return null;
        return new Result(width, height, fps, Math.max(0, totalBytes), codec, hasAudio, fragmented);
    }

    private static long parseMvex(byte[] data, int start, int end, long videoTrackId) {
        int pos = start;
        while (pos + 8 <= end) {
            Box box = readBox(data, pos, end);
            if (box == null) break;
            if ("trex".equals(box.type) && box.payload + 16 <= box.end) {
                long trackId = u32(data, box.payload + 4);
                long dur = u32(data, box.payload + 12);
                if (dur > 0 && (videoTrackId < 0 || trackId == videoTrackId)) return dur;
            }
            pos = box.end;
        }
        return 0;
    }

    private static long parseMoofSampleDuration(byte[] data, int start, int end, long videoTrackId, long trexDuration) {
        int pos = start;
        while (pos + 8 <= end) {
            Box box = readBox(data, pos, end);
            if (box == null) break;
            if ("traf".equals(box.type)) {
                long trackId = -1;
                long tfhdDuration = 0;
                long trunDuration = 0;
                int tpos = box.payload;
                while (tpos + 8 <= box.end) {
                    Box child = readBox(data, tpos, box.end);
                    if (child == null) break;
                    if ("tfhd".equals(child.type) && child.payload + 8 <= child.end) {
                        int flags = (int) (u32(data, child.payload) & 0xFFFFFFL);
                        trackId = u32(data, child.payload + 4);
                        int off = child.payload + 8;
                        if ((flags & 0x01) != 0) off += 8;
                        if ((flags & 0x02) != 0) off += 4;
                        if ((flags & 0x08) != 0 && off + 4 <= child.end) tfhdDuration = u32(data, off);
                    } else if ("trun".equals(child.type) && child.payload + 8 <= child.end) {
                        int flags = (int) (u32(data, child.payload) & 0xFFFFFFL);
                        long sampleCount = u32(data, child.payload + 4);
                        int off = child.payload + 8;
                        if ((flags & 0x01) != 0) off += 4;
                        if ((flags & 0x04) != 0) off += 4;
                        if ((flags & 0x100) != 0 && sampleCount > 0 && off + 4 <= child.end) trunDuration = u32(data, off);
                    }
                    tpos = child.end;
                }
                if (videoTrackId < 0 || trackId < 0 || trackId == videoTrackId) {
                    if (trunDuration > 0) return trunDuration;
                    if (tfhdDuration > 0) return tfhdDuration;
                    if (trexDuration > 0) return trexDuration;
                }
            }
            pos = box.end;
        }
        return 0;
    }

    private static Track parseTrack(byte[] data, int start, int end) {
        Track track = new Track();
        int pos = start;
        while (pos + 8 <= end) {
            Box box = readBox(data, pos, end);
            if (box == null) break;
            if ("tkhd".equals(box.type) && box.payload + 4 <= box.end) {
                int ver = data[box.payload] & 0xFF;
                int idOff = 12;
                if (ver == 1 && box.payload + 24 <= box.end) idOff = 20;
                if (box.payload + idOff + 4 <= box.end) track.trackId = u32(data, box.payload + idOff);
                int dimOff = ver == 1 ? 88 : 76;
                if (box.payload + dimOff + 8 <= box.end) {
                    track.tkhdWidth = u16(data, box.payload + dimOff);
                    track.tkhdHeight = u16(data, box.payload + dimOff + 4);
                }
            } else if ("mdia".equals(box.type)) {
                parseMdia(data, box.payload, box.end, track);
            }
            pos = box.end;
        }
        return track;
    }

    private static void parseMdia(byte[] data, int start, int end, Track track) {
        int pos = start;
        while (pos + 8 <= end) {
            Box box = readBox(data, pos, end);
            if (box == null) break;
            if ("hdlr".equals(box.type) && box.payload + 12 <= box.end) {
                track.handler = ascii(data, box.payload + 8, 4);
            } else if ("mdhd".equals(box.type) && box.payload + 20 <= box.end) {
                int ver = data[box.payload] & 0xFF;
                int tsOff = ver == 1 ? 20 : 12;
                if (box.payload + tsOff + 4 <= box.end) track.timescale = u32(data, box.payload + tsOff);
            } else if ("minf".equals(box.type)) {
                parseMinf(data, box.payload, box.end, track);
            }
            pos = box.end;
        }
        if (track.timescale > 0 && track.sttsSamples > 0 && track.sttsDelta > 0) {
            track.sttsFps = roundedFps(track.timescale * (double) track.sttsSamples, track.sttsDelta);
        }
    }

    private static void parseMinf(byte[] data, int start, int end, Track track) {
        int pos = start;
        while (pos + 8 <= end) {
            Box box = readBox(data, pos, end);
            if (box == null) break;
            if ("stbl".equals(box.type)) {
                int spos = box.payload;
                while (spos + 8 <= box.end) {
                    Box child = readBox(data, spos, box.end);
                    if (child == null) break;
                    if ("stsd".equals(child.type) && child.payload + 16 <= child.end) {
                        long entryCount = u32(data, child.payload + 4);
                        if (entryCount >= 1) {
                            int entry = child.payload + 8;
                            long entrySize = u32(data, entry);
                            if (entrySize >= 16 && entry + entrySize <= child.end) {
                                track.codec = ascii(data, entry + 4, 4);
                                if (entry + 36 <= entry + entrySize) {
                                    track.stsdWidth = u16(data, entry + 32);
                                    track.stsdHeight = u16(data, entry + 34);
                                }
                            }
                        }
                    } else if ("stts".equals(child.type) && child.payload + 8 <= child.end) {
                        long entryCount = Math.min(u32(data, child.payload + 4), 4096L);
                        int epos = child.payload + 8;
                        for (int i = 0; i < entryCount && epos + 8 <= child.end; i++) {
                            long count = u32(data, epos);
                            long delta = u32(data, epos + 4);
                            track.sttsSamples += count;
                            track.sttsDelta += count * delta;
                            epos += 8;
                        }
                    }
                    spos = child.end;
                }
            }
            pos = box.end;
        }
    }

    private static int roundedFps(double numerator, long denominator) {
        if (denominator <= 0 || numerator <= 0) return 0;
        long rounded = Math.round(numerator / denominator);
        return rounded >= 1 && rounded <= 240 ? (int) rounded : 0;
    }

    private static Fetch fetch(String address, long start, long end, int maxRead) throws IOException {
        String current = address;
        for (int hop = 0; hop <= 5; hop++) {
            if (!DownloadFormat.webUrl(current)) return null;
            HttpURLConnection connection = (HttpURLConnection) new URL(current).openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(4_000);
                connection.setReadTimeout(4_000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                connection.setRequestProperty("Range", "bytes=" + start + "-" + end);
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_PARTIAL || status == HttpURLConnection.HTTP_OK) {
                    long total = parseTotalBytes(connection, status);
                    byte[] body = readAtMost(connection.getInputStream(),
                            status == HttpURLConnection.HTTP_OK ? Math.max(maxRead, TAIL_CHUNK * 2) : maxRead);
                    return new Fetch(body, total);
                }
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return null;
                String location = connection.getHeaderField("Location");
                if (location == null) return null;
                current = new URL(new URL(current), location).toExternalForm();
            } finally {
                connection.disconnect();
            }
        }
        return null;
    }

    private static long parseTotalBytes(HttpURLConnection connection, int status) {
        String contentRange = connection.getHeaderField("Content-Range");
        if (contentRange != null) {
            int slash = contentRange.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < contentRange.length()) {
                String tail = contentRange.substring(slash + 1).trim();
                if (!"*".equals(tail)) {
                    try {
                        long total = Long.parseLong(tail);
                        if (total > 0) return total;
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
        if (status == HttpURLConnection.HTTP_OK) {
            long len = connection.getContentLengthLong();
            if (len > 0) return len;
        }
        return 0;
    }

    private static byte[] readAtMost(InputStream input, int limit) throws IOException {
        try (InputStream stream = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, HEAD_CHUNK));
            byte[] buf = new byte[8192];
            int remaining = limit;
            while (remaining > 0) {
                int read = stream.read(buf, 0, Math.min(buf.length, remaining));
                if (read < 0) break;
                out.write(buf, 0, read);
                remaining -= read;
            }
            return out.toByteArray();
        }
    }

    private static Box readBox(byte[] data, int pos, int limit) {
        if (pos + 8 > limit) return null;
        long size = u32(data, pos);
        int hdr = 8;
        if (size == 1) {
            if (pos + 16 > limit) return null;
            size = u64(data, pos + 8);
            hdr = 16;
        } else if (size == 0) {
            size = limit - pos;
        }
        if (size < hdr || pos + size > limit) return null;
        return new Box(ascii(data, pos + 4, 4), pos + hdr, (int) (pos + size));
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24) | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8) | (b[off + 3] & 0xFFL);
    }

    private static long u64(byte[] b, int off) {
        long high = u32(b, off);
        long low = u32(b, off + 4);
        long value = (high << 32) | low;
        return value < 0 ? 0 : value;
    }

    private static String ascii(byte[] b, int off, int len) {
        return new String(b, off, len, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
    }

    private static final class Fetch {
        final byte[] bytes;
        final long totalBytes;

        Fetch(byte[] bytes, long totalBytes) {
            this.bytes = bytes;
            this.totalBytes = totalBytes;
        }
    }

    private static final class Box {
        final String type;
        final int payload;
        final int end;

        Box(String type, int payload, int end) {
            this.type = type;
            this.payload = payload;
            this.end = end;
        }
    }

    private static final class Track {
        long trackId = -1;
        String handler = "";
        String codec = "";
        int tkhdWidth;
        int tkhdHeight;
        int stsdWidth;
        int stsdHeight;
        long timescale;
        long sttsSamples;
        long sttsDelta;
        int sttsFps;
    }
}
