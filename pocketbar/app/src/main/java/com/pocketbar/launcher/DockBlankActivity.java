package com.pocketbar.launcher;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * External only: covers the tablet's own screen in black at the lowest brightness, and keeps
 * touches from reaching PocketBar underneath (the tablet is not a trackpad). When Shizuku or
 * root is there, the panel is powered off as well (see Dock.panel).
 *
 * Hold anywhere: back to the tablet. Double tap: screen off again.
 */
@TargetApi(26)
public class DockBlankActivity extends Activity {
    private static WeakReference<DockBlankActivity> current = new WeakReference<>(null);

    static void show(Context c) {
        DockBlankActivity a = current.get();
        if (a != null && !a.isFinishing()) { a.dark(); return; }
        Intent i = new Intent(c, DockBlankActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            c.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle());
        } catch (Exception ignored) { }
    }

    static void close() {
        DockBlankActivity a = current.get();
        if (a != null) a.finish();
    }

    private TextView hint;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = new WeakReference<>(this);
        // never takes the keyboard from ClassicDesk on the monitor; touches still land here
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        View root = getWindow().getDecorView();
        root.setBackgroundColor(Color.BLACK);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        hint = new TextView(this);
        hint.setText("ClassicDesk is on the monitor.\nHold here to go back to the tablet. Double tap to turn this screen off.");
        hint.setTextColor(0xFF555555);
        hint.setTextSize(16);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(Color.BLACK);
        setContentView(hint);
        GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { showHint(); return true; }
            @Override public void onLongPress(MotionEvent e) { Dock.toTablet(DockBlankActivity.this, true); }
            @Override public boolean onDoubleTap(MotionEvent e) { Dock.darkAgain(DockBlankActivity.this); return true; }
        });
        hint.setOnTouchListener((v, e) -> g.onTouchEvent(e));
        dark();
    }

    private final Runnable hideHint = () -> { if (hint != null) hint.setTextColor(Color.BLACK); };

    private void showHint() {
        hint.setTextColor(0xFF555555);
        hint.removeCallbacks(hideHint);
        hint.postDelayed(hideHint, 4000);
    }

    /** Black, lowest brightness, hint fading out. */
    void dark() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0f;   // backlight as low as it goes (off on some tablets)
        getWindow().setAttributes(lp);
        showHint();
    }

    @Override protected void onDestroy() {
        if (current.get() == this) current = new WeakReference<>(null);
        super.onDestroy();
    }

    // Back would show PocketBar on a screen that's meant to be off; Hold does that on purpose.
    @Override public void onBackPressed() { }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        return code == KeyEvent.KEYCODE_BACK || super.onKeyDown(code, e);
    }
}
