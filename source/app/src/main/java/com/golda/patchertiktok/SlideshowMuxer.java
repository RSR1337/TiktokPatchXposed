package com.golda.patchertiktok;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Movie;
import android.graphics.Paint;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.os.Bundle;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Encodes selected carousel/story photos together with the post's audio into an MP4 slideshow
 * using Android's MediaCodec, MediaExtractor and MediaMuxer without external libraries.
 */
final class SlideshowMuxer {
    private static final String VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final String AUDIO_MIME = MediaFormat.MIMETYPE_AUDIO_AAC;
    private static final int STATIC_FPS = 4;
    private static final int ANIMATED_FPS = 12;
    private static final long MIN_PHOTO_MS = 500L;
    private static final long DEFAULT_PHOTO_MS = 3_000L;
    private static final long MAX_VIDEO_MS = 5 * 60_000L;
    private static final long CODEC_TIMEOUT_US = 10_000L;
    private static final int MAX_SHORT_SIDE = 1080;
    private static final int MAX_LONG_SIDE = 1920;

    private SlideshowMuxer() { }

    static final class Result {
        final int width;
        final int height;
        final long durationMs;

        Result(int width, int height, long durationMs) {
            this.width = width;
            this.height = height;
            this.durationMs = durationMs;
        }
    }

    /** Computes an even, encoder-friendly output resolution preserving the primary image aspect ratio. */
    static int[] targetDimensions(int sourceWidth, int sourceHeight, int maxShort, int maxLong) {
        if (sourceWidth <= 0 || sourceHeight <= 0) return new int[]{1080, 1920};
        boolean portrait = sourceHeight >= sourceWidth;
        double limitW = portrait ? maxShort : maxLong;
        double limitH = portrait ? maxLong : maxShort;
        double scale = Math.min(1.0, Math.min(limitW / sourceWidth, limitH / sourceHeight));
        int w = roundMultiple((int) Math.round(sourceWidth * scale), 8);
        int h = roundMultiple((int) Math.round(sourceHeight * scale), 8);
        return new int[]{Math.max(64, w), Math.max(64, h)};
    }

    private static int roundMultiple(int value, int step) {
        return Math.max(step, ((value + step / 2) / step) * step);
    }

    /** Total slideshow length in milliseconds, matching audio duration when known. */
    static long totalDurationMs(int photoCount, long audioDurationMs) {
        return totalDurationMs(photoCount, audioDurationMs, 0);
    }

    /** Total slideshow length in ms; positive {@code secondsPerPhoto} sets fixed timing per slide. */
    static long totalDurationMs(int photoCount, long audioDurationMs, int secondsPerPhoto) {
        if (photoCount <= 0) return 0L;
        if (secondsPerPhoto > 0) {
            long requested = (long) photoCount * secondsPerPhoto * 1_000L;
            return Math.min(MAX_VIDEO_MS, Math.max(requested, photoCount * MIN_PHOTO_MS));
        }
        if (audioDurationMs > 0) {
            long capped = Math.min(audioDurationMs, MAX_VIDEO_MS);
            return Math.min(MAX_VIDEO_MS, Math.max(capped, photoCount * MIN_PHOTO_MS));
        }
        return Math.min(MAX_VIDEO_MS, Math.max(5_000L, photoCount * DEFAULT_PHOTO_MS));
    }

    /** End timestamps in microseconds for each slide, monotonically distributed across {@code totalDurationMs}. */
    static long[] slideEndTimesUs(int photoCount, long totalDurationMs) {
        long[] ends = new long[photoCount];
        long totalUs = Math.max(0L, totalDurationMs) * 1_000L;
        for (int i = 0; i < photoCount; i++) {
            ends[i] = Math.round((double) (i + 1) * totalUs / photoCount);
        }
        return ends;
    }

