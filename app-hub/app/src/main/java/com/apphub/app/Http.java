package com.apphub.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Small HTTP helper. GitHub only allows 60 unsigned API calls an hour, so every answer is kept
 * with its ETag: asking again with the ETag costs nothing when nothing changed, and the kept copy
 * is also used when the device is offline or the limit is used up.
 */
final class Http {
    private Http() { }

    interface Progress { void onProgress(long done, long total); }

    /** True when the last get() had to fall back to a saved copy. */
    static volatile boolean usedSaved;

    static String get(Context c, String url) throws Exception {
        OldTls.install(c);
        SharedPreferences p = c.getSharedPreferences("http", Context.MODE_PRIVATE);
        File saved = new File(c.getCacheDir(), "http-" + Integer.toHexString(url.hashCode()));
        String etag = saved.exists() ? p.getString("etag:" + url, null) : null;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setRequestProperty("Accept", "application/vnd.github+json");
            h.setRequestProperty("User-Agent", "AppHub");
            if (etag != null) h.setRequestProperty("If-None-Match", etag);
            h.setUseCaches(false);
            h.setConnectTimeout(15000);
            h.setReadTimeout(20000);
            int code = h.getResponseCode();
            if (code == 304 && saved.exists()) return read(new FileInputStream(saved));
            if (code != 200) {
                String msg = code == 403 || code == 429 ? "GitHub's limit for this hour is used up" : "HTTP " + code;
                h.disconnect();
                throw new Exception(msg);
            }
            String body = read(h.getInputStream());
            try (OutputStream o = new FileOutputStream(saved)) { o.write(body.getBytes("UTF-8")); }
            p.edit().putString("etag:" + url, h.getHeaderField("ETag")).apply();
            return body;
        } catch (Exception e) {
            if (saved.exists()) { usedSaved = true; return read(new FileInputStream(saved)); }
            throw e;
        }
    }

    static void download(Context c, String url, File to, Progress progress) throws Exception {
        OldTls.install(c);
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "AppHub");
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        // GitHub sends release files from another host; older Android won't follow that on its own
        for (int hops = 0; hops < 5; hops++) {
            int code = h.getResponseCode();
            if (code < 300 || code >= 400) break;
            URL next = new URL(h.getURL(), h.getHeaderField("Location"));
            h.disconnect();
            h = (HttpURLConnection) next.openConnection();
            h.setRequestProperty("User-Agent", "AppHub");
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
        }
        if (h.getResponseCode() != 200) throw new Exception("download failed (HTTP " + h.getResponseCode() + ")");
        long total = h.getContentLength();
        try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[32768];
            long done = 0, shown = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (done - shown > 200_000) { shown = done; progress.onProgress(done, total); }
            }
        }
    }

    private static String read(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
