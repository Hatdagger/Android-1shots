package com.parallelbible.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks on the repo's GitHub releases for a newer Parallel Bible build and installs it over this one.
 * Main-branch builds are tagged parallelbible-v1.N; the test build from the parallel-bible branch is the
 * parallelbible-preview release, titled "... (build 1.N)". N is the build's versionCode in both cases.
 */
public final class Updater {

    private static final String REPO = "https://api.github.com/repos/Hatdagger/android-1shots/releases";
    private static final String PREFIX = "parallelbible-v1.";
    private static final String PREVIEW = "parallelbible-preview";
    private static final Pattern BUILD = Pattern.compile("build 1\\.(\\d+)");

    public interface Result { void onResult(String message, Runnable install); }

    @SuppressWarnings("deprecation")
    public static int currentVersion(Context c) {
        try {
            android.content.pm.PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) { return 0; }
    }

    /** Looks for a newer build. `install` is non-null only when there is one. */
    public static void check(final Context c, final Result r) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final int mine = currentVersion(c);
        new Thread(new Runnable() { @Override public void run() {
            try {
                int best = -1; String url = null;
                JSONArray rel = new JSONArray(get(REPO + "?per_page=50"));
                for (int i = 0; i < rel.length(); i++) {
                    JSONObject o = rel.getJSONObject(i);
                    int n = buildOf(o);
                    String apk = n > best ? apkOf(o) : null;
                    if (apk != null) { best = n; url = apk; }
                }
                // the release list can lag behind a fresh build, so also ask for the preview by name
                try {
                    JSONObject o = new JSONObject(get(REPO + "/tags/" + PREVIEW));
                    int n = buildOf(o);
                    String apk = n > best ? apkOf(o) : null;
                    if (apk != null) { best = n; url = apk; }
                } catch (Exception ignored) { }
                final int b = best; final String u = url;
                ui.post(new Runnable() { @Override public void run() {
                    if (b > mine && u != null) r.onResult("Build 1." + b + " is available (you have 1." + mine + ").",
                            new Runnable() { @Override public void run() { install(c, u); } });
                    else r.onResult("Parallel Bible is up to date (build 1." + mine + ").", null);
                } });
            } catch (final Exception e) {
                ui.post(new Runnable() { @Override public void run() {
                    r.onResult("Couldn't check for updates: " + e.getMessage(), null);
                } });
            }
        } }).start();
    }

    /** The build number a release holds, or -1 if it isn't a Parallel Bible build. */
    private static int buildOf(JSONObject o) {
        if (o.optBoolean("draft")) return -1;
        String tag = o.optString("tag_name");
        try {
            if (tag.startsWith(PREFIX)) return Integer.parseInt(tag.substring(PREFIX.length()));
            if (tag.equals(PREVIEW)) {
                Matcher m = BUILD.matcher(o.optString("name"));
                if (m.find()) return Integer.parseInt(m.group(1));
            }
        } catch (NumberFormatException ignored) { }
        return -1;
    }

    private static String apkOf(JSONObject o) {
        JSONArray assets = o.optJSONArray("assets");
        if (assets == null) return null;
        for (int k = 0; k < assets.length(); k++) {
            JSONObject a = assets.optJSONObject(k);
            if (a != null && a.optString("name").endsWith(".apk")) return a.optString("browser_download_url", null);
        }
        return null;
    }

    private static String get(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setUseCaches(false);
        h.setConnectTimeout(15000);
        h.setReadTimeout(20000);
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static void install(final Context c, final String url) {
        final Handler ui = new Handler(Looper.getMainLooper());
        // a progress bar, so a slow download doesn't look like nothing is happening
        final android.widget.ProgressBar bar = new android.widget.ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setMax(100);
        final android.widget.TextView pct = new android.widget.TextView(c);
        pct.setText("Starting…");
        android.widget.LinearLayout box = new android.widget.LinearLayout(c);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * c.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(bar);
        box.addView(pct);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(c)
                .setTitle("Downloading update").setView(box).setCancelable(false).create();
        dlg.show();
        new Thread(new Runnable() { @Override public void run() {
            try {
                PackageInstaller pi = c.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(c.getPackageName());
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                    h.setInstanceFollowRedirects(true);
                    h.setConnectTimeout(15000);
                    h.setReadTimeout(60000);
                    final long total = h.getContentLength();
                    try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("update.apk", 0, total > 0 ? total : -1)) {
                        byte[] buf = new byte[65536]; int n; long got = 0; int shown = -1;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            got += n;
                            final int p = total > 0 ? (int) (got * 100 / total) : -1;
                            final long mb10 = got * 10 / (1024 * 1024);
                            if (p != shown) {
                                shown = p;
                                ui.post(new Runnable() { @Override public void run() {
                                    if (p >= 0) { bar.setIndeterminate(false); bar.setProgress(p); pct.setText(p + "%"); }
                                    else pct.setText((mb10 / 10.0) + " MB");
                                } });
                            }
                        }
                        s.fsync(out);
                    }
                    ui.post(new Runnable() { @Override public void run() { dismiss(dlg); } });
                    Intent done = new Intent(c, InstallResult.class);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent p = PendingIntent.getBroadcast(c, id, done, flags);
                    s.commit(p.getIntentSender());
                }
            } catch (final Exception e) {
                ui.post(new Runnable() { @Override public void run() {
                    dismiss(dlg);
                    Toast.makeText(c, "Update failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                } });
            }
        } }).start();
    }

    private static void dismiss(android.app.Dialog d) {
        try { if (d.isShowing()) d.dismiss(); } catch (Exception ignored) { }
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

    /** Before Android 8 the system asks during the install; from 8 on the app needs the "install apps" setting. */
    public static boolean canInstall(Activity a) {
        return Build.VERSION.SDK_INT < 26 || a.getPackageManager().canRequestPackageInstalls();
    }
}