    /** Converts ARGB_8888 pixels to BT.601 studio-range planar YUV420 buffers. */
    static void rgbToYuv420(int[] argb, int width, int height, byte[] yOut, byte[] uOut, byte[] vOut) {
        int uvWidth = width / 2;
        for (int row = 0; row < height; row++) {
            int rowOffset = row * width;
            int uvRowOffset = (row >> 1) * uvWidth;
            for (int col = 0; col < width; col++) {
                int pixel = argb[rowOffset + col];
                int r = (pixel >> 16) & 0xFF;
                int g = (pixel >> 8) & 0xFF;
                int b = pixel & 0xFF;
                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yOut[rowOffset + col] = (byte) clampByte(y);
                if ((row & 1) == 0 && (col & 1) == 0) {
                    int rSum = r, gSum = g, bSum = b;
                    int count = 1;
                    if (col + 1 < width) {
                        int p1 = argb[rowOffset + col + 1];
                        rSum += (p1 >> 16) & 0xFF;
                        gSum += (p1 >> 8) & 0xFF;
                        bSum += p1 & 0xFF;
                        count++;
                    }
                    if (row + 1 < height) {
                        int nextRow = rowOffset + width;
                        int p2 = argb[nextRow + col];
                        rSum += (p2 >> 16) & 0xFF;
                        gSum += (p2 >> 8) & 0xFF;
                        bSum += p2 & 0xFF;
                        count++;
                        if (col + 1 < width) {
                            int p3 = argb[nextRow + col + 1];
                            rSum += (p3 >> 16) & 0xFF;
                            gSum += (p3 >> 8) & 0xFF;
                            bSum += p3 & 0xFF;
                            count++;
                        }
                    }
                    int rAvg = rSum / count;
                    int gAvg = gSum / count;
                    int bAvg = bSum / count;
                    int u = ((-38 * rAvg - 74 * gAvg + 112 * bAvg + 128) >> 8) + 128;
                    int v = ((112 * rAvg - 94 * gAvg - 18 * bAvg + 128) >> 8) + 128;
                    int uvIndex = uvRowOffset + (col >> 1);
                    uOut[uvIndex] = (byte) clampByte(u);
                    vOut[uvIndex] = (byte) clampByte(v);
                }
            }
        }
    }

    private static int clampByte(int value) {
        return value < 0 ? 0 : Math.min(255, value);
    }

    /**
     * Downloads {@code photos} and {@code audio} into temporary cache files, merges them into an MP4
     * slideshow, and saves the result to storage.
     */
    static boolean downloadAndSave(Context context, List<DownloadModels.Item> photos, DownloadModels.Item audio,
            long hintedAudioMs, DownloadName.Info info, String batch, long now) {
        return downloadAndSave(context, photos, audio, hintedAudioMs, 0, info, batch, now, null).ok;
    }

    static MediaDownload.SaveResult downloadAndSave(Context context, List<DownloadModels.Item> photos,
            DownloadModels.Item audio, long hintedAudioMs, int secondsPerPhoto, DownloadName.Info info,
            String batch, long now, DownloadNotice.Session notice) {
        if (context == null || photos == null || photos.isEmpty()) {
            return new MediaDownload.SaveResult(false, null, null, false);
        }
        AtomicBoolean cancel = notice == null ? null : notice.cancelled;
        File workDir = new File(context.getCacheDir(), "tpx_slideshow_" + batch);
        if (!workDir.isDirectory() && !workDir.mkdirs()) {
            return new MediaDownload.SaveResult(false, null, null, false);
        }
        try {
            List<File> photoFiles = new ArrayList<>(photos.size());
            for (int i = 0; i < photos.size(); i++) {
                checkCancelled(cancel);
                if (notice != null) {
                    int pct = Math.round((i * 40f) / photos.size());
                    notice.progress(pct, String.format(Locale.ROOT, "%d / %d", i + 1, photos.size()));
                }
                File photoFile = new File(workDir, "img_" + i);
                if (MediaDownload.fetchToFile(photos.get(i), photoFile, null, cancel) == null) {
                    return new MediaDownload.SaveResult(false, null, null, cancel != null && cancel.get());
                }
                photoFiles.add(photoFile);
            }
            File audioFile = null;
            if (audio != null) {
                checkCancelled(cancel);
                if (notice != null) notice.progress(42, I18n.get(I18n.S.DL_AUDIO));
                audioFile = new File(workDir, "audio");
                if (MediaDownload.fetchToFile(audio, audioFile, null, cancel) == null) audioFile = null;
            }
            checkCancelled(cancel);
            File outMp4 = new File(workDir, "slideshow.mp4");
            Result result = merge(workDir, photoFiles, audioFile, hintedAudioMs, secondsPerPhoto, outMp4, notice, cancel);
            checkCancelled(cancel);
            if (notice != null) notice.progress(95, "95%");
            String quality = DownloadFormat.resolution(result.width, result.height);
            return MediaDownload.saveFileWithResult(context, outMp4, DownloadFormat.Kind.VIDEO, "video/mp4", "mp4",
                    quality, info, batch, 1, 1, now, null, cancel);
        } catch (MediaDownload.CancelledException cancelled) {
            return new MediaDownload.SaveResult(false, null, null, true);
        } catch (Throwable error) {
            RuntimeLog.log("slideshow merge failed: " + error);
            return new MediaDownload.SaveResult(false, null, null, cancel != null && cancel.get());
        } finally {
            deleteTree(workDir);
        }
    }

