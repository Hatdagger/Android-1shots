package com.parallelbible.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One translation, loaded from assets/bibles/&lt;id&gt;.txt.
 * Each line there is "book chapter verse&lt;TAB&gt;text", in Bible order.
 * Verses are looked up by a key (book, chapter, verse packed into one int),
 * so two translations line up verse by verse even when one leaves a verse out.
 */
final class Bible {

    /** id, short name, full name. All public domain except SMK and CLT (Claude wrote them for this app) and the SBL Greek (CC BY 4.0). */
    static final String[][] TRANSLATIONS = {
            {"kjv", "KJV", "King James Version (1769)"},
            {"web", "WEB", "World English Bible"},
            {"bsb", "BSB", "Berean Standard Bible"},
            {"asv", "ASV", "American Standard Version (1901)"},
            {"ylt", "YLT", "Young's Literal Translation (1898)"},
            {"bbe", "BBE", "Bible in Basic English (1949/1964)"},
            {"darby", "Darby", "Darby Bible (1890)"},
            {"webster", "Webster", "Webster Bible (1833)"},
            {"smk", "SMK", "Simple Modern KJV, New Testament (Claude's paraphrase)"},
            {"clt", "CLT", "Claude's Literal Translation (from the Greek and Hebrew, in progress)"},
            {"sblgnt", "Greek", "SBL Greek New Testament (original Greek)"},
            {"wlc", "Hebrew", "Westminster Leningrad Codex (original Hebrew Old Testament)"},
    };

    static int indexOf(String id) {
        for (int i = 0; i < TRANSLATIONS.length; i++) if (TRANSLATIONS[i][0].equals(id)) return i;
        return -1;
    }

    static String shortName(String id) {
        int i = indexOf(id);
        return i < 0 ? id : TRANSLATIONS[i][1];
    }

    static int key(int book, int chapter, int verse) { return book * 1000000 + chapter * 1000 + verse; }
    static int book(int key) { return key / 1000000; }
    static int chapter(int key) { return (key / 1000) % 1000; }
    static int verse(int key) { return key % 1000; }

    final String id;
    final int[] keys;
    final String[] texts;

    private Bible(String id, int[] keys, String[] texts) {
        this.id = id;
        this.keys = keys;
        this.texts = texts;
    }

    /** The verse's text, or null if this translation doesn't have it. */
    String text(int key) {
        int i = Arrays.binarySearch(keys, key);
        return i >= 0 ? texts[i] : null;
    }

    // Keep the last few translations in memory so switching back is instant.
    private static final Map<String, Bible> CACHE = new LinkedHashMap<String, Bible>(4, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bible> e) { return size() > 3; }
    };

    static Bible get(Context ctx, String id) throws IOException {
        synchronized (CACHE) {
            Bible b = CACHE.get(id);
            if (b != null) return b;
        }
        Bible b = load(ctx, id);
        synchronized (CACHE) { CACHE.put(id, b); }
        return b;
    }

    private static Bible load(Context ctx, String id) throws IOException {
        int[] keys = new int[31200];
        String[] texts = new String[31200];
        int n = 0;
        BufferedReader r = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("bibles/" + id + ".txt"), "UTF-8"), 1 << 16);
        try {
            String line;
            while ((line = r.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                int s1 = line.indexOf(' ');
                int s2 = line.indexOf(' ', s1 + 1);
                if (s1 < 0 || s2 < 0 || s2 > tab) continue;
                int b = Integer.parseInt(line.substring(0, s1));
                int c = Integer.parseInt(line.substring(s1 + 1, s2));
                int v = Integer.parseInt(line.substring(s2 + 1, tab));
                if (n == keys.length) {
                    keys = Arrays.copyOf(keys, n * 2);
                    texts = Arrays.copyOf(texts, n * 2);
                }
                keys[n] = key(b, c, v);
                texts[n] = line.substring(tab + 1);
                n++;
            }
        } finally {
            r.close();
        }
        return new Bible(id, Arrays.copyOf(keys, n), Arrays.copyOf(texts, n));
    }
}
