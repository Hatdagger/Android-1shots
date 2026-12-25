package com.rocksync.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/** Downloads from YouTube with yt-dlp and turns videos into files Rockbox can play, using FFmpeg. */
public class Downloader {
    public interface Progress { void update(String stage, float percent); }

    private static boolean ready;
    private static volatile Process ffmpegProcess;
    private static volatile String runningId;
    private static volatile boolean cancelled;

    private final Context ctx;
    private final Prefs prefs;

    public Downloader(Context c) {
        ctx = c.getApplicationContext();
        prefs = new Prefs(ctx);
    }

    /** Unpacks the downloader the first time, and keeps yt-dlp itself up to date (YouTube changes often). */
    public synchronized void prepare(Progress p) throws Exception {
        if (!ready) {
            p.update("Getting the downloader ready…", -1);
            YoutubeDL.getInstance().init(ctx);
            FFmpeg.getInstance().init(ctx);
            ready = true;
        }
        if (System.currentTimeMillis() - prefs.lastDownloaderUpdate() > 12L * 3600 * 1000) {
            p.update("Updating the downloader…", -1);
            try {
                YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel._STABLE);
                prefs.setLastDownloaderUpdate(System.currentTimeMillis());
            } catch (Exception ignored) {
                // Offline or GitHub busy: try again next time, use what we have
            }
        }
    }

    /** Forces a downloader update now (Settings button). Returns the new version. */
    public String updateNow() throws Exception {
        synchronized (this) {
            if (!ready) {
                YoutubeDL.getInstance().init(ctx);
                FFmpeg.getInstance().init(ctx);
                ready = true;
            }
        }
        YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel._STABLE);
        prefs.setLastDownloaderUpdate(System.currentTimeMillis());
        return YoutubeDL.getInstance().versionName(ctx);
    }

    public String version() {
        try { return YoutubeDL.getInstance().versionName(ctx); } catch (Exception e) { return null; }
    }

    /** Stops whatever download or conversion is running. */
    public static void cancelCurrent() {
        cancelled = true;
        String id = runningId;
        if (id != null) try { YoutubeDL.getInstance().destroyProcessById(id); } catch (Exception ignored) { }
        Process fp = ffmpegProcess;
        if (fp != null) fp.destroy();
    }

    public static File stagingDir(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File d = new File(base, "ready");
        d.mkdirs();
        return d;
    }

    /** A playlist's name and its videos (id, title), in order. */
    public static class Playlist {
        public String title;
        public List<String[]> entries = new ArrayList<>();
    }

    /** Reads a playlist's contents without downloading anything (Mixes, which never end, stop at 50). */
    public Playlist readPlaylist(Item item, Progress p) throws Exception {
        cancelled = false;
        prepare(p);
        p.update("Reading the playlist…", -1);
        YoutubeDLRequest r = new YoutubeDLRequest(item.url);
        r.addOption("--flat-playlist");
        r.addOption("--yes-playlist");
        r.addOption("-J");
        r.addOption("--playlist-end", item.url.contains("list=RD") ? "50" : "500");
        final String procId = "list-" + item.id + "-" + System.currentTimeMillis();
        runningId = procId;
        com.yausername.youtubedl_android.YoutubeDLResponse res;
        try {
            res = YoutubeDL.getInstance().execute(r, procId, null);
        } catch (YoutubeDL.CanceledException e) {
            throw new Exception("Stopped");
        } finally {
            runningId = null;
        }
        if (cancelled) throw new Exception("Stopped");
        org.json.JSONObject o = new org.json.JSONObject(res.getOut());
        Playlist pl = new Playlist();
        pl.title = o.optString("title", "Playlist");
        org.json.JSONArray es = o.optJSONArray("entries");
        if (es != null) for (int i = 0; i < es.length(); i++) {
            org.json.JSONObject e = es.optJSONObject(i);
            if (e == null) continue;
            String id = e.optString("id", null);
            if (id == null || id.length() != 11) continue;
            String t = e.optString("title", "");
            if (t.equals("[Private video]") || t.equals("[Deleted video]")) continue;
            pl.entries.add(new String[]{id, t});
        }
        if (pl.entries.isEmpty()) throw new Exception("This playlist is empty or private");
        return pl;
    }

    /** A finished file and the artist it belongs to. */
    public static class Result {
        public File file;
        public String artist, title;
        /** The MP4 the Rockbox video was made from, kept only when downloads are also saved on this device. */
        public File original;
    }

    /**
     * Downloads one YouTube link (or a whole playlist). Music comes out in the chosen audio format with tags
     * and cover art; video comes out converted for Rockbox (or as MP4). Files land in their own folder.
     */
    public List<Result> download(Item item, final Progress p) throws Exception {
        cancelled = false;
        prepare(p);
        File jobDir = new File(stagingDir(ctx), "job-" + item.id);
        deleteTree(jobDir);
        jobDir.mkdirs();

        YoutubeDLRequest r = new YoutubeDLRequest(item.url);
        // Artist folder / title . ext ; the folder name tells us the artist afterwards
        r.addOption("-o", jobDir.getAbsolutePath() + "/%(artist,creator,uploader,channel|Unknown)s/%(title).150B.%(ext)s");
        r.addOption("--windows-filenames");   // safe names for the player's FAT file system
        r.addOption("--no-mtime");
        r.addOption("--no-playlist");
        r.addOption("--newline");

        if (item.isVideo()) {
            r.addOption("-f", "bv*[height<=480][vcodec^=avc1]+ba[ext=m4a]/bv*[height<=480]+ba/b[height<=480]/b");
            r.addOption("--merge-output-format", "mp4");
        } else {
            String fmt = prefs.musicFormat();
            r.addOption("-x");
            r.addOption("--audio-format", fmt);
            r.addOption("--audio-quality", "0");
            r.addOption("--embed-metadata");
            if (!"opus".equals(fmt)) {
                // Cover art shows in Rockbox's Now Playing screen
                r.addOption("--embed-thumbnail");
                r.addOption("--convert-thumbnails", "jpg");
            }
        }

        final String procId = "job-" + item.id + "-" + System.currentTimeMillis();
        runningId = procId;
        final String what = item.isVideo() ? "Downloading video" : "Downloading";
        final int[] index = {1, 1};
        final Pattern pl = Pattern.compile("Downloading (?:item|video) (\\d+) of (\\d+)");
        try {
            YoutubeDL.getInstance().execute(r, procId, new Function3<Float, Long, String, Unit>() {
                @Override public Unit invoke(Float pct, Long eta, String line) {
                    Matcher m = pl.matcher(line);
                    if (m.find()) { index[0] = Integer.parseInt(m.group(1)); index[1] = Integer.parseInt(m.group(2)); }
                    String s = index[1] > 1 ? what + " " + index[0] + " of " + index[1] : what;
                    if (line.contains("[ExtractAudio]")) s = "Making " + prefs.musicFormat().toUpperCase(Locale.US);
                    else if (line.contains("[Merger]")) s = "Joining sound and picture";
                    else if (line.contains("[EmbedThumbnail]") || line.contains("[Metadata]")) s = "Adding cover and tags";
                    p.update(s, pct == null ? -1 : pct);
                    return Unit.INSTANCE;
                }
            });
        } catch (YoutubeDL.CanceledException e) {
            throw new Exception("Stopped");
        } finally {
            runningId = null;
        }
        if (cancelled) throw new Exception("Stopped");

        List<Result> out = new ArrayList<>();
        File[] artists = jobDir.listFiles();
        if (artists != null) for (File a : artists) {
            File[] files = a.isDirectory() ? a.listFiles() : new File[]{a};
            if (files == null) continue;
            Arrays.sort(files);
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.US);
                if (n.endsWith(".part") || n.endsWith(".ytdl") || n.endsWith(".jpg") || n.endsWith(".webp")
                        || n.endsWith(".png") || n.endsWith(".json") || n.contains(".temp.")) continue;
                Result res = new Result();
                res.file = f;
                res.artist = a.isDirectory() ? a.getName() : null;
                res.title = stripExt(f.getName());
                out.add(res);
            }
        }
        if (out.isEmpty()) throw new Exception("Nothing was downloaded");

        if (item.isVideo() && prefs.rockboxVideo()) {
            for (int i = 0; i < out.size(); i++) {
                Result res = out.get(i);
                String label = out.size() > 1 ? "Converting for Rockbox " + (i + 1) + " of " + out.size() : "Converting for Rockbox";
                File mpg = new File(res.file.getParentFile(), stripExt(res.file.getName()) + ".mpg");
                toRockboxVideo(res.file, mpg, label, p);
                if (prefs.autoExport()) res.original = res.file; else res.file.delete();
                res.file = mpg;
            }
        }
        return out;
    }

    /** Converts a video picked on the phone for Rockbox. Returns the finished file. */
    public File convertPhoneVideo(Item item, Progress p) throws Exception {
        cancelled = false;
        prepare(p);
        ContentResolver cr = ctx.getContentResolver();
        File jobDir = new File(stagingDir(ctx), "job-" + item.id);
        deleteTree(jobDir);
        jobDir.mkdirs();
        File src = new File(ctx.getCacheDir(), "src-" + item.id);
        p.update("Reading video", -1);
        InputStream in = cr.openInputStream(Uri.parse(item.uri));
        OutputStream os = new FileOutputStream(src);
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) {
            if (cancelled) break;
            os.write(b, 0, n);
        }
        in.close();
        os.close();
        if (cancelled) { src.delete(); throw new Exception("Stopped"); }
        File out = new File(jobDir, Device.safeName(stripExt(item.title)) + ".mpg");
        try {
            toRockboxVideo(src, out, "Converting for Rockbox", p);
        } finally {
            src.delete();
        }
        return out;
    }

    /**
     * Rockbox plays video with its MPEG player plugin: MPEG-2 video and MP2 sound in a .mpg file, sized to fit
     * the player's screen. Small sizes and a modest frame rate keep it smooth on old hardware.
     */
    private void toRockboxVideo(File in, File out, String label, Progress p) throws Exception {
        int[] wh = prefs.videoSize();
        int w = wh[0], h = wh[1];
        int vb = w * h <= 220 * 176 ? 384 : (w * h <= 320 * 240 ? 640 : 1200);
        String vf = "scale=" + w + ":" + h + ":force_original_aspect_ratio=decrease,"
                + "scale='max(16,trunc(iw/16)*16)':'max(16,trunc(ih/16)*16)',setsar=1";
        List<String> cmd = new ArrayList<>(Arrays.asList(
                ffmpegBin().getAbsolutePath(), "-y", "-hide_banner", "-nostdin", "-i", in.getAbsolutePath(),
                "-map", "0:v:0", "-map", "0:a:0?", "-vf", vf, "-r", "25",
                "-c:v", "mpeg2video", "-b:v", vb + "k", "-maxrate", (vb * 3 / 2) + "k", "-bufsize", (vb * 2) + "k",
                "-g", "15", "-bf", "2",
                "-c:a", "mp2", "-b:a", "160k", "-ar", "44100", "-ac", "2",
                "-f", "mpeg", out.getAbsolutePath()));
        runFfmpeg(cmd, label, p);
        if (!out.exists() || out.length() < 1024) throw new Exception("Video conversion failed");
    }

    private File ffmpegBin() { return new File(ctx.getApplicationInfo().nativeLibraryDir, "libffmpeg.so"); }

    private void runFfmpeg(List<String> cmd, String label, Progress p) throws Exception {
        File pk = new File(ctx.getNoBackupFilesDir(), "youtubedl-android/packages");
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("LD_LIBRARY_PATH", pk + "/ffmpeg/usr/lib:" + pk + "/python/usr/lib");
        pb.environment().put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
        p.update(label, 0);
        Process proc = pb.start();
        ffmpegProcess = proc;
        Pattern dur = Pattern.compile("Duration: (\\d+):(\\d+):(\\d+\\.?\\d*)");
        Pattern time = Pattern.compile("time=(\\d+):(\\d+):(\\d+\\.?\\d*)");
        double total = 0;
        StringBuilder tail = new StringBuilder(), line = new StringBuilder();
        Reader rd = new InputStreamReader(proc.getInputStream(), "UTF-8");
        int ch;
        while ((ch = rd.read()) != -1) {
            if (ch == '\r' || ch == '\n') {
                String l = line.toString();
                line.setLength(0);
                if (l.isEmpty()) continue;
                tail.append(l).append('\n');
                if (tail.length() > 4000) tail.delete(0, tail.length() - 4000);
                Matcher m = dur.matcher(l);
                if (total == 0 && m.find()) total = secs(m);
                m = time.matcher(l);
                if (total > 0 && m.find()) p.update(label, (float) Math.min(100, secs(m) * 100 / total));
            } else line.append((char) ch);
        }
        int code = proc.waitFor();
        ffmpegProcess = null;
        if (cancelled) throw new Exception("Stopped");
        if (code != 0) {
            String t = tail.toString().trim();
            int cut = t.lastIndexOf('\n');
            throw new Exception("Video conversion failed: " + (cut >= 0 ? t.substring(cut + 1) : t));
        }
    }

    private static double secs(Matcher m) {
        return Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
    }

    public static String stripExt(String n) {
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

    public static String extOf(String n) {
        int d = n == null ? -1 : n.lastIndexOf('.');
        return d > 0 ? n.substring(d + 1).toLowerCase(Locale.US) : "";
    }

    public static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }

    /** Name and size of a file picked on the phone. */
    public static String[] nameAndSize(ContentResolver cr, Uri u) {
        String name = u.getLastPathSegment();
        long size = 0;
        Cursor q = null;
        try {
            q = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
            if (q != null && q.moveToFirst()) {
                if (!q.isNull(0)) name = q.getString(0);
                if (!q.isNull(1)) size = q.getLong(1);
            }
        } catch (Exception ignored) {
        } finally {
            if (q != null) q.close();
        }
        return new String[]{name, String.valueOf(size)};
    }
}
