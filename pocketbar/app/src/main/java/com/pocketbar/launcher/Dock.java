package com.pocketbar.launcher;

import android.annotation.TargetApi;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.widget.Toast;

/**
 * A monitor on the USB-C port (or a dock). Three ways to use it:
 *
 *  - Mirror: Android's own mirroring; the monitor shows the tablet.
 *  - Extend: ClassicDesk on the monitor, PocketBar stays on the tablet.
 *  - External only: ClassicDesk on the monitor and the tablet's screen off.
 *    The panel is powered off through Shizuku or root (PanelPower); without
 *    either, the tablet shows black at the lowest brightness instead.
 *
 * Unplugging the monitor, Log Off in ClassicDesk, or "Back to the tablet" in the
 * notification goes back to Mirror: tablet screen on, PocketBar in front.
 * Needs Android 8.0+ (opening an app on a chosen screen).
 */
@TargetApi(26)
final class Dock {
    private Dock() { }

    static final String MIRROR = "mirror", EXTEND = "extend", ONLY = "only";
    static final String ACTION = "com.pocketbar.launcher.DOCK";      // extra "mode"
    static final String DESK_PKG = "com.hatdagger.classic_desk";
    static final String DESK_WINDOW = DESK_PKG + ".DeskWindowActivity";
    static final String DESK_CLOSE = DESK_PKG + ".DOCK_CLOSE";      // ClassicDesk closes its monitor window
    static final String FORCE_DESKTOP = "force_desktop_mode_on_external_displays";

    private static final Handler ui = new Handler(Looper.getMainLooper());

    static boolean supported() { return Build.VERSION.SDK_INT >= 26; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("dock", Context.MODE_PRIVATE); }

    /** The current choice: Mirror unless Extend or External only is running. */
    static String mode(Context c) { return prefs(c).getString("mode", MIRROR); }

    /** True while ClassicDesk is out on the monitor (Extend or External only). */
    static boolean active(Context c) { return supported() && !MIRROR.equals(mode(c)); }

    static String name(String mode) {
        return EXTEND.equals(mode) ? "Extend" : ONLY.equals(mode) ? "External only" : "Mirror";
    }

    // ---- finding the monitor ----------------------------------------------------------------

