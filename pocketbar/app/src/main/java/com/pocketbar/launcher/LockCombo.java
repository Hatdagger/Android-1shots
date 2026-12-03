package com.pocketbar.launcher;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.HashSet;

/**
 * L2 + R2 + Select + Start held together turns the screen off (locks the device) while PocketBar is open.
 * Also remembers which of those buttons were pressed together with another one, so a screen can skip a
 * button's normal job when it was only part of the combo.
 */
final class LockCombo {
    private LockCombo() { }

    private static final HashSet<Integer> down = new HashSet<>(), chorded = new HashSet<>();

    static boolean isComboKey(int c) {
        return c == KeyEvent.KEYCODE_BUTTON_L2 || c == KeyEvent.KEYCODE_BUTTON_R2
                || c == KeyEvent.KEYCODE_BUTTON_SELECT || c == KeyEvent.KEYCODE_BUTTON_START;
    }

    /** Feed every key event before anything else. Locks the device once all four are held. */
    static void feed(Activity a, KeyEvent e) {
        int c = e.getKeyCode();
        if (!isComboKey(c)) return;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            down.add(c);
            if (down.size() > 1) chorded.addAll(down);
            if (down.size() == 4) lock(a);
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            down.remove(c);
        }
    }

    /** True while two or more combo buttons are held. */
    static boolean chording() { return down.size() > 1; }

    /** On a button's release: true if it was held together with another combo button. Clears the mark. */
    static boolean wasChord(int c) { return chorded.remove(c); }

    /** Marks a button's press as already used up (e.g. it only woke a dimmed screen), so its release does nothing. */
    static void skip(int c) { if (isComboKey(c)) chorded.add(c); }

    /** Forget held buttons (their releases are lost once the screen goes off or another screen opens). */
    static void reset() { down.clear(); chorded.clear(); }

    private static void lock(Activity a) {
        try {
            DevicePolicyManager dpm = ((DevicePolicyManager) a.getSystemService(android.content.Context.DEVICE_POLICY_SERVICE));
            if (dpm.isAdminActive(new ComponentName(a, AdminReceiver.class))) {
                Sounds.ok();
                dpm.lockNow();
                return;
            }
        } catch (Exception ignored) { }
        Toast.makeText(a, "To lock with L2+R2+Select+Start, turn on Settings → Display & lock screen → Let PocketBar turn the screen off",
                Toast.LENGTH_LONG).show();
    }
}
