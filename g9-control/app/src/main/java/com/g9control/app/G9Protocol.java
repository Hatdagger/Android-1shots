package com.g9control.app;

/**
 * Commands for the Lenovo Legion G9 / G9 2026 controller.
 *
 * Worked out from Lenovo's own app, which uses GameSir's "GCM" command set:
 * every command is a few bytes, and the last byte is the sum of all the others.
 * Commands go over USB to the controller's last interface, and replies come back there.
 */
public final class G9Protocol {
    private G9Protocol() {}

    // ---- Back buttons ---------------------------------------------------------------
    // Controller's own numbers for the four back paddles.
    public static final int L4 = 1, R4 = 2, L5 = 3, R5 = 4;
    public static final int[] BACK_KEYS = {L4, R4, L5, R5};
    public static final String[] BACK_NAMES = {"L4", "R4", "L5", "R5"};

    /** What a back button can be set to: shown name and the byte the controller expects. */
    public static final String[] TARGET_NAMES = {
            "Nothing (off)",
            "A", "B", "X", "Y",
            "D-pad Up", "D-pad Down", "D-pad Left", "D-pad Right",
            "LB", "RB", "LT", "RT",
            "L3 (left stick click)", "R3 (right stick click)",
            "Select / View", "Start / Menu",
            "Left stick Up", "Left stick Down", "Left stick Left", "Left stick Right",
            "Left stick Up-Left", "Left stick Up-Right", "Left stick Down-Left", "Left stick Down-Right",
            "Right stick Up", "Right stick Down", "Right stick Left", "Right stick Right",
            "Right stick Up-Left", "Right stick Up-Right", "Right stick Down-Left", "Right stick Down-Right",
    };
    public static final int[] TARGET_CODES = {
            0x00, // Lenovo's app calls this the "NULL" key: the button does nothing
            0xB4, 0xB5, 0xB7, 0xB8,
            0xB0, 0xB1, 0xB2, 0xB3,
            0xBA, 0xBB, 0xBE, 0xBF,
            0xC0, 0xC1,
            0xBC, 0xBD,
            0xF1, 0xF5, 0xEF, 0xF3,
            0xF0, 0xF2, 0xF6, 0xF4,
            0xF9, 0xFD, 0xF7, 0xFB,
            0xF8, 0xFA, 0xFE, 0xFC,
    };

    public static int targetIndex(int code) {
        for (int i = 0; i < TARGET_CODES.length; i++) if (TARGET_CODES[i] == code) return i;
        return -1;
    }

    /** Ask what a back button is set to. Reply: [0x1F, 0, key, target, type, sum]. */
    public static byte[] queryMapping(int key) {
        return withSum(new byte[]{0x1F, 0, (byte) key, 0, 0, 0});
    }

    /** Set a back button to act like another button. */
    public static byte[] setMapping(int key, int targetCode) {
        return withSum(new byte[]{0x1F, 1, (byte) key, (byte) targetCode, 0, 0});
    }

    /** Put a back button back to its factory setting. */
    public static byte[] resetMapping(int key) {
        return withSum(new byte[]{0x1F, 2, (byte) key, 0, 0, 0});
    }

    // ---- Lighting -------------------------------------------------------------------
    // The two light rings around the sticks. 0 sets both at once.
    public static final int RING_BOTH = 0, RING_LEFT = 1, RING_RIGHT = 2;

    public static final int EFFECT_SOLID = 1, EFFECT_BREATHE = 2, EFFECT_RAINBOW = 4, EFFECT_OFF = 255;
    public static final String[] EFFECT_NAMES = {"Solid", "Breathing", "Rainbow", "Off"};
    public static final int[] EFFECT_CODES = {EFFECT_SOLID, EFFECT_BREATHE, EFFECT_RAINBOW, EFFECT_OFF};

    /** Ask a ring's current lighting. Reply: [5,12,len,0,ring, H,S,V, effect, speed, brightness, ...]. */
    public static byte[] queryRing(int ring) {
        return withSum(new byte[]{5, 12, 6, 0, (byte) ring, 0});
    }

    /**
     * Set ring lighting.
     * @param hue 0-360, sat 0-100, val 0-100 (the controller takes colours as hue/saturation/brightness)
     * @param speed 0-255, brightness 0-255 (used by breathing / rainbow)
     */
    public static byte[] setRing(int ring, float hue, int sat, int val, int effect, int speed, int brightness) {
        return withSum(new byte[]{5, 12, 12, 1, (byte) ring,
                (byte) Math.round(hue / 360f * 255f), (byte) sat, (byte) val,
                (byte) effect, (byte) speed, (byte) brightness, 0});
    }

    // Home (Legion) button light: key code 450 -> byte 0xC2, only "solid" is offered by Lenovo.
    public static byte[] setHomeLight(float hue, int sat, int val) {
        return withSum(new byte[]{5, 8, 10, 1, (byte) 0xC2,
                (byte) Math.round(hue / 360f * 255f), (byte) sat, (byte) val, (byte) EFFECT_SOLID, 0});
    }

    // ---- Helpers --------------------------------------------------------------------
    /** Last byte = sum of all other bytes (this is how the controller checks a command). */
    public static byte[] withSum(byte[] b) {
        int s = 0;
        for (int i = 0; i < b.length - 1; i++) s += b[i];
        b[b.length - 1] = (byte) s;
        return b;
    }

    public static boolean sumOk(byte[] b) {
        if (b == null || b.length < 2) return false;
        int s = 0;
        for (int i = 0; i < b.length - 1; i++) s += b[i];
        return (byte) s == b[b.length - 1];
    }

    public static String hex(byte[] b, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len && i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }
}
