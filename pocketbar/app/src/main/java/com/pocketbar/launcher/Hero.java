package com.pocketbar.launcher;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.MediaStore;

import com.pocketbar.launcher.hero.AudioAnalyzer;
import com.pocketbar.launcher.hero.Features;
import com.pocketbar.launcher.hero.Habits;
import com.pocketbar.launcher.hero.Mix;
import com.pocketbar.launcher.hero.MixMaker;
import com.pocketbar.launcher.hero.Mood;
import com.pocketbar.launcher.hero.MoodModel;
import com.pocketbar.launcher.hero.PlayEvent;
import com.pocketbar.launcher.hero.Track;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local Hero's playlist brain inside PocketBar: your music library, what you listen to,
 * the mood of each song (worked out from the sound itself, slowly in the background),
 * your own playlists, and the mixes made from all that.
 */
final class Hero {

    private static Hero instance;
    static synchronized Hero get(Context c) {
        if (instance == null) instance = new Hero(c.getApplicationContext());
        return instance;
    }

    final HeroStore store;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService analysisThread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> { Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST); r.run(); }, "mood-sorter");
        t.setDaemon(true);
        return t;
    });

    volatile List<Track> tracks = Collections.emptyList();
    volatile Map<Long, Track> byId = Collections.emptyMap();
    volatile Map<Long, String> paths = Collections.emptyMap();
    final Map<Long, Features> features = new ConcurrentHashMap<>();
    private final Map<Long, Long> analysedSize = new ConcurrentHashMap<>();
    volatile Habits habits = new Habits(Collections.emptyList(), 0, TimeZone.getDefault());
    volatile boolean scanned;

    volatile boolean analysing, analysisPaused;
    volatile int analysisDone, analysisTotal;

    /** Called on the main thread when the library, history or playlists change. */
    Runnable onChange;

    private Hero(Context c) {
        app = c;
        store = new HeroStore(c);
        analysisPaused = c.getSharedPreferences("pocketbar", Context.MODE_PRIVATE).getBoolean("moodSortPaused", false);
    }

    private void changed() { main.post(() -> { if (onChange != null) onChange.run(); }); }

    // ---- library ------------------------------------------------------------------------------

    /** Re-reads the music library and the history, then sorts new songs by mood in the background. */
    void refresh() {
        io.execute(() -> {
            try {
                List<Track> raw = scan();
                List<String> p = new ArrayList<>();
                for (Track t : raw) p.add(t.getDisplayName());   // scan() puts the full path here for now
                Map<String, Long> ids = store.songIds(p);
                List<Track> list = new ArrayList<>(raw.size());
                Map<Long, Track> by = new HashMap<>();
                for (Track t : raw) {
                    String path = t.getDisplayName();
                    Long id = ids.get(path);
                    if (id == null) continue;
                    Track n = new Track(id, t.getTitle(), t.getArtist(), t.getAlbum(), t.getGenre(), t.getYear(), t.getTrackNo(),
                            t.getDurationMs(), t.getSizeBytes(), 0, "", new File(path).getName(), t.getFolder(), t.getDateAddedSec(), 0);
                    list.add(n); by.put(id, n);
                }
                if (list.size() != tracks.size()) mixesMadeAt = 0;   // library changed: make the mixes again
                tracks = list; byId = by;
                paths = store.songPaths();
                features.clear(); analysedSize.clear();
                for (Map.Entry<Long, Object[]> e : store.features().entrySet()) {
                    analysedSize.put(e.getKey(), (Long) e.getValue()[0]);
                    if (e.getValue()[1] != null) features.put(e.getKey(), (Features) e.getValue()[1]);
                }
                habits = new Habits(store.plays(), System.currentTimeMillis(), TimeZone.getDefault());
                scanned = true;
            } catch (Exception e) {
                scanned = false;
            }
            changed();
            startAnalysis();
        });
    }

    /** Songs from Android's media library. Full path goes in displayName until refresh() swaps it. */
    private List<Track> scan() {
        Map<Long, String> genres = genres();
        String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.TRACK};
        String sel = "(" + MediaStore.Audio.Media.IS_MUSIC + " != 0 OR " + MediaStore.Audio.Media.DURATION + " > 60000) AND "
                + MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND " + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0 AND "
                + MediaStore.Audio.Media.IS_ALARM + " = 0 AND " + MediaStore.Audio.Media.DURATION + " > 15000";
        List<Track> out = new ArrayList<>();
        try (Cursor c = app.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, sel, null, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                String path = c.getString(6);
                if (path == null || !new File(path).isFile()) continue;
                String artist = s(c, 2); if (artist.equals("<unknown>")) artist = "";
                File f = new File(path);
                String g = genres.get(c.getLong(0));
                out.add(new Track(c.getLong(0), s(c, 1), artist, s(c, 3), g != null ? g : "", c.getInt(8), c.getInt(9) % 1000,
                        c.getLong(4), c.getLong(5), 0, "", path, f.getParent() != null ? f.getParent() : "", c.getLong(7), 0));
            }
        }
        return out;
    }

    /** Media id → genre (Android keeps genres in their own table). */
    private Map<Long, String> genres() {
        Map<Long, String> out = new HashMap<>();
        try (Cursor g = app.getContentResolver().query(MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME}, null, null, null)) {
            if (g == null) return out;
            while (g.moveToNext()) {
                String name = g.getString(1);
                if (name == null || name.isEmpty()) continue;
                try (Cursor m = app.getContentResolver().query(MediaStore.Audio.Genres.Members.getContentUri("external", g.getLong(0)),
                        new String[]{MediaStore.Audio.Genres.Members.AUDIO_ID}, null, null, null)) {
                    if (m != null) while (m.moveToNext()) out.put(m.getLong(0), name);
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static String s(Cursor c, int i) { String v = c.getString(i); return v != null ? v : ""; }

    String path(long id) { return paths.get(id); }

    /** A song's number, creating one for files the media library doesn't know about. */
    long idFor(File f) {
        Long id = null;
        for (Map.Entry<Long, String> e : paths.entrySet()) if (e.getValue().equals(f.getAbsolutePath())) { id = e.getKey(); break; }
        if (id != null) return id;
        long n = store.songId(f.getAbsolutePath());
        Map<Long, String> p = new HashMap<>(paths); p.put(n, f.getAbsolutePath()); paths = p;
        return n;
    }

    /** What to show for a song: "Title — Artist", or the file name. */
    String label(long id) {
        Track t = byId.get(id);
        if (t != null && !t.getTitle().isEmpty()) return t.getArtist().isEmpty() ? t.getTitle() : t.getTitle() + " — " + t.getArtist();
        String p = paths.get(id);
        if (p == null) return "Missing song";
        String n = new File(p).getName(); int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

    long durationMs(long id) { Track t = byId.get(id); return t != null ? t.getDurationMs() : 0; }

    /** Files for a list of songs, skipping any that are gone (SD card out, deleted). */
    List<File> files(List<Long> ids) {
        List<File> out = new ArrayList<>();
        for (long id : ids) { String p = paths.get(id); if (p != null && new File(p).isFile()) out.add(new File(p)); }
        return out;
    }

    // ---- listening history (fed by MusicService) -------------------------------------------------

    void recordPlay(File f, long startedAt, long playedMs, long durationMs, boolean completed) {
        io.execute(() -> {
            long id = idFor(f);
            store.addPlay(new PlayEvent(id, startedAt, playedMs, durationMs, completed));
            habits = new Habits(store.plays(), System.currentTimeMillis(), TimeZone.getDefault());
        });
    }

    // ---- mixes ----------------------------------------------------------------------------------

    private volatile List<Mix> mixes;
    private volatile long mixesMadeAt;

    private volatile boolean makingMixes;

    /**
     * The "made for you" mixes, or null while the first ones are being made. They're kept for a
     * while so the lists don't reshuffle every time you look, and made in the background.
     */
    List<Mix> mixes() {
        if (mixes == null || System.currentTimeMillis() - mixesMadeAt > 30 * 60_000L) remakeMixes();
        return mixes;
    }

    void remakeMixes() {
        if (makingMixes || !scanned) return;
        makingMixes = true;
        io.execute(() -> {
            try { buildMixes(); } catch (Exception ignored) { if (mixes == null) mixes = new ArrayList<>(); mixesMadeAt = System.currentTimeMillis(); }
            makingMixes = false;
            changed();
        });
    }

    private void buildMixes() {
        MixMaker mm = maker();
        Calendar cal = Calendar.getInstance();
        List<Mix> out = new ArrayList<>();
        out.add(mm.rightNow(cal.get(Calendar.HOUR_OF_DAY), 30));
        out.add(mm.onRepeat(30));
        out.add(mm.forgottenFavorites(System.currentTimeMillis(), 30));
        out.add(mm.freshFinds(40));
        for (Mood mood : Mood.values()) {
            Mix x = mm.moodMix(mood, 40);
            out.add(new Mix(x.getKey(), mood.getLabel() + " mix", x.getSubtitle(), x.getTracks()));
        }
        List<Mix> keep = new ArrayList<>();
        for (Mix x : out) if (x.getTracks().size() >= 3) keep.add(x);
        mixes = keep; mixesMadeAt = System.currentTimeMillis();
    }

    Mix mix(String key) {
        List<Mix> l = mixes;
        if (l != null) for (Mix m : l) if (m.getKey().equals(key)) return m;
        return null;
    }

    /** Songs that sound like this one (with this one first). */
    Mix soundsLike(File f) {
        Track seed = byId.get(idFor(f));
        if (seed == null) return null;
        Mix m = maker().soundsLike(seed, 30);
        return new Mix(m.getKey(), "Like " + seed.getTitle(), m.getSubtitle(), m.getTracks());
    }

    private MixMaker maker() {
        return new MixMaker(tracks, new HashMap<>(features), habits, Collections.emptyMap(), kotlin.random.Random.Default);
    }

    static List<Long> ids(List<Track> tracks) {
        List<Long> out = new ArrayList<>();
        for (Track t : tracks) out.add(t.getId());
        return out;
    }

    String moodOf(long id) {
        Track t = byId.get(id);
        if (t == null) return null;
        Mood m = MoodModel.INSTANCE.best(features.get(id), t.getGenre(), null);
        return m != null ? m.getLabel() : null;
    }

    // ---- mood sorting (audio analysis) ----------------------------------------------------------

    void setAnalysisPaused(boolean p) {
        analysisPaused = p;
        app.getSharedPreferences("pocketbar", Context.MODE_PRIVATE).edit().putBoolean("moodSortPaused", p).apply();
        if (!p) startAnalysis();
    }

    synchronized void startAnalysis() {
        if (analysing || analysisPaused) return;
        List<Track> todo = new ArrayList<>();
        for (Track t : tracks) { Long s = analysedSize.get(t.getId()); if (s == null || s != t.getSizeBytes()) todo.add(t); }
        if (todo.isEmpty()) return;
        analysing = true; analysisDone = 0; analysisTotal = todo.size();
        analysisThread.execute(() -> {
            for (Track t : todo) {
                if (analysisPaused) break;
                String p = paths.get(t.getId());
                Features f = null;
                if (p != null) try { f = analyze(p, t.getDurationMs()); } catch (Throwable ignored) { }
                store.putFeatures(t.getId(), t.getSizeBytes(), f);
                analysedSize.put(t.getId(), t.getSizeBytes());
                if (f != null) features.put(t.getId(), f);
                analysisDone++;
                try { Thread.sleep(Compat.SDK < 21 ? 1500 : 300); } catch (InterruptedException e) { break; }   // stay out of the way
            }
            analysing = false;
            mixesMadeAt = 0;   // new moods known: freshen the mixes next time they're looked at
            changed();
        });
    }

    private static final long WINDOW_US = 40_000_000L;

    /** Decodes ~40 s from the middle of a song to mono and works out its sound (tempo, energy, key…). */
    @SuppressWarnings("deprecation")
    private static Features analyze(String path, long durationMs) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(path);
            int trackIdx = -1; MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { trackIdx = i; fmt = f; break; }
            }
            if (trackIdx < 0) return null;
            ex.selectTrack(trackIdx);
            long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : durationMs * 1000;
            long startUs = durUs > WINDOW_US + 10_000_000 ? Math.min((long) (durUs * 0.3), durUs - WINDOW_US - 5_000_000) : 0;
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            ByteBuffer[] ins = Compat.SDK < 21 ? codec.getInputBuffers() : null;
            ByteBuffer[] outs = Compat.SDK < 21 ? codec.getOutputBuffers() : null;

            int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            boolean isFloat = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            float[] out = null; int n = 0;
            boolean inputDone = false;
            long deadline = System.currentTimeMillis() + 25_000;

            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(5_000);
                    if (inIdx >= 0) {
                        ByteBuffer buf = ins != null ? ins[inIdx] : codec.getInputBuffer(inIdx);
                        buf.clear();
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) { codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true; }
                        else { codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 5_000);
                if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    if (outs != null) outs = codec.getOutputBuffers();
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    isFloat = of.containsKey("pcm-encoding") && of.getInteger("pcm-encoding") == 4;   // ENCODING_PCM_FLOAT
                } else if (outIdx >= 0) {
                    if (out == null) out = new float[(int) (rate * (WINDOW_US / 1_000_000)) + rate];
                    ByteBuffer buf = (outs != null ? outs[outIdx] : codec.getOutputBuffer(outIdx)).duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    buf.position(info.offset); buf.limit(info.offset + info.size);
                    int ch = Math.max(1, channels);
                    if (isFloat) {
                        FloatBuffer fb = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
                        int frames = fb.remaining() / ch;
                        for (int i = 0; i < frames && n < out.length; i++) {
                            float s = 0; for (int c = 0; c < ch; c++) s += fb.get(i * ch + c);
                            out[n++] = s / ch;
                        }
                    } else {
                        ShortBuffer sb = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        int frames = sb.remaining() / ch;
                        for (int i = 0; i < frames && n < out.length; i++) {
                            float s = 0; for (int c = 0; c < ch; c++) s += sb.get(i * ch + c) / 32768f;
                            out[n++] = s / ch;
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if (n >= out.length || (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
            if (out == null || n < rate * 8) return null;
            // Halve high sample rates to keep the maths quick.
            float[] samples = java.util.Arrays.copyOf(out, n);
            int sr = rate;
            while (sr > 32000) {
                float[] half = new float[samples.length / 2];
                for (int i = 0; i < half.length; i++) half[i] = (samples[2 * i] + samples[2 * i + 1]) * 0.5f;
                samples = half; sr /= 2;
            }
            return AudioAnalyzer.INSTANCE.analyze(samples, sr);
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) { } try { codec.release(); } catch (Exception ignored) { } }
            ex.release();
        }
    }
}
