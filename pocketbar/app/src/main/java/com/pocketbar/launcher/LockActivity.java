package com.pocketbar.launcher;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.BatteryManager;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * PSP/Vita-style wake screen shown over Android's Swipe lock (or with None): wallpaper, clock, date, battery,
 * a peeled corner to drag away, or press the same face button 4 times. A small now-playing line shows while
 * music is loaded. Select pauses with one press; once paused the music controls are locked too, and Select
 * has to be pressed 4 times to resume. L1/R1/L2/R2 skip songs only while music is playing (unlocked), and a
 * shoulder or trigger that woke the screen turns it straight back off. A PIN, pattern or password still asks for itself.
 */
public class LockActivity extends Activity {

    private static final int PRESSES = 4;
    /** True when the home screen (not a game) was on screen as it turned off. */
    static boolean homeBehind = true;

    /** A picture of the home screen taken as the screen turned off; shown under the peeled corner. */
    static Bitmap behind;
    private Face face;
    private int theme = 0xFF1C3D8C;
    private Bitmap wall;
    private int lastBtn = -1, count = 0;
    private long lastPress = 0;
    private boolean unlocking = false;
    /** Buttons whose press we saw; a release with no press seen means that press woke the screen. */
    private final java.util.HashSet<Integer> held = new java.util.HashSet<>();
    private long resumedAt = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Compat.SDK >= 27) setShowWhenLocked(true);
        else getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        android.content.SharedPreferences prefs = getSharedPreferences("pocketbar", MODE_PRIVATE);
        int o = prefs.getInt("orient", 0);   // match the launcher: landscape, auto-rotate or portrait
        setRequestedOrientation(o == 0 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : o == 1 ? Compat.fullUserOrientation()
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        theme = prefs.getInt("lockColor", theme);
        String w = prefs.getString("lockWall", "wave");
        java.io.File f = "own".equals(w) ? new java.io.File(getFilesDir(), "lockwall.jpg")
                : "home".equals(w) ? new java.io.File(getFilesDir(), "wallpaper.jpg") : null;
        if (f != null && f.exists()) wall = BitmapFactory.decodeFile(f.getAbsolutePath());
        face = new Face(this);
        setContentView(face);
        Compat.hideBars(face);
    }

    @Override protected void onResume() {
        super.onResume();
        KeyguardManager km = ((KeyguardManager) getSystemService(android.content.Context.KEYGUARD_SERVICE));
        // a real PIN/pattern lock must not be covered; with Swipe or None we stay until unlocked
        if (km.isKeyguardSecure()) finish();
        unlocking = false; count = 0; lastBtn = -1;
        held.clear(); resumedAt = android.os.SystemClock.uptimeMillis();
        face.resetPeel();
        face.invalidate();
    }

    private void unlock() {
        if (unlocking) return;
        unlocking = true;
        Sounds.ok();
        KeyguardManager km = ((KeyguardManager) getSystemService(android.content.Context.KEYGUARD_SERVICE));
        if (!km.isKeyguardLocked()) { close(); return; }   // screen lock "None": nothing else to get past
        if (Compat.SDK < 26) {   // older Android: ask the window to take the swipe lock away, then leave
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
            face.postDelayed(this::close, 150);
            return;
        }
        km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
            @Override public void onDismissSucceeded() { close(); }
            @Override public void onDismissCancelled() { unlocking = false; face.resetPeel(); }
            @Override public void onDismissError() { close(); }
        });
    }

    /** Leaves the lock screen with no animation at all: the home screen is simply there. */
    private void close() {
        // bring the home screen forward ourselves with no animation (only if it was what was showing)
        if (homeBehind) try {
            startActivity(new android.content.Intent(this, MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                            | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Exception ignored) { }
        finish();
        overridePendingTransition(0, 0);
    }

    private static String btnName(int c) {
        switch (c) {
            case KeyEvent.KEYCODE_BUTTON_A: return "A";
            case KeyEvent.KEYCODE_BUTTON_B: return "B";
            case KeyEvent.KEYCODE_BUTTON_X: return "X";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "Select";
            default: return "Y";
        }
    }

    private static boolean shoulder(int c) {
        return c == KeyEvent.KEYCODE_BUTTON_L1 || c == KeyEvent.KEYCODE_BUTTON_R1
                || c == KeyEvent.KEYCODE_BUTTON_L2 || c == KeyEvent.KEYCODE_BUTTON_R2;
    }

    /** Turns the screen straight back off (needs PocketBar's "turn the screen off" permission). */
    private void sleepAgain() {
        try {
            DevicePolicyManager dpm = ((DevicePolicyManager) getSystemService(android.content.Context.DEVICE_POLICY_SERVICE));
            if (dpm.isAdminActive(new ComponentName(this, AdminReceiver.class))) dpm.lockNow();
        } catch (Exception ignored) { }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int c = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) held.add(c);
        if (e.getAction() == KeyEvent.ACTION_UP) {
            // Android doesn't hand us the press that wakes the screen, only its release: if a shoulder or
            // trigger woke it, put it right back to sleep. They never wake the device.
            boolean seen = held.remove(c);
            if (!seen && shoulder(c) && android.os.SystemClock.uptimeMillis() - resumedAt < 3000) sleepAgain();
        }
        if (Keys.drop(e)) return true;
        if (c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN || c == KeyEvent.KEYCODE_POWER) return super.dispatchKeyEvent(e);
        if (e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() > 0) return true;
        MusicService m = MusicService.instance;
        boolean music = m != null && m.hasQueue();
        boolean playing = music && m.isPlaying();   // music controls are unlocked only while a song plays
        switch (c) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_X: case KeyEvent.KEYCODE_BUTTON_Y: {
                long now = android.os.SystemClock.uptimeMillis();
                if (c != lastBtn || now - lastPress > 2500) { lastBtn = c; count = 0; }
                lastPress = now;
                count++;
                Sounds.tick();
                if (count >= PRESSES) unlock();
                face.invalidate();
                break;
            }
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_L2: if (playing) m.prev(); break;
            case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_R2: if (playing) m.next(); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: {
                if (!music) break;
                if (playing) { m.pause(); count = 0; lastBtn = -1; Sounds.tick(); break; }   // one press pauses and locks
                // paused: Select 4 times in a row resumes, like unlocking
                long now = android.os.SystemClock.uptimeMillis();
                if (c != lastBtn || now - lastPress > 2500) { lastBtn = c; count = 0; }
                lastPress = now;
                count++;
                if (count >= PRESSES) { m.resume(); count = 0; lastBtn = -1; Sounds.ok(); } else Sounds.tick();
                break;
            }
            // a headset's or Bluetooth remote's own media buttons keep working as before
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: if (music) m.prev(); break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: if (music) m.next(); break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (music) m.toggle(); break;
        }
        face.invalidate();
        return true;
    }

    class Face extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d = getResources().getDisplayMetrics().density;
        private final float rest = 64 * d;            // size of the peeled corner at rest
        private final PointF tip = new PointF();      // where the corner of the page is pulled to
        private boolean dragging = false, placed = false;
        private ValueAnimator anim;

        Face(Context c) { super(c); }

        /** Portrait peels from the bottom-right corner, landscape from the top-right. */
        private boolean bottom() { return getHeight() > getWidth(); }
        private float cy() { return bottom() ? getHeight() : 0; }
        private float restY() { return bottom() ? getHeight() - rest : rest; }

        void resetPeel() { if (getWidth() > 0) { tip.set(getWidth() - rest, restY()); placed = true; } else placed = false; invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int w = getWidth();
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // only the folded corner can be grabbed
                    if (unlocking || x < w - rest * 2f || (bottom() ? y < getHeight() - rest * 2f : y > rest * 2f)) return true;
                    if (anim != null) anim.cancel();
                    dragging = true;
                    tip.set(Math.min(x, w - rest * 0.5f), bottom() ? Math.min(y, getHeight() - rest * 0.5f) : Math.max(y, rest * 0.5f));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) return true;
                    tip.set(Math.min(x, w - 1), bottom() ? Math.min(y, getHeight() - 1) : Math.max(y, 1));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    if (!dragging) return true;
                    dragging = false;
                    float dist = (float) Math.hypot(w - tip.x, tip.y - cy());
                    if (dist > Math.max(w, getHeight()) * 0.45f) animateTo(-w * 1.2f, bottom() ? -getHeight() * 1.2f : getHeight() * 2.2f, true);
                    else animateTo(w - rest, restY(), false);
                    return true;
            }
            return true;
        }

        private void animateTo(float tx, float ty, boolean thenUnlock) {
            final float sx = tip.x, sy = tip.y;
            anim = ValueAnimator.ofFloat(0, 1).setDuration(thenUnlock ? 320 : 220);
            anim.addUpdateListener(a -> { float t = (float) a.getAnimatedValue(); tip.set(sx + (tx - sx) * t, sy + (ty - sy) * t); invalidate(); });
            if (thenUnlock) anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) { unlock(); }
            });
            anim.start();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (!placed || !dragging) resetPeel(); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (!placed) resetPeel();
            drawPage(c, w, h);
            drawPeel(c, w, h);
            postInvalidateDelayed(dragging || (anim != null && anim.isRunning()) ? 16 : 500);
        }

        private void drawPage(Canvas c, int w, int h) {
            float u = Math.min(w, h);          // text sizes follow the short side, so portrait matches landscape
            if (wall != null) {
                float s = Math.max(w / (float) wall.getWidth(), h / (float) wall.getHeight());
                float bw = wall.getWidth() * s, bh = wall.getHeight() * s;
                c.drawBitmap(wall, null, new RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2), p);
                p.setColor(0x55000000); c.drawRect(0, 0, w, h, p);
            } else {
                int dark = Color.rgb(Color.red(theme) / 3, Color.green(theme) / 3, Color.blue(theme) / 3);
                p.setShader(new LinearGradient(0, 0, 0, h, theme, dark, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p); p.setShader(null);
                p.setColor(0x22FFFFFF);
                Path wave = new Path();
                wave.moveTo(0, h * 0.62f);
                for (int x = 0; x <= w; x += 8) wave.lineTo(x, h * 0.62f + (float) Math.sin(x / (w / 3.0)) * h * 0.05f);
                wave.lineTo(w, h); wave.lineTo(0, h); wave.close(); c.drawPath(wave, p);
            }

            java.util.Date now = new java.util.Date();
            String time = android.text.format.DateFormat.getTimeFormat(getContext()).format(now);
            String date = new java.text.SimpleDateFormat("MMMM d (EEEE)", java.util.Locale.getDefault()).format(now);
            Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            String batt = "";
            if (bat != null) {
                int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / Math.max(1, bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
                batt = lvl + "%" + (st == BatteryManager.BATTERY_STATUS_CHARGING ? "  · charging" : st == BatteryManager.BATTERY_STATUS_FULL ? "  · full" : "");
            }
            p.setColor(Color.WHITE); p.setShadowLayer(4 * d, 0, 1 * d, 0x88000000);
            p.setTextAlign(Paint.Align.RIGHT); p.setTextSize(u * 0.04f); p.setAlpha(210);
            c.drawText(batt, w - rest - 16 * d, 32 * d, p);
            // Vita-style clock, lower left
            p.setTextAlign(Paint.Align.LEFT); p.setAlpha(230);
            p.setTextSize(u * 0.055f); c.drawText(date, 40 * d, h * 0.62f, p);
            p.setAlpha(255); p.setTextSize(u * 0.2f); c.drawText(time, 36 * d, h * 0.62f + u * 0.2f, p);

            // now playing: just the title and a progress bar
            MusicService m = MusicService.instance;
            if (m != null && m.hasQueue()) {
                float top = 28 * d, left = 40 * d, right = h > w ? w - 40 * d : w * 0.55f;
                p.setTextSize(u * 0.04f); p.setAlpha(m.isPlaying() ? 240 : 150);
                String t = m.title(); if (t == null) t = "";
                int n = p.breakText(t, true, right - left, null);
                c.drawText(n < t.length() ? t.substring(0, Math.max(0, n - 1)) + "…" : t, left, top + u * 0.035f, p);
                p.clearShadowLayer();
                float by = top + u * 0.06f, bh = 3 * d;
                p.setColor(0x55FFFFFF); c.drawRoundRect(new android.graphics.RectF(left, by, right, by + bh), bh, bh, p);
                int dur = m.duration();
                if (dur > 0) { p.setColor(Color.WHITE); c.drawRoundRect(new android.graphics.RectF(left, by, left + (right - left) * Math.min(1f, m.position() / (float) dur), by + bh), bh, bh, p); }
                p.setShadowLayer(4 * d, 0, 1 * d, 0x88000000);
            }

            // only once a face button has been pressed: how many more to go
            if (count > 0 && count < PRESSES && android.os.SystemClock.uptimeMillis() - lastPress < 2500) {
                p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(u * 0.045f);
                int left = PRESSES - count;
                c.drawText("Press " + btnName(lastBtn) + " " + left + " more time" + (left == 1 ? "" : "s")
                        + (lastBtn == KeyEvent.KEYCODE_BUTTON_SELECT ? " to resume music" : " to unlock"), w / 2f, h * 0.93f, p);
                float r = 5 * d, gap = 18 * d, x0 = w / 2f - gap * (PRESSES - 1) / 2f;
                for (int i = 0; i < PRESSES; i++) { p.setAlpha(i < count ? 255 : 90); c.drawCircle(x0 + i * gap, h * 0.85f, r, p); }
                p.setAlpha(255);
            }
            p.clearShadowLayer();
        }

        /** Folds the top-right corner of the page over to the point "tip", like peeling a sticker. */
        private void drawPeel(Canvas c, int w, int h) {
            float cx = w, cy = cy();
            float mx = (cx + tip.x) / 2, my = (cy + tip.y) / 2;   // the fold runs through here...
            float nx = cx - tip.x, ny = cy - tip.y;              // ...at right angles to this
            float len = (float) Math.hypot(nx, ny);
            if (len < 1) return;
            nx /= len; ny /= len;
            // the part of the page beyond the fold is lifted off
            float[][] rect = {{0, 0}, {w, 0}, {w, h}, {0, h}};
            java.util.List<float[]> cut = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                float[] a = rect[i], b = rect[(i + 1) % 4];
                float da = (a[0] - mx) * nx + (a[1] - my) * ny, db = (b[0] - mx) * nx + (b[1] - my) * ny;
                if (da >= 0) cut.add(a);
                if ((da >= 0) != (db >= 0)) { float t = da / (da - db); cut.add(new float[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t}); }
            }
            if (cut.size() < 3) return;
            Path hole = new Path(), flap = new Path();
            for (int i = 0; i < cut.size(); i++) {
                float[] q = cut.get(i);
                float dd = (q[0] - mx) * nx + (q[1] - my) * ny;
                float rx = q[0] - 2 * dd * nx, ry = q[1] - 2 * dd * ny;   // mirrored across the fold
                if (i == 0) { hole.moveTo(q[0], q[1]); flap.moveTo(rx, ry); } else { hole.lineTo(q[0], q[1]); flap.lineTo(rx, ry); }
            }
            hole.close(); flap.close();
            if (behind != null) {
                c.save(); c.clipPath(hole);
                c.drawBitmap(behind, null, new RectF(0, 0, w, h), p);
                p.setColor(0x22000000); c.drawPath(hole, p);   // a touch of shade under the flap
                c.restore();
            } else { p.setColor(Color.BLACK); c.drawPath(hole, p); }
            // the back of the page: white fading into the theme blue, with a soft shadow
            p.setShadowLayer(6 * d, -2 * d, 3 * d, 0x99000000);
            p.setShader(new LinearGradient(mx, my, tip.x, tip.y, 0xFFFFFFFF, 0xFFB8C8DC, Shader.TileMode.CLAMP));
            c.drawPath(flap, p);
            p.setShader(null); p.clearShadowLayer();
            p.setColor(theme); p.setAlpha(200); p.setStrokeWidth(2 * d); p.setStyle(Paint.Style.STROKE);
            c.drawPath(flap, p);
            p.setStyle(Paint.Style.FILL); p.setAlpha(255);
        }
    }
}
