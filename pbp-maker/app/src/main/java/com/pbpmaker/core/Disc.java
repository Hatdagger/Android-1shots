package com.pbpmaker.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One PlayStation disc, ready to pack: the data track as raw 2352-byte sectors, and the
 * disc's table of contents. Audio tracks are listed in the TOC but not packed, since the
 * PSP can't play CD audio stored as raw tracks.
 */
public class Disc implements AutoCloseable {
    public static final int RAW = 2352;

    public final Source data;
    public final byte[] toc;
    public final boolean cooked;
    public final int audioTracks;

    private Disc(Source data, byte[] toc, boolean cooked, int audioTracks) {
        this.data = data;
        this.toc = toc;
        this.cooked = cooked;
        this.audioTracks = audioTracks;
    }

    @Override public void close() throws IOException { data.close(); }

    // ---------------------------------------------------------------- loading

    /** Opens a .cue, .bin, .img or .iso by name. */
    public static Disc open(FileAccess dir, String name) throws IOException {
        if (name.toLowerCase(Locale.ROOT).endsWith(".cue")) {
            Source s = dir.open(name);
            byte[] b = new byte[(int) Math.min(s.size(), 256 * 1024)];
            s.read(0, b, 0, b.length);
            s.close();
            return fromCue(new String(b, StandardCharsets.ISO_8859_1), name, dir);
        }
        return fromImage(dir, name);
    }

    /** A lone image file: one data track, raw or 2048-byte sectors. */
    public static Disc fromImage(FileAccess dir, String name) throws IOException {
        Source s = dir.open(name);
        boolean raw = looksRaw(s);
        if (!raw && s.size() % 2048 != 0 && s.size() % RAW == 0) raw = true;
        Source data = raw ? s : new CookedSource(s);
        long sectors = data.size() / RAW;
        List<Track> tracks = new ArrayList<>();
        tracks.add(new Track(1, false, 0));
        return new Disc(data, buildToc(tracks, sectors), !raw, 0);
    }

    static boolean looksRaw(Source s) throws IOException {
        if (s.size() < RAW) return false;
        byte[] h = new byte[12];
        s.read(0, h, 0, 12);
        if (h[0] != 0 || h[11] != 0) return false;
        for (int i = 1; i <= 10; i++) if (h[i] != (byte) 0xFF) return false;
        return true;
    }

    // ---------------------------------------------------------------- cue sheets

    static final class Track {
        final int number;
        final boolean audio;
        final long start; // absolute sector of INDEX 01 (0 = disc start, before the 2s lead-in)
        Track(int number, boolean audio, long start) { this.number = number; this.audio = audio; this.start = start; }
    }

    private static final class CueTrack {
        int number;
        String mode;
        int fileIndex;
        long index0 = -1, index1 = -1; // sectors within the file
        long pregap;
    }

