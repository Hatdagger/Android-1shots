package com.duohome.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One photo, full screen. Swipe (or D-pad left/right) for the next one, pinch or double-tap to zoom. */
public class ViewerActivity extends Activity implements ZoomImageView.Listener {

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private List<Photos.Photo> photos;
    private int pos;
    private int turn;          // counts loads, so a slow old photo can't replace a newer one
    private int maxSize;

    private ZoomImageView image;
    private TextView counter, back;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        photos = Photos.showing;
        if (photos == null || photos.isEmpty()) { finish(); return; }
        pos = b != null ? b.getInt("pos") : getIntent().getIntExtra("pos", 0);
        pos = Math.max(0, Math.min(photos.size() - 1, pos));

        // load photos a bit larger than the screen so zooming stays sharp, without eating all the memory
        DisplayMetrics dm = getResources().getDisplayMetrics();
        maxSize = Math.min(2048, Math.max(dm.widthPixels, dm.heightPixels) * 3 / 2);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        image = new ZoomImageView(this);
        image.setListener(this);
        root.addView(image, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        float d = dm.density;
        int pad = Math.round(12 * d);

        back = chip("‹ Back");
        back.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        bl.setMargins(pad, pad, pad, pad);
        root.addView(back, bl);

        counter = chip("");
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cl.setMargins(pad, pad, pad, pad);
        root.addView(counter, cl);

        setContentView(root);
        show(pos);
    }

    private TextView chip(String s) {
        float d = getResources().getDisplayMetrics().density;
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setTextColor(0xFFFFFFFF);
        t.setBackgroundColor(0x99000000);
        t.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(8 * d));
        return t;
    }

    private void show(int p) {
        pos = p;
        counter.setText((p + 1) + " / " + photos.size());
        final int mine = ++turn;
        final Photos.Photo photo = photos.get(p);
        loader.execute(() -> {
            if (mine != turn) return;   // already flipped past this one
            Bitmap bmp = Photos.full(getContentResolver(), photo, maxSize);
            runOnUiThread(() -> {
                if (mine != turn || isFinishing()) return;
                image.setBitmap(bmp);
                if (bmp == null) counter.setText((pos + 1) + " / " + photos.size() + "  (can't open this one)");
            });
        });
    }

    @Override public boolean onSwipe(int direction) {
        int next = pos + direction;
        if (next < 0 || next >= photos.size()) return false;
        show(next);
        return true;
    }

    /** A tap hides or shows the Back button and the counter. */
    @Override public void onTap() {
        int v = back.getVisibility() == View.VISIBLE ? View.INVISIBLE : View.VISIBLE;
        back.setVisibility(v);
        counter.setVisibility(v);
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { onSwipe(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { onSwipe(-1); return true; }
        return super.onKeyDown(code, e);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pos", pos);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }
}
