package com.pocketbar.launcher;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The queue, kept in SharedPreferences. Everything the download needs is
 * decided when the item is added, so the queue can run with nobody watching.
 * Only one item is handed to Android's DownloadManager at a time; when it
 * finishes, DownloadQueueReceiver calls pump() and the next one starts.
 * Everything runs in the main process (private browsing hands items over
 * with a broadcast), so the list is never written from two processes.
 */
public final class DownloadQueue {

    public static final String WAITING = "waiting";
    public static final String RUNNING = "downloading";
    public static final String DONE = "done";
    public static final String FAILED = "failed";
    public static final String SKIPPED = "skipped";

    /** Tries per item before it is marked failed and the queue moves on. */
    static final int MAX_TRIES = 3;

    public static final class Item {
        public long id;
        public String url;
        public String name;
        public String folder = "";      // subfolder inside Download, "" = Download itself
        public boolean wifiOnly;
        public boolean keepBoth = true; // false = skip when a file with that name exists
        public String referer;
        public String userAgent;
        public String cookie;           // taken when queued (private browsing has its own cookies)
        public String mime;
        public String status = WAITING;
        public long dmId = -1;
        public int tries;
        public long size = -1;
        public String error;
        public String savedName;        // name actually used (may differ when keeping both)

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("url", url); o.put("name", name); o.put("folder", folder);
            o.put("wifiOnly", wifiOnly); o.put("keepBoth", keepBoth);
            o.putOpt("referer", referer); o.putOpt("ua", userAgent);
            o.putOpt("cookie", cookie); o.putOpt("mime", mime);
            o.put("status", status); o.put("dmId", dmId); o.put("tries", tries);
            o.put("size", size); o.putOpt("error", error); o.putOpt("saved", savedName);
            return o;
        }

        static Item fromJson(JSONObject o) {
            Item i = new Item();
            i.id = o.optLong("id"); i.url = o.optString("url"); i.name = o.optString("name");
            i.folder = o.optString("folder", ""); i.wifiOnly = o.optBoolean("wifiOnly");
            i.keepBoth = o.optBoolean("keepBoth", true);
            i.referer = o.has("referer") ? o.optString("referer") : null;
            i.userAgent = o.has("ua") ? o.optString("ua") : null;
            i.cookie = o.has("cookie") ? o.optString("cookie") : null;
            i.mime = o.has("mime") ? o.optString("mime") : null;
            i.status = o.optString("status", WAITING); i.dmId = o.optLong("dmId", -1);
            i.tries = o.optInt("tries"); i.size = o.optLong("size", -1);
            i.error = o.has("error") ? o.optString("error") : null;
            i.savedName = o.has("saved") ? o.optString("saved") : null;
            return i;
        }

        public String shownName() { return savedName != null ? savedName : name; }

