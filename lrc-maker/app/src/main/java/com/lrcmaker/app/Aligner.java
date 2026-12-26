package com.lrcmaker.app;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Turns heard words into lyric lines, or gives known lyrics the times at which their words were heard. */
public class Aligner {

    // ------------------------------------------------------------ known lyrics + heard words

    private static final float GAP_OPEN = -0.9f, GAP_MORE = -0.12f;

    /** Fills in the time of every line. Returns the share of the lyrics' words that were heard (0 to 1). */
    public static float align(Lrc lrc, List<Word> heard, long durationMs) { return align(lrc, heard, durationMs, 280); }

    /** wordMs = how long a word usually lasts. */
    static float align(Lrc lrc, List<Word> heard, long durationMs, long wordMs) {
        List<String> a = new ArrayList<>();
        List<Integer> lineOf = new ArrayList<>(), posIn = new ArrayList<>();
        int[] count = new int[lrc.lines.size()];
        for (int i = 0; i < lrc.lines.size(); i++) {
            Lrc.Line l = lrc.lines.get(i);
            l.time = -1;
            l.guessed = false;
            if (isHeading(l.text)) continue;
            for (String t : tokens(l.text)) { a.add(t); lineOf.add(i); posIn.add(count[i]++); }
        }
        List<String> b = new ArrayList<>();
        List<long[]> when = new ArrayList<>();
        for (Word w : heard) {
            List<String> ts = tokens(w.text);
            for (int k = 0; k < ts.size(); k++) {
                b.add(ts.get(k));
                long len = w.end - w.start;
                when.add(new long[]{w.start + len * k / ts.size(), w.start + len * (k + 1) / ts.size()});
            }
        }
        int n = a.size(), m = b.size();
        if (n == 0 || m == 0) { fill(lrc, count, durationMs); return 0; }

        int[] match = match(a, b);
        int hits = 0;
        int[] lineHits = new int[count.length];
        for (int i = 0; i < n; i++) if (match[i] >= 0) { hits++; lineHits[lineOf.get(i)]++; }

        long prev = -1;
        for (int i = 0; i < n; i++) {
            int line = lineOf.get(i);
            Lrc.Line l = lrc.lines.get(line);
            if (match[i] < 0 || l.time >= 0) continue;
            // one stray little word in a long line isn't proof of where the line is
            if (lineHits[line] * 4 < count[line] && count[line] > 3) continue;
            long t = when.get(match[i])[0] - posIn.get(i) * wordMs;
            if (posIn.get(i) > 0) {
                // don't reach back over words that belong to the line before
                int p = i - posIn.get(i) - 1;
                if (p >= 0 && match[p] >= 0) t = Math.max(t, when.get(match[p])[1]);
            }
            l.time = Math.max(prev < 0 ? 0 : prev + 20, t);     // the same time would make them a pair
            prev = l.time;
        }
        fill(lrc, count, durationMs);
        return hits / (float) n;
    }

    /** Lines nobody heard get a time between their neighbours, by how many words there are. */
    private static void fill(Lrc lrc, int[] count, long duration) {
        List<Lrc.Line> ls = lrc.lines;
        int i = 0;
        while (i < ls.size()) {
            if (ls.get(i).time >= 0) { i++; continue; }
            int j = i;
            while (j < ls.size() && ls.get(j).time < 0) j++;
            long from = i > 0 ? ls.get(i - 1).time : -1, to = j < ls.size() ? ls.get(j).time : -1;
            float total = 0;
            for (int k = i; k < j; k++) total += weight(count[k]);
            float before = i > 0 ? weight(count[i - 1]) : 0;
            float step;                                  // ms for one word
            if (from >= 0 && to >= 0) step = Math.min(600f, (to - from) / (total + before));
            else if (from >= 0) step = Math.min(400f, Math.max(0, duration - from) / (total + before + 1));
            else step = to >= 0 ? Math.min(400f, to / Math.max(1f, total)) : duration / Math.max(1f, total + 1);
            float at = from >= 0 ? from + before * step : to >= 0 ? to - total * step : step;
            for (int k = i; k < j; k++) {
                ls.get(k).time = Math.max(0, (long) at);
                ls.get(k).guessed = !ls.get(k).text.isEmpty();
                at += weight(count[k]) * step;
            }
            i = j;
        }
    }

    private static float weight(int words) { return words == 0 ? 0.5f : words; }

