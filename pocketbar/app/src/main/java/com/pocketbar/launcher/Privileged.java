package com.pocketbar.launcher;

import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;

import rikka.shizuku.Shizuku;

/**
 * Runs a shell command with more rights than an app has: as the shell user through Shizuku
 * (works on a stock tablet), or as root (Magisk). Only used for the monitor features.
 * The Shizuku library needs Android 7.0+, so nothing here is touched on older Android.
 */
final class Privileged {
    private Privileged() { }

    static final int SHIZUKU_REQUEST = 7310;
    static String lastOutput = "";

    static boolean shizukuRunning() {
        if (Build.VERSION.SDK_INT < 24) return false;
        try { return Shizuku.pingBinder() && !Shizuku.isPreV11(); } catch (Throwable t) { return false; }
    }

    static boolean shizukuAllowed() {
        try { return shizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    /** Shows Shizuku's "Allow PocketBar?" box. */
    static void askShizuku(Runnable onAllowed) {
        if (!shizukuRunning()) return;
        try {
            if (onAllowed != null) {
                Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                    @Override public void onRequestPermissionResult(int code, int result) {
                        if (code != SHIZUKU_REQUEST) return;
                        Shizuku.removeRequestPermissionResultListener(this);
                        if (result == PackageManager.PERMISSION_GRANTED) onAllowed.run();
                    }
                });
            }
            Shizuku.requestPermission(SHIZUKU_REQUEST);
        } catch (Throwable ignored) { }
    }

    static boolean hasRoot() {
        String[] places = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su"};
        for (String p : places) if (new File(p).exists()) return true;
        return false;
    }

    /** How PocketBar can run privileged commands right now, or null. */
    static String how() {
        if (shizukuAllowed()) return "Shizuku";
        if (hasRoot()) return "root";
        return null;
    }

    /** Runs cmd with sh -c. Blocks, so call it off the UI thread. Returns the exit code, or -1. */
    static int run(String cmd) {
        Process p = null;
        try {
            if (shizukuAllowed()) {
                // Shizuku 13 hides newProcess, but it is still there and still the simplest way
                Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                m.setAccessible(true);
                p = (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
            } else if (hasRoot()) {
                p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            }
            if (p == null) { lastOutput = "no Shizuku or root"; return -1; }
            String out = read(p.getInputStream()) + read(p.getErrorStream());
            int code = p.waitFor();
            lastOutput = out.trim();
            return code;
        } catch (Throwable t) {
            lastOutput = String.valueOf(t);
            return -1;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) { }
        }
    }

    private static String read(InputStream in) {
        StringBuilder b = new StringBuilder();
        try {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) if (b.length() < 8000) b.append(new String(buf, 0, n));
        } catch (Exception ignored) { }
        return b.toString();
    }
}
