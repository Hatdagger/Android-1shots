package com.longbox.app;

import android.content.Context;

import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * One comic: a list of page images, in reading order.
 * CBZ files are read straight from the ZIP. CBR / CB7 / CBT files are unpacked once
 * into the app's cache by the 7-Zip engine (that copes with RAR5 too), then read from there.
 */
abstract class Book implements Closeable {

    interface Progress { void onProgress(int done, int total); }

    final File file;
    final List<String> pages = new ArrayList<>();
    /** From ComicInfo.xml: the comic says it reads right to left. */
    boolean manga;
    /** From ComicInfo.xml: the comic says it's a long-strip webtoon. */
    boolean webtoon;

    Book(File file) { this.file = file; }

    int count() { return pages.size(); }

    abstract InputStream stream(int page) throws IOException;

    byte[] bytes(int page) throws IOException {
        try (InputStream in = stream(page)) {
            return Util.readAll(in);
        }
    }

    /** Width and height of a page without decoding the whole picture. */
    int[] size(int page) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = new java.io.BufferedInputStream(stream(page), 64 * 1024)) {
            android.graphics.BitmapFactory.decodeStream(in, null, o);
        } catch (Exception ignored) {}
        return new int[]{Math.max(1, o.outWidth), Math.max(1, o.outHeight)};
    }

    @Override public void close() {}

    static Book open(Context ctx, File f, Progress p) throws Exception {
        if (Util.isZip(f)) {
            try {
                return new ZipBook(f);
            } catch (Exception e) {
                // Fall through to 7-Zip, which is more forgiving of odd ZIPs.
            }
        }
        return SevenBook.open(ctx, f, p);
    }

    void readComicInfo(String xml) {
        if (xml == null) return;
        String x = xml.toLowerCase(Locale.ROOT).replace(" ", "");
        if (x.contains("<manga>yesandrighttoleft</manga>")) manga = true;
        if (x.contains("<format>webtoon</format>") || x.contains("<format>webcomic</format>")) webtoon = true;
    }

    // ------------------------------------------------------------------ CBZ

    static final class ZipBook extends Book {
        private final ZipFile zip;
        private final Map<String, ZipEntry> entries = new HashMap<>();

        ZipBook(File f) throws IOException {
            super(f);
            ZipFile z;
            try {
                z = new ZipFile(f);
                // Touch every name: a ZIP made on old Windows may not be UTF-8.
                Enumeration<? extends ZipEntry> e = z.entries();
                while (e.hasMoreElements()) e.nextElement().getName();
            } catch (IllegalArgumentException bad) {
                if (android.os.Build.VERSION.SDK_INT < 24) throw new IOException(bad);
                z = new ZipFile(f, Charset.forName("CP437"));
            }
            zip = z;
            List<String> names = new ArrayList<>();
            String info = null;
            Enumeration<? extends ZipEntry> e = zip.entries();
            while (e.hasMoreElements()) {
                ZipEntry en = e.nextElement();
                if (en.isDirectory()) continue;
                String n = en.getName();
                if (Util.isImage(n)) {
                    names.add(n);
                    entries.put(n, en);
                } else if (Util.fileName(n).equalsIgnoreCase("ComicInfo.xml")) {
                    try (InputStream in = zip.getInputStream(en)) {
                        info = new String(Util.readAll(in), "UTF-8");
                    } catch (Exception ignored) {}
                }
            }
            pages.addAll(Util.sorted(names));
            readComicInfo(info);
        }

        @Override InputStream stream(int page) throws IOException {
            return zip.getInputStream(entries.get(pages.get(page)));
        }

        @Override public void close() {
            try { zip.close(); } catch (IOException ignored) {}
        }

        static byte[] cover(File f) throws IOException {
            try (ZipFile z = new ZipFile(f)) {
                List<String> names = new ArrayList<>();
                Enumeration<? extends ZipEntry> e = z.entries();
                while (e.hasMoreElements()) {
                    ZipEntry en = e.nextElement();
                    if (!en.isDirectory() && Util.isImage(en.getName())) names.add(en.getName());
                }
                if (names.isEmpty()) return null;
                try (InputStream in = z.getInputStream(z.getEntry(Util.sorted(names).get(0)))) {
                    return Util.readAll(in);
                }
            }
        }
    }

    // ------------------------------------------------------------------ CBR / CB7 / CBT

    static final class SevenBook extends Book {
        private final File dir;

        private SevenBook(File f, File dir) {
            super(f);
            this.dir = dir;
        }

        @Override InputStream stream(int page) throws IOException {
            return new FileInputStream(new File(dir, page + ".p"));
        }

        static File cacheDir(Context ctx, File f) {
            File root = new File(ctx.getCacheDir(), "books");
            return new File(root, Util.hash(f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified()));
        }

        static SevenBook open(Context ctx, File f, Progress p) throws Exception {
            File dir = cacheDir(ctx, f);
            File done = new File(dir, "done");
            if (!done.exists()) {
                Util.deleteTree(dir);
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                tidyCache(dir.getParentFile(), dir);
                unpack(f, dir, p);
                //noinspection ResultOfMethodCallIgnored
                done.createNewFile();
            }
            //noinspection ResultOfMethodCallIgnored
            dir.setLastModified(System.currentTimeMillis());
            SevenBook b = new SevenBook(f, dir);
            String list = readText(new File(dir, "list.txt"));
            if (list != null) {
                for (String line : list.split("\n")) if (!line.isEmpty()) b.pages.add(line);
            }
            b.readComicInfo(readText(new File(dir, "comicinfo.xml")));
            return b;
        }

        /** Keeps only the few most recently read unpacked comics. */
        private static void tidyCache(File root, File keep) {
            File[] all = root.listFiles();
            if (all == null || all.length <= 4) return;
            Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            int kept = 0;
            for (File d : all) {
                if (d.equals(keep)) continue;
                if (kept < 3) { kept++; continue; }
                Util.deleteTree(d);
            }
        }

        private static String readText(File f) {
            if (!f.exists()) return null;
            try (InputStream in = new FileInputStream(f)) {
                return new String(Util.readAll(in), "UTF-8");
            } catch (IOException e) {
                return null;
            }
        }

        private static void unpack(File f, File dir, Progress p) throws Exception {
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                IInArchive arc = SevenZip.openInArchive(null, new RandomAccessFileInStream(raf));
                try {
                    int n = arc.getNumberOfItems();
                    List<String> names = new ArrayList<>();
                    Map<String, Integer> byName = new HashMap<>();
                    int infoIndex = -1;
                    for (int i = 0; i < n; i++) {
                        Object folder = arc.getProperty(i, PropID.IS_FOLDER);
                        if (Boolean.TRUE.equals(folder)) continue;
                        String path = String.valueOf(arc.getProperty(i, PropID.PATH));
                        if (Util.isImage(path)) {
                            names.add(path);
                            byName.put(path, i);
                        } else if (Util.fileName(path).equalsIgnoreCase("ComicInfo.xml")) {
                            infoIndex = i;
                        }
                    }
                    List<String> order = Util.sorted(names);
                    final Map<Integer, String> outName = new HashMap<>();
                    for (int k = 0; k < order.size(); k++) outName.put(byName.get(order.get(k)), k + ".p");
                    if (infoIndex >= 0) outName.put(infoIndex, "comicinfo.xml");

                    int[] indices = new int[outName.size()];
                    int c = 0;
                    for (Integer i : outName.keySet()) indices[c++] = i;
                    Arrays.sort(indices);

                    StringBuilder list = new StringBuilder();
                    for (String s : order) list.append(s.replace('\n', ' ')).append('\n');
                    try (OutputStream os = new FileOutputStream(new File(dir, "list.txt"))) {
                        os.write(list.toString().getBytes("UTF-8"));
                    }

                    final int total = indices.length;
                    final int[] finished = {0};
                    final Progress prog = p;
                    final File outDir = dir;
                    arc.extract(indices, false, new IArchiveExtractCallback() {
                        FileOutputStream cur;

                        void closeCur() {
                            if (cur != null) {
                                try { cur.close(); } catch (IOException ignored) {}
                                cur = null;
                            }
                        }

                        @Override
                        public ISequentialOutStream getStream(int index, ExtractAskMode mode) throws SevenZipException {
                            closeCur();
                            if (mode != ExtractAskMode.EXTRACT) return null;
                            String name = outName.get(index);
                            if (name == null) return null;
                            try {
                                cur = new FileOutputStream(new File(outDir, name));
                            } catch (IOException e) {
                                throw new SevenZipException("Can't write to the cache", e);
                            }
                            final FileOutputStream os = cur;
                            return new ISequentialOutStream() {
                                @Override public int write(byte[] data) throws SevenZipException {
                                    try {
                                        os.write(data);
                                    } catch (IOException e) {
                                        throw new SevenZipException("Can't write to the cache", e);
                                    }
                                    return data.length;
                                }
                            };
                        }

                        @Override public void prepareOperation(ExtractAskMode mode) {}

                        @Override public void setOperationResult(ExtractOperationResult result) {
                            closeCur();
                            finished[0]++;
                            if (prog != null) prog.onProgress(finished[0], total);
                        }

                        @Override public void setTotal(long t) {}

                        @Override public void setCompleted(long done) {}
                    });
                } finally {
                    arc.close();
                }
            }
        }

        /** First page only, for the cover picture in the library. */
        static byte[] cover(Context ctx, File f) throws Exception {
            File dir = cacheDir(ctx, f);
            if (new File(dir, "done").exists() && new File(dir, "0.p").exists()) {
                try (InputStream in = new FileInputStream(new File(dir, "0.p"))) {
                    return Util.readAll(in);
                }
            }
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                IInArchive arc = SevenZip.openInArchive(null, new RandomAccessFileInStream(raf));
                try {
                    int n = arc.getNumberOfItems();
                    List<String> names = new ArrayList<>();
                    Map<String, Integer> byName = new HashMap<>();
                    for (int i = 0; i < n; i++) {
                        if (Boolean.TRUE.equals(arc.getProperty(i, PropID.IS_FOLDER))) continue;
                        String path = String.valueOf(arc.getProperty(i, PropID.PATH));
                        if (Util.isImage(path)) { names.add(path); byName.put(path, i); }
                    }
                    if (names.isEmpty()) return null;
                    Collections.sort(names, Util.NATURAL);
                    final int want = byName.get(names.get(0));
                    final ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    arc.extract(new int[]{want}, false, new IArchiveExtractCallback() {
                        @Override public ISequentialOutStream getStream(int index, ExtractAskMode mode) {
                            if (index != want || mode != ExtractAskMode.EXTRACT) return null;
                            return new ISequentialOutStream() {
                                @Override public int write(byte[] data) {
                                    bo.write(data, 0, data.length);
                                    return data.length;
                                }
                            };
                        }
                        @Override public void prepareOperation(ExtractAskMode mode) {}
                        @Override public void setOperationResult(ExtractOperationResult r) {}
                        @Override public void setTotal(long t) {}
                        @Override public void setCompleted(long c) {}
                    });
                    return bo.toByteArray();
                } finally {
                    arc.close();
                }
            }
        }
    }

    static byte[] cover(Context ctx, File f) throws Exception {
        if (Util.isZip(f)) {
            try {
                return ZipBook.cover(f);
            } catch (Exception ignored) {}
        }
        return SevenBook.cover(ctx, f);
    }
}
