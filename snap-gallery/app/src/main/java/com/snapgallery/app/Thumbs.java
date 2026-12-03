package com.snapgallery.app;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Loads small preview pictures using the thumbnails Android already keeps, and remembers
 * them in memory. The newest request goes first, so whatever you've just scrolled to shows up
 * before the rows you flew past.
 */
final class Thumbs {

    private static LruCache<String, Bitmap> cache;
    private static final Handler main = new Handler(Looper.getMainLooper());

    // last-in-first-out queue: newest request is loaded first
    private static final ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override public boolean offer(Runnable r) { return offerFirst(r); }
            });

    static void init(Context c) {
        if (cache != null) return;
        int mb = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getLargeMemoryClass();
        cache = new LruCache<String, Bitmap>(mb * 1024 * 1024 / 5) {
            @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
        };
    }

    static void forget() { if (cache != null) cache.evictAll(); }

    /** The remembered grid thumbnail, if there is one (lets the viewer show something instantly). */
    static Bitmap peek(Media.Item it, int size) {
        return cache == null ? null : cache.get((it.video ? "v" : "i") + it.id + "@" + size);
    }

    /** Puts the thumbnail for `it` into `iv`, now if it's remembered, otherwise when it's loaded. */
    static void show(Context c, ImageView iv, Media.Item it, int size) {
        init(c);
        final String key = (it.video ? "v" : "i") + it.id + "@" + size;
        iv.setTag(key);
        Bitmap b = cache.get(key);
        iv.setImageBitmap(b);
        if (b != null) return;
        final Context app = c.getApplicationContext();
        pool.execute(() -> {
            if (!key.equals(iv.getTag())) return;     // scrolled away before its turn came
            Bitmap got = null;
            try {
                got = app.getContentResolver().loadThumbnail(it.uri(), new Size(size, size), null);
            } catch (Throwable ignored) { }
            if (got == null) return;
            final Bitmap ready = got;
            main.post(() -> {
                cache.put(key, ready);
                if (key.equals(iv.getTag())) iv.setImageBitmap(ready);
            });
        });
    }

    private Thumbs() { }
}
