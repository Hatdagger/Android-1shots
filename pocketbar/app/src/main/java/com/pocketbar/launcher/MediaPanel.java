package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Small media controls that pop up when Select is held on the PocketBar home screen.
 * D-pad left/right picks a button, A presses it, L1/R1 (or L2/R2) change song, X (square) shuffle,
 * Y (triangle) repeat all / one / off, tap Select plays/pauses, B or holding Select puts it away.
 */
public class MediaPanel extends View {

    private static final int PREV = 0, PLAY = 1, NEXT = 2, SHUFFLE = 3, REPEAT = 4, N = 5;
    private int sel = PLAY, color = 0xFF1C3D8C;
    private float show;                 // 0 hidden .. 1 fully up
    private boolean open;
    private final float dp;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF card = new RectF();
    private final RectF[] btn = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};

    public MediaPanel(Context c) { super(c); dp = c.getResources().getDisplayMetrics().density; setVisibility(GONE); }

    public boolean isOpen() { return open; }

    public void open(int themeColor) {
        color = themeColor; open = true; sel = PLAY;
        setVisibility(VISIBLE); bringToFront(); Sounds.tick(); invalidate();
    }

    public void close() { if (!open) return; open = false; invalidate(); }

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
        Sounds.tick(); invalidate();
    }

    public void key(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: sel = (sel + N - 1) % N; Sounds.tick(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: sel = (sel + 1) % N; Sounds.tick(); break;
            case KeyEvent.KEYCODE_BUTTON_L1: press(PREV); break;
            case KeyEvent.KEYCODE_BUTTON_R1: press(NEXT); break;
            case KeyEvent.KEYCODE_BUTTON_X: press(SHUFFLE); break;
            case KeyEvent.KEYCODE_BUTTON_Y: press(REPEAT); break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: press(sel); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: press(PLAY); break;
            case KeyEvent.KEYCODE_BUTTON_L2: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: press(PREV); break;
            case KeyEvent.KEYCODE_BUTTON_R2: case KeyEvent.KEYCODE_MEDIA_NEXT: press(NEXT); break;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE: close(); break;
        }
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!open) return false;
        if (e.getAction() == MotionEvent.ACTION_UP) {
            if (!card.contains(e.getX(), e.getY())) { close(); return true; }
            for (int i = 0; i < N; i++) if (btn[i].contains(e.getX(), e.getY())) { sel = i; press(i); }
        }
        return true;
    }

    private static String time(int ms) { int s = Math.max(0, ms / 1000); return (s / 60) + ":" + String.format(java.util.Locale.US, "%02d", s % 60); }

    @Override protected void onDraw(Canvas c) {
        show += ((open ? 1 : 0) - show) * 0.3f;
        if (Math.abs((open ? 1 : 0) - show) < 0.01f) {
            show = open ? 1 : 0;
            if (!open) { setVisibility(GONE); return; }
        }
        int w = getWidth(), h = getHeight();
        c.drawColor(Color.argb((int) (120 * show), 0, 0, 0));

        float cw = Math.min(w * 0.6f, 520 * dp), ch = 166 * dp;
        float cx = (w - cw) / 2f, cy = h - (ch + 24 * dp) * show;
        card.set(cx, cy, cx + cw, cy + ch);
        p.setStyle(Paint.Style.FILL);
        p.setColor((color & 0x00FFFFFF) | 0xEE000000);
        c.drawRoundRect(card, 16 * dp, 16 * dp, p);
        p.setColor(0x22FFFFFF); c.drawRoundRect(new RectF(cx, cy, cx + cw, cy + ch * 0.45f), 16 * dp, 16 * dp, p);

        MusicService s = m();
        boolean has = s != null && s.hasQueue();
        String title = has ? s.title() : "Nothing playing";
        p.setColor(Color.WHITE); p.setTextSize(17 * dp); p.setTextAlign(Paint.Align.CENTER);
        CharSequence t = android.text.TextUtils.ellipsize(title, new android.text.TextPaint(p), cw - 40 * dp, android.text.TextUtils.TruncateAt.END);
        c.drawText(t.toString(), cx + cw / 2, cy + 30 * dp, p);

        // progress
        float px = cx + 60 * dp, pw = cw - 120 * dp, py = cy + 50 * dp;
        p.setColor(0x55FFFFFF); c.drawRoundRect(new RectF(px, py, px + pw, py + 4 * dp), 2 * dp, 2 * dp, p);
        if (has && s.duration() > 0) {
            float f = Math.min(1, s.position() / (float) s.duration());
            p.setColor(Color.WHITE); c.drawRoundRect(new RectF(px, py, px + pw * f, py + 4 * dp), 2 * dp, 2 * dp, p);
            p.setTextSize(11 * dp); p.setTextAlign(Paint.Align.RIGHT); c.drawText(time(s.position()), px - 8 * dp, py + 5 * dp, p);
            p.setTextAlign(Paint.Align.LEFT); c.drawText(time(s.duration()), px + pw + 8 * dp, py + 5 * dp, p);
        } else if (!has) {
            p.setTextSize(11 * dp); p.setTextAlign(Paint.Align.CENTER); p.setColor(0xBBFFFFFF);
            c.drawText("Pick a folder in Music to start", cx + cw / 2, py + 22 * dp, p);
        }

        // buttons
        float bs = 44 * dp, gap = 18 * dp, total = bs * N + gap * (N - 1), bx = cx + (cw - total) / 2, by = cy + ch - bs - 26 * dp;
        for (int i = 0; i < N; i++) {
            RectF r = btn[i]; r.set(bx + i * (bs + gap), by, bx + i * (bs + gap) + bs, by + bs);
            boolean on = i == sel;
            p.setColor(on ? 0xFFFFFFFF : 0x33FFFFFF); c.drawOval(r, p);
            int ic = on ? (color | 0xFF000000) : (has ? Color.WHITE : 0x88FFFFFF);
            if (i == SHUFFLE && has && !s.shuffle && !on) ic = 0x88FFFFFF;
            if (i == REPEAT && has && !s.repeat && !on) ic = 0x88FFFFFF;
            drawIcon(c, i, r, ic, has && s.isPlaying());
        }
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(10 * dp); p.setColor(0xAAFFFFFF);
        c.drawText("L1/R1 song   □ shuffle   △ repeat   B close", cx + cw / 2, cy + ch - 6 * dp, p);
        if (msg != null && System.currentTimeMillis() < msgUntil) {
            p.setTextSize(13 * dp); p.setColor(Color.WHITE); c.drawText(msg, cx + cw / 2, cy - 10 * dp, p);
        }
        p.setTextAlign(Paint.Align.LEFT);
        postInvalidateDelayed(show < 1 ? 16 : 500);
    }

    private String msg; private long msgUntil;
    private void flash(String m) { msg = m; msgUntil = System.currentTimeMillis() + 1400; }

    private void drawIcon(Canvas c, int which, RectF r, int col, boolean playing) {
        float x = r.centerX(), y = r.centerY(), s = r.width() * 0.22f;
        p.setColor(col); p.setStyle(Paint.Style.FILL);
        Path path = new Path();
        switch (which) {
            case PLAY:
                if (playing) { c.drawRect(x - s, y - s, x - s * 0.3f, y + s, p); c.drawRect(x + s * 0.3f, y - s, x + s, y + s, p); }
                else { path.moveTo(x - s * 0.7f, y - s); path.lineTo(x + s, y); path.lineTo(x - s * 0.7f, y + s); path.close(); c.drawPath(path, p); }
                break;
            case PREV: case NEXT: {
                float d = which == NEXT ? 1 : -1;
                path.moveTo(x - s * d, y - s); path.lineTo(x + s * 0.5f * d, y); path.lineTo(x - s * d, y + s); path.close();
                c.drawPath(path, p);
                c.drawRect(Math.min(x + s * 0.5f * d, x + s * 0.85f * d), y - s, Math.max(x + s * 0.5f * d, x + s * 0.85f * d), y + s, p);
                break;
            }
            case REPEAT: {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp);
                c.drawRoundRect(new RectF(x - s, y - s * 0.6f, x + s, y + s * 0.6f), s * 0.5f, s * 0.5f, p);
                p.setStyle(Paint.Style.FILL);
                path.moveTo(x + s * 0.1f, y - s * 0.95f); path.lineTo(x + s * 0.55f, y - s * 0.6f); path.lineTo(x + s * 0.1f, y - s * 0.25f); path.close();
                c.drawPath(path, p);
                MusicService ms = m();
                if (ms != null && ms.repeatOne) { p.setTextSize(s * 1.0f); p.setTextAlign(Paint.Align.CENTER); c.drawText("1", x, y + s * 0.35f, p); }
                break;
            }
            case SHUFFLE:
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp);
                c.drawLine(x - s, y - s * 0.6f, x + s * 0.7f, y + s * 0.6f, p);
                c.drawLine(x - s, y + s * 0.6f, x + s * 0.7f, y - s * 0.6f, p);
                p.setStyle(Paint.Style.FILL);
                path.moveTo(x + s, y - s * 0.6f); path.lineTo(x + s * 0.4f, y - s); path.lineTo(x + s * 0.5f, y - s * 0.2f); path.close();
                path.moveTo(x + s, y + s * 0.6f); path.lineTo(x + s * 0.4f, y + s); path.lineTo(x + s * 0.5f, y + s * 0.2f); path.close();
                c.drawPath(path, p);
                break;
        }
    }
}
