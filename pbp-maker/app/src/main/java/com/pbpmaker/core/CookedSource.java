package com.pbpmaker.core;

import java.io.IOException;

/**
 * Shows a 2048-byte-per-sector .iso as a raw 2352-byte-per-sector disc (Mode 2 Form 1),
 * rebuilding the sync, header, subheader, EDC and ECC of every sector.
 * Video and streamed audio (Form 2 sectors) can't be rebuilt from such an image.
 */
public class CookedSource implements Source {
    private final Source iso;
    private final long sectors;
    private final byte[] sector = new byte[2352];
    private long cached = -1;

    public CookedSource(Source iso) {
        this.iso = iso;
        this.sectors = (iso.size() + 2047) / 2048;
    }

    @Override public long size() { return sectors * 2352; }

    @Override
    public synchronized void read(long pos, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            long s = pos / 2352;
            int in = (int) (pos % 2352);
            int n = Math.min(len, 2352 - in);
            if (s >= sectors) {
                java.util.Arrays.fill(b, off, off + len, (byte) 0);
                return;
            }
            if (s != cached) build(s);
            System.arraycopy(sector, in, b, off, n);
            pos += n; off += n; len -= n;
        }
    }

    private void build(long lba) throws IOException {
        java.util.Arrays.fill(sector, (byte) 0);
        sector[0] = 0;
        for (int i = 1; i <= 10; i++) sector[i] = (byte) 0xFF;
        sector[11] = 0;
        long a = lba + 150;
        sector[12] = bcd((int) (a / 75 / 60));
        sector[13] = bcd((int) (a / 75 % 60));
        sector[14] = bcd((int) (a % 75));
        sector[15] = 2;
        // subheader: data sector, repeated
        sector[18] = 0x08;
        sector[22] = 0x08;
        iso.read(lba * 2048, sector, 24, 2048);
        Ecc.finishMode2Form1(sector);
        cached = lba;
    }

    private static byte bcd(int v) { return (byte) ((v / 10) * 16 + v % 10); }

    @Override public void close() throws IOException { iso.close(); }
}
