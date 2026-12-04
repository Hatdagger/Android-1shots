package com.pbpmaker.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.Deflater;

/**
 * Writes a PSP EBOOT.PBP for one or more PS1 discs, in the layout of popstation
 * (as kept up in pop-fe and PSXPackager): PARAM.SFO, icon, the POPS loader, then the
 * compressed disc images in DATA.PSAR.
 */
public class PbpWriter {
    public static final int BLOCK = 0x9300; // 16 raw sectors
    public static final int MAX_DISCS = 5;

    public interface Progress {
        /** Called now and then; return false to cancel. */
        boolean update(int disc, long done, long total);
    }

    /** The fixed pieces every EBOOT carries (loader, boot logo, templates). */
    public static final class Parts {
        public byte[] dataPsp, psTitle, startHeader, startFooter, logo;
    }

    public static final class DiscEntry {
        public final Disc disc;
        public final String gameId;
        public DiscEntry(Disc disc, String gameId) { this.disc = disc; this.gameId = gameId; }
    }

    public static class Cancelled extends IOException {
        public Cancelled() { super("Cancelled"); }
    }

    private final Parts parts;
    private int level = 9;
    private int threads = Math.max(1, Runtime.getRuntime().availableProcessors());

    public PbpWriter(Parts parts) { this.parts = parts; }

    public PbpWriter level(int l) { level = l; return this; }
    public PbpWriter threads(int t) { threads = Math.max(1, t); return this; }

