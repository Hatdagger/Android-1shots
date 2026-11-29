package com.pocketbar.launcher;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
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
 * PSP-style wake screen shown over Android's swipe lock: clock, date, battery and
 * "Press ✕ to continue". A unlocks (no swipe needed), B turns the screen back off.
 * Only works with the Swipe (or None) screen lock: a PIN, pattern or password still asks for itself.
 */
public class LockActivity extends Activity {

    private View face;
    private int theme = 0xFF1C3D8C;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setShowWhenLocked(true);
        theme = getSharedPreferences("pocketbar", MODE_PRIVATE).getInt("lockColor", theme);
        face = new Face(this);
        setContentView(face);
        face.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override protected void onResume() {
        super.onResume();
        KeyguardManager km = getSystemService(KeyguardManager.class);
        // a real PIN/pattern lock must not be covered; with Swipe or None we stay until A is pressed
        if (km.isKeyguardSecure()) finish();
        face.invalidate();
    }

    private void unlock() {
        Sounds.ok();
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (!km.isKeyguardLocked()) { finish(); return; }   // screen lock "None": nothing else to get past
        km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
            @Override public void onDismissSucceeded() { finish(); }
            @Override public void onDismissCancelled() { }
            @Override public void onDismissError() { finish(); }
        });
    }

    private void sleep() {
        DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
        if (dpm.isAdminActive(new ComponentName(this, AdminReceiver.class))) dpm.lockNow();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int c = e.getKeyCode();
        if (c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN || c == KeyEvent.KEYCODE_POWER) return super.dispatchKeyEvent(e);
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (c == KeyEvent.KEYCODE_BUTTON_A || c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER || c == KeyEvent.KEYCODE_BUTTON_START) unlock();
        else if (c == KeyEvent.KEYCODE_BUTTON_B || c == KeyEvent.KEYCODE_BACK) sleep();
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) { if (e.getAction() == MotionEvent.ACTION_UP) unlock(); return true; }

    class Face extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Face(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            int dark = Color.rgb(Color.red(theme) / 3, Color.green(theme) / 3, Color.blue(theme) / 3);
            p.setShader(new LinearGradient(0, 0, 0, h, theme, dark, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p); p.setShader(null);
            // a soft wave, like the XMB
            p.setColor(0x22FFFFFF);
            android.graphics.Path wave = new android.graphics.Path();
            wave.moveTo(0, h * 0.62f);
            for (int x = 0; x <= w; x += 8) wave.lineTo(x, h * 0.62f + (float) Math.sin(x / (w / 3.0)) * h * 0.05f);
            wave.lineTo(w, h); wave.lineTo(0, h); wave.close(); c.drawPath(wave, p);

            java.util.Date now = new java.util.Date();
            String time = android.text.format.DateFormat.getTimeFormat(getContext()).format(now);
            String date = new java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.getDefault()).format(now);
            Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            String batt = "";
            if (bat != null) {
                int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / Math.max(1, bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
                batt = lvl + "%" + (st == BatteryManager.BATTERY_STATUS_CHARGING ? "  · charging" : st == BatteryManager.BATTERY_STATUS_FULL ? "  · full" : "");
            }
            p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(h * 0.2f); c.drawText(time, w / 2f, h * 0.42f, p);
            p.setTextSize(h * 0.05f); p.setAlpha(220); c.drawText(date, w / 2f, h * 0.52f, p);
            p.setTextSize(h * 0.04f); p.setAlpha(200); p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(batt, w - 24 * d, 36 * d, p);
            // blinking prompt
            boolean on = (System.currentTimeMillis() / 700) % 2 == 0;
            p.setTextAlign(Paint.Align.CENTER); p.setTextSize(h * 0.05f); p.setAlpha(on ? 255 : 120);
            c.drawText("Press ✕ (A) to continue", w / 2f, h * 0.82f, p);
            p.setTextSize(h * 0.03f); p.setAlpha(150);
            c.drawText("○ (B) turns the screen off", w / 2f, h * 0.89f, p);
            p.setAlpha(255);
            postInvalidateDelayed(350);
        }
    }
}
