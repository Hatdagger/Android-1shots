package com.lrcmaker.app;

import com.atilika.kuromoji.ipadic.Token;
import com.atilika.kuromoji.ipadic.Tokenizer;

import java.util.HashMap;
import java.util.Map;

/** Reads Japanese writing and spells it in our letters (Hepburn romaji). Works without a connection. */
public class Japanese {
    private static Tokenizer words;

    /** Kana gives Japanese away; kanji alone could be Chinese. */
    public static boolean is(String s) {
        for (int i = 0; i < s.length(); i++) if (kana(s.charAt(i))) return true;
        return false;
    }

    public static boolean is(Lrc l) {
        int n = 0, all = 0;
        for (Lrc.Line x : l.lines) if (!x.text.isEmpty()) { all++; if (is(x.text)) n++; }
        return n > 0 && n * 5 >= all;
    }

    /** Anything our alphabet doesn't cover: kana or kanji. */
    public static boolean written(String s) {
        for (int i = 0; i < s.length(); i++) if (kana(s.charAt(i)) || kanji(s.charAt(i))) return true;
        return false;
    }

    private static boolean kana(char c) { return c >= 0x3041 && c <= 0x3096 || c >= 0x30A1 && c <= 0x30FA || c >= 0xFF66 && c <= 0xFF9D; }
    private static boolean kanji(char c) { return c >= 0x4E00 && c <= 0x9FFF || c >= 0x3400 && c <= 0x4DBF || c == '々'; }

    /** "君の名は" gives "Kimi no na wa". */
    public static synchronized String romaji(String line) {
        if (!written(line)) return line;
        if (words == null) words = new Tokenizer();                // takes a second or two, and is kept
        String s = java.text.Normalizer.normalize(line, java.text.Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder(), kana = new StringBuilder();
        Token before = null;
        for (Token t : words.tokenize(s)) {
            String w = t.getSurface(), read = reading(t);
            if (read == null) {                                    // English words, numbers, punctuation
                flush(out, kana);
                put(out, w);
            } else {
                if (!joins(before, t)) flush(out, kana);
                kana.append(read);
            }
            before = t;
        }
        flush(out, kana);
        String r = out.toString().replaceAll("\\s+", " ").trim();
        for (int i = 0; i < r.length(); i++) if (Character.isLetter(r.charAt(i)))
            return r.substring(0, i) + Character.toUpperCase(r.charAt(i)) + r.substring(i + 1);
        return r;
    }

    // Whisper and a lyrics site rarely agree on kanji or kana, or on where words end. By sound they do agree, so
    // Japanese songs are matched syllable by syllable: "ki mi no na wa".

    private static final java.util.regex.Pattern BEAT = java.util.regex.Pattern.compile("[^aeiou\\s]*[aeiou]|[^aeiou\\s]+");

    static String beats(String line) {
        StringBuilder b = new StringBuilder();
        java.util.regex.Matcher m = BEAT.matcher(romaji(line).toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}\\s]", ""));
        while (m.find()) b.append(b.length() == 0 ? "" : " ").append(m.group());
        return b.toString();
    }

    /** The heard words as syllables, each with its time. A whole phrase is read at once, since kanji depend on their neighbours. */
    static java.util.List<Word> beats(java.util.List<Word> heard) {
        java.util.List<Word> out = new java.util.ArrayList<>();
        for (int i = 0; i < heard.size(); ) {
            int j = i;
            StringBuilder s = new StringBuilder();
            while (j < heard.size() && heard.get(j).segment == heard.get(i).segment) s.append(heard.get(j++).text).append(written(heard.get(j - 1).text) ? "" : " ");
            // syllables of each piece on its own tell how far along the phrase each time is
            int[] upTo = new int[j - i];
            int sum = 0;
            for (int k = i; k < j; k++) { String p = beats(heard.get(k).text); sum += p.isEmpty() ? 0 : p.split(" ").length; upTo[k - i] = sum; }
            String all = beats(s.toString());
            String[] b = all.isEmpty() ? new String[0] : all.split(" ");
            for (int n = 0; n < b.length && sum > 0; n++) {
                double a = n * (double) sum / b.length, z = (n + 1) * (double) sum / b.length;
                out.add(new Word(heard.get(i).segment, time(heard, i, upTo, a), Math.max(time(heard, i, upTo, a), time(heard, i, upTo, z - 1e-6)), 1, b[n]));
            }
            i = j;
        }
        return out;
    }

