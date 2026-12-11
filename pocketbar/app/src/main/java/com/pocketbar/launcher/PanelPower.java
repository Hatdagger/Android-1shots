package com.pocketbar.launcher;

import android.os.Build;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Turns the tablet's own screen panel off or on while Android keeps running, so a monitor
 * plugged into the USB-C port stays on (the same trick scrcpy uses for "turn screen off").
 *
 * This is not run inside PocketBar. Android only lets the shell user (Shizuku) or root do it,
 * so PocketBar starts it as its own little program:
 *
 *     CLASSPATH=PocketBar.apk app_process /system/bin com.pocketbar.launcher.PanelPower off
 *
 * Pressing the power button, or Android turning the screen off and on, brings the panel back.
 */
public final class PanelPower {
    private PanelPower() { }

    private static final int POWER_MODE_OFF = 0;
    private static final int POWER_MODE_NORMAL = 2;

    public static void main(String[] args) {
        boolean on = args.length > 0 && "on".equals(args[0]);
        boolean ok;
        try {
            ok = set(on);
        } catch (Throwable t) {
            t.printStackTrace();
            ok = false;
        }
        System.out.println(ok ? "ok" : "failed");
        System.exit(ok ? 0 : 1);
    }

    static boolean set(boolean on) throws Exception {
        int sdk = Build.VERSION.SDK_INT;
        // Android 15 has a proper call for this, per screen.
        if (sdk >= 35 && requestDisplayPower(on)) return true;

        Class<?> sc = Class.forName("android.view.SurfaceControl");
        Method setMode = sc.getMethod("setDisplayPowerMode", IBinder.class, int.class);
        IBinder token = internalToken(sc);
        if (token == null) {
            System.err.println("no built-in screen found");
            return false;
        }
        setMode.invoke(null, token, on ? POWER_MODE_NORMAL : POWER_MODE_OFF);
        return true;
    }

    /** The tablet's own (built-in) screen, never the monitor. */
    private static IBinder internalToken(Class<?> sc) {
        // Android 10 to 13
        try {
            return (IBinder) sc.getMethod("getInternalDisplayToken").invoke(null);
        } catch (Throwable ignored) { }
        // Android 9 and older
        try {
            return (IBinder) sc.getMethod("getBuiltInDisplay", int.class).invoke(null, 0);
        } catch (Throwable ignored) { }
        // Android 12 and newer: go through the physical screens and pick the built-in one.
        Class<?> ids = sc;
        long[] list = null;
        try {
            list = (long[]) sc.getMethod("getPhysicalDisplayIds").invoke(null);
        } catch (Throwable ignored) { }
        if (list == null) {
            // Android 14 moved these to DisplayControl, inside services.jar
            try {
                ids = displayControl();
                list = (long[]) ids.getMethod("getPhysicalDisplayIds").invoke(null);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        if (list == null || list.length == 0) return null;
        long pick = list[0];   // Android lists the built-in screen first
        for (long id : list) {
            try {
                Object info = sc.getMethod("getStaticDisplayInfo", long.class).invoke(null, id);
                if (info != null && info.getClass().getField("isInternal").getBoolean(info)) { pick = id; break; }
            } catch (Throwable ignored) { }
        }
        try {
            return (IBinder) ids.getMethod("getPhysicalDisplayToken", long.class).invoke(null, pick);
        } catch (Throwable t) {
            t.printStackTrace();
            return null;
        }
    }

    private static Class<?> displayControl() throws Exception {
        Method create = Class.forName("com.android.internal.os.ClassLoaderFactory").getDeclaredMethod("createClassLoader",
                String.class, String.class, String.class, ClassLoader.class, int.class, boolean.class, String.class);
        ClassLoader cl = (ClassLoader) create.invoke(null, "/system/framework/services.jar", null, null,
                ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> dc = cl.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), dc, "android_servers");
        return dc;
    }

    /** Android 15+: DisplayManager's requestDisplayPower for screen 0 (the built-in one). */
    private static boolean requestDisplayPower(boolean on) {
        try {
            Class<?> g = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object global = g.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field f = g.getDeclaredField("mDm");
            f.setAccessible(true);
            Object dm = f.get(global);
            Object r = dm.getClass().getMethod("requestDisplayPower", int.class, boolean.class).invoke(dm, 0, on);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }
}
