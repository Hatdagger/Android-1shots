package com.pbpmaker.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Builds the PARAM.SFO the PSP menu reads (title, game ID) for a PS1 game. */
final class Sfo {
    private Sfo() {}

    private static final int INT = 0x0404, UTF8 = 0x0204;

    static byte[] build(String gameId, String title) {
        Object[][] e = {
                {"BOOTABLE", INT, 1, 4},
                {"CATEGORY", UTF8, "ME", 4},
                {"DISC_ID", UTF8, gameId, 16},
                {"DISC_VERSION", UTF8, "1.00", 8},
                {"LICENSE", UTF8, "Copyright(C) Sony Computer Entertainment America Inc.", 512},
                {"PARENTAL_LEVEL", INT, 3, 4},
                {"PSP_SYSTEM_VER", UTF8, "3.01", 8},
                {"REGION", INT, 0x8000, 4},
                {"TITLE", UTF8, title, 128},
        };
        ByteArrayOutputStream keys = new ByteArrayOutputStream();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] index = new byte[16 * e.length];
        for (int i = 0; i < e.length; i++) {
            String key = (String) e[i][0];
            int fmt = (Integer) e[i][1];
            int max = (Integer) e[i][3];
            int keyOff = keys.size(), dataOff = data.size();
            byte[] kb = key.getBytes(StandardCharsets.US_ASCII);
            keys.write(kb, 0, kb.length);
            keys.write(0);
            byte[] value = new byte[max];
            int len;
            if (fmt == INT) {
                int v = (Integer) e[i][2];
                put32(value, 0, v);
                len = 4;
            } else {
                byte[] s = Text.utf8Limit((String) e[i][2], max - 1);
                System.arraycopy(s, 0, value, 0, s.length);
                len = s.length + 1;
            }
            data.write(value, 0, max);
            int o = i * 16;
            put16(index, o, keyOff);
            put16(index, o + 2, fmt);
            put32(index, o + 4, len);
            put32(index, o + 8, max);
            put32(index, o + 12, dataOff);
        }
        while (keys.size() % 4 != 0) keys.write(0);
        byte[] hdr = new byte[20];
        hdr[1] = 'P'; hdr[2] = 'S'; hdr[3] = 'F';
        put32(hdr, 4, 0x101);
        put32(hdr, 8, 20 + index.length);
        put32(hdr, 12, 20 + index.length + keys.size());
        put32(hdr, 16, e.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(hdr, 0, hdr.length);
        out.write(index, 0, index.length);
        byte[] k = keys.toByteArray();
        out.write(k, 0, k.length);
        byte[] d = data.toByteArray();
        out.write(d, 0, d.length);
        return out.toByteArray();
    }

    static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); }

    static void put32(byte[] b, int o, long v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24);
    }
}
