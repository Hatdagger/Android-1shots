package com.lrcmaker.app;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Turns any song Android can play into what the listener needs: one channel, 16,000 samples a second. */
public class Decoder {
    public static final int RATE = 16000;

    public interface Stop { boolean stopped(); }

    public static float[] decode(String path, Stop stop) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(path);
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount() && f == null; i++) {
                MediaFormat t = ex.getTrackFormat(i);
                String mime = t.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { ex.selectTrack(i); f = t; }
            }
            if (f == null) throw new IOException("no sound in this file");
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            codec.configure(f, null, null, 0);
            codec.start();
            int channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            boolean floats = false, inDone = false;
            Resampler rs = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            float[] mono = new float[8192];
            long quietSince = System.currentTimeMillis();
            while (true) {
                if (stop.stopped()) throw new IOException("stopped");
                if (!inDone) {
                    int i = codec.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        ByteBuffer b = codec.getInputBuffer(i);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 5000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat nf = codec.getOutputFormat();
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    floats = nf.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT;
                } else if (o >= 0) {
                    quietSince = System.currentTimeMillis();
                    ByteBuffer b = codec.getOutputBuffer(o);
                    if (b != null && info.size > 0) {
                        b.position(info.offset);
                        b.limit(info.offset + info.size);
                        b.order(ByteOrder.nativeOrder());
                        int frames = info.size / (channels * (floats ? 4 : 2));
                        if (mono.length < frames) mono = new float[frames];
                        for (int k = 0; k < frames; k++) {
                            float v = 0;
                            for (int c = 0; c < channels; c++) v += floats ? b.getFloat() : b.getShort() / 32768f;
                            mono[k] = v / channels;
                        }
                        if (rs == null) rs = new Resampler(rate, RATE);
                        rs.add(mono, frames);
                    }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                } else if (System.currentTimeMillis() - quietSince > 20000) throw new IOException("Android stopped reading this file");
            }
            if (rs == null) throw new IOException("no sound in this file");
            return rs.finish();
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException("Android can't read this file");
        } finally {
            if (codec != null) try { codec.release(); } catch (Exception ignored) { }
            ex.release();
        }
    }

    /** Changes the sample rate with a windowed-sinc filter, so high sounds don't fold back as noise. */
    static class Resampler {
        private static final int PHASES = 256, ZEROS = 10;
        private final double step;
        private final int half;
        private final float[][] taps = new float[PHASES + 1][];
        private float[] hist;             // the input still needed
        private int have;
        private long base;                // input index of hist[0]
        private long made;
        private float[] out = new float[RATE * 240];

        Resampler(int from, int to) {
            step = from / (double) to;
            double cut = Math.min(1, to / (double) from) * 0.95;
            half = (int) Math.ceil(ZEROS / cut);
            for (int p = 0; p <= PHASES; p++) {
                float[] t = new float[2 * half];
                double sum = 0;
                for (int k = 0; k < t.length; k++) {
                    double x = k - half + 1 - p / (double) PHASES, a = Math.PI * x * cut;
                    double w = Math.abs(x) >= half ? 0 : 0.5 + 0.5 * Math.cos(Math.PI * x / half);
                    double v = (Math.abs(a) < 1e-9 ? 1 : Math.sin(a) / a) * w;
                    t[k] = (float) v;
                    sum += v;
                }
                for (int k = 0; k < t.length; k++) t[k] /= sum;
                taps[p] = t;
            }
            hist = new float[65536];
            have = half;                  // silence before the first sample
            base = -half;
        }

        void add(float[] x, int n) {
            if (have + n > hist.length) hist = Arrays.copyOf(hist, Math.max(hist.length * 2, have + n));
            System.arraycopy(x, 0, hist, have, n);
            have += n;
            run();
        }

        private void run() {
            while (true) {
                double at = made * step;
                long i = (long) Math.floor(at);
                int s = (int) (i - half + 1 - base);
                if (s + 2 * half > have) break;
                float[] t = taps[(int) Math.round((at - i) * PHASES)];
                float v = 0;
                for (int k = 0; k < t.length; k++) v += t[k] * hist[s + k];
                if (made == out.length) out = Arrays.copyOf(out, out.length + RATE * 120);
                out[(int) made++] = v;
            }
            int drop = (int) Math.min(have, (long) Math.floor(made * step) - half + 1 - base);
            if (drop > 0) {
                System.arraycopy(hist, drop, hist, 0, have - drop);
                have -= drop;
                base += drop;
            }
        }

        float[] finish() {
            add(new float[half], half);
            return Arrays.copyOf(out, (int) made);
        }
    }
}