        public String relPath() {
            String n = shownName();
            return TextUtils.isEmpty(folder) ? n : folder + "/" + n;
        }
    }

    private DownloadQueue() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("downloadqueue", Context.MODE_PRIVATE);
    }

    public static synchronized List<Item> load(Context c) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("items", "[]"));
            for (int k = 0; k < a.length(); k++) out.add(Item.fromJson(a.getJSONObject(k)));
        } catch (JSONException ignored) {}
        return out;
    }

    public static synchronized void save(Context c, List<Item> items) {
        JSONArray a = new JSONArray();
        try { for (Item i : items) a.put(i.toJson()); } catch (JSONException ignored) {}
        prefs(c).edit().putString("items", a.toString()).apply();
    }

    public static boolean isPaused(Context c) { return prefs(c).getBoolean("paused", false); }

    public static void setPaused(Context c, boolean p) {
        prefs(c).edit().putBoolean("paused", p).apply();
        if (!p) pump(c);
    }

    // Remembered choices so the add screen starts with what was used last time
    public static String lastFolder(Context c) { return prefs(c).getString("lastFolder", ""); }
    public static boolean lastWifi(Context c) { return prefs(c).getBoolean("lastWifi", false); }
    public static boolean lastKeepBoth(Context c) { return prefs(c).getBoolean("lastKeepBoth", true); }

    public static final String ACTION_ADD = "com.pocketbar.launcher.QUEUE_ADD";

    /** Adds from any process: hands the items to the receiver in the main process. */
    public static void send(Context c, List<Item> newItems) {
        JSONArray a = new JSONArray();
        try { for (Item i : newItems) a.put(i.toJson()); } catch (JSONException ignored) {}
        c.sendBroadcast(new android.content.Intent(ACTION_ADD)
                .setClass(c, DownloadQueueReceiver.class).putExtra("items", a.toString()));
    }

    static List<Item> parse(String json) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int k = 0; k < a.length(); k++) out.add(Item.fromJson(a.getJSONObject(k)));
        } catch (Exception ignored) {}
        return out;
    }

    /** How many items are waiting or downloading. */
    public static int pending(Context c) {
        int n = 0;
        for (Item i : load(c)) if (WAITING.equals(i.status) || RUNNING.equals(i.status)) n++;
        return n;
    }

    public static synchronized void add(Context c, List<Item> newItems) {
        List<Item> items = load(c);
        long now = System.currentTimeMillis();
        for (Item i : newItems) {
            i.id = now++;
            i.status = WAITING; i.tries = 0; i.dmId = -1; i.savedName = null; i.error = null;
            items.add(i);
        }
        save(c, items);
        if (!newItems.isEmpty()) {
            Item f = newItems.get(0);
            prefs(c).edit().putString("lastFolder", f.folder).putBoolean("lastWifi", f.wifiOnly)
                    .putBoolean("lastKeepBoth", f.keepBoth).apply();
        }
        pump(c);
    }

    public static File downloadDir() {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    /**
     * Brings the list in line with DownloadManager, then starts the next
     * waiting item if nothing is running. Safe to call any time.
     */
    public static synchronized void pump(Context c) {
        List<Item> items = load(c);
        DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        boolean running = false;

        for (Item i : items) {
            if (!RUNNING.equals(i.status)) continue;
            int[] st = query(dm, i.dmId);
            if (st == null) {
                // DownloadManager lost it (cleared by the user or the system): try again
                retryOrFail(i, "Download was cancelled");
            } else if (st[0] == DownloadManager.STATUS_SUCCESSFUL) {
                i.status = DONE;
                i.error = null;
            } else if (st[0] == DownloadManager.STATUS_FAILED) {
                dm.remove(i.dmId);
                retryOrFail(i, reason(st[1]));
            } else {
                running = true;
            }
        }

        if (!running && !isPaused(c)) {
            for (Item i : items) {
                if (!WAITING.equals(i.status)) continue;
                if (start(c, dm, i)) break;   // started one; the rest wait their turn
                // skipped or could not start: look at the next one
            }
        }
        save(c, items);
    }

    private static void retryOrFail(Item i, String why) {
        i.dmId = -1;
        i.error = why;
        i.status = i.tries >= MAX_TRIES ? FAILED : WAITING;
    }

    /** @return true when the item is now downloading. */
    private static boolean start(Context c, DownloadManager dm, Item i) {
        File dir = TextUtils.isEmpty(i.folder) ? downloadDir() : new File(downloadDir(), i.folder);
        String name = i.name;
        if (i.tries == 0 || i.savedName == null) {
            if (new File(dir, name).exists()) {
                if (!i.keepBoth) {
                    i.status = SKIPPED;
                    i.error = "A file with this name was already there";
                    return false;
                }
                name = uniqueName(dir, name);
            }
        } else {
            name = i.savedName;   // retry: reuse the name picked the first time
        }
        try {
            if (!dir.exists()) dir.mkdirs();
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(i.url));
            r.setTitle(name);
            r.setDescription("Download Queue");
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            String sub = TextUtils.isEmpty(i.folder) ? name : i.folder + "/" + name;
            r.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, sub);
            r.setAllowedOverMetered(!i.wifiOnly);
            r.setAllowedOverRoaming(!i.wifiOnly);
            if (!TextUtils.isEmpty(i.userAgent)) r.addRequestHeader("User-Agent", i.userAgent);
            if (!TextUtils.isEmpty(i.referer)) r.addRequestHeader("Referer", i.referer);
            if (!TextUtils.isEmpty(i.cookie)) r.addRequestHeader("Cookie", i.cookie);
            if (!TextUtils.isEmpty(i.mime)) r.setMimeType(i.mime);
            i.dmId = dm.enqueue(r);
            i.savedName = name;
            i.tries++;
            i.status = RUNNING;
            i.error = null;
            return true;
        } catch (Exception e) {
            // Android refused the link or the folder: no point retrying it right away
            i.dmId = -1;
            i.status = FAILED;
            i.error = e.getMessage() != null ? e.getMessage() : e.toString();
            return false;
        }
    }

    static String uniqueName(File dir, String name) {
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        for (int n = 1; n < 1000; n++) {
            String candidate = base + " (" + n + ")" + ext;
            if (!new File(dir, candidate).exists()) return candidate;
        }
        return base + " (" + System.currentTimeMillis() + ")" + ext;
    }

    /** {status, reason, bytesSoFar, totalBytes} or null when DownloadManager has no such id. */
    public static int[] query(DownloadManager dm, long id) {
        long[] l = queryLong(dm, id);
        return l == null ? null : new int[]{(int) l[0], (int) l[1]};
    }

    public static long[] queryLong(DownloadManager dm, long id) {
        if (id < 0) return null;
        Cursor cur = null;
        try {
            cur = dm.query(new DownloadManager.Query().setFilterById(id));
            if (cur == null || !cur.moveToFirst()) return null;
            return new long[]{
                    cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))};
        } catch (Exception e) {
            return null;
        } finally {
            if (cur != null) cur.close();
        }
    }

    static String reason(int r) {
        switch (r) {
            case DownloadManager.ERROR_INSUFFICIENT_SPACE: return "Not enough storage space";
            case DownloadManager.ERROR_TOO_MANY_REDIRECTS: return "Too many redirects";
            case DownloadManager.ERROR_HTTP_DATA_ERROR: return "Connection dropped";
            case DownloadManager.ERROR_CANNOT_RESUME: return "Server can't resume the download";
            case DownloadManager.ERROR_DEVICE_NOT_FOUND: return "Storage not found";
            case DownloadManager.ERROR_FILE_ALREADY_EXISTS: return "File already exists";
            case DownloadManager.ERROR_FILE_ERROR: return "Couldn't write the file";
            case DownloadManager.ERROR_UNHANDLED_HTTP_CODE: return "Server refused the download";
            default:
                return r >= 400 && r < 600 ? "Server answered " + r : "Download failed (" + r + ")";
        }
    }

    /** Removes an item; if it is the one downloading, cancels it and moves on. */
    public static synchronized void remove(Context c, long id) {
        List<Item> items = load(c);
        DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        for (int k = 0; k < items.size(); k++) {
            Item i = items.get(k);
            if (i.id != id) continue;
            if (RUNNING.equals(i.status) && i.dmId >= 0) dm.remove(i.dmId);
            items.remove(k);
            break;
        }
        save(c, items);
        pump(c);
    }

    public static synchronized void move(Context c, long id, int delta) {
        List<Item> items = load(c);
        for (int k = 0; k < items.size(); k++) {
            if (items.get(k).id != id) continue;
            int to = Math.max(0, Math.min(items.size() - 1, k + delta));
            items.add(to, items.remove(k));
            break;
        }
        save(c, items);
    }

    public static synchronized void retry(Context c, long id) {
        List<Item> items = load(c);
        for (Item i : items) {
            if (i.id == id && (FAILED.equals(i.status) || SKIPPED.equals(i.status))) {
                if (SKIPPED.equals(i.status)) i.keepBoth = true;   // asked again on purpose: save beside the old one
                i.status = WAITING;
                i.tries = 0;
                i.error = null;
                i.savedName = null;
            }
        }
        save(c, items);
        pump(c);
    }

    public static synchronized void clearFinished(Context c) {
        List<Item> items = load(c);
        List<Item> keep = new ArrayList<>();
        for (Item i : items) if (WAITING.equals(i.status) || RUNNING.equals(i.status)) keep.add(i);
        save(c, keep);
    }

    /**
     * Asks the server what the file is before it is queued: {name, mime, size}.
     * Opens the download, reads only the headers and hangs up. Runs on a background thread.
     */
    public static String[] probe(String url, String ua, String cookie, String referer) {
        String name = android.webkit.URLUtil.guessFileName(url, null, null), mime = null, size = "-1";
        java.net.HttpURLConnection h = null;
        try {
            h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(8000);
            h.setInstanceFollowRedirects(true);
            if (!TextUtils.isEmpty(ua)) h.setRequestProperty("User-Agent", ua);
            if (!TextUtils.isEmpty(cookie)) h.setRequestProperty("Cookie", cookie);
            if (!TextUtils.isEmpty(referer)) h.setRequestProperty("Referer", referer);
            int code = h.getResponseCode();
            if (code < 400) {
                String disp = h.getHeaderField("Content-Disposition");
                mime = h.getContentType();
                if (mime != null && mime.contains(";")) mime = mime.substring(0, mime.indexOf(';')).trim();
                String finalUrl = h.getURL().toString();
                name = android.webkit.URLUtil.guessFileName(finalUrl, disp, mime);
                String star = filenameStar(disp);
                if (star != null) name = star;
                size = String.valueOf(h.getContentLength());
            }
        } catch (Exception ignored) {
        } finally {
            if (h != null) h.disconnect();
        }
        return new String[]{cleanName(name), mime, size};
    }

    /** filename*=UTF-8''name.ext, which guessFileName doesn't read. */
    private static String filenameStar(String disp) {
        if (disp == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(disp);
        if (!m.find()) return null;
        try { return java.net.URLDecoder.decode(m.group(1).trim(), "UTF-8"); } catch (Exception e) { return null; }
    }

    /** Takes out characters Android can't put in a file name. */
    public static String cleanName(String n) {
        if (n == null) return "download";
        n = n.replaceAll("[\\\\/:*?\"<>|\\u0000-\\u001f]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.isEmpty()) n = "download";
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    public static String size(long b) {
        if (b < 0) return "";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(java.util.Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0);
    }
}