    public void write(FileChannel ch, List<DiscEntry> discs, String title, byte[] icon0, byte[] pic1,
                      Progress progress) throws IOException {
        if (discs.isEmpty()) throw new IOException("No discs");
        if (discs.size() > MAX_DISCS) throw new IOException("A PSP EBOOT holds at most " + MAX_DISCS + " discs");
        ch.truncate(0);
        Out out = new Out(ch);
        boolean multi = discs.size() > 1;
        String mainId = discs.get(0).gameId;

        byte[] sfo = Sfo.build(mainId, title);
        int[] offs = new int[8];
        int cur = 0x28;
        offs[0] = cur; cur += sfo.length;                          // PARAM.SFO
        offs[1] = cur; if (icon0 != null) cur += icon0.length;     // ICON0.PNG
        offs[2] = cur;                                             // ICON1.PMF
        offs[3] = cur;                                             // PIC0.PNG
        offs[4] = cur; if (pic1 != null) cur += pic1.length;       // PIC1.PNG
        offs[5] = cur;                                             // SND0.AT3
        offs[6] = cur; cur += parts.dataPsp.length;                // DATA.PSP
        long psar = align(cur, 0x10000);
        offs[7] = (int) psar;                                      // DATA.PSAR

        byte[] header = new byte[0x28];
        header[1] = 'P'; header[2] = 'B'; header[3] = 'P';
        Sfo.put32(header, 4, 0x10000);
        for (int i = 0; i < 8; i++) Sfo.put32(header, 8 + i * 4, offs[i]);
        out.write(header);
        out.write(sfo);
        if (icon0 != null) out.write(icon0);
        if (pic1 != null) out.write(pic1);
        out.write(parts.dataPsp);

        long total = 0;
        for (DiscEntry d : discs) total += align(d.disc.data.size(), BLOCK);
        long[] done = {0};

        byte[] psTitle = null;
        if (multi) {
            psTitle = parts.psTitle.clone();
            out.seek(psar + psTitle.length);
        } else {
            out.seek(psar);
        }

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < discs.size(); i++) {
                if (multi) {
                    out.seek(align(out.pos(), 0x8000));
                    Sfo.put32(psTitle, 0x200 + i * 4, out.pos() - psar);
                }
                writeDisc(out, pool, i, discs.get(i), title, total, done, progress);
                out.seek(align(out.end(), 0x10));
            }
        } finally {
            pool.shutdownNow();
        }

        long startDat = align(out.pos(), 0x10);
        if (multi) {
            byte[] t = "PSTITLEIMG000000".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(t, 0, psTitle, 0, 16);
            Sfo.put32(psTitle, 0x10, startDat - psar);
            Sfo.put32(psTitle, 0x284, startDat - psar + 0x2d31);
            putId(psTitle, 0x264, mainId);
            byte[] tb = Text.utf8Limit(title, 0x400 - 0x30c - 1);
            System.arraycopy(tb, 0, psTitle, 0x30c, tb.length);
            out.seek(psar);
            out.write(psTitle);
        }
        out.seek(startDat);
        byte[] sh = parts.startHeader.clone();
        Sfo.put32(sh, 20, parts.logo.length);
        out.write(sh);
        out.write(parts.logo);
        out.write(parts.startFooter);
        out.flush();
        ch.truncate(out.end());
        ch.force(false);
    }

    private static void putId(byte[] b, int o, String id) {
        byte[] s = ("_" + id.substring(0, 4) + "_" + id.substring(4, 9)).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(s, 0, b, o, s.length);
    }

    private void writeDisc(Out out, ExecutorService pool, int discNum, DiscEntry entry, String title,
                           long total, long[] done, Progress progress) throws IOException {
        Source src = entry.disc.data;
        long isoSize = align(src.size(), BLOCK);
        int blocks = (int) (isoSize / BLOCK);
        if (blocks * 32L > 0x100000 - 0x4000) throw new IOException("Disc image is too big");
        long base = out.pos();

        // block 1: PSISOIMG header with (for now) the padded size
        byte[] b1 = new byte[1024];
        System.arraycopy("PSISOIMG0000".getBytes(StandardCharsets.US_ASCII), 0, b1, 0, 12);
        Sfo.put32(b1, 12, isoSize + 0x100000);
        out.write(b1);
        // block 2: game ID
        byte[] b2 = new byte[1024];
        putId(b2, 0, entry.gameId);
        out.write(b2);
        // block 3: TOC, and where the disc data starts
        byte[] b3 = new byte[1024];
        System.arraycopy(entry.disc.toc, 0, b3, 0, Math.min(entry.disc.toc.length, 1020));
        Sfo.put32(b3, 0x3fc, 0x100000);
        out.write(b3);
        // block 4: audio track table (empty)
        out.write(new byte[1568]);
        // block 5: length (patched below) and title
        long p2 = out.pos();
        byte[] b5 = new byte[480];
        b5[8] = (byte) 0xFF; b5[9] = 0x07;
        byte[] tb = Text.utf8Limit(title, 128);
        System.arraycopy(tb, 0, b5, 12, tb.length);
        out.write(b5);
        out.write(new byte[11264]);
        // index table, filled in after compressing
        long indexPos = out.pos();
        byte[] index = new byte[blocks * 32];
        out.seek(base + 0x100000);

        long offset = 0;
        int chunk = threads * 4;
        byte[][] in = new byte[chunk][];
        for (int first = 0; first < blocks; first += chunk) {
            int n = Math.min(chunk, blocks - first);
            List<Future<byte[][]>> jobs = new ArrayList<>(n);
            for (int k = 0; k < n; k++) {
                if (in[k] == null) in[k] = new byte[BLOCK];
                src.read((long) (first + k) * BLOCK, in[k], 0, BLOCK);
                final byte[] buf = in[k];
                jobs.add(pool.submit(() -> compress(buf)));
            }
            for (int k = 0; k < n; k++) {
                byte[][] r;
                try {
                    r = jobs.get(k).get();
                } catch (Exception e) {
                    throw new IOException("Compression failed", e);
                }
                byte[] stored = r[0];
                int len = stored == null ? BLOCK : stored.length;
                int io = (first + k) * 32;
                Sfo.put32(index, io, offset);
                Sfo.put16(index, io + 4, len);
                System.arraycopy(r[1], 0, index, io + 8, 16);
                out.write(stored == null ? in[k] : stored, 0, len);
                offset += len;
            }
            done[0] += (long) n * BLOCK;
            if (progress != null && !progress.update(discNum, done[0], total)) throw new Cancelled();
        }

        out.seek(align(out.pos(), 0x10));
        long endOffset = out.pos() - base;
        out.seek(indexPos);
        out.write(index);
        byte[] four = new byte[4];
        Sfo.put32(four, 0, endOffset);
        out.seek(base + 12);
        out.write(four);
        Sfo.put32(four, 0, endOffset + 0x2d31);
        out.seek(p2);
        out.write(four);
        out.seek(base + endOffset);
    }

    /** {stored bytes or null if it didn't shrink, first 16 bytes of SHA-1 of the raw block}. */
    private byte[][] compress(byte[] buf) throws Exception {
        byte[] sha = MessageDigest.getInstance("SHA-1").digest(buf);
        Deflater d = new Deflater(level, true);
        try {
            d.setInput(buf);
            d.finish();
            byte[] o = new byte[BLOCK];
            int n = 0;
            while (!d.finished() && n < BLOCK) n += d.deflate(o, n, BLOCK - n);
            byte[] stored = null;
            if (d.finished() && n < BLOCK) {
                stored = new byte[n];
                System.arraycopy(o, 0, stored, 0, n);
            }
            return new byte[][]{stored, sha};
        } finally {
            d.end();
        }
    }

    static long align(long v, long a) { return (v + a - 1) / a * a; }

    /** Buffered positional writer over a file channel. Gaps read back as zeros. */
    private static final class Out {
        private final FileChannel ch;
        private final ByteBuffer buf = ByteBuffer.allocate(1 << 20);
        private long bufStart, end;

        Out(FileChannel ch) { this.ch = ch; }

        long pos() { return bufStart + buf.position(); }
        long end() { return Math.max(end, pos()); }

        void seek(long p) throws IOException {
            flush();
            bufStart = p;
        }

        void write(byte[] b) throws IOException { write(b, 0, b.length); }

        void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                if (!buf.hasRemaining()) flush();
                int n = Math.min(len, buf.remaining());
                buf.put(b, off, n);
                off += n; len -= n;
            }
            end = Math.max(end, pos());
        }

        void flush() throws IOException {
            buf.flip();
            long p = bufStart;
            while (buf.hasRemaining()) p += ch.write(buf, p);
            bufStart = p;
            buf.clear();
        }
    }
}
