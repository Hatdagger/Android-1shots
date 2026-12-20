package com.ferry.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Talks to Ferry Dock, the small program on the PC that downloads files for the phone.
 * The phone finds it with a broadcast on the Wi-Fi ("FERRY?"), pairs once with the code
 * Ferry Dock shows, then sends downloads to it. The PC keeps its own queue and saves one
 * file at a time, so the phone can sleep.
 */
public final class PcLink {

    static final int HTTP_PORT = 8737, UDP_PORT = 8738;

    private PcLink() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("pc", Context.MODE_PRIVATE);
    }

    public static boolean paired(Context c) { return !prefs(c).getString("host", "").isEmpty(); }
    public static String name(Context c) { return prefs(c).getString("name", "My PC"); }
    static String host(Context c) { return prefs(c).getString("host", ""); }
    static String key(Context c) { return prefs(c).getString("key", ""); }

    public static void forget(Context c) { prefs(c).edit().clear().apply(); }

    // ---- finding PCs ---------------------------------------------------------------------

    static final class Found { String name, host; Found(String n, String h) { name = n; host = h; } }

    /** Asks the whole Wi-Fi "any Ferry Dock here?" and collects answers for a moment. Background thread only. */
    static List<Found> discover(Context c) {
        List<Found> out = new ArrayList<>();
        WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        try {
            if (wm != null) { lock = wm.createMulticastLock("ferry"); lock.acquire(); }
        } catch (Exception ignored) { }
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(400);
            byte[] ask = "FERRY?".getBytes("UTF-8");
            List<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            try {
                if (wm != null && wm.getDhcpInfo() != null) {
                    int ip = wm.getDhcpInfo().ipAddress, mask = wm.getDhcpInfo().netmask;
                    if (ip != 0 && mask != 0) {
                        int bc = (ip & mask) | ~mask;
                        targets.add(InetAddress.getByAddress(new byte[]{(byte) bc, (byte) (bc >> 8), (byte) (bc >> 16), (byte) (bc >> 24)}));
                    }
                }
            } catch (Exception ignored) { }
            long end = System.currentTimeMillis() + 2000;
            int round = 0;
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                if (round++ < 3) for (InetAddress t : targets) {
                    try { s.send(new DatagramPacket(ask, ask.length, t, UDP_PORT)); } catch (Exception ignored) { }
                }
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    String[] parts = new String(p.getData(), 0, p.getLength(), "UTF-8").split("\\|");
                    if (parts.length >= 3 && parts[0].equals("FERRY")) {
                        String host = p.getAddress().getHostAddress() + ":" + parts[2].trim();
                        boolean dup = false;
                        for (Found f : out) if (f.host.equals(host)) dup = true;
                        if (!dup) out.add(new Found(parts[1], host));
                    }
                } catch (SocketTimeoutException ignored) { }
            }
        } catch (Exception ignored) {
        } finally {
            if (lock != null) try { lock.release(); } catch (Exception ignored) { }
        }
        return out;
    }

    // ---- talking to Ferry Dock -------------------------------------------------------------

    private static String call(String host, String key, String method, String path, String body) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL("http://" + host + path).openConnection();
        h.setConnectTimeout(4000);
        h.setReadTimeout(8000);
        h.setRequestMethod(method);
        if (key != null) h.setRequestProperty("X-Ferry-Key", key);
        if (body != null) {
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
        }
        int code = h.getResponseCode();
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
        }
        h.disconnect();
        if (code == 401) throw new Exception("Wrong pairing code");
        if (code >= 400) throw new Exception("PC answered " + code);
        return b.toString("UTF-8");
    }

    /** Checks the code; returns the PC's name when it's right. Background thread only. */
    static String hello(String host, String key) throws Exception {
        JSONObject o = new JSONObject(call(host, key, "GET", "/api/hello", null));
        if (!"FerryDock".equals(o.optString("app"))) throw new Exception("That isn't Ferry Dock");
        if (!o.optBoolean("paired")) throw new Exception("Wrong pairing code");
        return o.optString("name", "My PC");
    }

    /** Sends downloads to the PC's queue. Returns how many were ahead of them. Background thread only. */
    static int send(Context c, List<DownloadQueue.Item> items) throws Exception {
        JSONArray a = new JSONArray();
        for (DownloadQueue.Item i : items) {
            JSONObject o = new JSONObject();
            o.put("url", i.url);
            o.put("name", i.name);
            o.put("folder", i.folder);
            o.put("keepBoth", i.keepBoth);
            o.putOpt("cookie", i.cookie);
            o.putOpt("ua", i.userAgent);
            o.putOpt("referer", i.referer);
            a.put(o);
        }
        JSONObject r = new JSONObject(call(host(c), key(c), "POST", "/api/add", a.toString()));
        return r.optInt("ahead");
    }

    /** The PC's queue, or null when it can't be reached. Background thread only. */
    static JSONObject list(Context c) {
        if (!paired(c)) return null;
        try { return new JSONObject(call(host(c), key(c), "GET", "/api/list", null)); } catch (Exception e) { return null; }
    }

    static void action(Context c, long id, String action) throws Exception {
        JSONObject o = new JSONObject();
        if (id != 0) o.put("id", id);
        o.put("action", action);
        call(host(c), key(c), "POST", "/api/action", o.toString());
    }

    // ---- setting it up ---------------------------------------------------------------------

    /** Finds Ferry Dock on the Wi-Fi, asks the pairing code and saves it. Runs done() once paired. */
    static void setup(final Activity a, final Runnable done) {
        final AlertDialog searching = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Looking for your PC…")
                .setMessage("Start Ferry Dock on the PC. It must be on the same Wi-Fi as this phone.")
                .setNegativeButton("Cancel", null)
                .show();
        new Thread(() -> {
            final List<Found> found = discover(a);
            a.runOnUiThread(() -> {
                if (a.isFinishing() || !searching.isShowing()) return;
                searching.dismiss();
                List<String> names = new ArrayList<>();
                for (Found f : found) names.add(f.name + "   (" + f.host.replace(":" + HTTP_PORT, "") + ")");
                names.add("Search again");
                names.add("Type the PC's address…");
                new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(found.isEmpty() ? "No PC found. Is Ferry Dock running?" : "Send downloads to")
                        .setItems(names.toArray(new String[0]), (d, i) -> {
                            if (i < found.size()) askCode(a, found.get(i).host, done);
                            else if (i == found.size()) setup(a, done);
                            else askAddress(a, done);
                        })
                        .show();
            });
        }).start();
    }

    private static void askAddress(final Activity a, final Runnable done) {
        final EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setHint("e.g. 192.168.1.20");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("PC's address")
                .setMessage("Ferry Dock shows it when it starts (or run ipconfig on the PC).")
                .setView(e)
                .setPositiveButton("Next", (d, w) -> {
                    String h = e.getText().toString().trim().replaceFirst("^https?://", "").replaceAll("/.*$", "");
                    if (h.isEmpty()) return;
                    if (!h.contains(":")) h = h + ":" + HTTP_PORT;
                    askCode(a, h, done);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void askCode(final Activity a, final String host, final Runnable done) {
        final EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setHint("6-digit code");
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Pairing code")
                .setMessage("Type the code Ferry Dock shows on the PC.")
                .setView(e)
                .setPositiveButton("Pair", (d, w) -> {
                    final String key = e.getText().toString().trim();
                    new Thread(() -> {
                        try {
                            String name = hello(host, key);
                            prefs(a).edit().putString("host", host).putString("key", key).putString("name", name).apply();
                            a.runOnUiThread(() -> {
                                Toast.makeText(a, "Paired with " + name, Toast.LENGTH_SHORT).show();
                                if (done != null) done.run();
                            });
                        } catch (Exception ex) {
                            a.runOnUiThread(() -> new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                    .setTitle("Couldn't pair")
                                    .setMessage(ex.getMessage() != null ? ex.getMessage() : "The PC didn't answer.")
                                    .setPositiveButton("Try again", (x, y) -> askCode(a, host, done))
                                    .setNegativeButton("Cancel", null)
                                    .show());
                        }
                    }).start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
