package com.pocketbar.launcher;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;
import java.util.ArrayList;

/** Full-screen video. A pause/play, B back, L1/R1 or left/right seek 10 s, up/down previous/next file. */
public class VideoActivity extends Activity {

    private VideoView v;
    private TextView label;
    private ArrayList<String> files;
    private int index;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        files = getIntent().getStringArrayListExtra("files");
        index = getIntent().getIntExtra("index", 0);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        v = new VideoView(this);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        label = new TextView(this);
        label.setTextColor(Color.WHITE); label.setTextSize(16); label.setPadding(30, 20, 30, 20);
        label.setBackgroundColor(0x88000000);
        root.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        root.setOnClickListener(x -> toggle());
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        v.setOnCompletionListener(m -> { if (index < files.size() - 1) { index++; load(); } else finish(); });
        v.setOnErrorListener((m, w, x) -> { show("Can't play this video"); return true; });
        load();
    }

    private void load() {
        File f = new File(files.get(index));
        v.setVideoURI(Uri.fromFile(f));
        v.start();
        show(f.getName());
    }

    private void show(String s) {
        label.setText(s); label.setVisibility(View.VISIBLE);
        label.removeCallbacks(hide); label.postDelayed(hide, 2500);
    }
    private final Runnable hide = () -> label.setVisibility(View.GONE);

    private void toggle() { if (v.isPlaying()) { v.pause(); show("Paused"); } else { v.start(); show("Playing"); } }

    private void seek(int ms) {
        int to = Math.max(0, Math.min(v.getDuration(), v.getCurrentPosition() + ms));
        v.seekTo(to);
        show(fmt(to) + " / " + fmt(v.getDuration()));
    }

    private static String fmt(int ms) { int s = ms / 1000; return (s / 60) + ":" + String.format("%02d", s % 60); }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        LockCombo.feed(this, e);   // L2 + R2 + Select + Start: lock the device
        return super.dispatchKeyEvent(e);
    }

    @Override protected void onPause() { LockCombo.reset(); super.onPause(); }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (Keys.drop(e)) return true;
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE:
                toggle(); return true;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: finish(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_BUTTON_R1: seek(10000); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_BUTTON_L1: seek(-10000); return true;
            case KeyEvent.KEYCODE_BUTTON_R2: seek(60000); return true;
            case KeyEvent.KEYCODE_BUTTON_L2: seek(-60000); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (index < files.size() - 1) { index++; load(); } return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (index > 0) { index--; load(); } return true;
        }
        return super.onKeyDown(code, e);
    }
}
