package com.pbpmaker.core;

/** CD-ROM error detection (EDC) and correction (ECC) codes, as in ECM by Neill Corlett. */
final class Ecc {
    private static final int[] F = new int[256];
    private static final int[] B = new int[256];
    private static final int[] EDC = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int j = (i << 1) ^ ((i & 0x80) != 0 ? 0x11D : 0);
            F[i] = j & 0xFF;
            B[i ^ (j & 0xFF)] = i;
            int edc = i;
            for (int k = 0; k < 8; k++) edc = (edc >>> 1) ^ ((edc & 1) != 0 ? 0xD8018001 : 0);
            EDC[i] = edc;
        }
    }

    private Ecc() {}

    static int edc(byte[] b, int off, int len) {
        int edc = 0;
        for (int i = 0; i < len; i++) edc = (edc >>> 8) ^ EDC[(edc ^ b[off + i]) & 0xFF];
        return edc;
    }

    /** Fills EDC and ECC of a Mode 2 Form 1 sector whose header, subheader and data are set. */
    static void finishMode2Form1(byte[] s) {
        int e = edc(s, 16, 2056);
        s[2072] = (byte) e;
        s[2073] = (byte) (e >>> 8);
        s[2074] = (byte) (e >>> 16);
        s[2075] = (byte) (e >>> 24);
        // Mode 2 computes ECC with the 4 header bytes as zero
        byte h0 = s[12], h1 = s[13], h2 = s[14], h3 = s[15];
        s[12] = s[13] = s[14] = s[15] = 0;
        block(s, 86, 24, 2, 86, 2076); // P
        block(s, 52, 43, 86, 88, 2248); // Q
        s[12] = h0; s[13] = h1; s[14] = h2; s[15] = h3;
    }

    private static void block(byte[] s, int majorCount, int minorCount, int majorMult, int minorInc, int dest) {
        int size = majorCount * minorCount;
        for (int major = 0; major < majorCount; major++) {
            int index = (major >> 1) * majorMult + (major & 1);
            int a = 0, b = 0;
            for (int minor = 0; minor < minorCount; minor++) {
                int t = s[12 + index] & 0xFF;
                index += minorInc;
                if (index >= size) index -= size;
                a ^= t;
                b ^= t;
                a = F[a];
            }
            a = B[F[a] ^ b];
            s[dest + major] = (byte) a;
            s[dest + major + majorCount] = (byte) (a ^ b);
        }
    }
}
