package com.lrcmaker.app;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Makes the lyrics for one song: online first, then by listening. */
public class Maker {
    public static final int ONLINE = 0, TIMED = 1, BY_EAR = 2;

    public static class Result {
        public Lrc lrc;
        public int how;
        public String note;               // something that didn't work, though there are lyrics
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
        Result r = find(c, s, words, stop, st);
        r.lrc.unfold();
        r.note = readable(c, r.lrc, stop, st);
        if (stop.stopped()) throw new Problem("Stopped");
        return r;
    }

    /**
     * Japanese lines become romaji with the English under them, at the same time stamp, as set in Settings.
     * Returns what went wrong with the translation, or null.
     */
    static String readable(Context c, Lrc l, Decoder.Stop stop, Stage st) {
        boolean romaji = Store.romaji(c), english = Store.english(c), keep = Store.keepJapanese(c) || !romaji;
        if (!Japanese.is(l) || !romaji && !english) return null;
        String note = null;
        List<Integer> at = new ArrayList<>();
        List<String> text = new ArrayList<>(), en = null;
        for (int i = 0; i < l.lines.size(); i++) {
            // some lyrics come with a translation already
            boolean has = i + 1 < l.lines.size() && l.twin(i + 1) && !Japanese.written(l.lines.get(i + 1).text);
            if (Japanese.written(l.lines.get(i).text) && !has) { at.add(i); text.add(l.lines.get(i).text); }
        }
        if (english && !text.isEmpty()) try { en = Translate.english(text, stop, st); }
        catch (Exception e) { note = "The English translation didn't work: " + e.getMessage(); }
        if (romaji) st.onStage("Writing romaji", -1);
        List<Lrc.Line> out = new ArrayList<>();
        for (int i = 0; i < l.lines.size(); i++) {
            Lrc.Line x = l.lines.get(i);
            if (!Japanese.written(x.text)) { out.add(x); continue; }
            if (keep) out.add(x);
            if (romaji) {
                String r = Japanese.romaji(x.text);
                if (i + 1 == l.lines.size() || !l.twin(i + 1) || !l.lines.get(i + 1).text.equalsIgnoreCase(r)) add(out, x, r);
            }
            int k = at.indexOf(i);
            if (en != null && k >= 0 && !en.get(k).isEmpty() && !Japanese.written(en.get(k))) { add(out, x, en.get(k)); l.google = true; }
        }
        l.lines.clear();
        l.lines.addAll(out);
        Japanese.release();
        return note;
    }

    private static void add(List<Lrc.Line> out, Lrc.Line at, String text) {
        Lrc.Line n = new Lrc.Line(at.time, text);
        n.guessed = at.guessed;
        // a line that is the same in both, such as a name, shows once
        if (!out.isEmpty() && out.get(out.size() - 1).time == n.time && out.get(out.size() - 1).text.equalsIgnoreCase(text)) return;
        out.add(n);
    }

    private static Result find(Context c, Song s, String words, Decoder.Stop stop, Stage st) throws Problem {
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
            byte[] raw = stop.stopped() ? null : Ears.listen(handle, pcm, lang, Ears.threads(), p -> st.onStage("Listening", p));
            if (stop.stopped()) throw new Problem("Stopped");
            if (raw == null) throw new Problem("Listening failed on this song");
            heard = Ears.parse(raw);
        } catch (IOException e) {
            throw new Problem(stop.stopped() ? "Stopped" : "Couldn't open the song: " + e.getMessage());
        } catch (OutOfMemoryError e) { throw new Problem("Not enough memory to listen to this song"); }

        if (words != null) {
            r.lrc = Lrc.parse(words);
            r.how = TIMED;
            r.lrc.hideFolded();
            int kana = 0;                                // the words may be romaji already, so what was heard counts too
            for (Word w : heard) if (Japanese.is(w.text)) kana++;
            boolean ja = Japanese.is(r.lrc) || kana * 3 > heard.size();
            r.heard = ja ? Japanese.align(r.lrc, heard, length) : Aligner.align(r.lrc, heard, length);
            if (ja) r.heard = Math.max(0, (r.heard - 0.3f) / 0.7f);       // syllables also match by chance
            if (r.heard < 0.3f) throw new Problem("Couldn't make out enough of the words to time them");
        } else {
            r.lrc = Aligner.lines(heard);
            r.how = BY_EAR;
            if (r.lrc.lines.size() < 2) throw new Problem("Couldn't hear any singing");
        }
        return r;
    }

    /** Frees the memory the listener holds (a few hundred MB). */
    public static void release() {
        if (handle != 0) Ears.close(handle);
        handle = 0;
    }
}
