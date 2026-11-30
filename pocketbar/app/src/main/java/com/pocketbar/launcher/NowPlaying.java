package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.media.audiofx.Visualizer;
import android.text.TextUtils;
import android.view.KeyEvent;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen Now Playing page, drawn inside the bar so the waves float over the visualizer.
 * Same buttons as the Select mini player: left/right pick a button, A presses it, L1/R1 or L2/R2 change song,
 * X shuffle, Y repeat, tap Select play/pause, B closes. Up/down changes the visualizer.
 */
public class NowPlaying implements XmbView.Layer {

    private static final int PREV = 0, PLAY = 1, NEXT = 2, SHUFFLE = 3, REPEAT = 4, N = 5;
    static final String[] VIS_NAMES = {"Bars", "Wave", "Ring", "Off"};

    private final Context ctx;
    private final XmbView xmb;
    private final float dp;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Path path = new Path();

    private boolean open;
    private int sel = PLAY;
    public int visMode;
    public Runnable onVisModeChanged, needsMicPermission;
    public boolean micAllowed;

    // track details, filled in the background when the song changes
    private File loadedFor;
    private String title, artist, album, extra;
    private Bitmap art;

    // visualizer
    private Visualizer vis;
    private int visSession;
    private final byte[] wave = new byte[1024];
    private final float[] bands = new float[48], peaks = new float[48];
    private volatile boolean haveData;

    private String msg; private long msgUntil;

    public NowPlaying(Context c, XmbView x) {
        ctx = c; xmb = x; dp = c.getResources().getDisplayMetrics().density;
        tp.setColor(Color.WHITE);
    }

    public boolean isOpen() { return open; }

    public void open() {
        open = true; sel = PLAY;
        xmb.fullscreen = this;
        if (!micAllowed && needsMicPermission != null && visMode != 3) needsMicPermission.run();
        Sounds.ok(); xmb.invalidate();
    }

    public void close() {
        if (!open) return;
        open = false; xmb.fullscreen = null;
        releaseVis();
        Sounds.back(); xmb.invalidate();
    }

    /** Stop listening while PocketBar is in the background. */
    public void pause() { releaseVis(); }

    private static MusicService m() { return MusicService.instance; }

    private void press(int b) {
        MusicService s = m();
        if (s == null || !s.hasQueue()) return;
        switch (b) {
            case PREV: s.prev(); break;
            case PLAY: s.toggle(); break;
            case NEXT: s.next(); break;
            case SHUFFLE: s.setShuffle(!s.shuffle); flash(s.shuffle ? "Shuffle on" : "Shuffle off"); break;
            case REPEAT: s.cycleRepeat(); flash(s.repeatName()); break;
        }
        Sounds.tick();
    }

    public void key(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: sel = (sel + N - 1) % N; Sounds.tick(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: sel = (sel + 1) % N; Sounds.tick(); break;
            case KeyEvent.KEYCODE_DPAD_UP: setVis((visMode + VIS_NAMES.length - 1) % VIS_NAMES.length); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: setVis((visMode + 1) % VIS_NAMES.length); break;
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_L2: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: press(PREV); break;
            case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_R2: case KeyEvent.KEYCODE_MEDIA_NEXT: press(NEXT); break;
            case KeyEvent.KEYCODE_BUTTON_X: press(SHUFFLE); break;
            case KeyEvent.KEYCODE_BUTTON_Y: press(REPEAT); break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: press(sel); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: press(PLAY); break;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE: close(); break;
        }
        xmb.invalidate();
    }

    private void setVis(int mode) {
        visMode = mode;
        flash("Visualizer: " + VIS_NAMES[mode]);
        if (mode == 3) releaseVis();
        else if (!micAllowed && needsMicPermission != null) needsMicPermission.run();
        if (onVisModeChanged != null) onVisModeChanged.run();
        Sounds.tick();
    }

    private void flash(String s) { msg = s; msgUntil = System.currentTimeMillis() + 1400; }

    // ---- visualizer ----------------------------------------------------------------------------

