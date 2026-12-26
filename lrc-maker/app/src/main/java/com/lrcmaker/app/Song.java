package com.lrcmaker.app;

import android.content.Context;
import android.database.Cursor;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** A song on the device. */
public class Song {
    public String path, title, artist, album;
    public long duration;
    public boolean hasLrc;
    /** False when the artist came out of the file name or isn't known at all. */
    public boolean tagged;

    public File file() { return new File(path); }
    public File lrc() { return lrcFor(path); }

    public static File lrcFor(String path) {
        int dot = path.lastIndexOf('.'), slash = path.lastIndexOf('/');
        return new File((dot > slash ? path.substring(0, dot) : path) + ".lrc");
    }

    /** Every song Android knows about, by artist and title. */
    public static List<Song> all(Context c) {
        List<Song> out = new ArrayList<>();
        Map<String, Set<String>> folders = new HashMap<>();
        String[] cols = {MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION};
        // no value yet = Android has seen the file but not read its tags
        String where = "(" + MediaStore.Audio.Media.IS_MUSIC + " != 0 OR " + MediaStore.Audio.Media.IS_MUSIC + " IS NULL)";
        try (Cursor q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, where, null, null)) {
            while (q != null && q.moveToNext()) {
                Song s = of(q.getString(0), q.getString(1), q.getString(2), q.getString(3), q.getLong(4));
                if (s == null) continue;
                File f = s.file();
                Set<String> names = folders.get(f.getParent());
                if (names == null) {
                    names = new HashSet<>();
                    String[] l = f.getParentFile() == null ? null : f.getParentFile().list();
                    if (l != null) for (String n : l) names.add(n.toLowerCase(Locale.ROOT));
                    folders.put(f.getParent(), names);
                }
                if (!names.isEmpty() && !names.contains(f.getName().toLowerCase(Locale.ROOT))) continue;   // deleted since Android last looked
                s.hasLrc = names.contains(s.lrc().getName().toLowerCase(Locale.ROOT));
                out.add(s);
            }
        }
        Collections.sort(out, (a, b) -> {
            int r = a.artist.compareToIgnoreCase(b.artist);
            return r != 0 ? r : a.title.compareToIgnoreCase(b.title);
        });
        return out;
    }

    static Song of(String path, String title, String artist, String album, long duration) {
        if (path == null) return null;
        Song s = new Song();
        s.path = path;
        s.duration = duration;
        String name = new File(path).getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        s.artist = artist == null || artist.equals("<unknown>") ? "" : artist.trim();
        s.album = album == null || album.equals("<unknown>") ? "" : album.trim();
        s.tagged = !s.artist.isEmpty();
        // Without a title tag, Android gives the file name as the title
        boolean noTitle = title == null || title.trim().isEmpty() || title.trim().equals(name);
        if (noTitle || !s.tagged) {
            String[] at = Names.split(noTitle ? name : title);
            s.title = at[1];
            if (!s.tagged) s.artist = at[0];
        } else s.title = title.trim();
        return s;
    }
}