    static Result merge(File workDir, List<File> imageFiles, File audioFile, long hintedAudioMs, File outMp4)
            throws IOException {
        return merge(workDir, imageFiles, audioFile, hintedAudioMs, 0, outMp4, null, null);
    }

    static Result merge(File workDir, List<File> imageFiles, File audioFile, long hintedAudioMs,
            int secondsPerPhoto, File outMp4, DownloadNotice.Session notice, AtomicBoolean cancel) throws IOException {
        if (imageFiles == null || imageFiles.isEmpty()) throw new IOException("No images to merge");
        int[] baseBounds = firstValidBounds(imageFiles);
        if (baseBounds == null) throw new IOException("Unreadable images");

        PreparedAudio preparedAudio = audioFile != null && audioFile.isFile()
                ? prepareAudio(workDir, audioFile, hintedAudioMs, cancel)
                : null;
        long audioDurationMs = preparedAudio != null ? preparedAudio.durationMs : Math.max(0L, hintedAudioMs);
        long totalMs = totalDurationMs(imageFiles.size(), audioDurationMs, secondsPerPhoto);
        long[] slideEndsUs = slideEndTimesUs(imageFiles.size(), totalMs);

        int[] size = targetDimensions(baseBounds[0], baseBounds[1], MAX_SHORT_SIDE, MAX_LONG_SIDE);
        try {
            encodeAndMux(imageFiles, slideEndsUs, preparedAudio, size[0], size[1], outMp4, notice, cancel);
            return new Result(size[0], size[1], totalMs);
        } catch (MediaDownload.CancelledException cancelled) {
            throw cancelled;
        } catch (Throwable firstError) {
            // Fall back to 720p if the device encoder rejects 1080p configuration.
            int[] fallback = targetDimensions(baseBounds[0], baseBounds[1], 720, 1280);
            if (fallback[0] == size[0] && fallback[1] == size[1]) {
                if (firstError instanceof IOException) throw (IOException) firstError;
                throw new IOException(firstError);
            }
            outMp4.delete();
            encodeAndMux(imageFiles, slideEndsUs, preparedAudio, fallback[0], fallback[1], outMp4, notice, cancel);
            return new Result(fallback[0], fallback[1], totalMs);
        }
    }