    /** For each word of a, the index of the word of b it was matched with, or -1. Order is kept (Gotoh alignment). */
    private static int[] match(List<String> a, List<String> b) {
        int n = a.size(), m = b.size();
        final float no = -1e9f;
        // M: a[i] sits on b[j]; X: a[i] wasn't heard; Y: b[j] isn't in the lyrics
        float[][] s = new float[3][m + 1], p = new float[3][m + 1];
        byte[][] from = new byte[n + 1][m + 1];          // 2 bits for each of the three tables
        for (int j = 0; j <= m; j++) { p[0][j] = j == 0 ? 0 : no; p[1][j] = no; p[2][j] = 0; from[0][j] = (byte) (2 << 4); }
        for (int i = 1; i <= n; i++) {
            for (int j = 0; j <= m; j++) {
                int fm = 0, fx, fy = 0;
                if (j == 0) s[0][j] = no;
                else {
                    float sim = similarity(a.get(i - 1), b.get(j - 1));
                    float gain = sim >= 0.6f ? 0.5f + 1.5f * (sim - 0.5f) * Math.min(1f, a.get(i - 1).length() / 4f + 0.35f) : no;
                    fm = best(p[0][j - 1], p[1][j - 1], p[2][j - 1]);
                    s[0][j] = p[fm][j - 1] + gain;
                }
                float o = p[0][j] + GAP_OPEN, e = p[1][j] + GAP_MORE, y = p[2][j] + GAP_OPEN;
                fx = best(o, e, y);
                s[1][j] = fx == 0 ? o : fx == 1 ? e : y;
                if (j == 0) s[2][j] = no;
                else {
                    float free = i == n ? 0 : 1;         // extra words after the end cost nothing
                    o = s[0][j - 1] + GAP_OPEN * free;
                    float x = s[1][j - 1] + GAP_OPEN * free;
                    e = s[2][j - 1] + GAP_MORE * free;
                    fy = best(o, x, e);
                    s[2][j] = fy == 0 ? o : fy == 1 ? x : e;
                }
                from[i][j] = (byte) (fm | fx << 2 | fy << 4);
            }
            float[][] t = p; p = s; s = t;
        }
        int[] r = new int[n];
        java.util.Arrays.fill(r, -1);
        int i = n, j = m, st = best(p[0][m], p[1][m], p[2][m]);
        while (i > 0) {
            int f = from[i][j];
            if (st == 0) { r[i - 1] = j - 1; st = f & 3; i--; j--; }
            else if (st == 1) { st = f >> 2 & 3; i--; }
            else { st = f >> 4 & 3; j--; }
        }
        return r;
    }

    private static int best(float a, float b, float c) { return a >= b && a >= c ? 0 : b >= c ? 1 : 2; }

    static float similarity(String a, String b) {
        if (a.equals(b)) return 1;
        int n = a.length(), m = b.length();
        if (Math.min(n, m) * 2 < Math.max(n, m)) return 0;
        int[] p = new int[m + 1], c = new int[m + 1];
        for (int j = 0; j <= m; j++) p[j] = j;
        for (int i = 1; i <= n; i++) {
            c[0] = i;
            for (int j = 1; j <= m; j++)
                c[j] = Math.min(Math.min(c[j - 1], p[j]) + 1, p[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] t = p; p = c; c = t;
        }
        return 1 - p[m] / (float) Math.max(n, m);
    }

    /** [Chorus], (Verse 2) and the like: not sung. */
    static boolean isHeading(String s) {
        return s.matches("(?i)\\s*[\\[(]\\s*(verse|chorus|bridge|intro|outro|hook|refrain|pre-?chorus|post-?chorus|instrumental|interlude|solo|break|strophe|refrão|coro|estribillo)\\b.*[\\])]\\s*");
    }

    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        String n = Normalizer.normalize(s, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        StringBuilder w = new StringBuilder();
        for (int i = 0; i < n.length(); ) {
            int c = n.codePointAt(i);
            i += Character.charCount(c);
            if (isWide(c)) {                             // no spaces in Chinese and Japanese: one character at a time
                if (w.length() > 0) { out.add(w.toString()); w.setLength(0); }
                out.add(new String(Character.toChars(c)));
            } else if (Character.isLetterOrDigit(c)) w.appendCodePoint(c);
            else if (c == '\'' || c == '\u2019' || Character.getType(c) == Character.NON_SPACING_MARK) { /* don't → dont, é → e */ }
            else if (w.length() > 0) { out.add(w.toString()); w.setLength(0); }
        }
        if (w.length() > 0) out.add(w.toString());
        return out;
    }

    static boolean isWide(int c) {
        Character.UnicodeScript u = Character.UnicodeScript.of(c);
        return u == Character.UnicodeScript.HAN || u == Character.UnicodeScript.HIRAGANA || u == Character.UnicodeScript.KATAKANA;
    }

    // ------------------------------------------------------------ heard words only

    private static final Set<String> NOISE = new HashSet<>();
    static {
        // What whisper tends to "hear" in instrumental parts, learned from video subtitles
        for (String s : new String[]{"thanks for watching", "thank you for watching", "thank you", "thank you very much", "please subscribe",
                "subscribe", "bye", "you", "music", "applause", "subtitles by the amara org community", "sous titres realises para la communaute d amara org",
                "subtitulos realizados por la comunidad de amara org", "untertitel der amara org community", "untertitelung des zdf 2020", "ご視聴ありがとうございました"}) {
            StringBuilder b = new StringBuilder();
            for (String t : tokens(s)) b.append(t).append(' ');
            NOISE.add(b.toString().trim());
        }
    }

    private static final int LONG = 44;

    /** Lyric lines from what was heard. */
    public static Lrc lines(List<Word> words) {
        Lrc out = new Lrc();
        List<Word> cur = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            if (!cur.isEmpty()) {
                Word p = cur.get(cur.size() - 1);
                int len = width(cur);
                boolean stop = p.text.matches(".*[.!?。！？…]$"), comma = p.text.matches(".*[,;:、，]$");
                // whisper starts most sung lines with a capital, even without a full stop before it
                boolean caps = Character.isUpperCase(w.text.codePointAt(0)) && !w.text.matches("I|I'.*") && !p.text.matches("(?i)the|a|an|my|in")
                        && i + 1 < words.size() && words.get(i + 1).segment == w.segment;      // a name at the end isn't a new line
                boolean newPart = w.segment != p.segment;
                long gap = w.start - p.end;
                if (gap > 4000 || (newPart && (gap > 1200 || caps || stop || comma || isWide(w.text.codePointAt(0)))) || (stop && len > 6) || (comma && len > 22) || (caps && len > 14)) {
                    split(out, cur);
                    cur = new ArrayList<>();
                }
            }
            cur.add(w);
        }
        split(out, cur);
        return out;
    }

