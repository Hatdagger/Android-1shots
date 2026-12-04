package com.pbpmaker.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds a game's ID (like SLUS00594) from the boot file named in its SYSTEM.CNF. */
public final class GameId {
    private GameId() {}

    private static final Pattern ID = Pattern.compile("([A-Z]{4})[_\\-.]?(\\d{3})[._]?(\\d{2})");
    private static final Pattern ID_IN_NAME = Pattern.compile("(?i)\\b([A-Z]{4})[_\\-. ]?(\\d{3})[._]?(\\d{2})\\b");

    /** Reads the ID from the disc, or returns null if it can't be found. */
    public static String read(Source disc) {
        try {
            byte[] pvd = sector(disc, 16);
            if (pvd == null || !new String(pvd, 1, 5, StandardCharsets.US_ASCII).equals("CD001")) return null;
            long rootLba = le32(pvd, 156 + 2);
            long rootLen = le32(pvd, 156 + 10);
            byte[] cnf = findFile(disc, rootLba, rootLen, "SYSTEM.CNF");
            if (cnf != null) {
                String id = fromSystemCnf(new String(cnf, StandardCharsets.ISO_8859_1));
                if (id != null) return id;
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static String fromSystemCnf(String text) {
        for (String line : text.split("\r\n|\r|\n")) {
            String t = line.trim();
            if (!t.toUpperCase(Locale.ROOT).startsWith("BOOT")) continue;
            int eq = t.indexOf('=');
            if (eq < 0) continue;
            String path = t.substring(eq + 1).trim().toUpperCase(Locale.ROOT);
            int cut = Math.max(path.lastIndexOf('\\'), Math.max(path.lastIndexOf('/'), path.lastIndexOf(':')));
            String file = path.substring(cut + 1);
            int semi = file.indexOf(';');
            if (semi >= 0) file = file.substring(0, semi);
            file = file.trim();
            Matcher m = ID.matcher(file);
            if (m.find()) return m.group(1) + m.group(2) + m.group(3);
        }
        return null;
    }

    /** An ID written in a file name, like "Game (SLUS-00594).bin", or null. */
    public static String fromName(String name) {
        Matcher m = ID_IN_NAME.matcher(name);
        if (m.find()) return (m.group(1) + m.group(2) + m.group(3)).toUpperCase(Locale.ROOT);
        return null;
    }

    /** True for a valid 4-letter, 5-digit ID. */
    public static boolean valid(String id) {
        return id != null && id.matches("[A-Z]{4}\\d{5}");
    }

    private static byte[] findFile(Source disc, long lba, long len, String want) throws IOException {
        long sectors = (len + 2047) / 2048;
        for (long s = 0; s < sectors && s < 64; s++) {
            byte[] d = sector(disc, lba + s);
            if (d == null) return null;
            int p = 0;
            while (p < 2048) {
                int recLen = d[p] & 0xFF;
                if (recLen == 0) break;
                int nameLen = d[p + 32] & 0xFF;
                String name = new String(d, p + 33, Math.min(nameLen, 2048 - p - 33), StandardCharsets.ISO_8859_1);
                int semi = name.indexOf(';');
                if (semi >= 0) name = name.substring(0, semi);
                if (name.equalsIgnoreCase(want)) {
                    long fl = le32(d, p + 2);
                    long fs = le32(d, p + 10);
                    int size = (int) Math.min(fs, 16 * 1024);
                    byte[] out = new byte[size];
                    int done = 0;
                    for (long k = 0; done < size; k++) {
                        byte[] fd = sector(disc, fl + k);
                        if (fd == null) break;
                        int n = Math.min(2048, size - done);
                        System.arraycopy(fd, 0, out, done, n);
                        done += n;
                    }
                    return out;
                }
                p += recLen;
            }
        }
        return null;
    }

    /** The 2048 user-data bytes of a raw sector (Mode 2 Form 1, or Mode 1). */
    private static byte[] sector(Source disc, long lba) throws IOException {
        long pos = lba * Disc.RAW;
        if (pos + Disc.RAW > disc.size()) return null;
        byte[] raw = new byte[Disc.RAW];
        disc.read(pos, raw, 0, Disc.RAW);
        int off = raw[15] == 1 ? 16 : 24;
        byte[] d = new byte[2048];
        System.arraycopy(raw, off, d, 0, 2048);
        return d;
    }

    private static long le32(byte[] b, int o) {
        return (b[o] & 0xFFL) | (b[o + 1] & 0xFFL) << 8 | (b[o + 2] & 0xFFL) << 16 | (b[o + 3] & 0xFFL) << 24;
    }
}
