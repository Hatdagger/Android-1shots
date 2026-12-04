package com.pbpmaker.app;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Turns any picture into the PSP menu icon (ICON0.PNG, 80x80). */
final class Icons {
    private Icons() {}

    static final int SIZE = 80;

    static Bitmap load(ContentResolver cr, Uri uri) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
            int sample = 1;
            while (o.outWidth / (sample * 2) >= SIZE * 2 && o.outHeight / (sample * 2) >= SIZE * 2) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap src;
            try (InputStream in = cr.openInputStream(uri)) { src = BitmapFactory.decodeStream(in, null, o2); }
            if (src == null) return null;
            Bitmap out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            float scale = Math.min((float) SIZE / src.getWidth(), (float) SIZE / src.getHeight());
            int w = Math.max(1, Math.round(src.getWidth() * scale)), h = Math.max(1, Math.round(src.getHeight() * scale));
            int x = (SIZE - w) / 2, y = (SIZE - h) / 2;
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            new Canvas(out).drawBitmap(src, null, new Rect(x, y, x + w, y + h), p);
            src.recycle();
            return out;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    static byte[] png(Bitmap b) {
        if (b == null) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        return o.toByteArray();
    }
}
