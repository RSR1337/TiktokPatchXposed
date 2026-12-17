package com.golda.patchertiktok;

import android.graphics.Bitmap;

import com.bumptech.glide.gifdecoder.GifDecoder;
import com.bumptech.glide.gifdecoder.GifHeader;
import com.bumptech.glide.gifdecoder.GifHeaderParser;
import com.bumptech.glide.gifdecoder.StandardGifDecoder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** Advances GIF frames on the encoder timeline, independent of wall-clock playback. */
final class GifSlide implements AutoCloseable {
    private static final GifDecoder.BitmapProvider BUFFERS = new GifDecoder.BitmapProvider() {
        @Override public Bitmap obtain(int width, int height, Bitmap.Config config) {
            return Bitmap.createBitmap(width, height, config);
        }
        @Override public void release(Bitmap bitmap) { bitmap.recycle(); }
        @Override public byte[] obtainByteArray(int size) { return new byte[size]; }
        @Override public void release(byte[] array) { }
        @Override public int[] obtainIntArray(int size) { return new int[size]; }
        @Override public void release(int[] array) { }
    };

    private final StandardGifDecoder decoder;
    private Bitmap frame;
    private long nextMs;

    private GifSlide(StandardGifDecoder decoder) {
        this.decoder = decoder;
    }

    static boolean isGif(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            return input.read() == 'G' && input.read() == 'I' && input.read() == 'F';
        }
    }

    /** Sample frames at the output resolution instead of turning large animations into stills. */
    static GifSlide open(File file, int targetWidth, int targetHeight) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            FileChannel channel = input.getChannel();
            if (channel.size() < 13 || channel.size() > Integer.MAX_VALUE) return null;
            ByteBuffer data = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
            GifHeader header = new GifHeaderParser().setData(data).parseHeader();
            int width = header.getWidth(), height = header.getHeight();
            if (header.getStatus() != GifDecoder.STATUS_OK || header.getNumFrames() < 2
                    || width <= 0 || height <= 0) return null;
            int sample = sampleSize(width, height, targetWidth, targetHeight);
            // Glide still needs one index per original pixel, plus sampled ARGB working buffers.
            long bytes = (long) width * height + 12L * (width / sample) * (height / sample);
            if (bytes > Runtime.getRuntime().maxMemory() / 2 || (long) width * height > Integer.MAX_VALUE) return null;
            return new GifSlide(new StandardGifDecoder(BUFFERS, header, data, sample));
        }
    }

    static int sampleSize(int width, int height, int targetWidth, int targetHeight) {
        int ratio = Math.max(width / targetWidth, height / targetHeight);
        return Integer.highestOneBit(Math.max(1, Math.min(ratio, Math.min(width, height))));
    }

    /** Decode intermediate frames too, since their disposal affects the next image. */
    boolean advanceTo(long elapsedMs) throws IOException {
        if (elapsedMs < nextMs) return false;
        while (elapsedMs >= nextMs) {
            if (frame != null) frame.recycle();
            decoder.advance();
            frame = decoder.getNextFrame();
            if (frame == null) throw new IOException("Cannot decode slideshow GIF frame");
            nextMs += Math.max(1, decoder.getNextDelay());
        }
        return true;
    }

    Bitmap frame() { return frame; }

    @Override public void close() {
        if (frame != null) frame.recycle();
        decoder.clear();
    }
}