    private static int width(List<Word> ws) {
        int n = -1;
        for (Word w : ws) n += width(w.text) + (isWide(w.text.codePointAt(0)) ? 0 : 1);
        return n;
    }

    /** Cuts a long line where the singer pauses, preferably near the middle, so no single word is left over. */
    private static void split(Lrc out, List<Word> ws) {
        if (ws.isEmpty()) return;
        int all = width(ws);
        if (all <= LONG || ws.size() < 4) { add(out, ws); return; }
        int best = -1;
        double top = -1e9;
        for (int i = 2; i <= ws.size() - 2; i++) {
            Word p = ws.get(i - 1), w = ws.get(i);
            double at = width(ws.subList(0, i)) / (double) all;
            double score = Math.min(1500, w.start - p.end) / 500.0 + (p.text.matches(".*[,;:、，]$") ? 2 : 0)
                    + (p.text.matches("(?i)the|a|an|my|your|to|of|and|in|on|for|that|i") ? -1 : 0) - Math.abs(at - 0.5) * 5;
            if (score > top) { top = score; best = i; }
        }
        split(out, new ArrayList<>(ws.subList(0, best)));
        split(out, new ArrayList<>(ws.subList(best, ws.size())));
    }

    private static int width(String s) { return s.isEmpty() ? 0 : isWide(s.codePointAt(0)) ? s.length() * 2 : s.length(); }

    private static void add(Lrc out, List<Word> ws) {
        if (ws.isEmpty()) return;
        StringBuilder b = new StringBuilder();
        float conf = 0;
        for (Word w : ws) {
            if (b.length() > 0 && !isWide(w.text.codePointAt(0))) b.append(' ');
            b.append(w.text);
            conf += w.confidence;
        }
        String s = b.toString().replaceAll("[♪♫]", "").replaceAll("^[\\s\\-–—]+|[\\s,;.、，。]+$", "").replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.matches("[\\[(*].*[\\])*]")) return;
        // credits from the video subtitles whisper learned from
        if (s.matches("(?i).*(\\b(translat|subtitl|caption|transcri)\\w* (by|from)\\b|amara\\.org|\\bsubscribe\\b|www\\.|\\.com\\b).*")) return;
        StringBuilder key = new StringBuilder();
        for (String t : tokens(s)) key.append(t).append(' ');
        String k = key.toString().trim();
        if (k.isEmpty() || (NOISE.contains(k) && (conf / ws.size() < 0.7f || ws.size() > 2))) return;
        // the same line over and over is whisper stuck in a loop, not a chorus
        int same = 0;
        for (int i = out.lines.size() - 1; i >= 0 && out.lines.get(i).text.equalsIgnoreCase(s); i--) same++;
        if (same >= 6) return;
        out.lines.add(new Lrc.Line(ws.get(0).start, s));
    }
}
