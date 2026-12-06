package com.longbox.app;

import android.content.Context;
import android.content.res.Resources;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Small helpers shared by every screen. */
final class Util {
    private Util() {}

    static int dp(float v) {
        return Math.round(v * Resources.getSystem().getDisplayMetrics().density);
    }

    static String ext(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int dot = name.lastIndexOf('.');
        if (dot <= slash) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static String baseName(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String n = name.substring(slash + 1);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    static String fileName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(slash + 1);
    }

    static boolean isImage(String name) {
        String n = fileName(name);
        if (n.startsWith(".") || n.startsWith("._")) return false;      // macOS junk files
        if (name.contains("__MACOSX")) return false;
        switch (ext(name)) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp":
            case "heic": case "heif": case "avif":
                return true;
        }
        return false;
    }

    static boolean isComic(String name) {
        switch (ext(name)) {
            case "cbz": case "cbr": case "cb7": case "cbt":
                return true;
        }
        return false;
    }

    /** Sorts "page2" before "page10", the way people expect. */
    static final Comparator<String> NATURAL = new Comparator<String>() {
        @Override public int compare(String a, String b) { return natural(a, b); }
    };

    static int natural(String a, String b) {
        String x = a.toLowerCase(Locale.ROOT), y = b.toLowerCase(Locale.ROOT);
        int i = 0, j = 0;
        while (i < x.length() && j < y.length()) {
            char c = x.charAt(i), d = y.charAt(j);
            if (Character.isDigit(c) && Character.isDigit(d)) {
                int si = i, sj = j;
                while (si < x.length() && x.charAt(si) == '0') si++;
                while (sj < y.length() && y.charAt(sj) == '0') sj++;
                int ei = si, ej = sj;
                while (ei < x.length() && Character.isDigit(x.charAt(ei))) ei++;
                while (ej < y.length() && Character.isDigit(y.charAt(ej))) ej++;
                int li = ei - si, lj = ej - sj;
                if (li != lj) return li - lj;
                for (int k = 0; k < li; k++) {
                    int diff = x.charAt(si + k) - y.charAt(sj + k);
                    if (diff != 0) return diff;
                }
                i = ei; j = ej;
            } else {
                if (c != d) return c - d;
                i++; j++;
            }
        }
        int r = (x.length() - i) - (y.length() - j);
        return r != 0 ? r : a.compareTo(b);
    }

    /** Comic files in the same folder, in reading order. */
    static List<File> comicsIn(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir == null ? null : dir.listFiles();
        if (all == null) return out;
        for (File f : all) if (f.isFile() && isComic(f.getName())) out.add(f);
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) { return natural(a.getName(), b.getName()); }
        });
        return out;
    }

    /** The comic that comes after this one in its folder, or null if it's the last. */
    static File nextComic(File current) {
        if (current == null) return null;
        List<File> list = comicsIn(current.getParentFile());
        for (int i = 0; i < list.size() - 1; i++) {
            if (list.get(i).getAbsolutePath().equals(current.getAbsolutePath())) return list.get(i + 1);
        }
        return null;
    }

    static boolean isZip(File f) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[4];
            return readFully(in, b) == 4 && b[0] == 'P' && b[1] == 'K'
                    && (b[2] == 3 || b[2] == 5 || b[2] == 7);
        } catch (IOException e) {
            return false;
        }
    }

    static int readFully(InputStream in, byte[] b) throws IOException {
        int n = 0;
        while (n < b.length) {
            int r = in.read(b, n, b.length - n);
            if (r < 0) break;
            n += r;
        }
        return n;
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(256 * 1024);
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
        return bo.toByteArray();
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static String hash(String s) {
        long h = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) h = 31 * h + s.charAt(i);
        return Long.toHexString(h);
    }

    /** Internal storage plus any SD cards / USB drives Android knows about. */
    static List<File> storageRoots(Context ctx) {
        List<File> roots = new ArrayList<>();
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null) roots.add(primary);
        File[] dirs = ctx.getExternalFilesDirs(null);
        if (dirs != null) {
            for (File d : dirs) {
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int cut = p.indexOf("/Android/data/");
                if (cut <= 0) continue;
                File root = new File(p.substring(0, cut));
                boolean dup = false;
                for (File r : roots) if (r.getAbsolutePath().equals(root.getAbsolutePath())) dup = true;
                if (!dup) roots.add(root);
            }
        }
        return roots;
    }

    static boolean isRoot(Context ctx, File dir) {
        for (File r : storageRoots(ctx)) if (r.getAbsolutePath().equals(dir.getAbsolutePath())) return true;
        return false;
    }

    static List<String> sorted(List<String> in) {
        String[] a = in.toArray(new String[0]);
        Arrays.sort(a, NATURAL);
        return new ArrayList<>(Arrays.asList(a));
    }
}