    /** The plugged-in monitor, or null. Skips screen recorders, casting to apps and other virtual screens. */
    static Display monitor(Context c) {
        if (!supported()) return null;
        DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) if (usable(d)) return d;
        for (Display d : dm.getDisplays()) if (usable(d)) return d;
        return null;
    }

    private static boolean usable(Display d) {
        if (d == null || d.getDisplayId() == Display.DEFAULT_DISPLAY) return false;
        if ((d.getFlags() & Display.FLAG_PRIVATE) != 0) return false;
        int type = -1;
        try { type = (Integer) Display.class.getMethod("getType").invoke(d); } catch (Throwable ignored) { }
        return type != 4 && type != 5;   // TYPE_OVERLAY, TYPE_VIRTUAL
    }

    static boolean deskInstalled(Context c) {
        try { c.getPackageManager().getPackageInfo(DESK_PKG, 0); return true; } catch (Exception e) { return false; }
    }

    // ---- switching ----------------------------------------------------------------------------

    static void apply(Context c, String mode) {
        Context app = c.getApplicationContext();
        Display m = monitor(app);
        if (MIRROR.equals(mode) || m == null) {
            if (!MIRROR.equals(mode)) toast(app, "No monitor connected");
            toTablet(app, true);
            return;
        }
        if (deskIntent(app) == null) { toast(app, "ClassicDesk isn't installed"); return; }
        prefs(app).edit().putString("mode", mode).apply();
        app.startForegroundService(new Intent(app, DockService.class));
        if (ONLY.equals(mode)) {
            // Black over the tablet first, then ClassicDesk on the monitor, so the monitor ends up
            // with the keyboard and mouse; then the tablet's panel goes off.
            DockBlankActivity.show(app);
            ui.postDelayed(() -> {
                if (!ONLY.equals(mode(app))) return;
                openDesk(app);
                ui.postDelayed(() -> { if (ONLY.equals(mode(app))) panel(app, false); }, 800);
            }, 400);
        } else {
            DockBlankActivity.close();
            panel(app, true);
            if (!openDesk(app)) toTablet(app, false);
        }
    }

    /** External only, after the tablet woke up: dark again, keyboard and mouse back to the monitor. */
    static void darkAgain(Context c) {
        Context app = c.getApplicationContext();
        if (!ONLY.equals(mode(app))) return;
        DockBlankActivity.show(app);
        ui.postDelayed(() -> {
            if (!ONLY.equals(mode(app))) return;
            openDesk(app);
            panel(app, false);
        }, 400);
    }

    /** Back to the tablet: screen on, ClassicDesk off the monitor, PocketBar in front. */
    static void toTablet(Context c, boolean closeDesk) {
        Context app = c.getApplicationContext();
        boolean was = active(app);
        prefs(app).edit().putString("mode", MIRROR).apply();
        DockBlankActivity.close();
        panel(app, true);
        if (closeDesk) {
            try { app.sendBroadcast(new Intent(DESK_CLOSE).setPackage(DESK_PKG)); } catch (Exception ignored) { }
        }
        app.stopService(new Intent(app, DockService.class));
        if (was) {
            try {
                Intent home = new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(home, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
            } catch (Exception ignored) { }
        }
    }

    private static Intent deskIntent(Context c) {
        Intent i = new Intent(Intent.ACTION_MAIN).setClassName(DESK_PKG, DESK_WINDOW);
        if (i.resolveActivity(c.getPackageManager()) == null) i = c.getPackageManager().getLaunchIntentForPackage(DESK_PKG);
        return i;
    }

    /** Opens ClassicDesk full screen on the monitor (or brings it to the front there). */
    private static boolean openDesk(Context c) {
        Display m = monitor(c);
        Intent i = deskIntent(c);
        if (m == null || i == null) return false;
        int displayId = m.getDisplayId();
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("pocketbar_dock", true);
        ActivityOptions o = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
        // Full screen, also when the monitor is in Android's desktop (freeform window) mode.
        // Hidden in Android; harmless if refused.
        try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(o, 1); } catch (Throwable ignored) { }
        try {
            c.startActivity(i, o.toBundle());
            return true;
        } catch (Exception e) {
            toast(c, "Android wouldn't open ClassicDesk on the monitor: " + e.getMessage());
            return false;
        }
    }

    // ---- the tablet's own screen ------------------------------------------------------------

    /** Powers the tablet's panel off or on (Shizuku or root), in the background. */
    static void panel(Context c, boolean on) {
        Context app = c.getApplicationContext();
        boolean wasOff = prefs(app).getBoolean("panelOff", false);
        if (on && !wasOff) return;
        if (!on && Privileged.how() == null) return;   // the black screen is all we can do
        new Thread(() -> {
            String cmd = "CLASSPATH='" + app.getApplicationInfo().sourceDir + "' app_process /system/bin "
                    + PanelPower.class.getName() + (on ? " on" : " off");
            int code = Privileged.run(cmd);
            prefs(app).edit().putBoolean("panelOff", !on && code == 0).apply();
            if (code != 0 && !on) {
                String why = Privileged.lastOutput;
                if (why.length() > 120) why = why.substring(why.length() - 120);
                String msg = "Couldn't turn the tablet screen off (" + why + "). It stays black instead.";
                ui.post(() -> toast(app, msg));
            }
        }, "panel").start();
    }

    static boolean panelOff(Context c) { return prefs(c).getBoolean("panelOff", false); }

    /** How the tablet screen goes off in External only, for the menu. */
    static String offMethod() {
        if (Privileged.shizukuAllowed()) return "Shizuku: the tablet screen turns fully off";
        if (Privileged.hasRoot()) return "Root: the tablet screen turns fully off";
        if (Privileged.shizukuRunning()) return "Shizuku is running · A: allow PocketBar to use it";
        return "No Shizuku or root: the tablet goes black instead · A: get Shizuku";
    }

    // ---- Android's desktop mode on monitors (puts the mouse pointer on the monitor) ----------

    static boolean forceDesktop(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), FORCE_DESKTOP, 0) != 0;
    }

    static void setForceDesktop(Context c, boolean on, Runnable done) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            int code = Privileged.run("settings put global " + FORCE_DESKTOP + (on ? " 1" : " 0"));
            ui.post(() -> {
                toast(app, code == 0 ? "Done. Restart the tablet for it to take effect." : "Needs Shizuku or root: " + Privileged.lastOutput);
                if (done != null) done.run();
            });
        }, "settings").start();
    }

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }
}
