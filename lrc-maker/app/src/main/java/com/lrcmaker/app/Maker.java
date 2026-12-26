package com.lrcmaker.app;

import android.content.Context;

import java.io.IOException;
import java.util.List;

/** Makes the lyrics for one song: online first, then by listening. */
public class Maker {
    public static final int ONLINE = 0, TIMED = 1, BY_EAR = 2;

    public static class Result {
        public Lrc lrc;
        public int how;
        public float heard = 1;           // share of the known words that were recognised
    }

    /** Something to tell the person, in plain words. */
    public static class Problem extends Exception {
        Problem(String m) { super(m); }
    }

    public interface Stage { void onStage(String text, int pct); }

    private static long handle;
    private static int loaded;

    /** words = lyrics the person already has, or null to go and find them. */
    public static Result make(Context c, Song s, String words, Decoder.Stop stop, Stage st) throws Problem {
        Result r = new Result();
        String offline = null;
        if (words == null && Store.online(c)) {
            st.onStage("Looking for lyrics online", -1);
            try {
                Online.Hit h = Online.find(s);
                if (h != null && !h.synced.isEmpty()) {
                    Lrc l = Lrc.parse(h.synced);
                    if (l.isTimed()) { r.lrc = l; r.how = ONLINE; return r; }
                }
                if (h != null && h.plain.isEmpty() && h.instrumental) throw new Problem("Listed as instrumental, so there are no words");
                if (h != null && !h.plain.isEmpty()) words = h.plain;
            } catch (IOException e) { offline = "Couldn't reach the lyrics site"; }
        }
        if (stop.stopped()) throw new Problem("Stopped");
        int size = Models.chosen(c);
        if (!Store.listen(c) || !Models.have(c, size))
            throw new Problem(offline != null ? offline : words != null ? "Found the words but no times" : "No lyrics found online");
        if (!Ears.load(c.getApplicationInfo().nativeLibraryDir)) throw new Problem("Listening doesn't work on this device");
        if (s.duration > 25 * 60000L) throw new Problem("Too long to listen to (over 25 minutes)");

        st.onStage("Opening the song", -1);
        List<Word> heard;
        long length = s.duration;
        try {
            float[] pcm = Decoder.decode(s.path, stop);
            if (length <= 0) length = pcm.length / 16;
            if (handle == 0 || loaded != size) {
                release();
                handle = Ears.open(Models.file(c, size).getPath(), size);
                loaded = size;
            }
            if (handle == 0) {
                Models.file(c, size).delete();
                throw new Problem("The listening pack is damaged. It will download again next time");
            }
            st.onStage("Listening", 0);
            String lang = Store.language(c);
            if (lang.equals("auto")) lang = Ears.language(handle, pcm, Ears.threads());
            byte[] raw = stop.stopped() ? null : Ears.listen(handle, pcm, lang, hint(words), Ears.threads(), p -> st.onStage("Listening", p));
            if (stop.stopped()) throw new Problem("Stopped");
            if (raw == null) throw new Problem("Listening failed on this song");
            heard = Ears.parse(raw);
        } catch (IOException e) {
            throw new Problem(stop.stopped() ? "Stopped" : "Couldn't open the song: " + e.getMessage());
        } catch (OutOfMemoryError e) { throw new Problem("Not enough memory to listen to this song"); }

        if (words != null) {
            r.lrc = Lrc.parse(words);
            r.how = TIMED;
            r.heard = Aligner.align(r.lrc, heard, length);
            if (r.heard < 0.3f) throw new Problem("Couldn't make out enough of the words to time them");
        } else {
            r.lrc = Aligner.lines(heard);
            r.how = BY_EAR;
            if (r.lrc.lines.size() < 2) throw new Problem("Couldn't hear any singing");
        }
        return r;
    }

    /** The first lines of the known words. Whisper hears names and unusual words better after reading them. */
    private static String hint(String words) {
        if (words == null) return null;
        String s = Lrc.parse(words).plain().replaceAll("\\s+", " ");
        return s.length() > 600 ? s.substring(0, 600) : s;
    }

    /** Frees the memory the listener holds (a few hundred MB). */
    public static void release() {
        if (handle != 0) Ears.close(handle);
        handle = 0;
    }
}
