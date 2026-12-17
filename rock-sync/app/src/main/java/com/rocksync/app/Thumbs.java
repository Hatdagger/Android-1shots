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
