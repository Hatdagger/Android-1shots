package com.pocketbar.launcher;

import android.media.AudioManager;
import android.media.ToneGenerator;

/** Tiny menu blips, made on the fly so there are no sound files to ship. */
public final class Sounds {
    public static boolean on = true;
    private static ToneGenerator tg;

    private static void play(int tone, int ms) {
        if (!on) return;
        try {
            if (tg == null) tg = new ToneGenerator(AudioManager.STREAM_SYSTEM, 25);
            tg.startTone(tone, ms);
        } catch (RuntimeException ignored) { }
    }

    public static void tick() { play(ToneGenerator.TONE_PROP_BEEP, 12); }
    public static void ok() { play(ToneGenerator.TONE_PROP_ACK, 40); }
    public static void back() { play(ToneGenerator.TONE_PROP_NACK, 30); }
}
