package com.pocketbar.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.FrameLayout;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Two-pane file manager in the spirit of the UnleashX dashboard on the original Xbox.
 * L1/L2 focus the left pane, R1/R2 the right. A opens, B goes up, Y marks, Start opens the menu.
 * Copy, move and unzip go into the folder shown in the other pane. Either pane can also be an FTP server.
 */
public class FilesActivity extends Activity {

    static final int LOCAL = 0, SERVERS = 1, REMOTE = 2;

    /** A saved FTP server. */
    static class Srv {
        String name, host, user, pass; int port = 21;
        boolean nearby;   // another PocketBar found on the network, not saved in the list
        JSONObject json() throws Exception { return new JSONObject().put("name", name).put("host", host).put("port", port).put("user", user).put("pass", pass); }
        static Srv of(JSONObject o) { Srv s = new Srv(); s.name = o.optString("name"); s.host = o.optString("host"); s.port = o.optInt("port", 21); s.user = o.optString("user"); s.pass = o.optString("pass"); return s; }
    }

    /** One side of the screen. LOCAL with dir == null is the drive list. */
    static class Pane {
        int mode = LOCAL;
        File dir;
        Srv srv; FTPClient ftp; String rpath = "/";
        boolean loading;
        int cursor, top;
        final Set<String> marked = new HashSet<>();
        final List<Entry> items = new ArrayList<>();
        boolean local() { return mode == LOCAL && dir != null; }
    }

    static final int K_FILE = 0, K_UP = 1, K_DRIVE = 2, K_FTPROOT = 3, K_SERVER = 4, K_ADDSERVER = 5, K_HOST = 6, K_NEARBY = 7;

    static class Entry {
        final int kind; final String name;
        File f;                         // local file or drive
        String rpath; boolean rdir; long rsize;   // remote file
        Srv srv;
        Entry(int kind, String name) { this.kind = kind; this.name = name; }
        static Entry local(File f) { Entry e = new Entry(K_FILE, f.getName()); e.f = f; return e; }
        boolean real() { return kind == K_FILE; }
        boolean isDir() { return kind != K_FILE || (f != null ? f.isDirectory() : rdir); }
    }

    private final Pane[] panes = {new Pane(), new Pane()};
    private int focus = 0;
    private Screen screen;
    private OskView osk;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private int theme = 0xFF1C3D8C;
    private SharedPreferences prefs;

    // context menu
    private List<String> menuItems; private List<Runnable> menuActions; private String menuTitle; private int menuSel;
    // busy overlay
    private volatile String busy; private volatile boolean cancel;
    // progress: current file and the whole job, in bytes (allTotal 0 = no bars)
    private volatile long fileDone, fileTotal, allDone, allTotal, startMs;
    private String toast; private long toastUntil;
    private boolean ltDown, rtDown;
    // other PocketBars sharing files on this network (found by name, address filled in when resolved)
    private final List<Srv> nearby = new ArrayList<>();
    private android.net.nsd.NsdManager nsd;
    private android.net.nsd.NsdManager.DiscoveryListener discovery;
    private final List<android.net.nsd.NsdServiceInfo> toResolve = new ArrayList<>();
    private boolean resolving;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // allow handing file:// links to other apps (targetSdk 28 launcher)
        android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
        prefs = getSharedPreferences("pocketbar", MODE_PRIVATE);
        theme = prefs.getInt("lockColor", theme);
        FrameLayout root = new FrameLayout(this);
        screen = new Screen(this);
        root.addView(screen);
        osk = new OskView(this);
        root.addView(osk, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        // both panes start on the drive list (Internal, SD, FTP servers, Share this device)
        panes[0].dir = null; panes[1].dir = null;
        load(panes[0]); load(panes[1]);
    }

    // ---- listing -------------------------------------------------------------------------------

