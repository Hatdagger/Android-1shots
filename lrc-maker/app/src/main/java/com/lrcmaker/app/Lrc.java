package com.lrcmaker.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lyrics with a time for each line, and the .lrc text format. */
public class Lrc {
    public static class Line {
        public long time;          // ms, or -1 while it has no time yet
        public String text;
        public boolean guessed;    // the time was filled in between its neighbours, not heard
        String more;               // lines shown together with this one, while they're folded away

        public Line(long time, String text) { this.time = time; this.text = text; }
    }

    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern OFFSET = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("^\\s*\\[[a-zA-Z#]+:.*]\\s*$");
    private static final Pattern WORD_STAMP = Pattern.compile("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>");

    public final List<Line> lines = new ArrayList<>();
    public boolean google;         // has lines from Google Translate, which has to be said wherever they show
    private static final String GOOGLE = "English by Google Translate";

    /** Reads .lrc text. Lines without a time are kept (time -1), so plain lyrics work too. */
    public static Lrc parse(String s) {
        Lrc l = new Lrc();
        long offset = 0;
        boolean timed = false;
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        for (String raw : s.split("\r\n|\r|\n", -1)) {
            Matcher o = OFFSET.matcher(raw);
            if (o.find()) {
                try { offset = Long.parseLong(o.group(1).replace("+", "")); } catch (NumberFormatException ignored) { }
                continue;
            }
            List<Long> times = new ArrayList<>();
            Matcher m = STAMP.matcher(raw);
            int end = 0;
            while (m.find() && raw.substring(end, m.start()).trim().isEmpty()) {
                String f = m.group(3) == null ? "0" : m.group(3);
                long ms = f.length() == 1 ? Long.parseLong(f) * 100 : f.length() == 2 ? Long.parseLong(f) * 10 : Long.parseLong(f);
                times.add(Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000 + ms);
                end = m.end();
            }
            String text = WORD_STAMP.matcher(raw.substring(end)).replaceAll("").replaceAll("\\s+", " ").trim();
            if (times.isEmpty()) {
                if (raw.contains(GOOGLE)) l.google = true;
                if (!TAG.matcher(raw).matches()) l.lines.add(new Line(-1, text));
            } else {
                timed = true;
                for (long t : times) l.lines.add(new Line(t, text));
            }
        }
        if (timed) {
            // a positive offset means the lyrics show sooner
            List<Line> keep = new ArrayList<>();
            for (Line x : l.lines) if (x.time >= 0) { x.time = Math.max(0, x.time - offset); keep.add(x); } else if (!x.text.isEmpty()) keep.add(x);
            l.lines.clear();
            l.lines.addAll(keep);
            boolean all = true;
            for (Line x : keep) all &= x.time >= 0;
            if (all) l.sort();
        } else l.trim();
        return l;
    }

    /** Drops blank lines at both ends and double blank lines. */
    private void trim() {
        List<Line> k = new ArrayList<>();
        for (Line x : lines) if (!x.text.isEmpty() || (!k.isEmpty() && !k.get(k.size() - 1).text.isEmpty())) k.add(x);
        while (!k.isEmpty() && k.get(k.size() - 1).text.isEmpty()) k.remove(k.size() - 1);
        lines.clear();
        lines.addAll(k);
    }

    public void sort() {
        Collections.sort(lines, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) { return Long.compare(a.time, b.time); }
        });
    }

    /** Is this line shown together with the one before it, such as a translation? */
    public boolean twin(int i) {
        return i > 0 && lines.get(i).time >= 0 && lines.get(i).time == lines.get(i - 1).time && !lines.get(i).text.isEmpty() && !lines.get(i - 1).text.isEmpty();
    }

    /** The words with each group of lines that show together on one line, for unfold() to take apart again. */
    public String folded() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) b.append(i == 0 ? "" : twin(i) ? "\u0001" : "\n").append(lines.get(i).text);
        return b.toString();
    }

    void hideFolded() {
        for (Line l : lines) {
            int k = l.text.indexOf('\u0001');
            if (k >= 0) { l.more = l.text.substring(k + 1); l.text = l.text.substring(0, k); }
        }
    }

    void unfold() {
        List<Line> r = new ArrayList<>();
        for (Line l : lines) {
            r.add(l);
            if (l.more != null) for (String t : l.more.split("\u0001")) {
                Line n = new Line(l.time, t);
                n.guessed = l.guessed;
                r.add(n);
            }
            l.more = null;
        }
        lines.clear();
        lines.addAll(r);
    }

    public boolean isTimed() {
        int n = 0;
        for (Line l : lines) { if (l.time >= 0) n++; else if (!l.text.isEmpty()) return false; }
        return n > 0;
    }

    public int untimed() {
        int n = 0;
        for (Line l : lines) if (l.time < 0 && !l.text.isEmpty()) n++;
        return n;
    }

    /** True while nothing has a time at all. */
    public boolean noTimes() {
        for (Line l : lines) if (l.time >= 0 && !l.text.isEmpty()) return false;
        return true;
    }

    /** The line being sung at this moment, or -1 before the first one. */
    public int at(long ms) {
        int r = -1;
        for (int i = 0; i < lines.size(); i++) { long t = lines.get(i).time; if (t >= 0 && t <= ms) r = i; else if (t > ms) break; }
        return r;
    }

    public String plain() {
        StringBuilder b = new StringBuilder();
        for (Line l : lines) b.append(l.text).append('\n');
        return b.toString().trim();
    }

    /** New words from the text editor, keeping the time of every line that didn't change. */
    public Lrc withText(String text) {
        Lrc n = parse(text);
        n.google = google;
        if (n.isTimed()) return n;
        if (n.lines.size() == lines.size()) {        // only reworded: every line stays where it was
            for (int i = 0; i < lines.size(); i++) { n.lines.get(i).time = lines.get(i).time; n.lines.get(i).guessed = lines.get(i).guessed; }
            return n;
        }
        int from = 0;
        for (Line l : n.lines) {
            if (l.text.isEmpty()) continue;
            for (int i = from; i < lines.size(); i++)
                if (lines.get(i).text.equals(l.text)) { l.time = lines.get(i).time; l.guessed = lines.get(i).guessed; from = i + 1; break; }
        }
        long last = -1;
        for (Line l : n.lines) if (l.time >= 0) { if (l.time < last) l.time = -1; else last = l.time; }
        return n;
    }

    public static String stamp(long ms) {
        long cs = Math.max(0, ms + 5) / 10;
        return String.format(Locale.US, "%02d:%02d.%02d", cs / 6000, cs / 100 % 60, cs % 100);
    }

    public String format(String title, String artist, String album, long durationMs) {
        StringBuilder b = new StringBuilder();
        tag(b, "ti", title);
        tag(b, "ar", artist);
        tag(b, "al", album);
        if (durationMs > 0) tag(b, "length", String.format(Locale.US, "%02d:%02d", durationMs / 60000, durationMs / 1000 % 60));
        tag(b, "re", google ? "LRC Maker, " + GOOGLE : "LRC Maker");
        for (Line l : lines) if (l.time >= 0) b.append('[').append(stamp(l.time)).append(']').append(l.text).append('\n');
        return b.toString();
    }

    private static void tag(StringBuilder b, String k, String v) {
        if (v != null && !v.trim().isEmpty()) b.append('[').append(k).append(':').append(v.replaceAll("[\\r\\n\\[\\]]", " ").trim()).append("]\n");
    }
}
