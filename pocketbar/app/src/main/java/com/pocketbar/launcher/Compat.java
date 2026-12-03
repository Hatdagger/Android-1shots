package com.pocketbar.launcher;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.StatFs;
import android.view.View;

import java.io.File;

/**
 * Small helpers that let PocketBar run all the way back to Android 4.1 (Jelly Bean),
 * e.g. on a first-generation Nexus 7. Each one uses the modern call where Android has it
 * and an older equivalent where it doesn't.
 */
public final class Compat {
    private Compat() { }

    static final int SDK = Build.VERSION.SDK_INT;

    /** Android 5.0+: the built-in web browser and the "Running apps" list need it. */
    static boolean hasBrowser() { return SDK >= 21; }
    static boolean hasRecents() { return SDK >= 21; }

    /** String.join only exists from Android 8.0. */
    static String join(CharSequence sep, Iterable<? extends CharSequence> parts) {
        StringBuilder b = new StringBuilder();
        boolean first = true;
        for (CharSequence p : parts) { if (!first) b.append(sep); b.append(p); first = false; }
        return b.toString();
    }

    /** Runtime permissions arrived in Android 6.0; before that everything is granted at install. */
    static boolean granted(Context c, String perm) {
        return SDK < 23 || c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static void request(Activity a, String[] perms, int code) {
        if (SDK >= 23) a.requestPermissions(perms, code);
    }

    /** Notification builder with a channel on Android 8.0+, plain builder before. */
    static Notification.Builder notification(Context c, String channel, String channelName) {
        if (SDK >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_LOW));
            return new Notification.Builder(c, channel);
        }
        return new Notification.Builder(c);
    }

    static void startForeground(Context c, Intent i) {
        if (SDK >= 26) c.startForegroundService(i); else c.startService(i);
    }

    /**
     * Full-screen mode. Android 4.4+ hides the bars and lets a swipe bring them back.
     * Older Android can't do that without eating the next touch, so the bars are only dimmed.
     */
    static void hideBars(View v) {
        if (SDK >= 19) {
            v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE);
        }
    }

    /** "Follow the sensor, but respect the user's rotation lock" (4.3+); plain sensor before. */
    static int fullUserOrientation() {
        return SDK >= 18 ? ActivityInfo.SCREEN_ORIENTATION_FULL_USER : ActivityInfo.SCREEN_ORIENTATION_SENSOR;
    }

    /** App storage folders on every storage device (4.4+); just the main one before. */
    static File[] externalFilesDirs(Context c) {
        if (SDK >= 19) return c.getExternalFilesDirs(null);
        return new File[]{ c.getExternalFilesDir(null) };
    }

    @SuppressWarnings("deprecation")
    static long freeBytes(StatFs s) {
        if (SDK >= 18) return s.getAvailableBytes();
        return (long) s.getAvailableBlocks() * s.getBlockSize();
    }

    @SuppressWarnings("deprecation")
    static long totalBytes(StatFs s) {
        if (SDK >= 18) return s.getTotalBytes();
        return (long) s.getBlockCount() * s.getBlockSize();
    }

    /** Device name the user set (4.2+), else the model name. */
    static String deviceName(Context c) {
        String n = null;
        if (SDK >= 17) {
            try { n = android.provider.Settings.Global.getString(c.getContentResolver(), "device_name"); } catch (Exception ignored) { }
        }
        return n == null || n.isEmpty() ? Build.MODEL : n;
    }
}
