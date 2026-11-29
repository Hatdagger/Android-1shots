package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.List;

/** Full-screen picture viewer. Left/right flip, B closes, Y sets the picture as wallpaper. */
public class PhotoView extends View {

    public interface SetWallpaper { void set(File f); }

    private List<File> files;
    private int index;
    private Bitmap bmp;
    private SetWallpaper wp;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int loadToken;

    public PhotoView(Context c) { super(c); setVisibility(GONE); p.setColor(Color.WHITE); }

    public boolean isOpen() { return getVisibility() == VISIBLE; }

    public void open(List<File> files, int i, SetWallpaper wp) {
        this.files = files; this.index = i; this.wp = wp;
        setVisibility(VISIBLE); bringToFront(); load();
    }

    private void load() {
        final int token = ++loadToken;
        final File f = files.get(index);
        bmp = null; invalidate();
        final int target = Math.max(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels);
        new Thread(() -> {
            Bitmap b = null;
            try { b = MainActivity.decodeSampled(f, target / 2); } catch (Throwable ignored) { }
            final Bitmap fb = b;
            ui.post(() -> { if (token == loadToken) { bmp = fb; invalidate(); } });
        }).start();
    }

    public void key(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_DPAD_DOWN:
                if (index < files.size() - 1) { index++; load(); } break;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_DPAD_UP:
                if (index > 0) { index--; load(); } break;
            case KeyEvent.KEYCODE_BUTTON_Y: if (wp != null) wp.set(files.get(index)); break;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE:
                setVisibility(GONE); bmp = null; break;
        }
    }

    private float downX;
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN) downX = e.getX();
        if (e.getAction() == MotionEvent.ACTION_UP) {
            float dx = e.getX() - downX;
            if (dx < -80) key(KeyEvent.KEYCODE_DPAD_RIGHT);
            else if (dx > 80) key(KeyEvent.KEYCODE_DPAD_LEFT);
        }
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        int w = getWidth(), h = getHeight();
        if (bmp != null) {
            float sc = Math.min(w / (float) bmp.getWidth(), h / (float) bmp.getHeight());
            float bw = bmp.getWidth() * sc, bh = bmp.getHeight() * sc;
            c.drawBitmap(bmp, null, new RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2), p);
        }
        p.setTextSize(h * 0.028f); p.setAlpha(190);
        c.drawText((index + 1) + " / " + files.size() + "   " + files.get(index).getName()
                + "      ◀ ▶ flip   Y set as wallpaper   B close", w * 0.02f, h - h * 0.025f, p);
        p.setAlpha(255);
    }
}
