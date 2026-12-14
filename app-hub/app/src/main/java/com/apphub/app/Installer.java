package com.apphub.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Downloads and installs apps one at a time, so "Install all" on a new device asks for one
 * confirmation after another instead of piling them up.
 * Android 5.0+ uses PackageInstaller (same as PocketBar's updater); Android 4.x gets the APK handed
 * to its install screen, and the next one starts when App Hub comes back to the front.
 */
final class Installer {
    private Installer() { }

    interface Listener {
        /** Something changed: progress, a finished install, or a message to show. */
        void onInstallerChanged(String message);
    }

    static Listener listener;
    static final Deque<Catalog.App> queue = new ArrayDeque<>();
    static Catalog.App current;
    static int percent = -1;           // download progress of `current`, -1 while waiting
    static boolean waitingForOldInstaller;
    private static final Handler ui = new Handler(Looper.getMainLooper());

    static boolean busy(Catalog.App a) {
        return a == current || queue.contains(a);
    }

    static void add(Context c, Catalog.App a) {
        if (busy(a) || !a.canInstall()) return;
        queue.add(a);
        if (current == null) next(c.getApplicationContext());
        else tell(null);
    }

    static void cancelQueue() {
        queue.clear();
        tell(null);
    }

    /** Called when App Hub is back in front: on Android 4.x that's when the system installer is done. */
    static void resumed(Context c) {
        if (waitingForOldInstaller) {
            waitingForOldInstaller = false;
            finished(c.getApplicationContext(), null);
        }
    }

    private static void next(Context c) {
        current = queue.poll();
        percent = -1;
        if (current == null) { tell(null); return; }
        final Catalog.App a = current;
        tell(null);
        new Thread(() -> {
            try {
                File dir = Build.VERSION.SDK_INT < 21 ? c.getExternalFilesDir(null) : c.getCacheDir();
                if (dir == null) throw new Exception("storage isn't available");
                File apk = new File(dir, "download.apk");
                Http.download(c, a.apkUrl, apk, (done, total) -> {
                    if (total > 0) ui.post(() -> { percent = (int) (done * 100 / total); tell(null); });
                });
                ui.post(() -> { percent = 100; tell(null); });
                if (Build.VERSION.SDK_INT >= 21) installNew(c, apk);
                else ui.post(() -> installOld(c, apk));
            } catch (Exception e) {
                ui.post(() -> finished(c, a.name + ": " + e.getMessage()));
            }
        }).start();
    }

    private static void installNew(Context c, File apk) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setSize(apk.length());
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("app.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent p = PendingIntent.getBroadcast(c, id, new Intent(c, Result.class), flags);
            s.commit(p.getIntentSender());
        }
        apk.delete();
    }

    @SuppressWarnings("deprecation")
    private static void installOld(Context c, File apk) {
        apk.setReadable(true, false);
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        waitingForOldInstaller = true;
        try { c.startActivity(i); }
        catch (Exception e) { waitingForOldInstaller = false; finished(c, current.name + ": " + e.getMessage()); }
    }

    private static void finished(Context c, String message) {
        current = null;
        percent = -1;
        tell(message);
        if (!queue.isEmpty()) next(c);
    }

    private static void tell(String message) {
        if (listener != null) listener.onInstallerChanged(message);
    }

    /** Android reports back here: first to ask the person to confirm, then with the outcome. */
    public static class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); return; }
                    catch (Exception e) { finished(c.getApplicationContext(), "Couldn't open the install screen: " + e.getMessage()); }
                }
                return;
            }
            String name = current != null ? current.name : "App";
            String msg = null;
            if (status == PackageInstaller.STATUS_SUCCESS) msg = name + " installed";
            else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) msg = name + ": install cancelled";
            else {
                String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || (m != null && m.contains("signatures")))
                    m = "the installed copy was signed with a different key. Uninstall it first (long-press it here), then install again";
                else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE)
                    m = "it doesn't support this device";
                else if (status == PackageInstaller.STATUS_FAILURE_STORAGE)
                    m = "not enough storage";
                msg = name + " didn't install: " + m;
            }
            finished(c.getApplicationContext(), msg);
        }
    }
}
