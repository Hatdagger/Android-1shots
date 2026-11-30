package com.g9control.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.Set;

/**
 * Media controls while a back button is held.
 *
 *   Hold the "music" button (L4 by default):  L1 = previous song, R1 = next song
 *   Hold the "volume" button (L5 by default): D-pad up/down = volume, A = play/pause, Start = mute
 *
 * Works in every app through Android's accessibility key filter. Keys used by the layer
 * are swallowed so the game or app underneath doesn't also see them.
 */
public class MediaLayerService extends AccessibilityService implements SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String PREFS = "g9";
    public static final String K_ENABLED = "layer_on", K_MUSIC = "music_key", K_VOLUME = "volume_key", K_LEARNING = "learning";

    private static MediaLayerService running;
    public static boolean isRunning() { return running != null; }

    private SharedPreferences prefs;
    private AudioManager audio;
    private boolean enabled, learning;
    private int musicKey, volumeKey;
    private boolean musicHeld, volumeHeld;
    private final Set<Integer> swallowedDown = new HashSet<>();
    private int lastHatY;

    @Override
    protected void onServiceConnected() {
        running = this;
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(this);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        load();
        // Some controllers send the D-pad as a "hat" instead of keys. On Android 15+ we can
        // watch those without blocking them for games.
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                getClass().getMethod("setObservedMotionEventSources", int.class)
                        .invoke(this, InputDevice.SOURCE_JOYSTICK);
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onDestroy() {
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        running = null;
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        running = null;
        return super.onUnbind(intent);
    }

    private void load() {
        enabled = prefs.getBoolean(K_ENABLED, true);
        learning = prefs.getBoolean(K_LEARNING, false);
        musicKey = prefs.getInt(K_MUSIC, 0);
        volumeKey = prefs.getInt(K_VOLUME, 0);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) { load(); }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (!enabled || learning) return false;
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;

        // The layer buttons themselves.
        if (code != 0 && code == musicKey) { musicHeld = down; return true; }
        if (code != 0 && code == volumeKey) { volumeHeld = down; return true; }

        // Let go of a key we swallowed on the way down: swallow the release too.
        if (!down) return swallowedDown.remove(code);

        boolean handled = false;
        if (musicHeld) {
            if (code == KeyEvent.KEYCODE_BUTTON_L1) { if (e.getRepeatCount() == 0) media(KeyEvent.KEYCODE_MEDIA_PREVIOUS); handled = true; }
            else if (code == KeyEvent.KEYCODE_BUTTON_R1) { if (e.getRepeatCount() == 0) media(KeyEvent.KEYCODE_MEDIA_NEXT); handled = true; }
        }
        if (!handled && volumeHeld) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) { volume(AudioManager.ADJUST_RAISE); handled = true; }
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN) { volume(AudioManager.ADJUST_LOWER); handled = true; }
            else if (code == KeyEvent.KEYCODE_BUTTON_A) { if (e.getRepeatCount() == 0) media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); handled = true; }
            else if (code == KeyEvent.KEYCODE_BUTTON_START) { if (e.getRepeatCount() == 0) volume(AudioManager.ADJUST_TOGGLE_MUTE); handled = true; }
        }
        if (handled) swallowedDown.add(code);
        return handled;
    }

    /** D-pad sent as a hat (Android 15+ only, can't be hidden from the app underneath). */
    @Override
    public void onMotionEvent(MotionEvent e) {
        if (!enabled || learning || !volumeHeld) { lastHatY = 0; return; }
        float y = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        int hat = y < -0.5f ? -1 : y > 0.5f ? 1 : 0;
        if (hat != lastHatY && hat != 0) volume(hat < 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER);
        lastHatY = hat;
    }

    private void media(int keycode) {
        long t = SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, keycode, 0));
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, keycode, 0));
    }

    private void volume(int direction) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
}
