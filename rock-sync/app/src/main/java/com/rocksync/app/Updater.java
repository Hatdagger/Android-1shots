package com.rocksync.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps RockSync itself up to date: looks for a newer "rocksync-v1.N" release on GitHub, downloads the APK for this
 * phone's processor and hands it to Android's installer (Android asks the person to confirm).
 */
public class Updater {
    public interface Listener { void onUpdaterChanged(); }

    private static final String RELEASES = "https://api.github.com/repos/Hatdagger/Android-1shots/releases?per_page=40";
    private static final Pattern TAG = Pattern.compile("^rocksync-v1\\.(\\d+)$");

    public static volatile int latest = -1;          // newest build number on GitHub
    public static volatile String latestUrl;          // its APK for this phone
    public static volatile long latestSize;
    public static volatile boolean checking, downloading;
    public static volatile int percent = -1;
    public static volatile String message;            // last result to show
    private static Listener listener;
    private static final Handler main = new Handler(Looper.getMainLooper());

    public static void setListener(Listener l) { listener = l; }

    public static int installedBuild(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; } catch (Exception e) { return 0; }
    }

    public static boolean updateAvailable(Context c) { return latest > installedBuild(c) && latestUrl != null; }

    private static String assetName() {
        boolean is64 = Build.VERSION.SDK_INT >= 23 ? android.os.Process.is64Bit() : false;
        return is64 ? "RockSync-arm64.apk" : "RockSync-arm32.apk";
    }

    /** Checks GitHub. quiet = automatic check on start (at most every 6 hours, no "up to date" message). */
    public static void check(final Context ctx, final boolean quiet) {
        final Context c = ctx.getApplicationContext();
        final SharedPreferences sp = c.getSharedPreferences("updater", Context.MODE_PRIVATE);
        if (checking || downloading) return;
        if (quiet && System.currentTimeMillis() - sp.getLong("lastCheck", 0) < 6 * 3600 * 1000L) {
            latest = sp.getInt("latest", -1);
            latestUrl = sp.getString("latestUrl", null);
            latestSize = sp.getLong("latestSize", 0);
            tell();
            return;
        }
        checking = true;
        if (!quiet) message = null;
        tell();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(RELEASES).openConnection();
                    h.setRequestProperty("Accept", "application/vnd.github+json");
                    h.setConnectTimeout(10000);
                    h.setReadTimeout(15000);
                    if (h.getResponseCode() != 200) throw new Exception("GitHub said " + h.getResponseCode());
                    JSONArray a = new JSONArray(read(h.getInputStream()));
                    int best = -1;
                    String url = null;
                    long size = 0;
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject r = a.getJSONObject(i);
                        if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue;
                        Matcher m = TAG.matcher(r.optString("tag_name"));
                        if (!m.matches()) continue;
                        int n = Integer.parseInt(m.group(1));
                        if (n <= best) continue;
                        JSONArray as = r.optJSONArray("assets");
                        if (as == null) continue;
                        for (int k = 0; k < as.length(); k++) {
                            JSONObject asset = as.getJSONObject(k);
                            if (assetName().equals(asset.optString("name"))) {
                                best = n;
                                url = asset.optString("browser_download_url");
                                size = asset.optLong("size");
                            }
                        }
                    }
                    latest = best;
                    latestUrl = url;
                    latestSize = size;
                    sp.edit().putLong("lastCheck", System.currentTimeMillis()).putInt("latest", best)
                            .putString("latestUrl", url).putLong("latestSize", size).apply();
                    if (!quiet) message = updateAvailable(c) ? null : "RockSync is up to date (1." + installedBuild(c) + ")";
                } catch (Exception e) {
                    if (!quiet) message = "Couldn't check for updates: " + (e.getMessage() == null ? "no connection" : e.getMessage());
                }
                checking = false;
                tell();
            }
        }, "update-check").start();
    }

    /** Downloads the newer build and starts Android's installer. */
    public static void install(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (downloading || latestUrl == null) return;
        downloading = true;
        percent = 0;
        message = null;
        tell();
        new Thread(new Runnable() {
            @Override public void run() {
                File apk = new File(c.getCacheDir(), "update.apk");
                try {
                    HttpURLConnection h = open(latestUrl);
                    long total = h.getContentLengthLong() > 0 ? h.getContentLengthLong() : latestSize;
                    InputStream in = h.getInputStream();
                    OutputStream out = new FileOutputStream(apk);
                    byte[] buf = new byte[1 << 16];
                    long got = 0;
                    int n, last = -1;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        got += n;
                        if (total > 0) {
                            percent = (int) (got * 100 / total);
                            if (percent != last) { last = percent; tell(); }
                        }
                    }
                    out.close();
                    in.close();
                    percent = 100;
                    message = "Opening the installer…";
                    tell();
                    PackageInstaller pi = c.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    sp.setSize(apk.length());
                    int id = pi.createSession(sp);
                    PackageInstaller.Session s = pi.openSession(id);
                    InputStream fin = new FileInputStream(apk);
                    OutputStream sout = s.openWrite("RockSync.apk", 0, apk.length());
                    while ((n = fin.read(buf)) > 0) sout.write(buf, 0, n);
                    s.fsync(sout);
                    sout.close();
                    fin.close();
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                    PendingIntent p = PendingIntent.getBroadcast(c, id, new Intent(c, Result.class), flags);
                    s.commit(p.getIntentSender());
                    s.close();
                } catch (Exception e) {
                    message = "Update failed: " + e.getMessage();
                    downloading = false;
                    percent = -1;
                } finally {
                    apk.delete();
                }
                tell();
            }
        }, "update-download").start();
    }

    private static HttpURLConnection open(String url) throws Exception {
        // GitHub sends release downloads through a redirect to another host
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            int code = h.getResponseCode();
            if (code >= 300 && code < 400) { url = h.getHeaderField("Location"); h.disconnect(); continue; }
            if (code != 200) throw new Exception("download said " + code);
            return h;
        }
        throw new Exception("too many redirects");
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    private static void tell() {
        main.post(new Runnable() {
            @Override public void run() { if (listener != null) listener.onUpdaterChanged(); }
        });
    }

    /** Android reports back here: first to ask the person to confirm, then with the outcome. */
    public static class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); return; } catch (Exception e) { message = "Couldn't open the installer: " + e.getMessage(); }
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                message = null;
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                message = "Update cancelled";
            } else {
                String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                message = "Update didn't install" + (m == null ? "" : ": " + m);
            }
            downloading = false;
            percent = -1;
            tell();
        }
    }
}
