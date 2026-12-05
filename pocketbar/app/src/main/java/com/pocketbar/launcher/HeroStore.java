package com.pocketbar.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.pocketbar.launcher.hero.Features;
import com.pocketbar.launcher.hero.PlayEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Playlists, listening history and mood-analysis results (the Local Hero database, adapted to
 * PocketBar). Songs are kept by file path; each path gets a fixed number the first time it's seen.
 */
class HeroStore extends SQLiteOpenHelper {

    HeroStore(Context c) { super(c, "playlists.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE songs (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT UNIQUE)");
        db.execSQL("CREATE TABLE plays (song INTEGER, started INTEGER, played INTEGER, duration INTEGER, completed INTEGER)");
        db.execSQL("CREATE TABLE features (song INTEGER PRIMARY KEY, size INTEGER, csv TEXT)");
        db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, created INTEGER, pos INTEGER)");
        db.execSQL("CREATE TABLE playlist_items (playlist INTEGER, pos INTEGER, song INTEGER)");
        db.execSQL("CREATE INDEX plays_song ON plays(song)");
        db.execSQL("CREATE INDEX items_pl ON playlist_items(playlist)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int a, int b) { }

    // ---- songs ------------------------------------------------------------------------

    /** path → number, for every song seen so far. */
    synchronized Map<String, Long> songIds() {
        Map<String, Long> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, path FROM songs", null)) {
            while (c.moveToNext()) out.put(c.getString(1), c.getLong(0));
        }
        return out;
    }

    synchronized Map<Long, String> songPaths() {
        Map<Long, String> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, path FROM songs", null)) {
            while (c.moveToNext()) out.put(c.getLong(0), c.getString(1));
        }
        return out;
    }

    synchronized long songId(String path) {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT id FROM songs WHERE path=?", new String[]{path})) {
            if (c.moveToFirst()) return c.getLong(0);
        }
        ContentValues v = new ContentValues(); v.put("path", path);
        return db.insert("songs", null, v);
    }

    /** Numbers for many paths at once (one transaction, for library scans). */
    synchronized Map<String, Long> songIds(List<String> paths) {
        Map<String, Long> known = songIds();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String p : paths) {
                if (known.containsKey(p)) continue;
                ContentValues v = new ContentValues(); v.put("path", p);
                known.put(p, db.insert("songs", null, v));
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        return known;
    }

    // ---- listening history -----------------------------------------------------------------

    synchronized void addPlay(PlayEvent e) {
        ContentValues v = new ContentValues();
        v.put("song", e.getTrackId()); v.put("started", e.getStartedAtMs()); v.put("played", e.getPlayedMs());
        v.put("duration", e.getDurationMs()); v.put("completed", e.getCompleted() ? 1 : 0);
        getWritableDatabase().insert("plays", null, v);
    }

    /** The last year of plays (older ones barely count anyway). */
    synchronized List<PlayEvent> plays() {
        List<PlayEvent> out = new ArrayList<>();
        long since = System.currentTimeMillis() - 365L * 86_400_000L;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT song, started, played, duration, completed FROM plays WHERE started > ?",
                new String[]{String.valueOf(since)})) {
            while (c.moveToNext()) out.add(new PlayEvent(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getInt(4) != 0));
        }
        return out;
    }

    // ---- mood analysis ---------------------------------------------------------------------

    /** song → {file size when analysed, features or null if it couldn't be read}. */
    synchronized Map<Long, Object[]> features() {
        Map<Long, Object[]> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT song, size, csv FROM features", null)) {
            while (c.moveToNext()) {
                String csv = c.getString(2);
                out.put(c.getLong(0), new Object[]{c.getLong(1), csv == null ? null : Features.Companion.fromCsv(csv)});
            }
        }
        return out;
    }

    synchronized void putFeatures(long song, long size, Features f) {
        ContentValues v = new ContentValues();
        v.put("song", song); v.put("size", size); v.put("csv", f == null ? null : f.toCsv());
        getWritableDatabase().insertWithOnConflict("features", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---- playlists -------------------------------------------------------------------------

    static class Playlist {
        final long id; final String name; final List<Long> songs;
        Playlist(long id, String name, List<Long> songs) { this.id = id; this.name = name; this.songs = songs; }
    }

    synchronized List<Playlist> playlists() {
        Map<Long, List<Long>> items = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT playlist, song FROM playlist_items ORDER BY playlist, pos", null)) {
            while (c.moveToNext()) {
                List<Long> l = items.get(c.getLong(0));
                if (l == null) items.put(c.getLong(0), l = new ArrayList<>());
                l.add(c.getLong(1));
            }
        }
        List<Playlist> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, name FROM playlists ORDER BY pos, created DESC", null)) {
            while (c.moveToNext()) {
                List<Long> l = items.get(c.getLong(0));
                out.add(new Playlist(c.getLong(0), c.getString(1), l != null ? l : new ArrayList<>()));
            }
        }
        return out;
    }

    synchronized Playlist playlist(long id) {
        for (Playlist p : playlists()) if (p.id == id) return p;
        return null;
    }

    synchronized long createPlaylist(String name, List<Long> songs) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE playlists SET pos = pos + 1");   // new ones go to the top
        ContentValues v = new ContentValues();
        v.put("name", name); v.put("created", System.currentTimeMillis()); v.put("pos", 0);
        long id = db.insert("playlists", null, v);
        setSongs(id, songs);
        return id;
    }

    synchronized void setSongs(long id, List<Long> songs) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("playlist_items", "playlist=?", new String[]{String.valueOf(id)});
            for (int i = 0; i < songs.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("playlist", id); v.put("pos", i); v.put("song", songs.get(i));
                db.insert("playlist_items", null, v);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void rename(long id, String name) {
        ContentValues v = new ContentValues(); v.put("name", name);
        getWritableDatabase().update("playlists", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void delete(long id) {
        getWritableDatabase().delete("playlist_items", "playlist=?", new String[]{String.valueOf(id)});
        getWritableDatabase().delete("playlists", "id=?", new String[]{String.valueOf(id)});
    }

    /** Saves the order of the playlists list. */
    synchronized void reorder(List<Long> ids) {
        SQLiteDatabase db = getWritableDatabase();
        for (int i = 0; i < ids.size(); i++) {
            ContentValues v = new ContentValues(); v.put("pos", i);
            db.update("playlists", v, "id=?", new String[]{String.valueOf(ids.get(i))});
        }
    }
}
