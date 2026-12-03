package com.pocketbar.launcher;

import android.util.LongSparseArray;
import android.view.KeyEvent;

/** Stops held buttons from acting like many quick presses. The D-pad is left alone so lists can still scroll when held. */
final class Keys {
    private Keys() { }
    private static final LongSparseArray<Long> lastUp = new LongSparseArray<>();

    static boolean isButton(int c) {
        switch (c) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_L2: case KeyEvent.KEYCODE_BUTTON_R2: case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_BUTTON_THUMBL: case KeyEvent.KEYCODE_BUTTON_THUMBR:
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_BUTTON_MODE:
            case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                return true;
        }
        return false;
    }

    /** True when this event should be thrown away: an auto-repeat of a held button, or contact bounce (<60 ms after letting go). */
    static boolean drop(KeyEvent e) { return drop(e, false); }

    /** keyboard = a keyboard is on screen: then holding a key repeats it (type, delete, move the cursor), except Start/Select. */
    static boolean drop(KeyEvent e, boolean keyboard) {
        int c = e.getKeyCode();
        if (keyboard && c != KeyEvent.KEYCODE_BUTTON_START && c != KeyEvent.KEYCODE_BUTTON_SELECT
                && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() > 0) return false;
        if (!isButton(c)) return false;
        long now = e.getEventTime();
        if (e.getAction() == KeyEvent.ACTION_UP) { lastUp.put(c, now); return false; }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (e.getRepeatCount() > 0) return true;
        long up = lastUp.get(c, -1L);
        return up >= 0 && now - up < 60;
    }
}