    private void ensureVis() {
        MusicService s = m();
        int sid = s != null ? s.sessionId() : 0;
        if (visMode == 3 || !micAllowed || sid == 0) { if (sid == 0) releaseVis(); return; }
        if (vis != null && sid == visSession) return;
        releaseVis();
        try {
            vis = new Visualizer(sid);
            vis.setEnabled(false);
            vis.setCaptureSize(Math.min(1024, Visualizer.getCaptureSizeRange()[1]));
            vis.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
            vis.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer v, byte[] w, int rate) {
                    System.arraycopy(w, 0, wave, 0, Math.min(w.length, wave.length)); haveData = true;
                }
                @Override public void onFftDataCapture(Visualizer v, byte[] fft, int rate) { fftToBands(fft); }
            }, Math.min(Visualizer.getMaxCaptureRate(), 30000), true, true);
            vis.setEnabled(true);
            visSession = sid;
        } catch (Throwable t) { vis = null; visSession = 0; }
    }

    private void releaseVis() {
        if (vis != null) { try { vis.setEnabled(false); vis.release(); } catch (Throwable ignored) { } }
        vis = null; visSession = 0; haveData = false;
    }

    /** Folds the FFT into bands spaced like hearing (more detail in the lows). */
    private void fftToBands(byte[] fft) {
        int n = fft.length / 2;
        for (int b = 0; b < bands.length; b++) {
            int lo = (int) Math.max(1, Math.pow(n, b / (float) bands.length));
            int hi = (int) Math.max(lo + 1, Math.pow(n, (b + 1) / (float) bands.length));
            float sum = 0;
            for (int i = lo; i < hi && i < n; i++) {
                float re = fft[2 * i], im = fft[2 * i + 1];
                sum = Math.max(sum, (float) Math.hypot(re, im));
            }
            float v = (float) Math.min(1, Math.log10(1 + sum) / 2.1);
            bands[b] = v > bands[b] ? v : bands[b] * 0.85f + v * 0.15f;
        }
        haveData = true;
    }

    // ---- track details -------------------------------------------------------------------------

    private void loadDetails(File f) {
        loadedFor = f;
        String base = f.getName(); int dot = base.lastIndexOf('.');
        title = dot > 0 ? base.substring(0, dot) : base; artist = null; album = f.getParentFile() != null ? f.getParentFile().getName() : null;
        extra = null; art = null;
        bg.execute(() -> {
            String t = null, ar = null, al = null, yr = null, ex;
            Bitmap pic = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(f.getAbsolutePath());
                t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                ar = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                if (ar == null) ar = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
                al = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                yr = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR);
                String br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                StringBuilder sb = new StringBuilder();
                String ext = dot > 0 ? base.substring(dot + 1).toUpperCase(Locale.ROOT) : "";
                sb.append(ext);
                if (br != null) try { sb.append(" · ").append(Integer.parseInt(br) / 1000).append(" kbps"); } catch (NumberFormatException ignored) { }
                if (yr != null && !yr.isEmpty()) sb.append(" · ").append(yr);
                ex = sb.toString();
                byte[] pic0 = r.getEmbeddedPicture();
                if (pic0 != null) pic = BitmapFactory.decodeByteArray(pic0, 0, pic0.length);
            } catch (Exception e) { ex = null; }
            try { r.release(); } catch (Exception ignored) { }
            if (pic == null) pic = folderArt(f.getParentFile());
            final String ft = t, far = ar, fal = al, fex = ex; final Bitmap fp = pic;
            xmb.post(() -> {
                if (f != loadedFor) return;
                if (ft != null && !ft.trim().isEmpty()) title = ft;
                artist = far; if (fal != null && !fal.trim().isEmpty()) album = fal;
                extra = fex; art = fp; xmb.invalidate();
            });
        });
    }

    private static Bitmap folderArt(File dir) {
        if (dir == null) return null;
        for (String n : new String[]{"cover.jpg", "folder.jpg", "Cover.jpg", "Folder.jpg", "cover.png", "folder.png", "front.jpg", "AlbumArt.jpg"}) {
            File f = new File(dir, n);
            if (f.isFile()) { Bitmap b = MainActivity.decodeSampled(f, 512); if (b != null) return b; }
        }
        return null;
    }

    // ---- drawing -------------------------------------------------------------------------------

    @Override public void under(Canvas c, int w, int h) {
        ensureVis();
        c.drawColor(0x66000000);
        if (visMode == 3 || vis == null || !haveData) return;
        MusicService s = m();
        boolean playing = s != null && s.isPlaying();
        if (!playing) for (int i = 0; i < bands.length; i++) bands[i] *= 0.9f;
        p.setStyle(Paint.Style.FILL);
        switch (visMode) {
            case 0: { // bars rising from the bottom, with falling peak caps
                float gap = 3 * dp, bw = (w - gap * (bands.length + 1)) / bands.length, maxH = h * 0.55f;
                for (int i = 0; i < bands.length; i++) {
                    float v = bands[i], x = gap + i * (bw + gap), top = h - v * maxH;
                    peaks[i] = Math.max(v, peaks[i] - 0.008f);
                    p.setColor(Color.argb(150, 255, 255, 255));
                    c.drawRect(x, top, x + bw, h, p);
                    p.setColor(Color.argb(230, 255, 255, 255));
                    float py = h - peaks[i] * maxH;
                    c.drawRect(x, py - 3 * dp, x + bw, py, p);
                }
                break;
            }
            case 1: { // the waveform as a glowing line across the middle
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.5f * dp);
                p.setColor(Color.argb(200, 255, 255, 255));
                path.reset();
                int n = wave.length; float mid = h * 0.5f, amp = h * 0.3f;
                for (int i = 0; i < n; i += 4) {
                    float v = playing ? ((wave[i] & 0xFF) - 128) / 128f : 0;
                    float x = w * i / (float) (n - 1), y = mid + v * amp;
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                c.drawPath(path, p);
                p.setStrokeWidth(10 * dp); p.setColor(Color.argb(40, 255, 255, 255));
                c.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case 2: { // bands as spokes around a ring behind the cover
                float cx = w * 0.27f, cy = h * 0.5f, r0 = h * 0.25f, len = h * 0.2f;
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(Math.max(2 * dp, (float) (2 * Math.PI * r0 / (bands.length * 2)) * 0.6f));
                p.setColor(Color.argb(170, 255, 255, 255));
                for (int k = 0; k < bands.length * 2; k++) {
                    int i = k < bands.length ? k : bands.length * 2 - 1 - k;   // mirrored so it meets itself
                    double a = Math.PI * 2 * k / (bands.length * 2) - Math.PI / 2;
                    float l = r0 + 4 * dp + bands[i] * len;
                    c.drawLine(cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                            cx + (float) Math.cos(a) * l, cy + (float) Math.sin(a) * l, p);
                }
                p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.BUTT);
                break;
            }
        }
    }

    @Override public void over(Canvas c, int w, int h) {
        MusicService s = m();
        boolean has = s != null && s.hasQueue();
        File f = has ? s.current() : null;
        if (f != null && f != loadedFor) loadDetails(f);

        // cover art (or a music note) on the left
        float side = Math.min(h * 0.46f, w * 0.34f), ax = w * 0.27f - side / 2, ay = h * 0.5f - side / 2;
        RectF box = new RectF(ax, ay, ax + side, ay + side);
        p.setStyle(Paint.Style.FILL);
        if (art != null) {
            float sc = Math.max(side / art.getWidth(), side / art.getHeight());
            float bw = art.getWidth() * sc, bh = art.getHeight() * sc;
            c.save(); c.clipRect(box);
            c.drawBitmap(art, null, new RectF(box.centerX() - bw / 2, box.centerY() - bh / 2, box.centerX() + bw / 2, box.centerY() + bh / 2), p);
            c.restore();
        } else {
            p.setColor(0x33FFFFFF); c.drawRoundRect(box, 12 * dp, 12 * dp, p);
            p.setColor(0xCCFFFFFF);
            float nx = box.centerX(), ny = box.centerY(), u = side * 0.12f;
            c.drawOval(new RectF(nx - u * 1.6f, ny + u * 0.6f, nx + u * 0.2f, ny + u * 1.9f), p);
            c.drawRect(nx - u * 0.05f, ny - u * 2.2f, nx + u * 0.25f, ny + u * 1.3f, p);
            c.drawRect(nx - u * 0.05f, ny - u * 2.2f, nx + u * 1.4f, ny - u * 1.6f, p);
        }

        // text on the right, on a dark see-through card so it reads over the visualizer
        float tx = w * 0.52f, maxW = w * 0.44f, y = h * 0.3f;
        float pad = h * 0.04f, bsz = h * 0.085f;
        RectF panel = new RectF(tx - pad, h * 0.22f, tx + maxW + pad, h * 0.72f + bsz + pad);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xB0000000); c.drawRoundRect(panel, 16 * dp, 16 * dp, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * dp); p.setColor(0x33FFFFFF);
        c.drawRoundRect(panel, 16 * dp, 16 * dp, p);
        p.setStyle(Paint.Style.FILL);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTextSize(h * 0.03f); tp.setColor(0xAAFFFFFF);
        c.drawText(has ? "NOW PLAYING  ·  " + (s.queueIndex() + 1) + " of " + s.queueSize() + (s.isPlaying() ? "" : "  ·  Paused") : "NOTHING PLAYING", tx, y, tp);
        y += h * 0.075f;
        tp.setTextSize(h * 0.06f); tp.setColor(Color.WHITE); tp.setFakeBoldText(true);
        c.drawText(ell(has ? title : "Pick a folder in Music to start", maxW), tx, y, tp);
        tp.setFakeBoldText(false);
        if (has) {
            tp.setTextSize(h * 0.04f); tp.setColor(0xEEFFFFFF);
            if (artist != null && !artist.isEmpty()) { y += h * 0.06f; c.drawText(ell(artist, maxW), tx, y, tp); }
            if (album != null && !album.isEmpty()) { y += h * 0.055f; tp.setColor(0xBBFFFFFF); c.drawText(ell(album, maxW), tx, y, tp); }
            if (extra != null && !extra.isEmpty()) { y += h * 0.05f; tp.setTextSize(h * 0.03f); tp.setColor(0x99FFFFFF); c.drawText(ell(extra, maxW), tx, y, tp); }

            // progress
            float py = h * 0.62f, pw = maxW;
            p.setColor(0x55FFFFFF); c.drawRoundRect(new RectF(tx, py, tx + pw, py + 5 * dp), 3 * dp, 3 * dp, p);
            int dur = s.duration(), pos = s.position();
            if (dur > 0) {
                p.setColor(Color.WHITE);
                c.drawRoundRect(new RectF(tx, py, tx + pw * Math.min(1, pos / (float) dur), py + 5 * dp), 3 * dp, 3 * dp, p);
                tp.setTextSize(h * 0.03f); tp.setColor(0xCCFFFFFF);
                c.drawText(time(pos), tx, py + h * 0.05f, tp);
                tp.setTextAlign(Paint.Align.RIGHT); c.drawText(time(dur), tx + pw, py + h * 0.05f, tp); tp.setTextAlign(Paint.Align.LEFT);
            }
        }

        // the same five buttons as the mini player
        float bs = h * 0.085f, gap = bs * 0.45f, bx = tx, by = h * 0.72f;
        for (int i = 0; i < N; i++) {
            RectF r = new RectF(bx + i * (bs + gap), by, bx + i * (bs + gap) + bs, by + bs);
            boolean on = i == sel;
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? 0xFFFFFFFF : 0x33FFFFFF); c.drawOval(r, p);
            int ic = on ? (xmb.themeColor | 0xFF000000) : (has ? Color.WHITE : 0x88FFFFFF);
            if (i == SHUFFLE && has && !s.shuffle && !on) ic = 0x88FFFFFF;
            if (i == REPEAT && has && !s.repeat && !s.repeatOne && !on) ic = 0x88FFFFFF;
            drawIcon(c, i, r, ic, has && s.isPlaying(), s);
        }

        tp.setTextAlign(Paint.Align.CENTER); tp.setTextSize(h * 0.026f); tp.setColor(0x99FFFFFF);
        String hint = "L1/R1 song   □ shuffle   △ repeat   Select play/pause   Up/Down visualizer: " + VIS_NAMES[visMode] + "   B back";
        if (visMode != 3 && !micAllowed) hint = "Visualizers need the microphone permission (nothing is recorded)   ·   B back";
        float hw = tp.measureText(hint) / 2 + h * 0.03f;   // a dark strip behind the hint line
        p.setStyle(Paint.Style.FILL); p.setColor(0xB0000000);
        c.drawRoundRect(new RectF(w / 2f - hw, h * 0.95f - h * 0.045f, w / 2f + hw, h * 0.95f + h * 0.02f), 10 * dp, 10 * dp, p);
        c.drawText(hint, w / 2f, h * 0.95f, tp);
        if (msg != null && System.currentTimeMillis() < msgUntil) {
            tp.setTextSize(h * 0.035f);
            float mw = tp.measureText(msg) / 2 + h * 0.03f;
            p.setColor(0xB0000000); c.drawRoundRect(new RectF(w / 2f - mw, h * 0.16f - h * 0.05f, w / 2f + mw, h * 0.16f + h * 0.02f), 10 * dp, 10 * dp, p);
            tp.setColor(Color.WHITE); c.drawText(msg, w / 2f, h * 0.16f, tp);
        }
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private String ell(String s, float maxW) { return TextUtils.ellipsize(s == null ? "" : s, tp, maxW, TextUtils.TruncateAt.END).toString(); }

    private static String time(int ms) { int s = Math.max(0, ms / 1000); return (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60); }

    private void drawIcon(Canvas c, int which, RectF r, int col, boolean playing, MusicService ms) {
        float x = r.centerX(), y = r.centerY(), s = r.width() * 0.22f;
        p.setColor(col); p.setStyle(Paint.Style.FILL);
        Path pa = new Path();
        switch (which) {
            case PLAY:
                if (playing) { c.drawRect(x - s, y - s, x - s * 0.3f, y + s, p); c.drawRect(x + s * 0.3f, y - s, x + s, y + s, p); }
                else { pa.moveTo(x - s * 0.7f, y - s); pa.lineTo(x + s, y); pa.lineTo(x - s * 0.7f, y + s); pa.close(); c.drawPath(pa, p); }
                break;
            case PREV: case NEXT: {
                float d = which == NEXT ? 1 : -1;
                pa.moveTo(x - s * d, y - s); pa.lineTo(x + s * 0.5f * d, y); pa.lineTo(x - s * d, y + s); pa.close();
                c.drawPath(pa, p);
                c.drawRect(Math.min(x + s * 0.5f * d, x + s * 0.85f * d), y - s, Math.max(x + s * 0.5f * d, x + s * 0.85f * d), y + s, p);
                break;
            }
            case REPEAT: {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp);
                c.drawRoundRect(new RectF(x - s, y - s * 0.6f, x + s, y + s * 0.6f), s * 0.5f, s * 0.5f, p);
                p.setStyle(Paint.Style.FILL);
                pa.moveTo(x + s * 0.1f, y - s * 0.95f); pa.lineTo(x + s * 0.55f, y - s * 0.6f); pa.lineTo(x + s * 0.1f, y - s * 0.25f); pa.close();
                c.drawPath(pa, p);
                if (ms != null && ms.repeatOne) { p.setTextSize(s); p.setTextAlign(Paint.Align.CENTER); c.drawText("1", x, y + s * 0.35f, p); p.setTextAlign(Paint.Align.LEFT); }
                break;
            }
            case SHUFFLE:
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp);
                c.drawLine(x - s, y - s * 0.6f, x + s * 0.7f, y + s * 0.6f, p);
                c.drawLine(x - s, y + s * 0.6f, x + s * 0.7f, y - s * 0.6f, p);
                p.setStyle(Paint.Style.FILL);
                pa.moveTo(x + s, y - s * 0.6f); pa.lineTo(x + s * 0.4f, y - s); pa.lineTo(x + s * 0.5f, y - s * 0.2f); pa.close();
                pa.moveTo(x + s, y + s * 0.6f); pa.lineTo(x + s * 0.4f, y + s); pa.lineTo(x + s * 0.5f, y + s * 0.2f); pa.close();
                c.drawPath(pa, p);
                break;
        }
    }
}
