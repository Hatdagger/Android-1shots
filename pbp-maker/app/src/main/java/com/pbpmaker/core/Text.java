package com.pbpmaker.core;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Small text helpers: game titles from file names, and byte-limited UTF-8. */
public final class Text {
    private Text() {}

    /** UTF-8 bytes of s, cut to at most max bytes without splitting a character. */
    public static byte[] utf8Limit(String s, int max) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length <= max) return b;
        int n = max;
        while (n > 0 && (b[n] & 0xC0) == 0x80) n--;
        byte[] out = new byte[n];
        System.arraycopy(b, 0, out, 0, n);
        return out;
    }

    /** "Final Fantasy VII (USA) (Disc 1).cue" -> "Final Fantasy VII". */
    public static String titleFromName(String name) {
        String t = name;
        int dot = t.lastIndexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        t = t.replaceAll("\\([^)]*\\)|\\[[^]]*]", " ");
        t = t.replaceAll("(?i)\\b(cd|disc|disk)\\s*\\d+\\b", " ");
        t = t.replace('_', ' ').replaceAll("\\s+", " ").trim();
        t = t.replaceAll("[\\s\\-,]+$", "");
        if (t.isEmpty()) t = name;
        return t;
    }

    /** The disc number in a file name like "(Disc 2)" or "CD2", or 0. */
    public static int discNumber(String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\b(?:cd|disc|disk)\\s*(\\d+)").matcher(name);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** A name for grouping discs of the same game: the file name without disc number. */
    public static String groupKey(String name) {
        String t = name;
        int dot = t.lastIndexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        t = t.replaceAll("(?i)[(\\[]?\\s*\\b(cd|disc|disk)\\s*\\d+\\s*(of\\s*\\d+)?\\s*[)\\]]?", " ");
        return t.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }
}