    public static Disc fromCue(String text, String cueName, FileAccess dir) throws IOException {
        List<String> files = new ArrayList<>();
        List<CueTrack> cts = new ArrayList<>();
        CueTrack cur = null;
        for (String raw : text.split("\r\n|\r|\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String up = line.toUpperCase(Locale.ROOT);
            if (up.startsWith("FILE ")) {
                files.add(fileName(line.substring(5)));
            } else if (up.startsWith("TRACK ")) {
                String[] p = line.split("\\s+");
                if (files.isEmpty()) throw new IOException("Cue sheet has a TRACK before any FILE");
                cur = new CueTrack();
                cur.number = Integer.parseInt(p[1]);
                cur.mode = p.length > 2 ? p[2].toUpperCase(Locale.ROOT) : "MODE2/2352";
                cur.fileIndex = files.size() - 1;
                cts.add(cur);
            } else if (up.startsWith("INDEX ") && cur != null) {
                String[] p = line.split("\\s+");
                int idx = Integer.parseInt(p[1]);
                long sec = msf(p[2]);
                if (idx == 0) cur.index0 = sec;
                else if (idx == 1) cur.index1 = sec;
            } else if (up.startsWith("PREGAP ") && cur != null) {
                cur.pregap = msf(line.split("\\s+")[1]);
            }
        }
        if (cts.isEmpty()) throw new IOException("No tracks in " + cueName);

        // resolve the files; a renamed .bin next to a one-file cue is still found
        String[] real = new String[files.size()];
        for (int i = 0; i < files.size(); i++) {
            real[i] = dir.find(files.get(i));
            if (real[i] == null && files.size() == 1) real[i] = guessBin(dir, cueName);
            if (real[i] == null) throw new IOException("Missing file: " + files.get(i));
        }

        CueTrack first = cts.get(0);
        if (first.mode.equals("AUDIO")) throw new IOException("First track is audio — not a PlayStation game disc");
        boolean cooked = first.mode.endsWith("/2048");
        if (first.mode.endsWith("/2336")) throw new IOException("MODE2/2336 images aren't supported — use a 2352 .bin");
        int fileSector = cooked ? 2048 : RAW;

        // absolute positions
        long[] fileStart = new long[files.size()];
        long pos = 0;
        for (int i = 0; i < files.size(); i++) {
            fileStart[i] = pos;
            int ss = sectorSizeOfFile(cts, i, fileSector);
            pos += dir.size(real[i]) / ss;
        }
        List<Track> tracks = new ArrayList<>();
        long gaps = 0;
        int audio = 0;
        for (CueTrack t : cts) {
            gaps += t.pregap;
            long idx1 = t.index1 >= 0 ? t.index1 : Math.max(0, t.index0);
            boolean isAudio = t.mode.equals("AUDIO");
            if (isAudio) audio++;
            tracks.add(new Track(t.number, isAudio, fileStart[t.fileIndex] + gaps + idx1));
        }
        long totalSectors = pos + gaps;

        // the data track: from track 1 up to where track 2 starts in the same file
        long dataStart = first.index1 >= 0 ? first.index1 : 0;
        long dataEnd = dir.size(real[first.fileIndex]) / fileSector;
        if (cts.size() > 1 && cts.get(1).fileIndex == first.fileIndex) {
            CueTrack t2 = cts.get(1);
            long s2 = t2.index0 >= 0 ? t2.index0 : t2.index1;
            if (s2 > dataStart) dataEnd = s2;
        }
        Source file = dir.open(real[first.fileIndex]);
        Source data;
        if (dataStart == 0 && dataEnd * fileSector >= file.size()) {
            data = file;
        } else {
            data = new WindowSource(file, dataStart * fileSector, (dataEnd - dataStart) * fileSector);
        }
        if (cooked) data = new CookedSource(data);
        return new Disc(data, buildToc(tracks, totalSectors), cooked, audio);
    }

    private static int sectorSizeOfFile(List<CueTrack> cts, int file, int fallback) {
        for (CueTrack t : cts) {
            if (t.fileIndex == file) {
                if (t.mode.endsWith("/2048")) return 2048;
                if (t.mode.endsWith("/2336")) return 2336;
                return RAW;
            }
        }
        return fallback;
    }

    private static String guessBin(FileAccess dir, String cueName) {
        String base = cueName.substring(0, cueName.length() - 4);
        for (String ext : new String[]{".bin", ".img", ".iso"}) {
            String f = dir.find(base + ext);
            if (f != null) return f;
        }
        return null;
    }

    private static String fileName(String rest) {
        rest = rest.trim();
        if (rest.startsWith("\"")) {
            int end = rest.indexOf('"', 1);
            return end > 0 ? rest.substring(1, end) : rest.substring(1);
        }
        int sp = rest.lastIndexOf(' ');
        return sp > 0 ? rest.substring(0, sp).trim() : rest;
    }

    private static long msf(String s) {
        String[] p = s.split(":");
        return (Long.parseLong(p[0]) * 60 + Long.parseLong(p[1])) * 75 + Long.parseLong(p[2]);
    }

    // ---------------------------------------------------------------- TOC

    private static byte bcd(long v) { return (byte) ((v / 10 % 10) * 16 + v % 10); }

    private static void putMsf(byte[] b, int off, long frames) {
        b[off] = bcd(frames / 75 / 60);
        b[off + 1] = bcd(frames / 75 % 60);
        b[off + 2] = bcd(frames % 75);
    }

    /** The disc TOC in the 10-bytes-per-entry form the PSP's PS1 emulator reads. */
    static byte[] buildToc(List<Track> tracks, long totalSectors) {
        byte[] toc = new byte[10 * (tracks.size() + 3)];
        Track first = tracks.get(0), last = tracks.get(tracks.size() - 1);
        int o = 0;
        // A0: first track, disc type (0x20 = CD-ROM XA)
        toc[o] = (byte) (first.audio ? 0x01 : 0x41); toc[o + 2] = (byte) 0xA0;
        toc[o + 7] = bcd(first.number); toc[o + 8] = 0x20;
        o += 10;
        // A1: last track
        toc[o] = (byte) (last.audio ? 0x01 : 0x41); toc[o + 2] = (byte) 0xA1;
        toc[o + 7] = bcd(last.number);
        o += 10;
        // A2: lead-out
        toc[o] = 0x01; toc[o + 2] = (byte) 0xA2;
        putMsf(toc, o + 7, totalSectors + 150);
        o += 10;
        for (Track t : tracks) {
            toc[o] = (byte) (t.audio ? 0x01 : 0x41);
            toc[o + 2] = bcd(t.number);
            putMsf(toc, o + 3, t.start);
            putMsf(toc, o + 7, t.start + 150);
            o += 10;
        }
        return toc;
    }

    /** A window into another source. */
    static final class WindowSource implements Source {
        private final Source s;
        private final long start, len;
        WindowSource(Source s, long start, long len) { this.s = s; this.start = start; this.len = len; }
        @Override public long size() { return len; }
        @Override public void read(long pos, byte[] b, int off, int n) throws IOException {
            int want = (int) Math.max(0, Math.min(n, len - pos));
            if (want > 0) s.read(start + pos, b, off, want);
            if (want < n) java.util.Arrays.fill(b, off + want, off + n, (byte) 0);
        }
        @Override public void close() throws IOException { s.close(); }
    }
}