    private static long time(java.util.List<Word> heard, int first, int[] upTo, double at) {
        for (int k = 0; k < upTo.length; k++) {
            int from = k == 0 ? 0 : upTo[k - 1];
            if (at < upTo[k]) { Word w = heard.get(first + k); return w.start + (long) ((w.end - w.start) * (at - from) / (upTo[k] - from)); }
        }
        return heard.get(first + upTo.length - 1).end;
    }

    /** Aligner.align for Japanese songs. */
    static float align(Lrc l, java.util.List<Word> heard, long duration) {
        Lrc sound = new Lrc();
        for (Lrc.Line x : l.lines) sound.lines.add(new Lrc.Line(-1, Aligner.isHeading(x.text) ? x.text : beats(x.text)));
        float r = Aligner.align(sound, beats(heard), duration, 150);
        for (int i = 0; i < l.lines.size(); i++) { l.lines.get(i).time = sound.lines.get(i).time; l.lines.get(i).guessed = sound.lines.get(i).guessed; }
        return r;
    }

    /** Frees the dictionary (tens of MB). */
    public static synchronized void release() { words = null; }

    /** In katakana, or null when there is nothing to spell out. */
    private static String reading(Token t) {
        String w = t.getSurface();
        if (!written(w)) return null;
        String pos = t.getPartOfSpeechLevel1();
        // these three are written one way and said another
        if (pos.equals("助詞")) {
            if (w.equals("は")) return "ワ";
            if (w.equals("へ")) return "エ";
            if (w.equals("を")) return "オ";
            if (w.equals("には")) return "ニワ";
            if (w.equals("とは")) return "トワ";
            if (w.equals("では")) return "デワ";
        }
        if (w.equals("もう一度")) return "モウ イチド";             // the dictionary has it as one word
        if (w.equals("こんにちは")) return "コンニチワ";
        if (w.equals("こんばんは")) return "コンバンワ";
        boolean plain = true;
        for (int i = 0; i < w.length(); i++) if (kanji(w.charAt(i))) plain = false;
        String r = plain ? w : t.getReading();
        if (r == null || r.equals("*")) return w;                  // not in the dictionary: kana still gets spelled
        return katakana(r);
    }

