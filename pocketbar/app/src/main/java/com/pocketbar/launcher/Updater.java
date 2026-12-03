package com.pocketbar.launcher;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks the repo's GitHub releases for a newer PocketBar build and installs it in place.
 * Every push to pocketbar/ makes a release tagged pocketbar-v1.N, and N is the app's versionCode.
 */
public final class Updater {

    private static final String API = "https://api.github.com/repos/Hatdagger/android-1shots/releases?per_page=30";
    private static final String PREFIX = "pocketbar-v1.";

    public interface Result { void onResult(String message, Runnable install); }

    public static int currentVersion(Context c) {
        try {
            android.content.pm.PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Compat.SDK >= 28 ? (int) p.getLongVersionCode() : oldVersionCode(p);
        }
        catch (Exception e) { return 0; }
    }

    @SuppressWarnings("deprecation")
    private static int oldVersionCode(android.content.pm.PackageInfo p) { return p.versionCode; }

    /** Looks for a newer build. `install` is non-null only when there is one. */
    public static void check(Context c, Result r) {
        OldTls.install(c);
        Handler ui = new Handler(Looper.getMainLooper());
        int mine = currentVersion(c);
        new Thread(() -> {
            try {
                JSONArray rel = new JSONArray(get(API));
                int best = -1; String url = null;
                for (int i = 0; i < rel.length(); i++) {
                    JSONObject o = rel.getJSONObject(i);
                    String tag = o.optString("tag_name");
                    if (!tag.startsWith(PREFIX) || o.optBoolean("draft")) continue;
                    int n;
                    try { n = Integer.parseInt(tag.substring(PREFIX.length())); } catch (NumberFormatException e) { continue; }
                    JSONArray assets = o.getJSONArray("assets");
                    for (int k = 0; k < assets.length(); k++) {
                        JSONObject a = assets.getJSONObject(k);
                        if (a.optString("name").endsWith(".apk") && n > best) { best = n; url = a.getString("browser_download_url"); }
                    }
                }
                // GitHub's release list can lag behind, so also ask for the next versions by name
                int probe = Math.max(best, mine);
                for (int miss = 0, n = probe + 1; miss < 3 && n < probe + 40; n++) {
                    String apk = apkFor(n);
                    if (apk != null) { best = n; url = apk; miss = 0; } else miss++;
                }
                final int b = best; final String u = url;
                ui.post(() -> {
                    if (b > mine && u != null) r.onResult("Version 1." + b + " is available (you have 1." + mine + ")", () -> install(c, u));
                    else r.onResult("PocketBar is up to date (1." + mine + ")", null);
                });
            } catch (Exception e) {
                ui.post(() -> r.onResult("Couldn't check for updates: " + e.getMessage(), null));
            }
        }).start();
    }

    private static final String TAG_API = "https://api.github.com/repos/Hatdagger/android-1shots/releases/tags/" + PREFIX;

    /** The APK download link for build 1.n, or null if there's no such release. */
    private static String apkFor(int n) {
        try {
            JSONArray assets = new JSONObject(get(TAG_API + n)).getJSONArray("assets");
            for (int k = 0; k < assets.length(); k++) {
                JSONObject a = assets.getJSONObject(k);
                if (a.optString("name").endsWith(".apk")) return a.getString("browser_download_url");
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static String get(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setUseCaches(false);
        h.setConnectTimeout(15000); h.setReadTimeout(20000);
        try (InputStream in = h.getInputStream()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static void install(Context c, String url) {
        Toast.makeText(c, "Downloading update…", Toast.LENGTH_SHORT).show();
        Handler ui = new Handler(Looper.getMainLooper());
        if (Compat.SDK < 21) { installOld(c, url, ui); return; }
        new Thread(() -> {
            try {
                PackageInstaller pi = c.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(c.getPackageName());
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                    h.setInstanceFollowRedirects(true);
                    try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("update.apk", 0, -1)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        s.fsync(out);
                    }
                    Intent done = new Intent(c, InstallResult.class);
                    PendingIntent p = PendingIntent.getBroadcast(c, id, done, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(p.getIntentSender());
                }
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(c, "Update failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /**
     * Android 4.x has no in-app installer: download the APK to the app's folder on storage
     * (where the system installer can read it) and hand it to Android's install screen.
     */
    private static void installOld(Context c, String url, Handler ui) {
        OldTls.install(c);
        new Thread(() -> {
            try {
                java.io.File dir = c.getExternalFilesDir(null);
                if (dir == null) throw new Exception("storage isn't available");
                java.io.File apk = new java.io.File(dir, "PocketBar-update.apk");
                HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                h.setInstanceFollowRedirects(true);
                h.setConnectTimeout(15000); h.setReadTimeout(30000);
                try (InputStream in = h.getInputStream(); OutputStream out = new java.io.FileOutputStream(apk)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(android.net.Uri.fromFile(apk), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ui.post(() -> c.startActivity(i));
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(c, "Update failed: " + e.getMessage()
                        + ". You can install the new APK over USB instead.", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Android asks the person to confirm the install; this shows that screen and reports errors. */
    public static class InstallResult extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(confirm); }
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || (msg != null && msg.contains("signatures")))
                    msg = "the new build was signed with a different key, so it can't install over this one";
                Toast.makeText(c, "Update didn't install: " + msg, Toast.LENGTH_LONG).show();
            }
        }
    }

    public static boolean canInstall(Activity a) {
        return Compat.SDK < 26 || a.getPackageManager().canRequestPackageInstalls();   // before 8.0 Android asks during the install
    }
}
