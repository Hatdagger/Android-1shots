package com.lrcmaker.app;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** The part that listens: whisper.cpp running on this device. Nothing is sent anywhere. */
public class Ears {
    public interface Percent { void onPercent(int pct); }

    private static final long WORD_BASE = 150, WORD_LETTER = 70, MAX_WORD = 900;

    private static Boolean ready;

    static native void init(String libraryDir);
    static native long open(String modelPath, int size);
    static native void close(long handle);
    static native void cancel(boolean on);
    static native String language(long handle, float[] pcm, int threads);
    static native byte[] listen(long handle, float[] pcm, String lang, String prompt, int threads, Percent cb);

    /** Loads the listening part. False if it can't run on this device. */
    public static synchronized boolean load(String libraryDir) {
        if (ready == null) {
            try {
                System.loadLibrary("ears");
                init(libraryDir);
                ready = true;
            } catch (UnsatisfiedLinkError e) { ready = false; }
        }
        return ready;
    }

    /** Makes a running listen() give up. */
    public static void stop() { if (ready != null && ready) cancel(true); }
    static void resume() { if (ready != null && ready) cancel(false); }

    public static int threads() {
        // The big cores do the work; using the small ones too makes everything wait for them
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }

    public static List<Word> parse(byte[] raw) {
        List<Word> out = new ArrayList<>();
        for (String line : new String(raw, Charset.forName("UTF-8")).split("\n")) {
            String[] f = line.split("\t", 5);
            if (f.length < 5) continue;
            String t = f[4].trim();
            if (t.isEmpty()) continue;
            // Only the end of a word is heard precisely. After a pause, the start would otherwise land on the word before.
            long start = Long.parseLong(f[1]) * 10, end = Long.parseLong(f[2]) * 10;
            start = Math.max(start, end - Math.min(MAX_WORD, WORD_BASE + WORD_LETTER * t.length()));
            out.add(new Word(Integer.parseInt(f[0]), start, end,
                    Float.parseFloat(f[3].replace(',', '.')), t));
        }
        return out;
    }
}
