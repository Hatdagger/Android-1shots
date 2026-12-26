package com.lrcmaker.app;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;

/** Reads and writes the .lrc files, and keeps the settings. */
public class Store {
    /** Android won't let the app write in that folder until the person picks it (SD cards on Android 10 and older). */
    public static class NeedsFolder extends IOException {
        NeedsFolder() { super("Android needs your OK to save on the SD card"); }
    }

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    public static boolean canRead(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public static String read(File f) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        }
        byte[] raw = b.toByteArray();
        if (raw.length > 1 && raw[0] == (byte) 0xFF && raw[1] == (byte) 0xFE) return new String(raw, "UTF-16");
        try {
            return java.nio.charset.Charset.forName("UTF-8").newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString();
        } catch (java.nio.charset.CharacterCodingException e) { return new String(raw, "windows-1252"); }   // older .lrc files
    }

    public static void write(Context c, File f, String text) throws IOException {
        byte[] data = text.getBytes("UTF-8");
        // into a second file first, so a full disk can't leave half a file where good lyrics were
        File tmp = new File(f.getPath() + ".tmp");
        try {
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(data); o.getFD().sync(); }
            if (tmp.renameTo(f)) return;
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
            return;
        } catch (IOException e) {
            Uri u = document(c, f);
            if (u == null) {
                if (onCard(f)) throw new NeedsFolder();
                throw new IOException("couldn't save next to the song: " + e.getMessage());
            }
            OutputStream o = c.getContentResolver().openOutputStream(u, "wt");
            if (o == null) throw new IOException("couldn't save next to the song");
            try { o.write(data); } finally { o.close(); }
        } finally { tmp.delete(); }
    }

    private static boolean onCard(File f) {
        return Build.VERSION.SDK_INT < 30 && !f.getPath().startsWith(Environment.getExternalStorageDirectory().getPath());
    }

    /** The file through a folder the person allowed, made if it isn't there yet. */
    private static Uri document(Context c, File f) {
        String[] p = f.getPath().split("/", 4);          // "", "storage", "1234-ABCD", "Music/x.lrc"
        if (p.length < 4 || !p[1].equals("storage")) return null;
        String id = p[2] + ":" + p[3];
        for (UriPermission g : c.getContentResolver().getPersistedUriPermissions()) {
            if (!g.isWritePermission()) continue;
            String root = DocumentsContract.getTreeDocumentId(g.getUri());
            if (!id.startsWith(root.endsWith(":") ? root : root + "/")) continue;
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(g.getUri(), id);
            if (f.exists()) return doc;
            int slash = id.lastIndexOf('/');
            String parent = slash > 0 ? id.substring(0, slash) : p[2] + ":";
            try {
                return DocumentsContract.createDocument(c.getContentResolver(),
                        DocumentsContract.buildDocumentUriUsingTree(g.getUri(), parent), "application/octet-stream", f.getName());
            } catch (Exception e) { return null; }
        }
        return null;
    }

    public static boolean delete(Context c, File f) {
        if (f.delete()) return true;
        Uri u = f.exists() ? document(c, f) : null;
        try { return u != null && DocumentsContract.deleteDocument(c.getContentResolver(), u); } catch (Exception e) { return false; }
    }

    /** Songs whose words were made by ear and haven't been looked over yet. */
    public static synchronized Set<String> toCheck(Context c) { return new HashSet<>(prefs(c).getStringSet("check", new HashSet<>())); }

    public static synchronized void setCheck(Context c, String path, boolean on) {
        Set<String> s = toCheck(c);
        if (on ? s.add(path) : s.remove(path)) prefs(c).edit().putStringSet("check", s).apply();
    }

    public static boolean online(Context c) { return prefs(c).getBoolean("online", true); }
    public static boolean listen(Context c) { return prefs(c).getBoolean("listen", true); }
    /** For Japanese songs. */
    public static boolean romaji(Context c) { return prefs(c).getBoolean("romaji", true); }
    public static boolean english(Context c) { return prefs(c).getBoolean("english", true); }
    public static boolean keepJapanese(Context c) { return prefs(c).getBoolean("keepJapanese", false); }
    public static String language(Context c) { return prefs(c).getString("language", "auto"); }
}