    private static String katakana(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); b.append(c >= 0x3041 && c <= 0x3096 ? (char) (c + 0x60) : c); }
        return b.toString();
    }

    /** Endings are part of the word before them: tabe + mashi + ta is one word. */
    private static boolean joins(Token a, Token t) {
        if (a == null || !written(a.getSurface())) return false;
        String p = t.getPartOfSpeechLevel1(), q = t.getPartOfSpeechLevel2(), w = t.getSurface(), ap = a.getPartOfSpeechLevel1();
        boolean verb = ap.equals("動詞") || ap.equals("助動詞") || ap.equals("形容詞");
        char end = a.getSurface().charAt(a.getSurface().length() - 1);
        if (end == 'っ' || end == 'ッ') return true;
        if (p.equals("助動詞")) return verb && !w.matches("だ|です|でし|だろ|でしょ|なら|らしい|べき");
        if (p.equals("助詞")) return verb && w.matches("て|で|ちゃ|じゃ|ば|たり|だり|つつ|ながら");
        if (p.equals("動詞")) return q.equals("接尾") || q.equals("非自立") && w.matches("い.*") && a.getSurface().matches("て|で|って|んで") || verb && q.equals("非自立") && w.matches("て.*|で.*|ちゃ.*|じゃ.*|とく.*|る|ん");
        if (p.equals("名詞")) return q.equals("接尾") && !w.matches("よう|みたい|さん|ちゃん|くん|君|様");
        return p.equals("形容詞") && q.equals("接尾") || ap.equals("接頭詞");
    }

    private static void put(StringBuilder out, String w) {
        String p = w.replace('、', ',').replace('。', '.').replaceAll("[・　]", " ").replace('「', '"').replace('」', '"').replace('『', '"').replace('』', '"')
                .replaceAll("[〜～]", "~").replace('…', '…');
        boolean mark = !p.isEmpty() && !Character.isLetterOrDigit(p.codePointAt(0));
        int n = out.length();
        boolean opened = n > 0 && "\"('".indexOf(out.charAt(n - 1)) >= 0 && (n == 1 || out.charAt(n - 2) == ' ');
        boolean opens = p.startsWith("(") || w.equals("「") || w.equals("『");
        // "it's" and "rock'n'roll" arrive in pieces
        boolean glued = n > 0 && (out.charAt(n - 1) == '\'' && !opened || opened);
        if (n > 0 && out.charAt(n - 1) != ' ' && !glued && (!mark || opens)) out.append(' ');
        out.append(p);
    }

    private static void flush(StringBuilder out, StringBuilder kana) {
        if (kana.length() > 0) put(out, spell(katakana(kana.toString())));
        kana.setLength(0);
    }

    // ------------------------------------------------------------ katakana to letters

    private static final Map<String, String> KANA = new HashMap<>();
    static {
        String[] rows = {"アイウエオ", "a i u e o", "カキクケコ", "ka ki ku ke ko", "サシスセソ", "sa shi su se so", "タチツテト", "ta chi tsu te to",
                "ナニヌネノ", "na ni nu ne no", "ハヒフヘホ", "ha hi fu he ho", "マミムメモ", "ma mi mu me mo", "ヤユヨ", "ya yu yo", "ラリルレロ", "ra ri ru re ro",
                "ワヰヱヲン", "wa i e o n", "ガギグゲゴ", "ga gi gu ge go", "ザジズゼゾ", "za ji zu ze zo", "ダヂヅデド", "da ji zu de do", "バビブベボ", "ba bi bu be bo",
                "パピプペポ", "pa pi pu pe po", "ァィゥェォ", "a i u e o", "ャュョヮヴ", "ya yu yo wa vu", "ヵヶ", "ka ke"};
        for (int i = 0; i < rows.length; i += 2) {
            String[] r = rows[i + 1].split(" ");
            for (int k = 0; k < r.length; k++) KANA.put(rows[i].substring(k, k + 1), r[k]);
        }
        String[][] pairs = {{"キ", "ky"}, {"ギ", "gy"}, {"ニ", "ny"}, {"ヒ", "hy"}, {"ビ", "by"}, {"ピ", "py"}, {"ミ", "my"}, {"リ", "ry"}, {"シ", "sh"}, {"ジ", "j"}, {"チ", "ch"}, {"ヂ", "j"}};
        for (String[] p : pairs) { KANA.put(p[0] + "ャ", p[1] + "a"); KANA.put(p[0] + "ュ", p[1] + "u"); KANA.put(p[0] + "ョ", p[1] + "o"); }
        String[] more = {"シェ she ジェ je チェ che ティ ti ディ di トゥ tu ドゥ du デュ dyu テュ tyu ファ fa フィ fi フェ fe フォ fo フュ fyu ウィ wi ウェ we ウォ wo ヴァ va ヴィ vi ヴェ ve ヴォ vo ツァ tsa ツィ tsi ツェ tse ツォ tso イェ ye"};
        String[] m = more[0].split(" ");
        for (int i = 0; i < m.length; i += 2) KANA.put(m[i], m[i + 1]);
    }

    static String spell(String k) {
        StringBuilder b = new StringBuilder();
        boolean twice = false;
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (c == 'ッ') { twice = true; continue; }
            if (c == 'ー') {                                       // a held vowel
                char v = b.length() == 0 ? 0 : b.charAt(b.length() - 1);
                if ("aiueo".indexOf(v) >= 0) b.append(v == 'o' ? 'o' : v);
                continue;
            }
            if (c == ' ') { b.append(c); continue; }
            String r = i + 1 < k.length() ? KANA.get(k.substring(i, i + 2)) : null;
            if (r != null) i++; else r = KANA.get(String.valueOf(c));
            if (r == null) r = String.valueOf(c);
            if (twice && r.matches("[a-z].*") && "aiueon".indexOf(r.charAt(0)) < 0) b.append(r.startsWith("ch") ? 't' : r.charAt(0));
            twice = false;
            // shin'ya, not shinya
            if (b.length() > 0 && b.charAt(b.length() - 1) == 'n' && i > 0 && "aiueoy".indexOf(r.charAt(0)) >= 0 && lastIsN(k, i, r)) b.append('\'');
            b.append(r);
        }
        return b.toString();
    }

    private static boolean lastIsN(String k, int i, String r) {
        int at = i - (r.length() > 1 && i > 0 && KANA.containsKey(k.substring(i - 1, i + 1)) ? 2 : 1);
        return at >= 0 && k.charAt(at) == 'ン';
    }
}
