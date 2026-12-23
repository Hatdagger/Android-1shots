package com.rocksync.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads YouTube thumbnails for the queue, cached in memory and on disk. */
public class Thumbs {
    private static final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final ExecutorService pool = Executors.newFixedThreadPool(3);
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** Loads any small picture (theme previews), cached the same way. */
    public static void loadUrl(final Context c, final String url, final ImageView into) {
        if (url != null && url.equals(into.getTag()) && into.getDrawable() != null) return;
        into.setTag(url);
        into.setImageDrawable(null);
        if (url == null) return;
        Bitmap b = mem.get(url);
        if (b != null) { into.setImageBitmap(b); return; }
        final File cache = new File(c.getCacheDir(), "thumbs/t" + Integer.toHexString(url.hashCode()) + "_" + url.length());
        pool.execute(new Runnable() {
            @Override public void run() {
                if (!url.equals(into.getTag())) return;   // scrolled past already
                Bitmap bm = null;
                try {
                    if (!cache.exists()) {
                        cache.getParentFile().mkdirs();
                        RockboxInstaller.download1(url, cache, "", null);
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(cache.getPath(), o);
                    o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 640);
                    o.inJustDecodeBounds = false;
                    bm = BitmapFactory.decodeFile(cache.getPath(), o);
                    if (bm == null) cache.delete();
                } catch (Exception ignored) { }
                final Bitmap done = bm;
                if (done == null) return;
                mem.put(url, done);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (url.equals(into.getTag())) into.setImageBitmap(done);
                    }
                });
            }
        });
    }

    public static void load(final Context c, final String videoId, final ImageView into) {
        into.setTag(videoId);
        if (videoId == null) { into.setImageDrawable(null); return; }
        Bitmap b = mem.get(videoId);
        if (b != null) { into.setImageBitmap(b); return; }
        into.setImageDrawable(null);
        final File cache = new File(c.getCacheDir(), "thumbs/" + videoId + ".jpg");
        pool.execute(new Runnable() {
            @Override public void run() {
                Bitmap bm = null;
                try {
                    if (!cache.exists()) {
                        cache.getParentFile().mkdirs();
                        HttpURLConnection h = (HttpURLConnection) new URL("https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg").openConnection();
                        h.setConnectTimeout(8000);
                        h.setReadTimeout(8000);
                        InputStream in = h.getInputStream();
                        FileOutputStream out = new FileOutputStream(cache);
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        out.close();
                        in.close();
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 2;
                    bm = BitmapFactory.decodeFile(cache.getPath(), o);
                } catch (Exception ignored) { }
                final Bitmap done = bm;
                if (done == null) return;
                mem.put(videoId, done);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (videoId.equals(into.getTag())) into.setImageBitmap(done);
                    }
                });
            }
        });
    }
}
