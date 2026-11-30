package com.pocketbar.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * Keeps the File Manager's FTP server running (also with the screen off or in another app) and
 * announces it on the local network so other PocketBars list it under "Nearby PocketBars".
 */
public class FtpService extends Service {

    static final String NSD_TYPE = "_pocketbar-ftp._tcp.";
    static final int PORT = 2121;
    private static final String CH = "ftp";

    static volatile boolean running;
    static volatile int clients;
    static volatile String nsdName;   // our name on the network, so we don't list ourselves
    static volatile String error;

    private FtpServer server;
    private NsdManager nsd;
    private NsdManager.RegistrationListener reg;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    static boolean toggle(Context c) {
        Intent i = new Intent(c, FtpService.class);
        if (running) { c.stopService(i); running = false; return false; }
        error = null;
        c.startForegroundService(i);
        running = true;
        return true;
    }

    /** Picks up a new code or name while sharing. */
    static void restart(Context c) { if (running) c.startForegroundService(new Intent(c, FtpService.class).setAction("restart")); }

    /** The 4-digit code other devices type to get in. Made once, kept. */
    static String code(Context c) {
        SharedPreferences p = c.getSharedPreferences("pocketbar", MODE_PRIVATE);
        String s = p.getString("ftpHostCode", null);
        if (s == null) { s = String.format(java.util.Locale.US, "%04d", new Random().nextInt(10000)); p.edit().putString("ftpHostCode", s).apply(); }
        return s;
    }

    static String newCode(Context c) {
        c.getSharedPreferences("pocketbar", MODE_PRIVATE).edit().remove("ftpHostCode").apply();
        return code(c);
    }

    /** This device's name as other PocketBars see it. */
    static String deviceName(Context c) {
        String n = c.getSharedPreferences("pocketbar", MODE_PRIVATE).getString("ftpHostName", null);
        if (n != null && !n.isEmpty()) return n;
        try { n = android.provider.Settings.Global.getString(c.getContentResolver(), "device_name"); } catch (Exception ignored) { }
        return n != null && !n.isEmpty() ? n : Build.MODEL;
    }

    /** The drives shared at the top folder. */
    static Map<String, File> roots(Context c) {
        Map<String, File> m = new LinkedHashMap<>();
        m.put("Internal storage", android.os.Environment.getExternalStorageDirectory());
        File[] dirs = c.getExternalFilesDirs(null);
        int n = 1;
        for (int i = 1; i < dirs.length; i++) {
            if (dirs[i] == null) continue;
            String p = dirs[i].getAbsolutePath();
            int cut = p.indexOf("/Android/");
            if (cut > 0) m.put(n++ == 1 ? "SD card" : "Drive " + n, new File(p.substring(0, cut)));
        }
        return m;
    }

    /** This device's Wi-Fi / hotspot address, for showing on screen. */
    static String ip() {
        try {
            String best = null;
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    String name = ni.getName();
                    if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("p2p")) return a.getHostAddress();
                    if (best == null && !name.startsWith("rmnet")) best = a.getHostAddress();
                }
            }
            return best;
        } catch (Exception e) { return null; }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "File sharing", NotificationManager.IMPORTANCE_LOW));
        startForeground(7, note());
        running = true;
        try {
            server = new FtpServer(roots(this), PORT, code(this), n -> { clients = n; getSystemService(NotificationManager.class).notify(7, note()); });
            server.start();
        } catch (Exception e) {
            error = "Couldn't start sharing: " + e.getMessage();
            running = false; stopSelf(); return;
        }
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketbar:ftp");
        wake.acquire();
        wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pocketbar:ftp");
        wifi.acquire();
        advertise();
    }

    private void advertise() {
        try {
            nsd = (NsdManager) getSystemService(NSD_SERVICE);
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(deviceName(this));
            info.setServiceType(NSD_TYPE);
            info.setPort(server.port());
            reg = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo s) { nsdName = s.getServiceName(); }
                @Override public void onRegistrationFailed(NsdServiceInfo s, int err) { }
                @Override public void onServiceUnregistered(NsdServiceInfo s) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int err) { }
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg);
        } catch (Exception ignored) { reg = null; }
    }

    private Notification note() {
        String ip = ip();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, FilesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Sharing files" + (clients > 0 ? " · " + clients + " connected" : ""))
                .setContentText((ip != null ? "ftp://" + ip + ":" + PORT : "No Wi-Fi") + "   code " + code(this))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && "restart".equals(i.getAction()) && server != null) {
            server.stop();
            try { if (nsd != null && reg != null) nsd.unregisterService(reg); } catch (Exception ignored) { }
            try { server = new FtpServer(roots(this), PORT, code(this), n -> { clients = n; getSystemService(NotificationManager.class).notify(7, note()); }); server.start(); }
            catch (Exception e) { error = "Couldn't restart sharing: " + e.getMessage(); running = false; stopSelf(); return START_NOT_STICKY; }
            advertise();
            getSystemService(NotificationManager.class).notify(7, note());
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false; clients = 0; nsdName = null;
        if (server != null) server.stop();
        try { if (nsd != null && reg != null) nsd.unregisterService(reg); } catch (Exception ignored) { }
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
