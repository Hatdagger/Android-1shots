package com.lrcmaker.app;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** The listening pack: the speech model whisper.cpp needs, downloaded once. */
public class Models {
    /** Which size: 1 = quick, 2 = accurate. The numbers are also what Ears.open expects. */
    public static final int QUICK = 1, ACCURATE = 2;

    static String BASE = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/";

    public interface Progress { void onPercent(int pct); }

    static String name(int size) { return size == QUICK ? "ggml-base-q5_1.bin" : "ggml-small-q5_1.bin"; }
    static long bytes(int size) { return size == QUICK ? 59707625L : 190085487L; }
    public static String mb(int size) { return size == QUICK ? "60 MB" : "190 MB"; }

    public static int chosen(Context c) { return Store.prefs(c).getInt("model", ACCURATE); }
    public static void choose(Context c, int size) { Store.prefs(c).edit().putInt("model", size).apply(); }

    public static File file(Context c, int size) { return new File(c.getFilesDir(), name(size)); }
    public static boolean have(Context c, int size) { return file(c, size).exists(); }

    /** Downloads the pack, carrying on where an earlier try stopped. */
    public static void download(Context c, int size, Decoder.Stop stop, Progress p) throws IOException {
        File done = file(c, size), part = new File(done.getPath() + ".part");
        if (done.exists()) return;
        if (c.getFilesDir().getUsableSpace() < bytes(size) - part.length() + 50_000_000L)
            throw new IOException("not enough free space, " + mb(size) + " needed");
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (stop.stopped()) throw new IOException("stopped");
            try {
                fetch(BASE + name(size), part, bytes(size), stop, p);
                if (!part.renameTo(done)) throw new IOException("couldn't store the listening pack");
                return;
            } catch (IOException e) {
                last = e;
                if (stop.stopped()) break;
                try { Thread.sleep(2000L * (attempt + 1)); } catch (InterruptedException x) { break; }
            }
        }
        throw last;
    }

    private static void fetch(String url, File part, long expect, Decoder.Stop stop, Progress p) throws IOException {
        long have = part.length();
        String sha = null;
        HttpURLConnection h = null;
        for (int hop = 0; ; hop++) {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setRequestProperty("User-Agent", "LRC Maker for Android");
            h.setRequestProperty("Accept-Encoding", "identity");
            if (have > 0) h.setRequestProperty("Range", "bytes=" + have + "-");
            int code = h.getResponseCode();
            String tag = h.getHeaderField("X-Linked-ETag");      // the file's SHA-256, sent with the redirect
            if (tag != null && tag.replace("\"", "").matches("[0-9a-f]{64}")) sha = tag.replace("\"", "");
            if (code >= 300 && code < 400 && hop < 6) {
                String to = h.getHeaderField("Location");
                h.disconnect();
                if (to == null) throw new IOException("the download moved");
                url = new URL(new URL(url), to).toString();
                continue;
            }
            if (code == 416) { h.disconnect(); break; }          // already complete
            if (code != 200 && code != 206) { h.disconnect(); throw new IOException("the download site said " + code); }
            if (code == 200) have = 0;
            long left = h.getContentLengthLong(), total = left > 0 ? have + left : 0;
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(part, have > 0)) {
                byte[] buf = new byte[1 << 16];
                int n, shown = -1;
                while ((n = in.read(buf)) > 0) {
                    if (stop.stopped()) throw new IOException("stopped");
                    out.write(buf, 0, n);
                    have += n;
                    int pct = (int) Math.min(100, have * 100 / expect);
                    if (pct != shown) p.onPercent(shown = pct);
                }
            }
            // what did arrive is kept, and the next try carries on from there
            if (have < total) throw new IOException("the download was cut off");
            break;
        }
        boolean magic = false;
        try (FileInputStream in = new FileInputStream(part)) {
            byte[] m = new byte[4];
            magic = in.read(m) == 4 && m[0] == 'l' && m[1] == 'm' && m[2] == 'g' && m[3] == 'g';
        }
        if (magic && sha == null && part.length() < expect * 9 / 10) throw new IOException("the download was cut off");
        if (!magic || (sha != null && !sha.equals(sha256(part)))) {
            part.delete();
            throw new IOException("the download was damaged");
        }
    }

    private static String sha256(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) d.update(buf, 0, n);
            StringBuilder b = new StringBuilder();
            for (byte x : d.digest()) b.append(String.format(Locale.US, "%02x", x));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }
}