    private List<Entry> drives() {
        List<Entry> out = new ArrayList<>();
        Entry in = new Entry(K_DRIVE, "Internal storage"); in.f = android.os.Environment.getExternalStorageDirectory(); out.add(in);
        File[] dirs = getExternalFilesDirs(null);
        int n = 1;
        for (int i = 1; i < dirs.length; i++) {
            if (dirs[i] == null) continue;
            String p = dirs[i].getAbsolutePath();
            int cut = p.indexOf("/Android/");
            if (cut > 0) { Entry e = new Entry(K_DRIVE, n++ == 1 ? "SD card" : "Drive " + n); e.f = new File(p.substring(0, cut)); out.add(e); }
        }
        try { // SD cards the above missed (e.g. not mounted yet when the app dir was made)
            android.os.storage.StorageManager sm = (android.os.storage.StorageManager) getSystemService(STORAGE_SERVICE);
            for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
                if (!v.isRemovable() || !"mounted".equals(v.getState())) continue;
                File f = android.os.Build.VERSION.SDK_INT >= 30 ? v.getDirectory() : (v.getUuid() != null ? new File("/storage/" + v.getUuid()) : null);
                if (f == null) continue;
                boolean have = false; for (Entry x : out) if (f.equals(x.f)) have = true;
                if (!have) { Entry e = new Entry(K_DRIVE, n++ == 1 ? "SD card" : "Drive " + n); e.f = f; out.add(e); }
            }
        } catch (Exception ignored) { }
        out.add(new Entry(K_FTPROOT, "FTP servers"));
        out.add(new Entry(K_HOST, "Share this device"));
        return out;
    }

    private boolean isDriveRoot(File f) {
        for (Entry d : drives()) if (d.f != null && d.f.equals(f)) return true;
        return false;
    }

    private void load(Pane p) {
        if (p.mode == REMOTE) { loadRemote(p, null); return; }
        p.items.clear();
        if (p.mode == SERVERS) {
            p.items.add(new Entry(K_UP, ".."));
            for (Srv s : nearby) { Entry e = new Entry(K_NEARBY, s.name); e.srv = s; p.items.add(e); }
            for (Srv s : servers()) { Entry e = new Entry(K_SERVER, s.name); e.srv = s; p.items.add(e); }
            p.items.add(new Entry(K_ADDSERVER, "Add a server…"));
        } else if (p.dir == null) {
            p.items.addAll(drives());
        } else {
            p.items.add(new Entry(K_UP, ".."));
            File[] fs = p.dir.listFiles();
            if (fs != null) {
                Arrays.sort(fs, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
                for (File f : fs) p.items.add(Entry.local(f));
            }
        }
        settle(p, null);
    }

    private void settle(Pane p, String selectName) {
        p.marked.retainAll(names(p));
        if (selectName != null) for (int i = 0; i < p.items.size(); i++) if (p.items.get(i).name.equals(selectName)) { p.cursor = i; break; }
        p.cursor = Math.max(0, Math.min(p.cursor, p.items.size() - 1));
        screen.invalidate();
    }

    /** Lists the FTP folder in the background (connecting first if needed). */
    private void loadRemote(Pane p, String selectName) {
        p.loading = true; screen.invalidate();
        final String path = p.rpath;
        bg.execute(() -> {
            List<Entry> out = new ArrayList<>(); String err = null;
            try {
                FTPClient c = client(p);
                FTPFile[] fs = c.listFiles(path);
                if (fs == null) throw new IOException(c.getReplyString().trim());
                List<FTPFile> list = new ArrayList<>();
                for (FTPFile f : fs) if (f != null && !f.getName().equals(".") && !f.getName().equals("..")) list.add(f);
                Collections.sort(list, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
                for (FTPFile f : list) { Entry e = new Entry(K_FILE, f.getName()); e.rpath = join(path, f.getName()); e.rdir = f.isDirectory(); e.rsize = f.getSize(); out.add(e); }
            } catch (Exception e) { err = e.getMessage() != null ? e.getMessage() : e.toString(); }
            final String fe = err;
            ui.post(() -> {
                p.loading = false;
                if (p.mode != REMOTE || !p.rpath.equals(path)) return;
                if (fe != null) { say("FTP: " + fe); disconnect(p); p.mode = SERVERS; p.cursor = 0; load(p); return; }
                p.items.clear();
                p.items.add(new Entry(K_UP, ".."));
                p.items.addAll(out);
                settle(p, selectName);
            });
        });
    }

    private Set<String> names(Pane p) { Set<String> s = new HashSet<>(); for (Entry e : p.items) if (e.real()) s.add(e.name); return s; }

    private void enter(Pane p, File dir, String selectName) {
        p.mode = LOCAL; p.dir = dir; p.cursor = 0; p.top = 0; p.marked.clear();
        load(p);
        settle(p, selectName);
    }

    private void enterRemote(Pane p, String path, String selectName) {
        p.mode = REMOTE; p.rpath = path; p.cursor = 0; p.top = 0; p.marked.clear(); p.items.clear();
        loadRemote(p, selectName);
    }

    private void enterServers(Pane p, String selectName) {
        disconnect(p);
        p.mode = SERVERS; p.cursor = 0; p.top = 0; p.marked.clear();
        load(p); settle(p, selectName);
    }

    private void goUp(Pane p) {
        Sounds.back();
        if (p.mode == SERVERS) { enter(p, null, "FTP servers"); return; }
        if (p.mode == REMOTE) {
            if (p.rpath.equals("/") || p.rpath.isEmpty()) { enterServers(p, p.srv.name); return; }
            String from = p.rpath.substring(p.rpath.lastIndexOf('/') + 1);
            enterRemote(p, parent(p.rpath), from);
            return;
        }
        if (p.dir == null) { finish(); return; }
        String from = p.dir.getName();
        if (isDriveRoot(p.dir)) { String dn = from; for (Entry d : drives()) if (d.f != null && d.f.equals(p.dir)) dn = d.name; enter(p, null, dn); }
        else enter(p, p.dir.getParentFile(), from);
    }

    private void open(Pane p) {
        if (p.items.isEmpty() || p.loading) return;
        Entry e = p.items.get(p.cursor);
        switch (e.kind) {
            case K_UP: goUp(p); return;
            case K_FTPROOT: Sounds.ok(); enterServers(p, null); return;
            case K_ADDSERVER: editServer(null); return;
            case K_SERVER: Sounds.ok(); connect(p, e.srv); return;
            case K_NEARBY: connectNearby(p, e.srv); return;
            case K_HOST: toggleHost(); return;
            case K_DRIVE: Sounds.ok(); enter(p, e.f, null); return;
        }
        Sounds.ok();
        if (p.mode == REMOTE) {
            if (e.rdir) { enterRemote(p, e.rpath, null); return; }
            // fetch it into the cache, then open it like a local file
            File dl = new File(new File(getCacheDir(), "ftp"), e.name);
            run("Downloading", () -> { allTotal = e.rsize; dl.getParentFile().mkdirs(); download(client(p), e.rpath, false, dl, e.rsize); }, () -> openFile(dl, false));
            return;
        }
        if (e.f.isDirectory()) { enter(p, e.f, null); return; }
        openFile(e.f, true);
    }

    private void openFile(File f, boolean allowUnzip) {
        String ext = ext(f.getName());
        if (allowUnzip && ext.equals("zip")) { unzip(Collections.singletonList(f)); return; }
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null && mime.startsWith("video/")) {
            ArrayList<String> one = new ArrayList<>(); one.add(f.getAbsolutePath());
            startActivity(new Intent(this, VideoActivity.class).putStringArrayListExtra("files", one).putExtra("index", 0));
            return;
        }
        if (ext.equals("apk")) mime = "application/vnd.android.package-archive";
        try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), mime != null ? mime : "*/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception ex) { say("No app can open this file"); }
    }

    private static String ext(String n) { int i = n.lastIndexOf('.'); return i < 0 ? "" : n.substring(i + 1).toLowerCase(Locale.ROOT); }

    /** Marked files, or the one under the cursor if nothing is marked. */
    private List<Entry> targets(Pane p) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : p.items) if (e.real() && p.marked.contains(e.name)) out.add(e);
        if (out.isEmpty() && !p.items.isEmpty() && p.cursor < p.items.size()) { Entry e = p.items.get(p.cursor); if (e.real()) out.add(e); }
        return out;
    }

    private static List<File> files(List<Entry> t) { List<File> out = new ArrayList<>(); for (Entry e : t) out.add(e.f); return out; }

    // ---- FTP -----------------------------------------------------------------------------------

    private List<Srv> servers() {
        List<Srv> out = new ArrayList<>();
        try { JSONArray a = new JSONArray(prefs.getString("ftpServers", "[]")); for (int i = 0; i < a.length(); i++) out.add(Srv.of(a.getJSONObject(i))); }
        catch (Exception ignored) { }
        return out;
    }

    private void saveServers(List<Srv> list) {
        JSONArray a = new JSONArray();
        try { for (Srv s : list) a.put(s.json()); } catch (Exception ignored) { }
        prefs.edit().putString("ftpServers", a.toString()).apply();
        for (Pane p : panes) if (p.mode == SERVERS) load(p);
    }

    private void ask(String prompt, String initial, boolean password, Consumer<String> done) {
        osk.open(prompt, initial, password, new OskView.Listener() {
            @Override public void onDone(String text) { done.accept(text.trim()); }
            @Override public void onCancel() { }
        });
    }

    /** Add (old == null) or edit a server: address, port, user name, password, then a name for the list. */
    private void editServer(Srv old) {
        Srv s = new Srv();
        if (old != null) { s.name = old.name; s.host = old.host; s.port = old.port; s.user = old.user; s.pass = old.pass; }
        ask("Server address (like 192.168.1.20)", old != null ? old.host : "", false, host -> {
            if (host.isEmpty()) return;
            s.host = host.replaceFirst("(?i)^ftp://", "").replaceAll("/.*$", "");
            ask("Port (usually 21)", String.valueOf(old != null ? old.port : 21), false, port -> {
                try { s.port = Integer.parseInt(port); } catch (Exception e) { s.port = 21; }
                ask("User name (leave empty for anonymous)", old != null ? old.user : "", false, user -> {
                    s.user = user;
                    ask("Password", old != null ? old.pass : "", true, pass -> {
                        s.pass = pass;
                        ask("Name for this server", old != null ? old.name : s.host, false, name -> {
                            s.name = name.isEmpty() ? s.host : name;
                            List<Srv> list = servers();
                            int at = -1;
                            if (old != null) for (int i = 0; i < list.size(); i++) if (list.get(i).name.equals(old.name) && list.get(i).host.equals(old.host)) at = i;
                            if (at >= 0) list.set(at, s); else list.add(s);
                            saveServers(list);
                            say("Server saved");
                        });
                    });
                });
            });
        });
    }

    private void deleteServer(Srv s) {
        List<Srv> list = servers();
        for (int i = 0; i < list.size(); i++) if (list.get(i).name.equals(s.name) && list.get(i).host.equals(s.host)) { list.remove(i); break; }
        saveServers(list);
    }

    private void connect(Pane p, Srv s) {
        disconnect(p);
        p.srv = s; p.mode = REMOTE; p.items.clear(); p.cursor = 0; p.top = 0; p.marked.clear(); p.loading = true;
        screen.invalidate();
        bg.execute(() -> {
            String start = "/", err = null;
            try { String w = client(p).printWorkingDirectory(); if (w != null && w.startsWith("/")) start = w; }
            catch (Exception e) { err = e.getMessage() != null ? e.getMessage() : e.toString(); }
            final String st = start, fe = err;
            ui.post(() -> {
                if (fe != null) {
                    p.loading = false; disconnect(p); p.mode = SERVERS; load(p);
                    if (s.nearby && fe.contains("password")) { forgetCode(s.name); say("Wrong code for " + s.name); }
                    else say("FTP: " + fe);
                    return;
                }
                enterRemote(p, st, null);
            });
        });
    }

    /** The pane's FTP connection, (re)connecting if needed. Only call off the UI thread. */
    private FTPClient client(Pane p) throws IOException {
        FTPClient c = p.ftp;
        if (c != null && c.isConnected()) {
            try { if (c.sendNoOp()) return c; } catch (IOException ignored) { }
            try { c.disconnect(); } catch (IOException ignored) { }
        }
        Srv s = p.srv;
        c = new FTPClient();
        c.setControlEncoding("UTF-8");
        c.setConnectTimeout(8000);
        c.setDefaultTimeout(20000);
        c.connect(s.host, s.port);
        if (!FTPReply.isPositiveCompletion(c.getReplyCode())) { c.disconnect(); throw new IOException("server refused the connection"); }
        boolean anon = s.user == null || s.user.isEmpty();
        if (!c.login(anon ? "anonymous" : s.user, anon ? "pocketbar@" : s.pass)) { c.disconnect(); throw new IOException("wrong user name or password"); }
        c.enterLocalPassiveMode();
        c.setFileType(FTP.BINARY_FILE_TYPE);
        c.setSoTimeout(20000);
        p.ftp = c;
        return c;
    }

    private void disconnect(Pane p) {
        final FTPClient c = p.ftp; p.ftp = null;
        if (c != null) bg.execute(() -> { try { c.logout(); } catch (Exception ignored) { } try { c.disconnect(); } catch (Exception ignored) { } });
    }

    private static String join(String dir, String name) { return dir.endsWith("/") ? dir + name : dir + "/" + name; }
    private static String parent(String path) { int i = path.lastIndexOf('/'); return i <= 0 ? "/" : path.substring(0, i); }

    // ---- sharing this device / other PocketBars nearby --------------------------------------

    private void toggleHost() {
        Sounds.ok();
        boolean on = FtpService.toggle(this);
        if (on) {
            String ip = FtpService.ip();
            say(ip != null ? "Sharing on " + ip + "  ·  code " + FtpService.code(this) : "Sharing on, but no Wi-Fi yet");
        } else say("Sharing off");
        ui.postDelayed(() -> { if (FtpService.error != null) { say(FtpService.error); FtpService.error = null; } for (Pane q : panes) if (q.mode == LOCAL && q.dir == null) load(q); }, 600);
        for (Pane q : panes) if (q.mode == LOCAL && q.dir == null) load(q);
    }

    private JSONObject codes() { try { return new JSONObject(prefs.getString("ftpNearbyCodes", "{}")); } catch (Exception e) { return new JSONObject(); } }
    private void forgetCode(String name) { JSONObject o = codes(); o.remove(name); prefs.edit().putString("ftpNearbyCodes", o.toString()).apply(); }

    /** Connect to another PocketBar: ask its code the first time, then remember it. */
    private void connectNearby(Pane p, Srv s) {
        if (s.host == null) { say("Still looking up " + s.name + "…"); return; }
        Sounds.ok();
        s.user = "pocketbar";
        String saved = codes().optString(s.name, "");
        if (!saved.isEmpty()) { s.pass = saved; connect(p, s); return; }
        ask("Code shown on " + s.name, "", false, code -> {
            if (code.isEmpty()) return;
            s.pass = code;
            try { JSONObject o = codes(); o.put(s.name, code); prefs.edit().putString("ftpNearbyCodes", o.toString()).apply(); } catch (Exception ignored) { }
            connect(p, s);
        });
    }

    private void startDiscovery() {
        if (discovery != null) return;
        nsd = (android.net.nsd.NsdManager) getSystemService(NSD_SERVICE);
        discovery = new android.net.nsd.NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int c) { }
            @Override public void onStopDiscoveryFailed(String t, int c) { }
            @Override public void onServiceFound(android.net.nsd.NsdServiceInfo info) {
                ui.post(() -> {
                    String n = info.getServiceName();
                    if (n.equals(FtpService.nsdName)) return;   // that's us
                    for (Srv s : nearby) if (s.name.equals(n)) return;
                    Srv s = new Srv(); s.name = n; s.nearby = true; s.port = FtpService.PORT;
                    nearby.add(s);
                    toResolve.add(info); resolveNext();
                    refreshServers();
                });
            }
            @Override public void onServiceLost(android.net.nsd.NsdServiceInfo info) {
                ui.post(() -> {
                    for (int i = 0; i < nearby.size(); i++) if (nearby.get(i).name.equals(info.getServiceName())) { nearby.remove(i); break; }
                    refreshServers();
                });
            }
        };
        try { nsd.discoverServices(FtpService.NSD_TYPE, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (Exception e) { discovery = null; }
    }

    private void stopDiscovery() {
        if (discovery != null) { try { nsd.stopServiceDiscovery(discovery); } catch (Exception ignored) { } discovery = null; }
        nearby.clear(); toResolve.clear(); resolving = false;
    }

    /** Android resolves one service at a time, so queue them. */
    private void resolveNext() {
        if (resolving || toResolve.isEmpty() || nsd == null) return;
        resolving = true;
        android.net.nsd.NsdServiceInfo info = toResolve.remove(0);
        try {
            nsd.resolveService(info, new android.net.nsd.NsdManager.ResolveListener() {
                @Override public void onResolveFailed(android.net.nsd.NsdServiceInfo i, int err) { ui.post(() -> { resolving = false; resolveNext(); }); }
                @Override public void onServiceResolved(android.net.nsd.NsdServiceInfo i) {
                    ui.post(() -> {
                        resolving = false;
                        for (Srv s : nearby) if (s.name.equals(i.getServiceName()) && i.getHost() != null) { s.host = i.getHost().getHostAddress(); s.port = i.getPort(); }
                        refreshServers(); resolveNext();
                    });
                }
            });
        } catch (Exception e) { resolving = false; }
    }

    private void refreshServers() { for (Pane q : panes) if (q.mode == SERVERS) { Entry e = q.items.isEmpty() ? null : q.items.get(q.cursor); load(q); settle(q, e != null ? e.name : null); } }

    // ---- the Start menu ------------------------------------------------------------------------

    private void openMenu() {
        Pane p = panes[focus], other = panes[1 - focus];
        if (p.loading) return;
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        Entry cur = p.items.isEmpty() ? null : p.items.get(p.cursor);
        if (cur != null && cur.kind == K_HOST) {
            names.add(FtpService.running ? "Stop sharing" : "Start sharing"); acts.add(this::toggleHost);
            names.add("New code"); acts.add(() -> {
                String c = FtpService.newCode(this);
                FtpService.restart(this);
                say("New code: " + c); load(p);
            });
            names.add("Name on the network"); acts.add(() -> ask("Name other devices see", FtpService.deviceName(this), false, nm -> {
                prefs.edit().putString("ftpHostName", nm).apply();
                FtpService.restart(this);
                say("Name set");
            }));
            showMenu("Share this device", names, acts);
            return;
        }
        if (p.mode == SERVERS && cur != null && cur.kind == K_NEARBY) {
            names.add("Connect"); acts.add(() -> connectNearby(p, cur.srv));
            names.add("Forget code"); acts.add(() -> { forgetCode(cur.srv.name); say("Code forgotten"); });
            showMenu(cur.srv.name, names, acts);
            return;
        }
        if (p.mode == SERVERS) {
            Entry e = p.items.isEmpty() ? null : p.items.get(p.cursor);
            if (e != null && e.kind == K_SERVER) {
                names.add("Connect"); acts.add(() -> connect(p, e.srv));
                names.add("Edit server"); acts.add(() -> editServer(e.srv));
                names.add("Delete server"); acts.add(() -> showMenu("Delete " + e.srv.name + "?", Arrays.asList("No", "Yes, delete"),
                        Arrays.<Runnable>asList(() -> { }, () -> deleteServer(e.srv))));
            }
            names.add("Add a server"); acts.add(() -> editServer(null));
            showMenu("FTP servers", names, acts);
            return;
        }
        List<Entry> t = targets(p);
        boolean inFolder = p.local() || p.mode == REMOTE;
        boolean otherOk = other.local() || other.mode == REMOTE;
        if (inFolder) {
            names.add("Select all"); acts.add(() -> p.marked.addAll(names(p)));
            names.add("Select none"); acts.add(() -> p.marked.clear());
        }
        if (t.size() == 1) { names.add("Rename"); acts.add(() -> rename(p, t.get(0))); }
        if (!t.isEmpty() && otherOk && !(p.mode == REMOTE && other.mode == REMOTE)) {
            String where = other.mode == REMOTE ? " to " + other.srv.name : " to other side";
            names.add((p.mode == REMOTE ? "Download" : other.mode == REMOTE ? "Upload" : "Copy") + where); acts.add(() -> transfer(p, other, t, false));
            names.add("Move" + where); acts.add(() -> transfer(p, other, t, true));
        }
        if (!t.isEmpty()) { names.add("Calculate used space"); acts.add(() -> usedSpace(p, t)); }
        if (!t.isEmpty()) { names.add("Delete"); acts.add(() -> confirmDelete(p, t)); }
        if (p.local() && !t.isEmpty()) {
            boolean allZip = true;
            for (Entry e : t) if (!ext(e.name).equals("zip")) allZip = false;
            if (allZip) { names.add(other.local() ? "Unzip to other side" : "Unzip here"); acts.add(() -> unzip(files(t))); }
            else { names.add("Zip"); acts.add(() -> zip(files(t))); }
        }
        if (inFolder) {
            names.add("New folder"); acts.add(() -> newFolder(p));
            names.add("Refresh"); acts.add(() -> { load(panes[0]); load(panes[1]); });
        }
        if (p.mode == REMOTE) { names.add("Disconnect"); acts.add(() -> enterServers(p, p.srv.name)); }
        if (names.isEmpty()) return;
        String what = !t.isEmpty() ? (t.size() == 1 ? t.get(0).name : t.size() + " items")
                : p.mode == REMOTE ? p.srv.name + p.rpath : p.dir == null ? "Drives" : p.dir.getName();
        showMenu(what, names, acts);
    }

    private void showMenu(String title, List<String> names, List<Runnable> acts) {
        menuTitle = title; menuItems = names; menuActions = acts; menuSel = 0;
        Sounds.ok(); screen.invalidate();
    }

    private void closeMenu() { menuItems = null; screen.invalidate(); }

    private void confirmDelete(Pane p, List<Entry> t) {
        showMenu("Delete " + (t.size() == 1 ? t.get(0).name : t.size() + " items") + "?",
                Arrays.asList("No", "Yes, delete"),
                Arrays.<Runnable>asList(() -> { }, () -> run("Deleting", () -> {
                    for (Entry e : t) {
                        if (cancel) break;
                        step(e.name);
                        if (p.mode == REMOTE) rdelete(client(p), e.rpath, e.rdir); else deleteTree(e.f);
                    }
                }, null)));
    }

    private void rename(Pane p, Entry e) {
        ask("Rename " + e.name, e.name, false, text -> {
            if (text.isEmpty() || text.contains("/") || text.equals(e.name)) return;
            if (p.mode == REMOTE) {
                run("Renaming", () -> { FTPClient c = client(p); if (!c.rename(e.rpath, join(parent(e.rpath), text))) throw new IOException(c.getReplyString().trim()); }, null);
                return;
            }
            File to = new File(e.f.getParentFile(), text);
            if (to.exists()) { say("Something with that name is already there"); return; }
            if (e.f.renameTo(to)) { say("Renamed"); p.marked.clear(); load(panes[0]); load(panes[1]); }
            else say("Couldn't rename (the SD card may be read-only for apps)");
        });
    }

    private void newFolder(Pane p) {
        ask("New folder name", "New folder", false, text -> {
            if (text.isEmpty() || text.contains("/")) return;
            if (p.mode == REMOTE) {
                final String path = join(p.rpath, text);
                run("Making folder", () -> { FTPClient c = client(p); if (!c.makeDirectory(path)) throw new IOException(c.getReplyString().trim()); }, null);
                return;
            }
            File f = new File(p.dir, text);
            if (f.mkdirs()) { load(panes[0]); load(panes[1]); enter(p, p.dir, text); }
            else say("Couldn't make the folder");
        });
    }

    private void transfer(Pane from, Pane to, List<Entry> t, boolean move) {
        if (from.local() && to.local()) {
            File dest = to.dir;
            for (Entry e : t) if (dest.getAbsolutePath().startsWith(e.f.getAbsolutePath() + "/") || dest.equals(e.f)) { say("Can't put a folder inside itself"); return; }
            run(move ? "Moving" : "Copying", () -> {
                step("Counting…"); long tot = 0; for (Entry e : t) tot += localSize(e.f); allTotal = tot;
                for (Entry e : t) {
                    if (cancel) break;
                    File f = e.f;
                    if (move && f.getParentFile() != null && f.getParentFile().equals(dest)) continue;
                    File out = freeName(dest, f.getName());
                    if (move && f.renameTo(out)) { startFile(f.getName(), 0); allDone += localSize(out); continue; }   // same drive: instant
                    copyTree(f, out);
                    if (move && !cancel) deleteTree(f);
                }
            }, null);
        } else if (from.local() && to.mode == REMOTE) {
            final String rdir = to.rpath;
            run(move ? "Moving" : "Uploading", () -> {
                FTPClient c = client(to);
                step("Counting…"); long tot = 0; for (Entry e : t) tot += localSize(e.f); allTotal = tot;
                for (Entry e : t) {
                    if (cancel) break;
                    upload(c, e.f, rdir);
                    if (move && !cancel) deleteTree(e.f);
                }
            }, null);
        } else if (from.mode == REMOTE && to.local()) {
            File dest = to.dir;
            run(move ? "Moving" : "Downloading", () -> {
                FTPClient c = client(from);
                step("Counting…"); long tot = 0; for (Entry e : t) tot += remoteSize(c, e.rpath, e.rdir, e.rsize); allTotal = tot;
                for (Entry e : t) {
                    if (cancel) break;
                    download(c, e.rpath, e.rdir, freeName(dest, e.name), e.rsize);
                    if (move && !cancel) rdelete(c, e.rpath, e.rdir);
                }
            }, null);
        }
    }

    private void zip(List<File> t) {
        File dir = t.get(0).getParentFile();
        String base = t.size() == 1 ? t.get(0).getName().replaceFirst("\\.[^.]+$", "") : "Archive";
        ask("Name of the zip", base, false, text -> {
            if (text.isEmpty()) return;
            if (!text.toLowerCase(Locale.ROOT).endsWith(".zip")) text += ".zip";
            File out = freeName(dir, text);
            run("Zipping", () -> {
                long tot = 0; for (File f : t) tot += localSize(f); allTotal = tot;
                try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
                    for (File f : t) addToZip(z, f, f.getName());
                }
                if (cancel) out.delete();
            }, null);
        });
    }

    private void unzip(List<File> t) {
        File dest = panes[1 - focus].local() ? panes[1 - focus].dir : t.get(0).getParentFile();
        run("Unzipping", () -> {
            long tot = 0; for (File zf : t) tot += zf.length(); allTotal = tot;
            for (File zf : t) {
                if (cancel) break;
                File out = freeName(dest, zf.getName().replaceFirst("(?i)\\.zip$", ""));
                out.mkdirs();
                String root = out.getCanonicalPath() + File.separator;
                try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new FilterInputStream(new FileInputStream(zf)) {
                    @Override public int read(byte[] b, int off, int len) throws IOException { int n = super.read(b, off, len); if (n > 0) allDone += n; return n; }
                }))) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null && !cancel) {
                        File f = new File(out, e.getName());
                        if (!f.getCanonicalPath().startsWith(root)) continue;   // ignore entries that try to escape the folder
                        startFile(e.getName(), e.getSize());
                        if (e.isDirectory()) { f.mkdirs(); continue; }
                        f.getParentFile().mkdirs();
                        try (OutputStream o = new FileOutputStream(f)) { pipe(z, o, false); }
                    }
                }
            }
        }, null);
    }

    // ---- file work (background) ----------------------------------------------------------------

    interface Job { void go() throws Exception; }

    private void run(String what, Job job, Runnable after) {
        cancel = false; busy = what + "…"; screen.invalidate();
        fileDone = fileTotal = allDone = allTotal = 0; startMs = android.os.SystemClock.uptimeMillis();
        bg.execute(() -> {
            String err = null;
            try { job.go(); } catch (Exception e) { err = e.getMessage() != null ? e.getMessage() : e.toString(); }
            final String fe = err;
            ui.post(() -> {
                busy = null;
                for (Pane p : panes) p.marked.clear();
                load(panes[0]); load(panes[1]);
                if (fe == null && !cancel && after != null) { after.run(); return; }
                say(cancel ? "Stopped" : fe != null ? "Failed: " + fe : "Done");
            });
        });
    }

    private void step(String name) { String b = busy; if (b == null) return; busy = b.split("\n")[0] + "\n" + name; ui.post(screen::invalidate); }

    /** A new file starts: its name on the box and the top bar back to zero. */
    private void startFile(String name, long size) { fileDone = 0; fileTotal = Math.max(0, size); step(name); }

    private void counted(long n) { fileDone += n; allDone += n; }

    private long[] cnt; // files, folders while calculating

    /** Total size of the highlighted / marked items (folders counted all the way down). Marks are kept. */
    private void usedSpace(Pane p, List<Entry> t) {
        cancel = false; busy = "Calculating used space…"; screen.invalidate();
        cnt = new long[2];
        bg.execute(() -> {
            long total = 0; String err = null;
            try {
                for (Entry e : t) {
                    if (cancel) break;
                    step(e.name);
                    if (p.mode == REMOTE) total += countRemote(client(p), e.rpath, e.rdir, e.rsize);
                    else total += countLocal(e.f);
                }
            } catch (Exception ex) { err = ex.getMessage() != null ? ex.getMessage() : ex.toString(); }
            final long tot = total; final String fe = err;
            ui.post(() -> {
                busy = null; screen.invalidate();
                if (cancel) { say("Stopped"); return; }
                if (fe != null) { say("Failed: " + fe); return; }
                String what = t.size() == 1 ? t.get(0).name : t.size() + " items";
                showMenu(what + ": " + bytes(tot) + "  (" + String.format(Locale.US, "%,d", tot) + " bytes)",
                        Arrays.asList(cnt[0] + " files, " + cnt[1] + " folders", "OK"),
                        Arrays.<Runnable>asList(() -> { }, () -> { }));
            });
        });
    }

    private long countLocal(File f) {
        if (cancel) return 0;
        if (!f.isDirectory()) { cnt[0]++; return f.length(); }
        cnt[1]++;
        long t = 0; File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) t += countLocal(k);
        return t;
    }

    private long countRemote(FTPClient c, String path, boolean dir, long size) throws IOException {
        if (!dir) { cnt[0]++; return Math.max(0, size); }
        cnt[1]++;
        long t = 0; FTPFile[] kids = c.listFiles(path);
        if (kids != null) for (FTPFile k : kids) {
            if (cancel || k == null || k.getName().equals(".") || k.getName().equals("..")) continue;
            t += countRemote(c, join(path, k.getName()), k.isDirectory(), k.getSize());
        }
        return t;
    }

    private static long localSize(File f) {
        if (!f.isDirectory()) return f.length();
        long t = 0; File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) t += localSize(k);
        return t;
    }

    private long remoteSize(FTPClient c, String path, boolean dir, long size) throws IOException {
        if (!dir) return Math.max(0, size);
        long t = 0; FTPFile[] kids = c.listFiles(path);
        if (kids != null) for (FTPFile k : kids) {
            if (cancel || k == null || k.getName().equals(".") || k.getName().equals("..")) continue;
            t += remoteSize(c, join(path, k.getName()), k.isDirectory(), k.getSize());
        }
        return t;
    }

    private static File freeName(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String stem = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { stem = name.substring(0, dot); ext = name.substring(dot); }
        for (int i = 2; ; i++) { f = new File(dir, stem + " (" + i + ")" + ext); if (!f.exists()) return f; }
    }

    private void copyTree(File from, File to) throws Exception {
        if (cancel) return;
        if (from.isDirectory()) {
            if (!to.mkdirs() && !to.isDirectory()) throw new Exception("can't write " + to.getName() + " (the SD card may be read-only for apps)");
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(to, k.getName()));
        } else {
            startFile(from.getName(), from.length());
            try (InputStream i = new FileInputStream(from); OutputStream o = new FileOutputStream(to)) { pipe(i, o, true); }
            to.setLastModified(from.lastModified());
        }
    }

    private void deleteTree(File f) {
        if (f.isDirectory()) { File[] kids = f.listFiles(); if (kids != null) for (File k : kids) deleteTree(k); }
        f.delete();
    }

    private void upload(FTPClient c, File f, String rdir) throws Exception {
        if (cancel) return;
        String r = join(rdir, f.getName());
        if (f.isDirectory()) {
            c.makeDirectory(r);   // fine if it's already there
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) upload(c, k, r);
        } else {
            startFile(f.getName(), f.length());
            try (InputStream i = new BufferedInputStream(new FileInputStream(f))) {
                InputStream w = new FilterInputStream(i) {
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        if (cancel) throw new IOException("stopped");
                        int n = super.read(b, off, len); if (n > 0) counted(n); return n;
                    }
                };
                if (!c.storeFile(r, w)) throw new IOException(c.getReplyString().trim());
            }
        }
    }

    private void download(FTPClient c, String rpath, boolean dir, File local) throws Exception { download(c, rpath, dir, local, -1); }

    private void download(FTPClient c, String rpath, boolean dir, File local, long size) throws Exception {
        if (cancel) return;
        if (dir) {
            if (!local.mkdirs() && !local.isDirectory()) throw new Exception("can't write " + local.getName());
            FTPFile[] kids = c.listFiles(rpath);
            if (kids != null) for (FTPFile k : kids) {
                if (k == null || k.getName().equals(".") || k.getName().equals("..")) continue;
                download(c, join(rpath, k.getName()), k.isDirectory(), new File(local, k.getName()), k.getSize());
            }
        } else {
            startFile(local.getName(), size);
            try (OutputStream o = new BufferedOutputStream(new FileOutputStream(local))) {
                OutputStream w = new FilterOutputStream(o) {
                    @Override public void write(byte[] b, int off, int len) throws IOException { if (cancel) throw new IOException("stopped"); out.write(b, off, len); counted(len); }
                };
                if (!c.retrieveFile(rpath, w)) { w.flush(); throw new IOException(c.getReplyString().trim()); }
                w.flush();
            } catch (Exception e) { local.delete(); throw e; }
        }
    }

    private void rdelete(FTPClient c, String path, boolean dir) throws Exception {
        if (cancel) return;
        if (dir) {
            FTPFile[] kids = c.listFiles(path);
            if (kids != null) for (FTPFile k : kids) {
                if (k == null || k.getName().equals(".") || k.getName().equals("..")) continue;
                rdelete(c, join(path, k.getName()), k.isDirectory());
            }
            if (!c.removeDirectory(path)) throw new IOException(c.getReplyString().trim());
        } else if (!c.deleteFile(path)) throw new IOException(c.getReplyString().trim());
    }

    private void addToZip(ZipOutputStream z, File f, String path) throws Exception {
        if (cancel) return;
        if (f.isDirectory()) {
            z.putNextEntry(new ZipEntry(path + "/")); z.closeEntry();
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) addToZip(z, k, path + "/" + k.getName());
        } else {
            startFile(f.getName(), f.length());
            z.putNextEntry(new ZipEntry(path));
            try (InputStream i = new FileInputStream(f)) { pipe(i, z, true); }
            z.closeEntry();
        }
    }

    private void pipe(InputStream i, OutputStream o, boolean countAll) throws Exception {
        byte[] b = new byte[1 << 16]; int n;
        while ((n = i.read(b)) > 0) {
            if (cancel) throw new Exception("stopped");
            o.write(b, 0, n);
            if (countAll) counted(n); else fileDone += n;
        }
    }

    private void say(String s) { toast = s; toastUntil = System.currentTimeMillis() + 3000; screen.invalidate(); }

    // ---- input ---------------------------------------------------------------------------------

    private void setFocus(int f) { if (focus != f) { focus = f; Sounds.tick(); screen.invalidate(); } }

    private void moveCursor(int d) {
        Pane p = panes[focus];
        if (p.items.isEmpty()) return;
        int n = Math.max(0, Math.min(p.items.size() - 1, p.cursor + d));
        if (n != p.cursor) { p.cursor = n; Sounds.tick(); screen.invalidate(); }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Keys.drop(e, osk != null && osk.isOpen())) return true;
        LockCombo.feed(this, e);
        int c = e.getKeyCode();
        if (osk.isOpen()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) return osk.key(c, e);
            if (e.getAction() == KeyEvent.ACTION_UP) return osk.keyUp(c);
            return true;
        }
        if (c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN || c == KeyEvent.KEYCODE_POWER) return super.dispatchKeyEvent(e);
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        key(c);
        return true;
    }

    private void key(int c) {
        if (busy != null) {
            if (c == KeyEvent.KEYCODE_BUTTON_B || c == KeyEvent.KEYCODE_BACK) { cancel = true; Sounds.back(); }
            return;
        }
        if (menuItems != null) {
            switch (c) {
                case KeyEvent.KEYCODE_DPAD_UP: menuSel = (menuSel + menuItems.size() - 1) % menuItems.size(); Sounds.tick(); break;
                case KeyEvent.KEYCODE_DPAD_DOWN: menuSel = (menuSel + 1) % menuItems.size(); Sounds.tick(); break;
                case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: {
                    Runnable r = menuActions.get(menuSel); closeMenu(); Sounds.ok(); r.run(); break;
                }
                case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_BUTTON_START: closeMenu(); Sounds.back(); break;
            }
            screen.invalidate();
            return;
        }
        Pane p = panes[focus];
        int page = Math.max(1, screen.rows() - 1);
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_UP: moveCursor(-1); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: moveCursor(1); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: moveCursor(-page); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: moveCursor(page); break;
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_L2: setFocus(0); break;
            case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_R2: setFocus(1); break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: open(p); break;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: if (!p.loading) goUp(p); break;
            case KeyEvent.KEYCODE_BUTTON_Y: {
                if (p.items.isEmpty()) break;
                Entry en = p.items.get(p.cursor);
                if (!en.real()) break;
                if (!p.marked.remove(en.name)) p.marked.add(en.name);
                Sounds.tick();
                if (p.cursor < p.items.size() - 1) p.cursor++;   // step down so Y can be tapped through a run of files
                screen.invalidate(); break;
            }
            case KeyEvent.KEYCODE_BUTTON_X: {   // show this folder on the other side too, like UnleashX's "same path"
                Pane o = panes[1 - focus];
                if (p.mode == REMOTE) { disconnect(o); o.srv = p.srv; o.mode = REMOTE; o.rpath = p.rpath; o.cursor = 0; o.top = 0; o.marked.clear(); loadRemote(o, null); }
                else if (p.mode == SERVERS) enterServers(o, null);
                else { disconnect(o); enter(o, p.dir, null); }
                Sounds.ok(); break;
            }
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MENU: openMenu(); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: setFocus(1 - focus); break;
        }
    }

    // D-pad (often sent as hat axes) and left stick, with repeat while held; also feeds the keyboard
    private int stickDir = 0;
    private final Runnable stickRepeat = new Runnable() {
        @Override public void run() { if (stickDir == 0) return; stickStep(stickDir); ui.postDelayed(this, 120); }
    };

    private void stickStep(int d) {
        int code = d == 1 ? KeyEvent.KEYCODE_DPAD_UP : d == 2 ? KeyEvent.KEYCODE_DPAD_DOWN : d == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
        if (osk.isOpen()) osk.key(code, null); else key(code);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK || e.getAction() != MotionEvent.ACTION_MOVE)
            return super.dispatchGenericMotionEvent(e);
        float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        float x = Math.abs(hx) > 0.5f ? hx : e.getAxisValue(MotionEvent.AXIS_X);
        float y = Math.abs(hy) > 0.5f ? hy : e.getAxisValue(MotionEvent.AXIS_Y);
        int d = 0;
        if (Math.abs(x) > 0.6f || Math.abs(y) > 0.6f) d = Math.abs(y) > Math.abs(x) ? (y < 0 ? 1 : 2) : (x < 0 ? 3 : 4);
        if (d != stickDir) {
            stickDir = d; ui.removeCallbacks(stickRepeat);
            if (d != 0) { stickStep(d); ui.postDelayed(stickRepeat, 350); }
        }
        // triggers as analog axes pick a side (not while typing)
        boolean lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.5f;
        boolean rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.5f;
        if (!osk.isOpen() && menuItems == null && busy == null) {
            if (lt && !ltDown) setFocus(0);
            if (rt && !rtDown) setFocus(1);
        }
        ltDown = lt; rtDown = rt;
        return true;
    }

    @Override protected void onResume() { super.onResume(); startDiscovery(); for (Pane p : panes) if (p.mode != REMOTE) load(p); }
    @Override protected void onPause() { LockCombo.reset(); stopDiscovery(); super.onPause(); }
    @Override protected void onDestroy() {
        cancel = true;
        for (Pane p : panes) disconnect(p);
        bg.shutdown();
        super.onDestroy();
    }

    // ---- drawing -------------------------------------------------------------------------------

    class Screen extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d = getResources().getDisplayMetrics().density;
        private float rowH, listTop, listBottom;

        Screen(Context c) { super(c); }

        int rows() { return rowH <= 0 ? 10 : (int) ((listBottom - listTop) / rowH); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP || busy != null || osk.isOpen()) return true;
            if (menuItems != null) { closeMenu(); return true; }
            int side = e.getX() < getWidth() / 2f ? 0 : 1;
            Pane pn = panes[side];
            if (e.getY() < listTop || e.getY() > listBottom) { setFocus(side); return true; }
            int i = pn.top + (int) ((e.getY() - listTop) / rowH);
            if (i >= pn.items.size()) { setFocus(side); return true; }
            boolean again = focus == side && pn.cursor == i;
            setFocus(side); pn.cursor = i; invalidate();
            if (again) open(pn);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            int dark = Color.rgb(Color.red(theme) / 4, Color.green(theme) / 4, Color.blue(theme) / 4);
            p.setShader(new LinearGradient(0, 0, 0, h, dark, Color.BLACK, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p); p.setShader(null);

            float pad = 14 * d;
            rowH = Math.max(28 * d, h / 16f);
            p.setTextSize(rowH * 0.6f); p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.LEFT);
            c.drawText("File Manager", pad, pad + rowH * 0.6f, p);
            p.setTextAlign(Paint.Align.RIGHT); p.setAlpha(170); p.setTextSize(rowH * 0.42f);
            c.drawText("L / R  side    A  open    B  up    Y  mark    X  same folder    START  menu", w - pad, pad + rowH * 0.55f, p);
            p.setAlpha(255);

            float top = pad + rowH * 1.2f, gap = 10 * d, pw = (w - pad * 2 - gap) / 2f;
            for (int i = 0; i < 2; i++) drawPane(c, panes[i], pad + i * (pw + gap), top, pw, h - top - pad, i == focus);

            if (menuItems != null) drawMenu(c, w, h);
            if (busy != null) drawBox(c, w, h, busy + "\n\nB  stop");
            else if (toast != null && System.currentTimeMillis() < toastUntil) {
                p.setTextSize(rowH * 0.5f); p.setTextAlign(Paint.Align.CENTER);
                float tw = p.measureText(toast) + 40 * d;
                p.setColor(0xEE000000); c.drawRoundRect(new RectF(w / 2f - tw / 2, h - pad - rowH * 1.6f, w / 2f + tw / 2, h - pad - rowH * 0.4f), 10 * d, 10 * d, p);
                p.setColor(Color.WHITE); c.drawText(toast, w / 2f, h - pad - rowH * 0.8f, p);
                postInvalidateDelayed(toastUntil - System.currentTimeMillis() + 20);
            }
        }

        private void drawPane(Canvas c, Pane pn, float x, float y, float pw, float ph, boolean on) {
            RectF r = new RectF(x, y, x + pw, y + ph);
            p.setColor(on ? 0x33FFFFFF : 0x18FFFFFF); c.drawRoundRect(r, 8 * d, 8 * d, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth((on ? 2.5f : 1) * d);
            p.setColor(on ? Color.WHITE : 0x55FFFFFF); c.drawRoundRect(r, 8 * d, 8 * d, p);
            p.setStyle(Paint.Style.FILL);

            float ip = 10 * d;
            // path header
            p.setTextAlign(Paint.Align.LEFT); p.setTextSize(rowH * 0.48f); p.setColor(on ? 0xFFFFE070 : 0xFFAAAAAA);
            String path = pn.mode == SERVERS ? "FTP servers & nearby PocketBars" : pn.mode == REMOTE ? "ftp://" + pn.srv.name + pn.rpath : pn.dir == null ? "Drives" : pretty(pn.dir);
            c.drawText(ellipsizeStart(path, pw - ip * 2), x + ip, y + rowH * 0.7f, p);
            p.setColor(0x44FFFFFF); c.drawRect(x + ip, y + rowH, x + pw - ip, y + rowH + 1 * d, p);

            listTop = y + rowH * 1.15f; listBottom = y + ph - rowH * 1.1f;
            int rows = (int) ((listBottom - listTop) / rowH);
            if (pn.cursor < pn.top) pn.top = pn.cursor;
            if (pn.cursor >= pn.top + rows) pn.top = pn.cursor - rows + 1;
            pn.top = Math.max(0, Math.min(pn.top, Math.max(0, pn.items.size() - rows)));

            for (int i = 0; i < rows && pn.top + i < pn.items.size(); i++) {
                Entry e = pn.items.get(pn.top + i);
                float ry = listTop + i * rowH;
                boolean cur = pn.top + i == pn.cursor, mark = pn.marked.contains(e.name) && e.real();
                if (cur) {
                    p.setColor(on ? theme : 0x55FFFFFF);
                    c.drawRoundRect(new RectF(x + 4 * d, ry + 1 * d, x + pw - 4 * d, ry + rowH - 1 * d), 5 * d, 5 * d, p);
                }
                if (mark) { p.setColor(0xFFFFD040); c.drawRect(x + 4 * d, ry + 3 * d, x + 8 * d, ry + rowH - 3 * d, p); }
                // icon
                float ix = x + ip + 4 * d, iy = ry + rowH * 0.25f, is = rowH * 0.5f;
                if (e.kind == K_ADDSERVER) {
                    p.setColor(0xFF9FE09F); p.setStrokeWidth(3 * d);
                    c.drawLine(ix + is * 0.6f, iy, ix + is * 0.6f, iy + is, p); c.drawLine(ix + is * 0.1f, iy + is / 2, ix + is * 1.1f, iy + is / 2, p);
                } else if (e.kind == K_HOST) {
                    boolean sharing = FtpService.running;
                    p.setColor(sharing ? 0xFF7CF0A0 : 0xFF888888);
                    c.drawCircle(ix + is * 0.6f, iy + is * 0.5f, is * 0.18f, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d);
                    c.drawArc(new RectF(ix + is * 0.1f, iy, ix + is * 1.1f, iy + is), -60, 120, false, p);
                    c.drawArc(new RectF(ix + is * 0.1f, iy, ix + is * 1.1f, iy + is), 120, 120, false, p);
                    p.setStyle(Paint.Style.FILL);
                } else if (e.kind == K_FTPROOT || e.kind == K_SERVER || e.kind == K_NEARBY) {
                    p.setColor(e.kind == K_NEARBY ? 0xFF9FD0FF : 0xFF9FE09F);
                    c.drawRoundRect(new RectF(ix, iy, ix + is * 1.25f, iy + is * 0.42f), 2 * d, 2 * d, p);
                    c.drawRoundRect(new RectF(ix, iy + is * 0.55f, ix + is * 1.25f, iy + is), 2 * d, 2 * d, p);
                } else if (e.isDir()) {
                    p.setColor(e.kind == K_UP ? 0xFFBBBBBB : e.kind == K_DRIVE ? 0xFF9FD0FF : 0xFFF5C542);
                    c.drawRoundRect(new RectF(ix, iy + is * 0.15f, ix + is * 1.25f, iy + is), 2 * d, 2 * d, p);
                    c.drawRect(ix, iy, ix + is * 0.55f, iy + is * 0.3f, p);
                } else {
                    p.setColor(0xFFE8E8E8);
                    c.drawRect(ix + is * 0.15f, iy - is * 0.05f, ix + is, iy + is, p);
                }
                // name + size
                p.setTextSize(rowH * 0.5f);
                p.setColor(mark ? 0xFFFFD040 : Color.WHITE);
                String size = e.kind == K_DRIVE ? free(e.f) + " free" : e.kind == K_SERVER ? e.srv.host
                        : e.kind == K_NEARBY ? (e.srv.host == null ? "looking…" : "PocketBar")
                        : e.kind == K_HOST ? (FtpService.running ? "ON · code " + FtpService.code(FilesActivity.this) : "OFF") : !e.real() ? ""
                        : e.isDir() ? "<DIR>" : bytes(e.f != null ? e.f.length() : e.rsize);
                p.setTextAlign(Paint.Align.RIGHT); p.setAlpha(mark ? 255 : 190);
                float sw = p.measureText(size);
                c.drawText(size, x + pw - ip, ry + rowH * 0.68f, p);
                p.setTextAlign(Paint.Align.LEFT); p.setAlpha(255);
                float nx = ix + is * 1.6f;
                String nm = e.name;
                int fit = p.breakText(nm, true, x + pw - ip - sw - 12 * d - nx, null);
                if (fit < nm.length()) nm = nm.substring(0, Math.max(0, fit - 1)) + "…";
                c.drawText(nm, nx, ry + rowH * 0.68f, p);
            }

            // footer: counts and free space
            int files = 0; for (Entry e : pn.items) if (e.real()) files++;
            String marks = pn.marked.isEmpty() ? "" : " · " + pn.marked.size() + " marked";
            String foot = pn.mode == SERVERS ? "A connect    START edit / delete"
                    : pn.mode == REMOTE ? (pn.loading ? "Loading…" : files + " items" + marks + "   ·   " + pn.srv.host)
                    : pn.dir == null ? (FtpService.running ? "Sharing at " + FtpService.ip() + ":" + FtpService.PORT + (FtpService.clients > 0 ? " · " + FtpService.clients + " connected" : "") : "A on Share this device lets other PocketBars in") : files + " items" + marks + "   ·   " + free(pn.dir) + " free";
            p.setTextSize(rowH * 0.42f); p.setColor(0xFFBBBBBB); p.setTextAlign(Paint.Align.LEFT);
            c.drawText(foot, x + ip, y + ph - rowH * 0.35f, p);
        }

        private void drawMenu(Canvas c, int w, int h) {
            p.setColor(0x99000000); c.drawRect(0, 0, w, h, p);
            float mw = Math.min(w * 0.5f, 360 * d), ih = rowH * 1.05f, mh = ih * (menuItems.size() + 1.3f);
            RectF r = new RectF(w / 2f - mw / 2, h / 2f - mh / 2, w / 2f + mw / 2, h / 2f + mh / 2);
            p.setColor(0xF0202838); c.drawRoundRect(r, 10 * d, 10 * d, p);
            p.setTextAlign(Paint.Align.LEFT); p.setTextSize(rowH * 0.48f); p.setColor(0xFFFFE070);
            c.drawText(ellipsizeStart(menuTitle, mw - 30 * d), r.left + 16 * d, r.top + ih * 0.8f, p);
            for (int i = 0; i < menuItems.size(); i++) {
                float iy = r.top + ih * (1.15f + i);
                if (i == menuSel) { p.setColor(theme); c.drawRoundRect(new RectF(r.left + 8 * d, iy, r.right - 8 * d, iy + ih), 6 * d, 6 * d, p); }
                p.setColor(Color.WHITE); p.setTextSize(rowH * 0.52f);
                c.drawText(menuItems.get(i), r.left + 18 * d, iy + ih * 0.66f, p);
            }
        }

        private void drawBox(Canvas c, int w, int h, String text) {
            p.setColor(0x99000000); c.drawRect(0, 0, w, h, p);
            String[] lines = text.split("\n");
            boolean bars = allTotal > 0;
            float mw = Math.min(w * 0.7f, 520 * d), lh = rowH * 0.8f, barBlock = lh * 1.6f;
            float mh = lh * (lines.length + 1) + (bars ? barBlock * 2 : 0);
            RectF r = new RectF(w / 2f - mw / 2, h / 2f - mh / 2, w / 2f + mw / 2, h / 2f + mh / 2);
            p.setColor(0xF0202838); c.drawRoundRect(r, 10 * d, 10 * d, p);
            p.setColor(Color.WHITE); p.setTextSize(rowH * 0.5f); p.setTextAlign(Paint.Align.CENTER);
            // title and file name on top, the "B stop" hint at the very bottom
            int last = lines.length - 1;
            for (int i = 0; i < lines.length; i++) {
                float y = r.top + lh * (1.1f + i) + (i == last && bars ? barBlock * 2 : 0);
                p.setAlpha(i == last ? 170 : 255);
                c.drawText(ellipsizeStart(lines[i], mw - 30 * d), w / 2f, y, p);
            }
            p.setAlpha(255);
            if (bars) {
                long fd = fileDone, ft = fileTotal, ad = Math.min(allDone, allTotal), at = allTotal;
                float bx = r.left + 20 * d, bw = mw - 40 * d;
                float y1 = r.top + lh * (lines.length - 1 + 0.6f);
                drawBar(c, bx, y1, bw, ft > 0 ? Math.min(1f, fd / (float) ft) : 0f,
                        "This file", ft > 0 ? bytes(fd) + " of " + bytes(ft) : bytes(fd));
                long el = android.os.SystemClock.uptimeMillis() - startMs;
                String time = clock(el);
                if (ad > 0 && el > 1500) {
                    long left = (long) (el * (double) (at - ad) / ad);
                    time += " · about " + clock(left) + " left · " + bytes(ad * 1000 / Math.max(1, el)) + "/s";
                }
                drawBar(c, bx, y1 + barBlock, bw, ad / (float) at, "Total", bytes(ad) + " of " + bytes(at) + " · " + time);
            }
            postInvalidateDelayed(150);
        }

        private void drawBar(Canvas c, float x, float y, float bw, float frac, String label, String info) {
            float bh = 10 * d;
            p.setTextSize(rowH * 0.4f); p.setColor(0xFFBBBBBB);
            p.setTextAlign(Paint.Align.LEFT); c.drawText(label + "  " + Math.round(frac * 100) + "%", x, y, p);
            p.setTextAlign(Paint.Align.RIGHT); c.drawText(info, x + bw, y, p);
            float top = y + 6 * d;
            p.setColor(0x44FFFFFF); c.drawRoundRect(new RectF(x, top, x + bw, top + bh), bh / 2, bh / 2, p);
            if (frac > 0) {
                p.setShader(new LinearGradient(x, 0, x + bw, 0, 0xFF6FB8FF, 0xFF7CF0A0, Shader.TileMode.CLAMP));
                c.drawRoundRect(new RectF(x, top, x + Math.max(bh, bw * frac), top + bh), bh / 2, bh / 2, p);
                p.setShader(null);
            }
            p.setTextAlign(Paint.Align.CENTER);
        }

        private String clock(long ms) { long s = ms / 1000; return s >= 3600 ? (s / 3600) + ":" + String.format(Locale.US, "%02d:%02d", s / 60 % 60, s % 60) : (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60); }

        private String ellipsizeStart(String s, float max) {
            if (p.measureText(s) <= max) return s;
            while (s.length() > 1 && p.measureText("…" + s) > max) s = s.substring(1);
            return "…" + s;
        }
    }

    private String pretty(File dir) {
        String a = dir.getAbsolutePath();
        for (Entry d : drives()) {
            if (d.f == null) continue;
            String r = d.f.getAbsolutePath();
            if (a.equals(r)) return d.name + "/";
            if (a.startsWith(r + "/")) return d.name + a.substring(r.length());
        }
        return a;
    }

    private static String free(File f) {
        try { return bytes(new StatFs(f.getAbsolutePath()).getAvailableBytes()); } catch (Exception e) { return "?"; }
    }

    static String bytes(long b) {
        if (b < 1024) return b + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = b; int i = -1;
        do { v /= 1024; i++; } while (v >= 1024 && i < u.length - 1);
        return String.format(Locale.US, v < 10 ? "%.1f %s" : "%.0f %s", v, u[i]);
    }
}
