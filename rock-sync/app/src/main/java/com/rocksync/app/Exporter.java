package com.rocksync.app;

import android.content.ContentResolver;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Saves music and videos into a folder on this phone or tablet, so any music app here can play them too.
 * The folder is one the person picked, reached through Android's storage access like the player is.
 */
public class Exporter {
    /** Live progress for the "Save to this device" row. */
    public static class State {
        public volatile boolean running;
        public volatile int done, total, saved, skipped, failed;
        public volatile String current = "";
        /** What happened, shown until the next export starts. */
        public volatile String message;
    }

    public static final State STATE = new State();
    /** Set to stop the running export after the current chunk. */
    static volatile boolean stop;

    static final String VIDEOS = "Videos";

    interface Source { InputStream open() throws Exception; }

    private final Context ctx;
    private final ContentResolver cr;
    private final Device.Player to = new Device.Player();
    private final Map<String, String> dirs = new HashMap<>();
    /** Playlist folders written to: folder path -> playlist name. */
    private final Map<String, String> albums = new HashMap<>();

    public Exporter(Context c) throws Exception {
        ctx = c.getApplicationContext();
        cr = ctx.getContentResolver();
        String tree = new Prefs(ctx).exportTree();
        if (tree == null) throw new Exception("Choose a folder first");
        to.tree = Uri.parse(tree);
        to.rootId = DocumentsContract.getTreeDocumentId(to.tree);
        if (!Device.exists(cr, to, to.rootId))
            throw new Exception("The folder on this device can't be opened. Choose it again in Settings.");
    }

    /** Saves a finished download. Returns false when it was already there. */
    public boolean save(Item it, File f) throws Exception {
        String folder = it.isVideo() ? VIDEOS : "";
        String sub = it.album != null ? it.album : it.isVideo() ? null : it.artist;
        if (sub != null) folder += (folder.isEmpty() ? "" : "/") + Device.safeName(sub);
        if (it.album != null) albums.put(folder, Device.safeName(it.album));
        return copy(() -> new FileInputStream(f), f.length(), folder, fileName(it, f.getName()), false);
    }

    /** Saves one file from the player. path is where it is on the player, like "Music/Daft Punk/Song.mp3". */
    public boolean saveFromPlayer(Device.Player from, Device.Entry e, String path) throws Exception {
        String target = targetPath(path, new Prefs(ctx));
        int cut = target.lastIndexOf('/');
        return copy(() -> cr.openInputStream(from.docUri(e.docId)), e.size,
                cut < 0 ? "" : target.substring(0, cut), target.substring(cut + 1), true);
    }

    /** The player's music folder becomes the chosen folder itself, and its video folder becomes "Videos" inside it. */
    static String targetPath(String path, Prefs prefs) {
        String m = prefs.musicFolder() + "/", v = prefs.videoFolder() + "/";
        if (path.regionMatches(true, 0, m, 0, m.length())) return path.substring(m.length());
        if (path.regionMatches(true, 0, v, 0, v.length())) return VIDEOS + "/" + path.substring(v.length());
        return path;
    }

    /** Name a queue item gets on the player and in the folder; playlist songs start with their number. */
    static String fileName(Item it, String raw) {
        String name = Device.safeName(Downloader.stripExt(raw)) + "." + Downloader.extOf(raw);
        if (it.album != null && it.track > 0) name = String.format(java.util.Locale.US, "%02d - %s", it.track, name);
        return name;
    }

    private boolean copy(Source src, long size, String folder, String name, boolean stoppable) throws Exception {
        // One file at a time, so a new download and a running export never make the same folder twice
        synchronized (STATE) { return copyOne(src, size, folder, name, stoppable); }
    }

