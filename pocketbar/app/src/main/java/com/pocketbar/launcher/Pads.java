package com.pocketbar.launcher;

import android.util.SparseArray;
import android.view.InputDevice;
import android.view.MotionEvent;

/**
 * Works out which axes are a controller's right stick.
 *
 * Android has no fixed rule for this. Many controllers put the right stick on Z/RZ, but plenty of
 * generic ones (and anything following the Linux gamepad layout) put the analog triggers on Z/RZ
 * and the right stick on RX/RY. A trigger on Z/RZ rests at -1, which looks exactly like a right
 * stick pushed all the way up, so treating it as a stick made the launcher think "volume up" was
 * being held forever.
 */
final class Pads {
    private Pads() {}

    /** Right stick on Z (x) / RZ (y). */
    static final int Z_RZ = 1;
    /** Right stick on RX (x) / RY (y). */
    static final int RX_RY = 2;
    /** No usable right stick. */
    static final int NONE = 0;

    private static final SparseArray<Integer> cache = new SparseArray<>();

    static int rightStick(MotionEvent e) {
        InputDevice d = e.getDevice();
        if (d == null) return NONE;
        int id = d.getId();
        Integer known = cache.get(id);
        if (known != null) return known;
        int src = e.getSource();
        boolean z = centered(d, MotionEvent.AXIS_Z, src) && centered(d, MotionEvent.AXIS_RZ, src);
        boolean r = centered(d, MotionEvent.AXIS_RX, src) && centered(d, MotionEvent.AXIS_RY, src);
        boolean triggers = has(d, MotionEvent.AXIS_LTRIGGER, src) || has(d, MotionEvent.AXIS_RTRIGGER, src)
                || has(d, MotionEvent.AXIS_BRAKE, src) || has(d, MotionEvent.AXIS_GAS, src);
        int pick;
        if (z && triggers) pick = Z_RZ;          // triggers have their own axes, so Z/RZ is the stick
        else if (r) pick = RX_RY;                // Z/RZ are probably the triggers; RX/RY is the stick
        else if (z) pick = Z_RZ;                 // only one candidate pair
        else pick = NONE;
        cache.put(id, pick);
        return pick;
    }

    static float rx(MotionEvent e) {
        int p = rightStick(e);
        return p == Z_RZ ? e.getAxisValue(MotionEvent.AXIS_Z) : p == RX_RY ? e.getAxisValue(MotionEvent.AXIS_RX) : 0f;
    }

    static float ry(MotionEvent e) {
        int p = rightStick(e);
        return p == Z_RZ ? e.getAxisValue(MotionEvent.AXIS_RZ) : p == RX_RY ? e.getAxisValue(MotionEvent.AXIS_RY) : 0f;
    }

    /** Forget a controller (it was unplugged, or a new one may reuse the id). */
    static void forget(int deviceId) { cache.remove(deviceId); }

    private static boolean has(InputDevice d, int axis, int src) {
        return d.getMotionRange(axis, src) != null || d.getMotionRange(axis) != null;
    }

    /** A stick axis runs from -1 to 1; a trigger runs from 0 to 1. */
    private static boolean centered(InputDevice d, int axis, int src) {
        InputDevice.MotionRange m = d.getMotionRange(axis, src);
        if (m == null) m = d.getMotionRange(axis);
        return m != null && m.getMin() < -0.5f;
    }
}
