package com.rocksync.app;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds and downloads the official Rockbox files for a player (the same "build-info" list Rockbox Utility reads),
 * and unpacks a Rockbox zip onto the player through Android's storage access.
 */
public class RockboxInstaller {
    public static final String BUILD_INFO = "https://download.rockbox.org/build-info";
    private static final String FALLBACK_VERSION = "4.0";
    private static final String FALLBACK_BUILD = "https://download.rockbox.org/release/%VERSION%/rockbox-%TARGET%-%VERSION%.zip";
    private static final String FALLBACK_FONTS = "https://download.rockbox.org/release/%VERSION%/rockbox-fonts-%VERSION%.zip";
    private static final String FALLBACK_BOOT = "https://download.rockbox.org/bootloader";
    /** Backup copies of the official files (same file names), for when download.rockbox.org can't be reached. */
    private static final String MIRROR = "https://raw.githubusercontent.com/Hatdagger/Android-1shots/main/rockbox-mirror/";

    public interface Progress { void update(String what, int percent); }

    /** Picks which files of a zip to unpack (paths use "/" and have no leading slash). */
    public interface Filter { boolean wants(String path); }

    /** Where to get each piece for one target. */
    public static class Release {
        public String version, buildUrl, fontsUrl, bootloaderUrl;
    }

    /** Reads build-info and works out the release for a target like "ipodvideo". Falls back to known URLs. */
    public static Release find(String target) {
        Map<String, String> ini = new HashMap<>();
        try {
            ini = parseIni(new String(get(BUILD_INFO, 1 << 20, null), "UTF-8"));
        } catch (Exception ignored) { }
        Release r = new Release();
        String v = ini.get("release/" + target);
        String direct = null;
        if (v != null && !v.trim().isEmpty()) {
            String[] parts = v.split(",");
            r.version = parts[0].trim();
            if (parts.length > 1 && !parts[1].trim().isEmpty()) direct = parts[1].trim();
        } else {
            r.version = FALLBACK_VERSION;
        }
        String build = direct != null ? direct : orElse(ini.get("release/build_url"), FALLBACK_BUILD);
        String fonts = orElse(ini.get("release/font_url"), FALLBACK_FONTS);
        r.buildUrl = fill(build, target, r.version);
        r.fontsUrl = fill(fonts, target, r.version);
        String boot = orElse(ini.get("bootloader/download_url"), FALLBACK_BOOT);
        while (boot.endsWith("/")) boot = boot.substring(0, boot.length() - 1);
        r.bootloaderUrl = boot + "/ipod/bootloader-" + target + ".ipod";
        return r;
    }

    private static String orElse(String a, String b) { return a == null || a.trim().isEmpty() ? b : a.trim(); }

    private static String fill(String s, String target, String version) {
        return s.replace("%TARGET%", target).replace("%VERSION%", version);
    }

