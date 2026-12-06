package com.longbox.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Picture decoding, plus the cover thumbnails shown in the library. */
final class Images {
    private Images() {}

    /** Safe size for one picture on the screen (GPUs refuse bigger ones). */
    static final int MAX_SIDE = 4096;

    static Bitmap decodeFit(byte[] data, int targetW, int targetH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int w = o.outWidth, h = o.outHeight;
        int s = 1;
        while (w / (s * 2) >= targetW && h / (s * 2) >= targetH) s *= 2;
        while (w / s > MAX_SIDE * 2 || h / s > MAX_SIDE * 2) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        Bitmap b;
        try {
            b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (OutOfMemoryError oom) {
            o.inSampleSize = s * 2;
            b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        }
        if (b == null) return null;
        if (b.getWidth() > MAX_SIDE || b.getHeight() > MAX_SIDE) {
            float k = Math.min(MAX_SIDE / (float) b.getWidth(), MAX_SIDE / (float) b.getHeight());
            Bitmap small = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                    Math.max(1, Math.round(b.getHeight() * k)), true);
            if (small != b) b.recycle();
            b = small;
        }
        return b;
    }

    // ------------------------------------------------------------------ covers

    private static final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** Shows the comic's first page in the image view, loading it in the background. */
    static void cover(final Context ctx, final File comic, final ImageView into) {
        final String key = comic.getAbsolutePath() + "|" + comic.lastModified();
        into.setTag(key);
        Bitmap hit = mem.get(key);
        if (hit != null) { into.setImageBitmap(hit); return; }
        into.setImageDrawable(null);
        final Context app = ctx.getApplicationContext();
        worker.execute(new Runnable() {
            @Override public void run() {
                if (!key.equals(into.getTag())) return;   // scrolled away already
                final Bitmap b = loadCover(app, comic, key);
                if (b == null) return;
                mem.put(key, b);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(into.getTag())) into.setImageBitmap(b);
                    }
                });
            }
        });
    }

    private static Bitmap loadCover(Context ctx, File comic, String key) {
        File dir = new File(ctx.getCacheDir(), "covers");
        File f = new File(dir, Util.hash(key) + ".jpg");
        if (f.exists()) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) return b;
        }
        try {
            byte[] data = Book.cover(ctx, comic);
            if (data == null) return null;
            Bitmap big = decodeFit(data, Util.dp(80), Util.dp(120));
            if (big == null) return null;
            int w = Util.dp(80);
            int h = Math.max(1, Math.round(big.getHeight() * (w / (float) big.getWidth())));
            Bitmap b = Bitmap.createScaledBitmap(big, w, Math.min(h, w * 3), true);
            if (b != big) big.recycle();
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            try (FileOutputStream os = new FileOutputStream(f)) {
                b.compress(Bitmap.CompressFormat.JPEG, 85, os);
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Small preview of an image file or content:// picture, for the comic maker. */
    static Bitmap thumb(Context ctx, android.net.Uri uri, int side) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (java.io.InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            int s = 1;
            while (o.outWidth / (s * 2) >= side && o.outHeight / (s * 2) >= side) s *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = s;
            try (java.io.InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, d);
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
