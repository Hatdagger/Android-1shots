package com.duohome.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Finds the photos on the device and loads them at a sensible size for small-memory phones. */
final class Photos {

    static final class Photo {
        long id;
        int rotation;
        String album;
        Uri uri() { return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id); }
    }

    /** The list the grid is showing right now; the full-screen viewer flips through the same list. */
    static List<Photo> showing = new ArrayList<>();

    /** Every photo on the device, newest first. */
    static List<Photo> all(ContentResolver cr) {
        List<Photo> out = new ArrayList<>();
        String[] cols = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.ORIENTATION};
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                Photo p = new Photo();
                p.id = c.getLong(0);
                p.album = c.getString(1);
                if (p.album == null || p.album.isEmpty()) p.album = "Other";
                p.rotation = c.getInt(2);
                out.add(p);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** A small square-ish picture for the grid. */
    static Bitmap thumb(ContentResolver cr, Photo p, int size) {
        if (Build.VERSION.SDK_INT >= 29) {
            try { return cr.loadThumbnail(p.uri(), new Size(size, size), null); } catch (Throwable ignored) { }
        }
        return decode(cr, p, size, true);
    }

    /** The picture for full-screen viewing, no bigger than `size` on its long side (roughly). */
    static Bitmap full(ContentResolver cr, Photo p, int size) {
        return decode(cr, p, size, false);
    }

    private static Bitmap decode(ContentResolver cr, Photo p, int size, boolean thumb) {
        try {
            Uri uri = p.uri();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;

            int sample = 1;
            if (thumb) {
                // keep the short side at least `size`
                while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= size) sample *= 2;
            } else {
                // bring the long side down to about `size`
                while (Math.max(o.outWidth, o.outHeight) / sample > size) sample *= 2;
            }

            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            if (thumb) d.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b;
            try (InputStream in = cr.openInputStream(uri)) { b = BitmapFactory.decodeStream(in, null, d); }
            if (b != null && p.rotation % 360 != 0) {
                Matrix m = new Matrix();
                m.postRotate(p.rotation);
                b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            }
            return b;
        } catch (Throwable t) {   // includes running out of memory on a huge picture
            return null;
        }
    }

    private Photos() { }
}