    /** Minimal INI reader: "[section]" + "key=value" become "section/key". */
    static Map<String, String> parseIni(String text) {
        Map<String, String> m = new HashMap<>();
        String section = "";
        for (String raw : text.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) { section = line.substring(1, line.length() - 1).trim(); continue; }
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim(), val = line.substring(eq + 1).trim();
            if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) val = val.substring(1, val.length() - 1);
            m.put(section.isEmpty() ? k : section + "/" + k, val);
        }
        return m;
    }

    // ------------------------------------------------------------------ downloads

    private interface Fetch<T> { T from(String url) throws IOException; }

    /**
     * Tries the official address (twice, a few seconds apart), then the backup copy with the same file name.
     * When everything fails, the error is the official address's, in plain words.
     */
    private static <T> T withMirror(String url, Fetch<T> f) throws IOException {
        IOException first;
        try {
            return f.from(url);
        } catch (IOException e) {
            first = e;
        }
        if (!(first instanceof HttpError)) {
            try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
            try { return f.from(url); } catch (IOException e) { first = e; }
        }
        String name = Uri.parse(url).getLastPathSegment();
        if (name != null && url.startsWith("https://download.rockbox.org/") && !url.equals(BUILD_INFO)) {
            try { return f.from(MIRROR + name); } catch (IOException ignored) { }
        }
        if (first instanceof java.net.UnknownHostException)
            throw new IOException("This device couldn't find " + Uri.parse(url).getHost() + " on the internet. Check the "
                    + "Wi-Fi, and turn off any VPN, ad blocker or Private DNS, then try again. Nothing on the iPod was changed.");
        throw first;
    }

    private static class HttpError extends IOException {
        HttpError(String m) { super(m); }
    }

    /** Downloads a small file into memory. */
    public static byte[] get(final String url, final int max, final Progress p) throws IOException {
        return withMirror(url, new Fetch<byte[]>() {
            @Override public byte[] from(String u) throws IOException { return get1(u, max, p); }
        });
    }

    private static byte[] get1(String url, int max, Progress p) throws IOException {
        HttpURLConnection c = open(url);
        try {
            long total = c.getContentLengthLong();
            if (total > max) throw new IOException("File is too big");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(c.getInputStream(), out, total, max, p, "Downloading");
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    /** Downloads a file to disk (through a temp file, so a cut-off download never looks finished). */
    public static File download(final String url, final File dest, final String label, final Progress p) throws IOException {
        return withMirror(url, new Fetch<File>() {
            @Override public File from(String u) throws IOException { return download1(u, dest, label, p); }
        });
    }

    /** One attempt, no retry and no backup copy (used for theme previews). */
    static File download1(String url, File dest, String label, Progress p) throws IOException {
        File tmp = new File(dest.getPath() + ".part");
        HttpURLConnection c = open(url);
        try (OutputStream out = new FileOutputStream(tmp)) {
            long total = c.getContentLengthLong();
            copy(c.getInputStream(), out, total, Long.MAX_VALUE, p, label);
        } finally {
            c.disconnect();
        }
        if (dest.exists() && !dest.delete()) throw new IOException("Couldn't replace " + dest.getName());
        if (!tmp.renameTo(dest)) throw new IOException("Couldn't save " + dest.getName());
        return dest;
    }

    private static HttpURLConnection open(String url) throws IOException {
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "RockSync");
            int code = c.getResponseCode();
            if (code / 100 == 3) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) break;
                url = new URL(new URL(url), loc.replace(" ", "%20")).toString();   // some theme files have spaces in their names
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new HttpError("Download failed (HTTP " + code + ") for " + Uri.parse(url).getLastPathSegment());
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }

    private static void copy(InputStream in, OutputStream out, long total, long max, Progress p, String label) throws IOException {
        byte[] b = new byte[64 * 1024];
        long done = 0;
        int lastPct = -2;
        try (InputStream i = new BufferedInputStream(in)) {
            int n;
            while ((n = i.read(b)) > 0) {
                out.write(b, 0, n);
                done += n;
                if (done > max) throw new IOException("File is too big");
                if (p != null) {
                    int pct = total > 0 ? (int) (done * 100 / total) : -1;
                    if (pct != lastPct) { lastPct = pct; p.update(label, pct); }
                }
            }
        }
        if (total > 0 && done != total) throw new IOException("Download was cut off");
    }

    public static byte[] readFile(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (InputStream in = new FileInputStream(f)) {
            int got = 0;
            while (got < b.length) {
                int n = in.read(b, got, b.length - got);
                if (n < 0) throw new IOException("Short read");
                got += n;
            }
        }
        return b;
    }

    // ------------------------------------------------------------------ unpacking onto the player

    /** Unpacks a zip onto the player's top folder, replacing files that are already there. */
    public static class Unpacker {
        private final ContentResolver cr;
        private final Device.Player player;
        /** Folder path ("" = top) -> document id. */
        private final Map<String, String> dirs = new HashMap<>();
        /** Folder document id -> (lower-case name -> entry). */
        private final Map<String, Map<String, Device.Entry>> kids = new HashMap<>();

        public Unpacker(ContentResolver cr, Device.Player player) {
            this.cr = cr;
            this.player = player;
            dirs.put("", player.rootId);
        }

        private Map<String, Device.Entry> children(String dirId) {
            Map<String, Device.Entry> m = kids.get(dirId);
            if (m == null) {
                m = new HashMap<>();
                for (Device.Entry e : Device.list(cr, player, dirId))
                    if (e.name != null) m.put(e.name.toLowerCase(Locale.ROOT), e);
                kids.put(dirId, m);
            }
            return m;
        }

        private String dir(String path) throws IOException {
            String id = dirs.get(path);
            if (id != null) return id;
            int slash = path.lastIndexOf('/');
            String parent = dir(slash < 0 ? "" : path.substring(0, slash));
            String name = slash < 0 ? path : path.substring(slash + 1);
            Map<String, Device.Entry> m = children(parent);
            Device.Entry e = m.get(name.toLowerCase(Locale.ROOT));
            if (e != null && !e.isDir()) {
                if (!Device.delete(cr, player, e.docId)) throw new IOException("A file is in the way of the folder " + path);
                m.remove(name.toLowerCase(Locale.ROOT));
                e = null;
            }
            if (e == null) {
                Uri made;
                try { made = DocumentsContract.createDocument(cr, player.docUri(parent), Document.MIME_TYPE_DIR, name); }
                catch (Exception ex) { made = null; }
                if (made == null) throw new IOException("Couldn't make the folder " + path + " on the iPod");
                e = new Device.Entry();
                e.docId = DocumentsContract.getDocumentId(made);
                e.name = name;
                e.mime = Document.MIME_TYPE_DIR;
                m.put(name.toLowerCase(Locale.ROOT), e);
                kids.put(e.docId, new HashMap<String, Device.Entry>());
            }
            dirs.put(path, e.docId);
            return e.docId;
        }

        /** Unpacks every entry of the zip. Returns how many files were written. */
        public int unpack(File zipFile, String label, Progress p) throws IOException {
            return unpack(zipFile, label, p, null);
        }

        /** Like {@link #unpack(File, String, Progress)}, but only the files the filter wants. */
        public int unpack(File zipFile, String label, Progress p, Filter filter) throws IOException {
            int written = 0;
            try (ZipFile z = new ZipFile(zipFile)) {
                int total = z.size(), i = 0;
                java.util.Enumeration<? extends ZipEntry> en = z.entries();
                byte[] buf = new byte[64 * 1024];
                while (en.hasMoreElements()) {
                    ZipEntry ze = en.nextElement();
                    i++;
                    String name = ze.getName().replace('\\', '/');
                    while (name.startsWith("/")) name = name.substring(1);
                    if (name.isEmpty() || name.contains("../") || name.equals("..")) continue;
                    if (filter != null && (ze.isDirectory() || name.endsWith("/") || !filter.wants(name))) continue;
                    if (ze.isDirectory() || name.endsWith("/")) {
                        String d = name;
                        while (d.endsWith("/")) d = d.substring(0, d.length() - 1);
                        if (!d.isEmpty()) dir(d);
                        continue;
                    }
                    int slash = name.lastIndexOf('/');
                    String parentPath = slash < 0 ? "" : name.substring(0, slash);
                    String file = name.substring(slash + 1);
                    String parent = dir(parentPath);
                    Map<String, Device.Entry> m = children(parent);
                    Device.Entry old = m.get(file.toLowerCase(Locale.ROOT));
                    if (old != null) {
                        if (old.isDir()) throw new IOException("A folder is in the way of " + name);
                        if (!Device.delete(cr, player, old.docId)) throw new IOException("Couldn't replace " + name);
                        m.remove(file.toLowerCase(Locale.ROOT));
                    }
                    Uri made;
                    try { made = DocumentsContract.createDocument(cr, player.docUri(parent), "application/octet-stream", file); }
                    catch (Exception ex) { made = null; }
                    if (made == null) throw new IOException("Couldn't write " + name + " to the iPod");
                    String madeId = DocumentsContract.getDocumentId(made);
                    if (!madeId.toLowerCase(Locale.ROOT).endsWith("/" + file.toLowerCase(Locale.ROOT))
                            && !madeId.toLowerCase(Locale.ROOT).endsWith(":" + file.toLowerCase(Locale.ROOT))) {
                        Device.delete(cr, player, madeId);   // Android renamed it (e.g. "name (1)"): Rockbox wouldn't find it
                        throw new IOException("Android wouldn't save " + name + " under its own name");
                    }
                    try (InputStream in = z.getInputStream(ze); OutputStream out = cr.openOutputStream(made, "w")) {
                        if (out == null) throw new IOException("Couldn't write " + name);
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    Device.Entry e = new Device.Entry();
                    e.docId = madeId;
                    e.name = file;
                    e.mime = "application/octet-stream";
                    m.put(file.toLowerCase(Locale.ROOT), e);
                    written++;
                    p.update(label, (int) ((long) i * 100 / Math.max(1, total)));
                }
            }
            return written;
        }
    }
}
