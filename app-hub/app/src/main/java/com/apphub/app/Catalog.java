package com.apphub.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * The list of apps (assets/catalog.json, refreshed from GitHub) and, for each one, the newest APK
 * among its GitHub releases.
 */
final class Catalog {
    private Catalog() { }

    static final String CATALOG_URL =
            "https://raw.githubusercontent.com/Hatdagger/Android-1shots/main/app-hub/app/src/main/assets/catalog.json";

    static final class App {
        String name, kind, repo, asset, pkg, about, abi;
        String[] tags;
        int minSdk;

        // found on GitHub
        String version;      // e.g. "1.260" or "Latest build"
        String apkUrl;
        long apkSize;
        long published;      // when the APK file was uploaded (ms)
        String pageUrl;
        String error;

        // on this device
        boolean installed;
        String installedVersion;
        long installedAt;

        boolean isGame() { return "game".equals(kind); }

        boolean fitsDevice() { return Build.VERSION.SDK_INT >= minSdk && abiOk(); }

        boolean abiOk() {
            if (abi == null) return true;
            if (Build.VERSION.SDK_INT >= 21) return Arrays.asList(Build.SUPPORTED_ABIS).contains(abi);
            return abi.equals(oldAbi());
        }

        /** Installed and nothing newer has been published since. */
        boolean upToDate() { return installed && (apkUrl == null || installedAt >= published); }

        boolean canInstall() { return apkUrl != null && fitsDevice(); }
    }

    @SuppressWarnings("deprecation")
    private static String oldAbi() { return Build.CPU_ABI; }

    /** The bundled list, so the app shows something even offline. */
    static List<App> bundled(Context c) {
        try { return parse(readAsset(c, "catalog.json")); }
        catch (Exception e) { return new ArrayList<>(); }
    }

    /** The list from GitHub, falling back to the bundled one. */
    static List<App> load(Context c) {
        try {
            List<App> l = parse(Http.get(c, CATALOG_URL));
            if (!l.isEmpty()) return l;
        } catch (Exception ignored) { }
        return bundled(c);
    }

    static List<App> parse(String json) throws Exception {
        JSONArray a = new JSONObject(json).getJSONArray("apps");
        List<App> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            App x = new App();
            x.name = o.getString("name");
            x.kind = o.optString("kind", "app");
            x.repo = o.getString("repo");
            x.asset = o.has("asset") ? o.getString("asset") : null;
            x.pkg = o.has("package") ? o.getString("package") : null;
            x.about = o.optString("about", "");
            x.abi = o.has("abi") ? o.getString("abi") : null;
            x.minSdk = o.optInt("minSdk", 16);
            JSONArray t = o.getJSONArray("tags");
            x.tags = new String[t.length()];
            for (int k = 0; k < t.length(); k++) x.tags[k] = t.getString(k);
            out.add(x);
        }
        return out;
    }

    /** Fills in what's installed on this device. Cheap, so it runs every time the screen comes back. */
    static void checkInstalled(Context c, List<App> apps) {
        PackageManager pm = c.getPackageManager();
        for (App a : apps) {
            a.installed = false;
            if (a.pkg == null) continue;
            try {
                PackageInfo p = pm.getPackageInfo(a.pkg, 0);
                a.installed = true;
                a.installedVersion = p.versionName;
                a.installedAt = p.lastUpdateTime;
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
    }

    /** Looks up the newest APK for every app: one release listing per repo. Runs off the UI thread. */
    static void findReleases(Context c, List<App> apps) {
        Set<String> repos = new LinkedHashSet<>();
        for (App a : apps) repos.add(a.repo);
        Map<String, List<JSONObject>> byRepo = new HashMap<>();
        Map<String, String> errors = new HashMap<>();
        for (String repo : repos) {
            try { byRepo.put(repo, releases(c, repo)); }
            catch (Exception e) { errors.put(repo, e.getMessage()); }
        }
        for (App a : apps) {
            a.apkUrl = null; a.version = null; a.error = null;
            List<JSONObject> rel = byRepo.get(a.repo);
            if (rel == null) { a.error = "Couldn't reach GitHub: " + errors.get(a.repo); continue; }
            pick(a, rel);
            if (a.apkUrl == null) a.error = "No release with an APK yet";
        }
    }

    private static List<JSONObject> releases(Context c, String repo) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        for (int page = 1; page <= 5; page++) {
            JSONArray a = new JSONArray(Http.get(c, "https://api.github.com/repos/" + repo + "/releases?per_page=100&page=" + page));
            for (int i = 0; i < a.length(); i++) out.add(a.getJSONObject(i));
            if (a.length() < 100) break;
        }
        return out;
    }

    /** The newest matching APK wins (by upload time, which also covers "latest" releases that get new files). */
    private static void pick(App a, List<JSONObject> releases) {
        for (JSONObject r : releases) {
            if (r.optBoolean("draft")) continue;
            String tag = r.optString("tag_name");
            String matched = null;
            for (String t : a.tags) {
                if (t.endsWith("*") ? tag.startsWith(t.substring(0, t.length() - 1)) : tag.equals(t)) { matched = t; break; }
            }
            if (matched == null) continue;
            JSONArray assets = r.optJSONArray("assets");
            if (assets == null) continue;
            for (int k = 0; k < assets.length(); k++) {
                JSONObject f = assets.optJSONObject(k);
                String name = f.optString("name");
                if (a.asset != null ? !name.equals(a.asset) : !name.toLowerCase(Locale.US).endsWith(".apk")) continue;
                long when = time(f.optString("updated_at"));
                if (a.apkUrl != null && when <= a.published) continue;
                a.apkUrl = f.optString("browser_download_url");
                a.apkSize = f.optLong("size");
                a.published = when;
                a.pageUrl = r.optString("html_url");
                a.version = matched.endsWith("*")
                        ? tag.substring(matched.length() - 1).replaceFirst("^v", "")
                        : r.optString("name", tag);
            }
        }
    }

    static long time(String iso) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(iso).getTime();
        } catch (Exception e) { return 0; }
    }

    private static String readAsset(Context c, String name) throws Exception {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