    private boolean copyOne(Source src, long size, String folder, String name, boolean stoppable) throws Exception {
        String dir = dirs.get(folder);
        if (dir == null) {
            dir = Device.ensureDir(cr, to, folder);
            dirs.put(folder, dir);
        }
        Device.Entry old = Device.child(cr, to, dir, name);
        if (old != null && !old.isDir() && old.size == size && size > 0) return false;

        InputStream in = src.open();
        if (in == null) throw new Exception("Couldn't read " + name);
        Uri made = null;
        long n = 0;
        try {
            if (old != null && !Device.delete(cr, to, old.docId)) throw new Exception("Couldn't replace the old " + name);
            // octet-stream keeps the file name exactly as given
            made = DocumentsContract.createDocument(cr, to.docUri(dir), "application/octet-stream", name);
            if (made == null) throw new Exception("Couldn't create the file in the folder");
            OutputStream out = cr.openOutputStream(made, "w");
            if (out == null) throw new Exception("Couldn't write to the folder");
            try {
                byte[] b = new byte[256 * 1024];
                int r;
                while ((r = in.read(b)) > 0) {
                    if (stoppable && stop) throw new Exception("Stopped");
                    out.write(b, 0, r);
                    n += r;
                }
            } finally {
                out.close();
            }
            if (size > 0 && n != size) throw new Exception("Only part of " + name + " could be read");
        } catch (Exception e) {
            // never leave half a song behind
            if (made != null) try { DocumentsContract.deleteDocument(cr, made); } catch (Exception ignored) { }
            throw e;
        } finally {
            in.close();
        }
        scan(DocumentsContract.getDocumentId(made));
        return true;
    }

    /** Tells Android about the new file, so music apps list it straight away. */
    private void scan(String docId) {
        if (!Device.AUTHORITY.equals(to.tree.getAuthority())) return;
        int c = docId.indexOf(':');
        if (c < 0) return;
        String vol = docId.substring(0, c), rel = docId.substring(c + 1);
        String base = vol.equals("primary") ? "/storage/emulated/0/" : vol.equals("home") ? "/storage/emulated/0/Documents/" : "/storage/" + vol + "/";
        MediaScannerConnection.scanFile(ctx, new String[]{base + rel}, null, null);
    }

    /** Writes a playlist file next to the songs of each playlist saved since the last call. */
    public void writePlaylists() {
        for (Map.Entry<String, String> e : albums.entrySet()) {
            String dir = dirs.get(e.getKey());
            if (dir != null) writePlaylist(cr, to, dir, e.getValue());
        }
        albums.clear();
    }

    /** Writes an .m3u8 playlist into a folder, listing its songs in track order. */
    static void writePlaylist(ContentResolver cr, Device.Player p, String dirId, String title) {
        try {
            List<String> names = new ArrayList<>();
            for (Device.Entry f : Device.list(cr, p, dirId)) {
                String ext = Downloader.extOf(f.name);
                if (f.isDir() || f.name.startsWith(".") || ext.equals("m3u8") || ext.equals("m3u")) continue;
                names.add(f.name);
            }
            Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
            StringBuilder b = new StringBuilder();
            for (String n : names) b.append(n).append("\n");
            String file = title + ".m3u8";
            Device.Entry old = Device.child(cr, p, dirId, file);
            if (old != null) Device.delete(cr, p, old.docId);
            Uri made = DocumentsContract.createDocument(cr, p.docUri(dirId), "application/octet-stream", file);
            if (made == null) return;
            OutputStream out = cr.openOutputStream(made, "w");
            out.write(b.toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) { }
    }

    /** Is this a file worth saving from the player (music, video or a playlist)? */
    static boolean isMedia(String name) {
        return name != null && !name.startsWith(".") && name.toLowerCase(java.util.Locale.US)
                .matches(".*\\.(mp3|m4a|m4b|aac|opus|ogg|oga|flac|wav|aif|aiff|wma|ape|wv|mpc|alac|mpg|mpeg|m2v|mp4|m4v|avi|mkv|webm|m3u8?)");
    }

    /** Downloads in the queue that can be saved now (files picked on the phone are already here). */
    static List<Item> exportable(QueueStore store) {
        List<Item> out = new ArrayList<>();
        for (Item i : store.snapshot())
            if (Item.FROM_YOUTUBE.equals(i.source) && i.localPath != null && !i.exported
                    && (i.state == Item.READY || i.state == Item.FAILED)) out.add(i);
        return out;
    }

    /** The chosen folder in words, like "Music › RockSync". */
    static String folderName(String tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
            int c = id.indexOf(':');
            if (c < 0) return "Chosen folder";
            String vol = id.substring(0, c), rel = id.substring(c + 1);
            String top = vol.equals("primary") ? "" : vol.equals("home") ? "Documents" : "SD card";
            if (top.isEmpty() && rel.isEmpty()) return "Internal storage";
            return (top + (top.isEmpty() || rel.isEmpty() ? "" : "/") + rel).replace("/", " › ");
        } catch (Exception e) {
            return "Chosen folder";
        }
    }
}
