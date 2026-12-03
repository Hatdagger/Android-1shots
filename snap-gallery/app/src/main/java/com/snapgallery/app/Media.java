package com.snapgallery.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the photos and videos Android already knows about (no folder scanning, so it's quick). */
final class Media {

    static final class Item {
        long id;
        boolean video;
        long bucket;
        String album;
        long durationMs;
        long expires;     // trash only: when Android deletes it for good (seconds)

        Uri uri() {
            return ContentUris.withAppendedId(video
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                    : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id);
        }
    }

    static final class Album {
        long bucket;
        String name;
        final List<Item> items = new ArrayList<>();
    }

    /** Everything, newest first. trash = true lists only what's in the Trash. */
    static List<Item> load(ContentResolver cr, boolean trash) {
        List<Item> out = new ArrayList<>();
        String[] cols = {
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.MediaColumns.BUCKET_ID,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                MediaStore.MediaColumns.DURATION,
                MediaStore.MediaColumns.DATE_EXPIRES};
        Bundle q = new Bundle();
        q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                MediaStore.Files.FileColumns.MEDIA_TYPE + " IN ("
                        + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + ","
                        + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")");
        // newest first: when it was taken if known, otherwise when it was added
        q.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "COALESCE(" + MediaStore.MediaColumns.DATE_TAKEN + ", "
                        + MediaStore.MediaColumns.DATE_ADDED + " * 1000) DESC");
        if (trash) q.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY);

        try (Cursor c = cr.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), cols, q, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                Item it = new Item();
                it.id = c.getLong(0);
                it.video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                it.bucket = c.getLong(2);
                it.album = c.getString(3);
                if (it.album == null || it.album.isEmpty()) it.album = "Other";
                it.durationMs = c.isNull(4) ? 0 : c.getLong(4);
                it.expires = c.isNull(5) ? 0 : c.getLong(5);
                out.add(it);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Groups the items into albums (folders); the album with the newest item comes first. */
    static List<Album> albums(List<Item> all) {
        Map<Long, Album> map = new LinkedHashMap<>();
        for (Item it : all) {
            Album a = map.get(it.bucket);
            if (a == null) {
                a = new Album();
                a.bucket = it.bucket;
                a.name = it.album;
                map.put(it.bucket, a);
            }
            a.items.add(it);
        }
        return new ArrayList<>(map.values());
    }

    static List<Uri> uris(List<Item> items) {
        List<Uri> out = new ArrayList<>(items.size());
        for (Item it : items) out.add(it.uri());
        return out;
    }

    static String count(List<Item> items) {
        int p = 0, v = 0;
        for (Item it : items) if (it.video) v++; else p++;
        if (v == 0) return p + (p == 1 ? " photo" : " photos");
        if (p == 0) return v + (v == 1 ? " video" : " videos");
        return p + (p == 1 ? " photo, " : " photos, ") + v + (v == 1 ? " video" : " videos");
    }

    static String duration(long ms) {
        long s = ms / 1000;
        if (s >= 3600) return String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format("%d:%02d", s / 60, s % 60);
    }

    // ---- The lists the screens share, so going back is instant (no re-reading). ----

    static List<Item> all = new ArrayList<>();
    static List<Item> trash = new ArrayList<>();
    /** What the viewer flips through: whichever grid opened it. */
    static List<Item> viewing = new ArrayList<>();

    private Media() { }
}
