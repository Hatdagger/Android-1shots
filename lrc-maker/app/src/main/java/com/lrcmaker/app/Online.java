package com.lrcmaker.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** Looks lyrics up on LRCLIB, a free public lyrics database. Only the song's name, artist, album and length are sent. */
public class Online {
    static String BASE = "https://lrclib.net/api/";

    public static class Hit {
        public String title, artist, album, synced, plain;
        public long duration;
        public boolean instrumental;

        static Hit of(JSONObject o) {
            Hit h = new Hit();
            h.title = text(o, "trackName");
            h.artist = text(o, "artistName");
            h.album = text(o, "albumName");
            h.synced = text(o, "syncedLyrics");
            h.plain = text(o, "plainLyrics");
            h.duration = Math.round(o.optDouble("duration", 0) * 1000);
            h.instrumental = o.optBoolean("instrumental");
            return h;
        }

        private static String text(JSONObject o, String k) { return o.isNull(k) ? "" : o.optString(k, "").trim(); }
    }

    /** The best match for this song, or null. Throws when the site can't be reached. */
    public static Hit find(Song s) throws IOException {
        String title = Names.title(s.title), artist = Names.artist(s.artist);
        if (title.isEmpty()) return null;
        List<Hit> hits = new ArrayList<>();
        if (!artist.isEmpty()) {
            String r = get("get?track_name=" + enc(title) + "&artist_name=" + enc(artist)
                    + (s.duration > 0 ? "&duration=" + Math.round(s.duration / 1000.0) : ""));
            if (r != null) try { hits.add(Hit.of(new JSONObject(r))); } catch (Exception ignored) { }
            Hit h = pick(s, title, artist, hits);
            if (h != null && !h.synced.isEmpty()) return h;
            hits.addAll(list("search?track_name=" + enc(title) + "&artist_name=" + enc(artist)));
        } else hits.addAll(list("search?q=" + enc(title)));
        return pick(s, title, artist, hits);
    }

    static Hit pick(Song s, String title, String artist, List<Hit> hits) {
        Hit best = null;
        double top = 0;
        for (Hit h : hits) {
            if (h.synced.isEmpty() && h.plain.isEmpty() && !h.instrumental) continue;
            float t = Names.alike(title, Names.title(h.title));
            float a = artist.isEmpty() ? (containsAll(s.path, h.artist) ? 1 : 0) : Names.alike(artist, Names.artist(h.artist));
            if (t < 0.75f || a < 0.7f) continue;
            double off = s.duration > 0 && h.duration > 0 ? Math.abs(s.duration - h.duration) / 1000.0 : 2;
            // times only fit the same recording; words alone may come from a longer or shorter version
            boolean timed = !h.synced.isEmpty() && off <= 3;
            if (!timed && (off > 40 || (h.plain.isEmpty() && !h.instrumental))) continue;
            if (h.instrumental && off > 3) continue;
            double score = (timed ? 100 : h.instrumental ? 20 : 40) + t * 10 + a * 10 - off;
            if (score > top) {
                top = score;
                best = h;
                if (!timed && !h.synced.isEmpty()) h.synced = "";
            }
        }
        return best;
    }

    private static boolean containsAll(String path, String artist) {
        List<String> in = Aligner.tokens(path), want = Aligner.tokens(artist);
        return !want.isEmpty() && in.containsAll(want);
    }

    /** What the person types into "Search by name". */
    public static List<Hit> search(String q) throws IOException {
        List<Hit> r = new ArrayList<>();
        for (Hit h : list("search?q=" + enc(q))) if (!h.synced.isEmpty() || !h.plain.isEmpty()) r.add(h);
        return r;
    }

    private static List<Hit> list(String path) throws IOException {
        List<Hit> out = new ArrayList<>();
        String r = get(path);
        if (r != null) try {
            JSONArray a = new JSONArray(r);
            for (int i = 0; i < a.length(); i++) out.add(Hit.of(a.getJSONObject(i)));
        } catch (Exception ignored) { }
        return out;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    private static String get(String path) throws IOException {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection h = (HttpURLConnection) new URL(BASE + path).openConnection();
            h.setRequestProperty("User-Agent", "LRC Maker for Android");
            h.setConnectTimeout(10000);
            h.setReadTimeout(20000);
            int code = h.getResponseCode();
            if (code == 200) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                try (InputStream in = h.getInputStream()) { while ((n = in.read(buf)) > 0) b.write(buf, 0, n); }
                return b.toString("UTF-8");
            }
            h.disconnect();
            if (code == 404 || code == 400) return null;
            if (attempt >= 2) throw new IOException("the lyrics site said " + code);
            try { Thread.sleep(1500L * (attempt + 1)); } catch (InterruptedException e) { throw new IOException("stopped"); }
        }
    }
}