    /** Extracts or transcodes an audio track from an audio or video file into a standard M4A container. */
    static boolean extractOrConvertToM4a(File inputMedia, File outM4a, AtomicBoolean cancel) {
        if (inputMedia == null || !inputMedia.isFile() || outM4a == null) return false;
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(inputMedia.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) return false;
            MediaFormat format = extractor.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (AUDIO_MIME.equals(mime) && format.containsKey("csd-0")) {
                remuxAudioTrackToM4a(extractor, track, format, outM4a, cancel);
                return outM4a.isFile() && outM4a.length() > 0;
            }
        } catch (MediaDownload.CancelledException cancelled) {
            outM4a.delete();
            return false;
        } catch (Throwable ignored) {
            outM4a.delete();
        } finally {
            extractor.release();
        }
        try {
            transcodeToAac(inputMedia, outM4a, 0L, cancel);
            return outM4a.isFile() && outM4a.length() > 0;
        } catch (Throwable error) {
            outM4a.delete();
            return false;
        }
    }

    private static void remuxAudioTrackToM4a(MediaExtractor extractor, int track, MediaFormat format,
            File outM4a, AtomicBoolean cancel) throws IOException {
        extractor.selectTrack(track);
        MediaMuxer muxer = new MediaMuxer(outM4a.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        boolean started = false;
        try {
            int muxTrack = muxer.addTrack(format);
            muxer.start();
            started = true;
            copyAudioSamples(extractor, muxer, muxTrack, 0L, Long.MAX_VALUE,
                    ByteBuffer.allocate(256 * 1024), new MediaCodec.BufferInfo(), new long[]{23_220L}, cancel);
            muxer.stop();
            started = false;
        } finally {
            releaseMuxer(muxer, started);
        }
    }

    private static void checkCancelled(AtomicBoolean cancel) throws MediaDownload.CancelledException {
        if ((cancel != null && cancel.get()) || Thread.currentThread().isInterrupted()) {
            throw new MediaDownload.CancelledException();
        }
    }

    private static int[] firstValidBounds(List<File> files) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        for (File file : files) {
            opts.outWidth = 0;
            opts.outHeight = 0;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (opts.outWidth > 0 && opts.outHeight > 0) return new int[]{opts.outWidth, opts.outHeight};
        }
        return null;
    }

    private static final class PreparedAudio {
        final File file;
        final int trackIndex;
        final MediaFormat format;
        final long durationMs;

        PreparedAudio(File file, int trackIndex, MediaFormat format, long durationMs) {
            this.file = file;
            this.trackIndex = trackIndex;
            this.format = format;
            this.durationMs = durationMs;
        }
    }

    private static PreparedAudio prepareAudio(File workDir, File audioFile, long hintedAudioMs,
            AtomicBoolean cancel) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(audioFile.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) return null;
            MediaFormat format = extractor.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            long durationMs = formatDurationMs(format, hintedAudioMs);
            if (AUDIO_MIME.equals(mime) && format.containsKey("csd-0")) {
                return new PreparedAudio(audioFile, track, format, durationMs);
            }
        } catch (Throwable error) {
            RuntimeLog.log("slideshow audio probe failed: " + error);
            return null;
        } finally {
            extractor.release();
        }
        File transcoded = new File(workDir, "audio_aac.m4a");
        transcodeToAac(audioFile, transcoded, MAX_VIDEO_MS * 1_000L, cancel);
        MediaExtractor aacExtractor = new MediaExtractor();
        try {
            aacExtractor.setDataSource(transcoded.getAbsolutePath());
            int track = findTrack(aacExtractor, "audio/");
            if (track < 0) return null;
            MediaFormat format = aacExtractor.getTrackFormat(track);
            long durationMs = formatDurationMs(format, hintedAudioMs);
            return new PreparedAudio(transcoded, track, format, durationMs);
        } finally {
            aacExtractor.release();
        }
    }

    private static int findTrack(MediaExtractor extractor, String prefix) {
        int count = extractor.getTrackCount();
        for (int i = 0; i < count; i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static long formatDurationMs(MediaFormat format, long fallbackMs) {
        if (format != null && format.containsKey(MediaFormat.KEY_DURATION)) {
            long us = format.getLong(MediaFormat.KEY_DURATION);
            if (us > 0) return us / 1_000L;
        }
        return Math.max(0L, fallbackMs);
    }

    private static void transcodeToAac(File inputAudio, File outM4a, long maxUs,
            AtomicBoolean cancel) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            extractor.setDataSource(inputAudio.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) throw new IOException("No audio track");
            extractor.selectTrack(track);
            MediaFormat inFormat = extractor.getTrackFormat(track);
            String inMime = inFormat.getString(MediaFormat.KEY_MIME);
            if (inMime == null) throw new IOException("Missing audio MIME");

            decoder = MediaCodec.createDecoderByType(inMime);
            decoder.configure(inFormat, null, null, 0);
            decoder.start();

            MediaCodec.BufferInfo decInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();
            int sampleRate = inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            muxer = new MediaMuxer(outM4a.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxTrack = -1;

            boolean extractorDone = false;
            boolean decoderDone = false;
            boolean encoderEosQueued = false;
            boolean encoderDone = false;
            byte[] pendingPcm = null;
            int pendingOffset = 0;
            long pendingPts = 0;

            while (!encoderDone) {
                checkCancelled(cancel);
                if (!extractorDone) {
                    int inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer buf = decoder.getInputBuffer(inIdx);
                        int size = buf == null ? -1 : extractor.readSampleData(buf, 0);
                        long pts = extractor.getSampleTime();
                        if (size < 0 || (maxUs > 0 && pts > maxUs)) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            extractorDone = true;
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, Math.max(0L, pts), 0);
                            extractor.advance();
                        }
                    }
                }

                if (pendingPcm == null && !decoderDone) {
                    int outIdx = decoder.dequeueOutputBuffer(decInfo, CODEC_TIMEOUT_US);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat pcmFormat = decoder.getOutputFormat();
                        if (pcmFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = pcmFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        }
                        if (pcmFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = pcmFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        }
                    } else if (outIdx >= 0) {
                        if (encoder == null && decInfo.size > 0) {
                            encoder = startAacEncoder(sampleRate, channels);
                        }
                        ByteBuffer outBuf = decoder.getOutputBuffer(outIdx);
                        if (outBuf != null && decInfo.size > 0) {
                            pendingPcm = new byte[decInfo.size];
                            outBuf.position(decInfo.offset);
                            outBuf.limit(decInfo.offset + decInfo.size);
                            outBuf.get(pendingPcm);
                            pendingOffset = 0;
                            pendingPts = decInfo.presentationTimeUs;
                        }
                        decoder.releaseOutputBuffer(outIdx, false);
                        if ((decInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true;
                        }
                    }
                }

                if (encoder == null && decoderDone) {
                    throw new IOException("Audio decoded no samples");
                }
                if (encoder == null) continue;

                if (pendingPcm != null || (decoderDone && !encoderEosQueued)) {
                    int encInIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (encInIdx >= 0) {
                        ByteBuffer encIn = encoder.getInputBuffer(encInIdx);
                        if (pendingPcm != null && encIn != null) {
                            int chunk = Math.min(encIn.remaining(), pendingPcm.length - pendingOffset);
                            encIn.put(pendingPcm, pendingOffset, chunk);
                            encoder.queueInputBuffer(encInIdx, 0, chunk, pendingPts, 0);
                            pendingOffset += chunk;
                            if (pendingOffset >= pendingPcm.length) {
                                pendingPcm = null;
                            } else {
                                long bytesPerSec = (long) sampleRate * channels * 2L;
                                if (bytesPerSec > 0) pendingPts += (chunk * 1_000_000L) / bytesPerSec;
                            }
                        } else if (decoderDone && !encoderEosQueued) {
                            encoder.queueInputBuffer(encInIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            encoderEosQueued = true;
                        }
                    }
                }

                int encOutIdx = encoder.dequeueOutputBuffer(encInfo, CODEC_TIMEOUT_US);
                if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxTrack = muxer.addTrack(encoder.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (encOutIdx >= 0) {
                    ByteBuffer encOut = encoder.getOutputBuffer(encOutIdx);
                    if (encOut != null && (encInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            && encInfo.size > 0 && muxerStarted) {
                        encOut.position(encInfo.offset);
                        encOut.limit(encInfo.offset + encInfo.size);
                        muxer.writeSampleData(muxTrack, encOut, encInfo);
                    }
                    encoder.releaseOutputBuffer(encOutIdx, false);
                    if ((encInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encoderDone = true;
                    }
                }
            }
            if (!muxerStarted) throw new IOException("AAC muxer did not start");
            muxer.stop();
            muxerStarted = false;
        } finally {
            extractor.release();
            releaseCodec(decoder);
            releaseCodec(encoder);
            releaseMuxer(muxer, muxerStarted);
        }
    }

    private static MediaCodec startAacEncoder(int sampleRate, int channels) throws IOException {
        MediaFormat format = MediaFormat.createAudioFormat(AUDIO_MIME, sampleRate, Math.max(1, Math.min(2, channels)));
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024);
        MediaCodec encoder = MediaCodec.createEncoderByType(AUDIO_MIME);
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoder.start();
        return encoder;
    }

    private static void encodeAndMux(List<File> imageFiles, long[] slideEndsUs, PreparedAudio audio,
            int width, int height, File outMp4, DownloadNotice.Session notice, AtomicBoolean cancel)
            throws IOException {
        @SuppressWarnings("deprecation")
        Movie[] movies = new Movie[imageFiles.size()];
        boolean hasAnimated = false;
        for (int i = 0; i < imageFiles.size(); i++) {
            @SuppressWarnings("deprecation")
            Movie movie = Movie.decodeFile(imageFiles.get(i).getAbsolutePath());
            if (movie != null && movie.duration() > 0 && movie.width() > 0 && movie.height() > 0) {
                movies[i] = movie;
                hasAnimated = true;
            }
        }
        int fps = hasAnimated ? ANIMATED_FPS : STATIC_FPS;
        long frameStepUs = 1_000_000L / fps;

        int[] encoderChoice = chooseVideoEncoder();
        String codecName = encoderChoice == null ? null : encoderName(encoderChoice[0]);
        int colorFormat = encoderChoice == null
                ? MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                : encoderChoice[1];

        MediaFormat videoFormat = MediaFormat.createVideoFormat(VIDEO_MIME, width, height);
        videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
        videoFormat.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(width, height) > 1280 ? 4_000_000 : 2_500_000);
        videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        videoFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        Bitmap canvasBitmap = null;
        boolean muxerStarted = false;
        try {
            encoder = codecName != null ? MediaCodec.createByCodecName(codecName) : MediaCodec.createEncoderByType(VIDEO_MIME);
            encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            muxer = new MediaMuxer(outMp4.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] tracks = {-1, -1}; // [videoTrack, audioTrack]
            boolean[] started = {false};

            canvasBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(canvasBitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int[] argb = new int[width * height];
            byte[] yBuf = new byte[width * height];
            byte[] uBuf = new byte[(width * height) / 4];
            byte[] vBuf = new byte[(width * height) / 4];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            long slideStartUs = 0;
            long lastQueuedPts = -1;
            long totalUsTarget = Math.max(1L, slideEndsUs[slideEndsUs.length - 1]);
            for (int i = 0; i < imageFiles.size(); i++) {
                checkCancelled(cancel);
                long slideEndUs = slideEndsUs[i];
                @SuppressWarnings("deprecation")
                Movie movie = movies[i];
                if (movie == null) {
                    renderSlide(imageFiles.get(i), canvas, canvasBitmap, paint, width, height, argb, yBuf, uBuf, vBuf);
                }
                requestSyncFrame(encoder);
                long pts = Math.max(slideStartUs, lastQueuedPts + 1);
                do {
                    checkCancelled(cancel);
                    if (movie != null) {
                        int animTimeMs = (int) (((pts - slideStartUs) / 1_000L) % movie.duration());
                        renderMovieFrame(movie, animTimeMs, canvas, canvasBitmap, width, height, argb, yBuf, uBuf, vBuf);
                    }
                    queueFrame(encoder, yBuf, uBuf, vBuf, width, height, colorFormat, pts);
                    lastQueuedPts = pts;
                    drainVideoEncoder(encoder, muxer, audio, tracks, started, info, false);
                    if (notice != null) {
                        int pct = 45 + Math.min(48, Math.round((pts * 48f) / totalUsTarget));
                        notice.progress(pct, pct + "%");
                    }
                    pts += frameStepUs;
                } while (pts < slideEndUs);
                slideStartUs = slideEndUs;
            }

            // Final end-of-stream frame at exact total duration.
            long totalUs = Math.max(slideEndsUs[slideEndsUs.length - 1], lastQueuedPts + 1);
            queueEndOfStream(encoder, totalUs);
            drainVideoEncoder(encoder, muxer, audio, tracks, started, info, true);
            muxerStarted = started[0];
            if (!muxerStarted) throw new IOException("Video muxer did not start");

            if (audio != null && tracks[1] >= 0) {
                writeAudioTrack(audio, muxer, tracks[1], totalUs, cancel);
            }
            muxer.stop();
            muxerStarted = false;
        } finally {
            if (canvasBitmap != null && !canvasBitmap.isRecycled()) canvasBitmap.recycle();
            releaseCodec(encoder);
            releaseMuxer(muxer, muxerStarted);
        }
    }

    @SuppressWarnings("deprecation")
    private static void renderMovieFrame(Movie movie, int timeMs, Canvas canvas, Bitmap canvasBitmap,
            int targetW, int targetH, int[] argb, byte[] yOut, byte[] uOut, byte[] vOut) {
        movie.setTime(Math.max(0, timeMs));
        canvas.drawColor(Color.BLACK);
        int mw = Math.max(1, movie.width());
        int mh = Math.max(1, movie.height());
        float scale = Math.min((float) targetW / mw, (float) targetH / mh);
        float dx = (targetW - mw * scale) / 2f;
        float dy = (targetH - mh * scale) / 2f;
        canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale);
        movie.draw(canvas, 0f, 0f);
        canvas.restore();
        canvasBitmap.getPixels(argb, 0, targetW, 0, 0, targetW, targetH);
        rgbToYuv420(argb, targetW, targetH, yOut, uOut, vOut);
    }

    private static void renderSlide(File imageFile, Canvas canvas, Bitmap canvasBitmap, Paint paint,
            int targetW, int targetH, int[] argb, byte[] yOut, byte[] uOut, byte[] vOut) throws IOException {
        Bitmap source = decodeScaledBitmap(imageFile, targetW, targetH);
        if (source == null) throw new IOException("Failed to decode image");
        try {
            canvas.drawColor(Color.BLACK);
            float scale = Math.min((float) targetW / source.getWidth(), (float) targetH / source.getHeight());
            float dx = (targetW - source.getWidth() * scale) / 2f;
            float dy = (targetH - source.getHeight() * scale) / 2f;
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            canvas.drawBitmap(source, matrix, paint);
            canvasBitmap.getPixels(argb, 0, targetW, 0, 0, targetW, targetH);
            rgbToYuv420(argb, targetW, targetH, yOut, uOut, vOut);
        } finally {
            source.recycle();
        }
    }

    private static Bitmap decodeScaledBitmap(File file, int reqW, int reqH) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            int sample = 1;
            while ((opts.outWidth / (sample * 2)) >= reqW && (opts.outHeight / (sample * 2)) >= reqH) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (decoded != null) return decoded;
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int w = info.getSize().getWidth();
                    int h = info.getSize().getHeight();
                    if (w > reqW || h > reqH) {
                        float scale = Math.min((float) reqW / w, (float) reqH / h);
                        decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                    }
                });
            } catch (IOException | RuntimeException ignored) { }
        }
        return null;
    }

    private static void requestSyncFrame(MediaCodec encoder) {
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(params);
        } catch (RuntimeException ignored) {
            // Best effort; key-frame interval still enforces sync frames.
        }
    }

    private static void queueFrame(MediaCodec encoder, byte[] y, byte[] u, byte[] v, int width, int height,
            int colorFormat, long ptsUs) {
        while (true) {
            int idx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
            if (idx < 0) continue;
            Image image = null;
            try {
                image = encoder.getInputImage(idx);
            } catch (RuntimeException ignored) { }
            int frameBytes = width * height * 3 / 2;
            if (image != null) {
                try {
                    Image.Plane[] planes = image.getPlanes();
                    writePlane(planes[0], y, width, height);
                    writePlane(planes[1], u, width / 2, height / 2);
                    writePlane(planes[2], v, width / 2, height / 2);
                } finally {
                    image.close();
                }
            } else {
                ByteBuffer buf = encoder.getInputBuffer(idx);
                if (buf != null) {
                    buf.clear();
                    if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
                        buf.put(y);
                        for (int i = 0; i < u.length; i++) {
                            buf.put(u[i]);
                            buf.put(v[i]);
                        }
                    } else {
                        buf.put(y);
                        buf.put(u);
                        buf.put(v);
                    }
                    frameBytes = buf.position();
                }
            }
            encoder.queueInputBuffer(idx, 0, frameBytes, ptsUs, 0);
            return;
        }
    }

    private static void queueEndOfStream(MediaCodec encoder, long ptsUs) {
        while (true) {
            int idx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
            if (idx < 0) continue;
            encoder.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            return;
        }
    }

    private static void writePlane(Image.Plane plane, byte[] src, int width, int height) {
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        if (pixelStride == 1 && rowStride == width) {
            buf.position(0);
            buf.put(src, 0, width * height);
            return;
        }
        for (int row = 0; row < height; row++) {
            int dstRow = row * rowStride;
            int srcRow = row * width;
            if (pixelStride == 1) {
                buf.position(dstRow);
                buf.put(src, srcRow, width);
            } else {
                for (int col = 0; col < width; col++) {
                    buf.put(dstRow + col * pixelStride, src[srcRow + col]);
                }
            }
        }
    }

    private static void drainVideoEncoder(MediaCodec encoder, MediaMuxer muxer, PreparedAudio audio,
            int[] tracks, boolean[] started, MediaCodec.BufferInfo info, boolean waitForEos) {
        while (true) {
            int idx = encoder.dequeueOutputBuffer(info, waitForEos ? CODEC_TIMEOUT_US : 0);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) break;
            } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (started[0]) continue;
                tracks[0] = muxer.addTrack(encoder.getOutputFormat());
                if (audio != null && audio.format != null) {
                    tracks[1] = muxer.addTrack(audio.format);
                }
                muxer.start();
                started[0] = true;
            } else if (idx >= 0) {
                ByteBuffer out = encoder.getOutputBuffer(idx);
                if (out != null && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        && info.size > 0 && started[0]) {
                    out.position(info.offset);
                    out.limit(info.offset + info.size);
                    muxer.writeSampleData(tracks[0], out, info);
                }
                encoder.releaseOutputBuffer(idx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        }
    }

    private static void writeAudioTrack(PreparedAudio audio, MediaMuxer muxer, int audioTrack, long maxUs,
            AtomicBoolean cancel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(256 * 1024);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long loopOffsetUs = 0;
        long[] stepUs = {23_220L};
        while (loopOffsetUs < maxUs) {
            checkCancelled(cancel);
            MediaExtractor extractor = new MediaExtractor();
            long nextOffset;
            try {
                extractor.setDataSource(audio.file.getAbsolutePath());
                extractor.selectTrack(audio.trackIndex);
                nextOffset = copyAudioSamples(extractor, muxer, audioTrack, loopOffsetUs, maxUs, buffer, info, stepUs, cancel);
            } finally {
                extractor.release();
            }
            if (nextOffset <= loopOffsetUs || nextOffset >= maxUs) break;
            loopOffsetUs = nextOffset;
        }
    }

    /** Copies audio samples from {@code extractor} shifted by {@code offsetUs}; returns next offset or -1 if done. */
    private static long copyAudioSamples(MediaExtractor extractor, MediaMuxer muxer, int muxTrack,
            long offsetUs, long maxUs, ByteBuffer buffer, MediaCodec.BufferInfo info,
            long[] stepUs, AtomicBoolean cancel) throws IOException {
        long firstRawPts = -1;
        long prevRawPts = -1;
        long lastEndUs = offsetUs;
        boolean wroteAny = false;
        while (true) {
            checkCancelled(cancel);
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) break;
            long samplePts = extractor.getSampleTime();
            if (samplePts < 0) {
                extractor.advance();
                continue;
            }
            if (firstRawPts < 0) firstRawPts = samplePts;
            long pts = offsetUs + Math.max(0L, samplePts - firstRawPts);
            if (pts > maxUs) return -1L;
            if (prevRawPts >= 0 && samplePts > prevRawPts) {
                stepUs[0] = Math.min(100_000L, Math.max(5_000L, samplePts - prevRawPts));
            }
            prevRawPts = samplePts;
            lastEndUs = pts + stepUs[0];
            info.set(0, size, pts, audioSyncSample(extractor.getSampleFlags()) ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            buffer.position(0);
            buffer.limit(size);
            muxer.writeSampleData(muxTrack, buffer, info);
            wroteAny = true;
            extractor.advance();
        }
        return wroteAny ? lastEndUs : -1L;
    }

    // Extractor encryption and partial-frame flags would mean codec config and end of stream to the muxer.
    static boolean audioSyncSample(int flags) throws IOException {
        if ((flags & (MediaExtractor.SAMPLE_FLAG_ENCRYPTED | MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)) != 0) {
            throw new IOException("Cannot mux encrypted or incomplete audio samples");
        }
        return (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
    }

    private static int[] chooseVideoEncoder() {
        MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        int fallbackIndex = -1;
        int fallbackColor = 0;
        for (int i = 0; i < infos.length; i++) {
            MediaCodecInfo info = infos[i];
            if (!info.isEncoder() || !supportsType(info, VIDEO_MIME)) continue;
            int color = pickColorFormat(info.getCapabilitiesForType(VIDEO_MIME));
            if (color == 0) continue;
            if (!isSoftwareOnly(info)) return new int[]{i, color};
            if (fallbackIndex < 0) {
                fallbackIndex = i;
                fallbackColor = color;
            }
        }
        return fallbackIndex >= 0 ? new int[]{fallbackIndex, fallbackColor} : null;
    }

    private static String encoderName(int index) {
        return new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()[index].getName();
    }

    private static boolean supportsType(MediaCodecInfo info, String mime) {
        for (String type : info.getSupportedTypes()) {
            if (mime.equalsIgnoreCase(type)) return true;
        }
        return false;
    }

    private static boolean isSoftwareOnly(MediaCodecInfo info) {
        String name = info.getName().toLowerCase(java.util.Locale.ROOT);
        return name.startsWith("omx.google.") || name.startsWith("c2.android.");
    }

    private static int pickColorFormat(MediaCodecInfo.CodecCapabilities caps) {
        int fallback = 0;
        for (int fmt : caps.colorFormats) {
            if (fmt == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) return fmt;
            if (fmt == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) fallback = fmt;
            else if (fallback == 0 && fmt == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) fallback = fmt;
        }
        return fallback;
    }

    private static void releaseCodec(MediaCodec codec) {
        if (codec == null) return;
        try { codec.stop(); } catch (RuntimeException ignored) { }
        try { codec.release(); } catch (RuntimeException ignored) { }
    }

    private static void releaseMuxer(MediaMuxer muxer, boolean started) {
        if (muxer == null) return;
        if (started) {
            try { muxer.stop(); } catch (RuntimeException ignored) { }
        }
        try { muxer.release(); } catch (RuntimeException ignored) { }
    }

    static void deleteTree(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
}
