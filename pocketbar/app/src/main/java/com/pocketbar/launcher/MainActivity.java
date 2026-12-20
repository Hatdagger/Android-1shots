package com.pocketbar.launcher;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.pocketbar.launcher.XmbView.Item;
import com.pocketbar.launcher.XmbView.Level;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final Set<String> AUDIO = new HashSet<>(Arrays.asList("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma", "mid", "midi", "amr", "3gp"));
    private static final Set<String> IMAGES = new HashSet<>(Arrays.asList("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif"));
    private static final Set<String> VIDEO = new HashSet<>(Arrays.asList("mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp", "ts", "mpg", "mpeg", "wmv", "flv"));
    private static final int REQ_WALLPAPER = 10, REQ_PERMS = 11, REQ_DELETE = 12;

    private XmbView xmb;
    private OskView osk;
    private PhotoView photo;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private final List<App> apps = new ArrayList<>();
    private WifiManager wifi;
    private AudioManager audio;

    static class App { String label, pkg, cls; Bitmap icon; }

    // ---- lifecycle ---------------------------------------------------------------------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("pocketbar", MODE_PRIVATE);
        wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        Sounds.on = prefs.getBoolean("sounds", true);
        MusicService.keepPlayingOverGames = prefs.getBoolean("musicOverGames", false);

        FrameLayout root = new FrameLayout(this);
        xmb = new XmbView(this);
        root.addView(xmb, new FrameLayout.LayoutParams(-1, -1));
        widgets = new Widgets(this, xmb);
        home = new HomeGrid(this, xmb, widgets, root);   // the portrait home screen, just above the waves
        xmb.widgetArea = home::place;
        xmb.onHomeChanged = home::sync;
        widgets.onChange = home::sync;
        np = new NowPlaying(this, xmb);
        np.visMode = prefs.getInt("visualizer", 0);
        np.micAllowed = Compat.granted(this, Manifest.permission.RECORD_AUDIO);
        np.onVisModeChanged = () -> prefs.edit().putInt("visualizer", np.visMode).apply();
        np.needsMicPermission = () -> Compat.request(this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
        photo = new PhotoView(this);
        root.addView(photo, new FrameLayout.LayoutParams(-1, -1));
        media = new MediaPanel(this);
        root.addView(media, new FrameLayout.LayoutParams(-1, -1));
        osk = new OskView(this);
        root.addView(osk, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);
        xmb.setFocusableInTouchMode(true);
        xmb.requestFocus();

        applyLook();
        // Playlists first: the Music tab reads them while the categories are built
        hero = Hero.get(this);
        hero.onChange = () -> xmb.refresh();
        if (Compat.granted(this, Manifest.permission.READ_EXTERNAL_STORAGE)) hero.refresh();
        buildCategories();
        xmb.cat = 4; // open on Games
        xmb.tabs = new XmbView.TabHandler() {   // portrait: the bottom tab bar
            @Override public boolean isPanel(int i) { return i >= 1 && i <= 4; }
            @Override public void open(int i) {
                if (i == 0) startSafe(new Intent(Settings.ACTION_SETTINGS));   // Settings: Android's own
                else if (i == 4) allApps();                                    // Games: the app drawer
                else if (i == 5) browser(null);                                // Internet: straight to the browser
                // Photos / Music / Videos: their top list is already storage devices + saved folders
            }
        };
        applyOrientation();
        xmb.onSwipeDown = this::swipeDown;
        xmb.homeSource = this::homeItems;
        xmb.home = homeItems();
        home.sync();
        xmb.onHomeLongPress = () -> {
            List<Object> m = new ArrayList<>(Arrays.asList(
                    "Add an app", (Runnable) () -> pickForHome("home"),
                    "Add a widget", (Runnable) widgets::pick,
                    "New folder", (Runnable) this::newHomeFolder));
            if (!home.hasClock()) { m.add("Add the clock"); m.add((Runnable) () -> home.setClock(true)); }
            if (!home.hasMusic()) { m.add("Add music controls"); m.add((Runnable) () -> home.setMusic(true)); }
            m.add("Screen: " + ORIENT_NAMES[prefs.getInt("orient", 0)]);
            m.add((Runnable) () -> { prefs.edit().putInt("orient", (prefs.getInt("orient", 0) + 1) % ORIENT_NAMES.length).apply(); applyOrientation(); });
            m.add("PocketBar settings"); m.add((Runnable) () -> xmb.showPanel(0));
            menu(m.toArray());
        };
        loadApps();

        MusicService.onChange = () -> ui.post(this::updateNowPlaying);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        registerReceiver(status, f);
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED); pf.addAction(Intent.ACTION_PACKAGE_REMOVED); pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
        IntentFilter mf = new IntentFilter();
        mf.addAction(Intent.ACTION_MEDIA_MOUNTED); mf.addAction(Intent.ACTION_MEDIA_UNMOUNTED); mf.addAction(Intent.ACTION_MEDIA_REMOVED);
        mf.addDataScheme("file");
        registerReceiver(mounts, mf);

        askPermissions();
        hideBars();
        watchMonitor();
    }

    private MediaPanel media;
    private NowPlaying np;
    private Widgets widgets;
    private HomeGrid home;

    @Override protected void onStart() { super.onStart(); widgets.start(); }
    @Override protected void onStop() { widgets.stop(); super.onStop(); }
    private boolean resumed;

    /** Hold Select: pop the media controls up, or put them away. A quick tap still plays/pauses. */
    private boolean selectDown, selectLong;
    private final Runnable selectHold = () -> {
        selectLong = true;
        if (LockCombo.chording()) return;           // part of L2+R2+Select+Start, not a hold
        if (np.isOpen()) return;                     // Now Playing already has the controls
        if (media.isOpen()) media.close(); else if (!photo.isOpen()) media.open(xmb.themeColor);
    };

    @Override protected void onPause() { LockCombo.reset(); resumed = false; ui.removeCallbacks(displayTick); undim(); getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); media.close(); np.pause(); stopHold(); stickDir = 0; stopVol(); super.onPause(); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        watchPads();
        poke();
        hideBars();
        xmb.refresh();
        updateNowPlaying();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(status); unregisterReceiver(packages); unregisterReceiver(mounts);
        stopVol();
        if (pads != null) ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(pads);
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean has) { if (has) { barsShown = false; hideBars(); } else stopVol(); }

    // ---- swipe down: Android's bars, then quick settings --------------------------------------

    private boolean barsShown;
    private final Runnable rehide = () -> { if (keepBars()) return; barsShown = false; hideBars(); };

    private void swipeDown() {
        if (!barsShown) {
            barsShown = true;
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            ui.removeCallbacks(rehide); ui.postDelayed(rehide, 5000);   // tuck them away again after a bit
        } else {
            ui.removeCallbacks(rehide);
            try {
                Object sb = getSystemService("statusbar");
                Class.forName("android.app.StatusBarManager").getMethod("expandSettingsPanel").invoke(sb);
            } catch (Exception e) { toast("Swipe down from the top-right corner for quick settings"); }
            ui.postDelayed(rehide, 5000);
        }
    }

    // ---- portrait home screen shortcuts -----------------------------------------------------
    // "home" holds app keys and "@Folder"; a folder's apps live in "hf_Folder".

    private List<Item> homeItems() {
        List<Item> out = new ArrayList<>();
        if (Dock.monitor(this) != null) out.add(monitorItem().key("monitor"));
        for (String k : list("home")) {
            if (k.startsWith("@")) {
                String name = k.substring(1);
                out.add(new Item(name).key("f:" + name).glyph(XmbView.G_FOLDER).a(() -> openHomeFolder(name)).opts(() -> menu(
                        "Open", (Runnable) () -> openHomeFolder(name),
                        "Add an app to it", (Runnable) () -> pickForHome("hf_" + name),
                        "Delete folder", (Runnable) () -> { List<String> h = list("home"); h.remove(k); saveList("home", h);
                            prefs.edit().remove("hf_" + name).apply(); })));
                continue;
            }
            App a = appByKey(k);
            if (a == null) continue;
            out.add(new Item(a.label).key("a:" + k).icon(a.icon).a(() -> launch(a)).opts(() -> menu(
                    "Start", (Runnable) () -> launch(a),
                    "Remove from home screen", (Runnable) () -> homeRemove(k),
                    "App info", (Runnable) () -> appInfo(a))));
        }
        return out;
    }

    /** HomeGrid: take a shortcut off the home screen. */
    void homeRemove(String k) { List<String> h = list("home"); h.remove(k); saveList("home", h); }

    /** HomeGrid: an app shortcut was dropped on a folder. */
    void homeIntoFolder(String k, String folder) {
        List<String> g = list("hf_" + folder);
        if (!g.contains(k)) { g.add(k); prefs.edit().putString("hf_" + folder, Compat.join("\n", g)).apply(); }
        homeRemove(k);
        toast("Moved into " + folder);
    }

    private App appByKey(String k) {
        App a = app(k);
        if (a != null) return a;
        String pkg = k.contains("/") ? k.substring(0, k.indexOf('/')) : k;
        for (App x : apps) if (x.pkg.equals(pkg)) return x;
        return null;
    }

    private void openHomeFolder(String name) {
        Level l = new Level(name, null);
        l.grid = true;
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            String pref = "hf_" + name;
            for (String k : list(pref)) {
                App a = appByKey(k);
                if (a == null) continue;
                out.add(new Item(a.label).icon(a.icon).a(() -> launch(a)).opts(() -> menu(
                        "Start", (Runnable) () -> launch(a),
                        "Remove from folder", (Runnable) () -> { List<String> g = list(pref); g.remove(k); saveList(pref, g); },
                        "App info", (Runnable) () -> appInfo(a))));
            }
            out.add(new Item("Add an app").glyph(XmbView.G_ADD).a(() -> pickForHome(pref)));
            return out;
        };
        l.items = l.rebuild.get();
        xmb.openPanel(4, l);
    }

    /** Pick an app to put on the home screen (pref "home") or into a home folder ("hf_Name"). */
    private void pickForHome(String pref) {
        List<Item> l = new ArrayList<>();
        for (App a : apps) {
            if (a.pkg.equals(getPackageName())) continue;
            String key = a.pkg + "/" + a.cls;
            l.add(new Item(a.label).icon(a.icon).a(() -> {
                List<String> g = list(pref);
                if (!g.contains(key)) { g.add(key); saveList(pref, g); }
                toast("Added " + a.label);
                if (pref.equals("home")) xmb.closePanel(); else xmb.back();
            }));
        }
        Level lv = new Level(pref.equals("home") ? "Add to home screen" : "Add to " + pref.substring(3), l);
        lv.grid = true;
        if (pref.equals("home")) xmb.openPanel(4, lv); else xmb.push(lv);
    }

    private void newHomeFolder() {
        osk.open("Folder name", "", false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (n.isEmpty()) return;
                List<String> h = list("home");
                if (h.contains("@" + n)) { toast("There's already a folder called " + n); return; }
                h.add("@" + n); saveList("home", h);
            }
            @Override public void onCancel() { }
        });
    }

    /** Portrait keeps Android's bars on screen unless turned off in settings. */
    private boolean keepBars() {
        return prefs.getBoolean("portraitBars", true)
                && getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        barsShown = false; hideBars();
    }

    private void hideBars() {
        if (Compat.SDK < 19) { barsShown = keepBars(); Compat.hideBars(getWindow().getDecorView()); return; }
        if (keepBars()) {
            barsShown = true;
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            return;
        }
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        for (String p : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.ACCESS_FINE_LOCATION})
            if (!Compat.granted(this, p)) need.add(p);
        if (!need.isEmpty()) Compat.request(this, need.toArray(new String[0]), REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (np != null) np.micAllowed = Compat.granted(this, Manifest.permission.RECORD_AUDIO);
        if (hero != null && !hero.scanned && Compat.granted(this, Manifest.permission.READ_EXTERNAL_STORAGE)) hero.refresh();
        xmb.refresh();
    }

    private final BroadcastReceiver status = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String act = i.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(act) || Intent.ACTION_SCREEN_ON.equals(act)) { screenChanged(Intent.ACTION_SCREEN_ON.equals(act)); return; }
            if (Intent.ACTION_BATTERY_CHANGED.equals(act)) {
                int lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                xmb.battery = lvl < 0 ? -1 : lvl * 100 / Math.max(1, sc);
                int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
                xmb.charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            xmb.invalidate();
        }
    };

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { loadApps(); }
    };

    // ---- input -------------------------------------------------------------------------

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (poke()) return true;            // first touch on a dimmed screen just wakes it up
        return super.dispatchTouchEvent(e);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Keys.drop(e, osk != null && osk.isOpen())) return true;
        int code = e.getKeyCode();
        LockCombo.feed(this, e);                     // L2 + R2 + Select + Start: lock the device
        boolean chord = e.getAction() == KeyEvent.ACTION_UP && LockCombo.wasChord(code);
        if (e.getAction() == KeyEvent.ACTION_DOWN && poke() && code != KeyEvent.KEYCODE_BUTTON_SELECT) { LockCombo.skip(code); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE
                || code == KeyEvent.KEYCODE_POWER) return super.dispatchKeyEvent(e);
        if (osk.isOpen()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) return osk.key(code, e);
            if (e.getAction() == KeyEvent.ACTION_UP) return osk.keyUp(code);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                selectDown = true; selectLong = false; ui.postDelayed(selectHold, 500);
            } else if (e.getAction() == KeyEvent.ACTION_UP && selectDown) {
                selectDown = false; ui.removeCallbacks(selectHold);
                if (!selectLong && !chord) {
                    if (np.isOpen()) np.key(code);
                    else if (media.isOpen()) media.key(code);
                    else if (MusicService.instance != null) MusicService.instance.toggle();
                }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2 || code == KeyEvent.KEYCODE_BUTTON_START) {
            // these act when let go, and only if pressed on their own (not as part of the lock combo)
            if (e.getAction() != KeyEvent.ACTION_UP || chord) return true;
            e = KeyEvent.changeAction(e, KeyEvent.ACTION_DOWN);
        }
        int dir = code == KeyEvent.KEYCODE_DPAD_UP ? 1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 2
                : code == KeyEvent.KEYCODE_DPAD_LEFT ? 3 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 4 : 0;
        if (dir != 0) {                              // our own repeat: normal speed first, then faster
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) startHold(dir);
            else if (e.getAction() == KeyEvent.ACTION_UP && holdDir == dir) stopHold();
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (np.isOpen()) { np.key(code); return true; }
        if (media.isOpen()) { media.key(code); return true; }
        if (photo.isOpen()) { photo.key(code); return true; }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: xmb.up(); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: xmb.down(); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: xmb.left(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: xmb.right(); break;
            case KeyEvent.KEYCODE_BUTTON_X: xmb.x(); break;
            case KeyEvent.KEYCODE_BUTTON_L1: xmb.move(-5); break;
            case KeyEvent.KEYCODE_BUTTON_R1: xmb.move(5); break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: xmb.a(); break;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE: if (!home.back()) xmb.back(); break;
            case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MENU: xmb.options(); break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (MusicService.instance != null) MusicService.instance.toggle(); break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_BUTTON_R2: if (MusicService.instance != null) MusicService.instance.next(); break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_BUTTON_L2: if (MusicService.instance != null) MusicService.instance.prev(); break;
            default: return super.dispatchKeyEvent(e);
        }
        return true;
    }

    // Holding a direction (D-pad, hat or left stick): one step, a pause, then repeats that speed up the longer it's held.
    private int stickDir = 0, holdDir = 0, holdSteps;
    private final Runnable holdRepeat = new Runnable() {
        @Override public void run() {
            if (holdDir == 0) return;
            stickStep(holdDir);
            holdSteps++;
            // ~6 steps a second at first, easing to ~25 a second after a couple of seconds
            long delay = holdSteps < 4 ? 160 : holdSteps < 10 ? 110 : holdSteps < 20 ? 70 : 40;
            ui.postDelayed(this, delay);
        }
    };

    private void startHold(int d) {
        ui.removeCallbacks(holdRepeat);
        holdDir = d; holdSteps = 0;
        stickStep(d);
        ui.postDelayed(holdRepeat, 380);
    }

    private void stopHold() { holdDir = 0; ui.removeCallbacks(holdRepeat); }

    private void stickStep(int d) {
        if (np.isOpen()) { np.key(d == 1 ? KeyEvent.KEYCODE_DPAD_UP : d == 2 ? KeyEvent.KEYCODE_DPAD_DOWN : d == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT); return; }
        if (media.isOpen()) { if (d == 3 || d == 4) media.key(d == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT); return; }
        if (osk.isOpen()) { osk.key(d == 1 ? KeyEvent.KEYCODE_DPAD_UP : d == 2 ? KeyEvent.KEYCODE_DPAD_DOWN : d == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT, null); return; }
        if (photo.isOpen()) { photo.key(d == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT); return; }
        if (d == 1) xmb.up(); else if (d == 2) xmb.down(); else if (d == 3) xmb.left(); else xmb.right();
    }

    // Right stick up/down changes the volume, but only while the launcher is on screen. The repeat
    // stops when the launcher is left, loses focus, or the controller goes away, and never runs
    // longer than a few seconds on its own, so nothing can keep turning the volume up in the background.
    private int volDir, volDevice = -1;
    private long volSince;
    private final Runnable volRepeat = new Runnable() { @Override public void run() {
        if (volDir == 0) return;
        if (!resumed || !hasWindowFocus() || InputDevice.getDevice(volDevice) == null
                || android.os.SystemClock.uptimeMillis() - volSince > 4000) { stopVol(); return; }
        volStep(); ui.postDelayed(this, 150);
    } };
    private void volStep() {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                volDir > 0 ? android.media.AudioManager.ADJUST_RAISE : android.media.AudioManager.ADJUST_LOWER,
                android.media.AudioManager.FLAG_SHOW_UI);
    }
    private void stopVol() { volDir = 0; volDevice = -1; ui.removeCallbacks(volRepeat); }

    /** Notice controllers being unplugged or changed, so nothing stays "held" from one that's gone. */
    private android.hardware.input.InputManager.InputDeviceListener pads;
    private void watchPads() {
        if (pads != null) return;
        pads = new android.hardware.input.InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) { Pads.forget(id); }
            @Override public void onInputDeviceChanged(int id) { Pads.forget(id); }
            @Override public void onInputDeviceRemoved(int id) {
                Pads.forget(id);
                if (id == volDevice) stopVol();
                if (stickDir != 0) { stickDir = 0; stopHold(); }
            }
        };
        ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(pads, ui);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            if (Math.abs(e.getAxisValue(MotionEvent.AXIS_X)) > 0.3f || Math.abs(e.getAxisValue(MotionEvent.AXIS_Y)) > 0.3f
                    || e.getAxisValue(MotionEvent.AXIS_HAT_X) != 0 || e.getAxisValue(MotionEvent.AXIS_HAT_Y) != 0
                    || Math.abs(Pads.rx(e)) > 0.3f || Math.abs(Pads.ry(e)) > 0.3f) poke();
            // right stick up/down: volume (triggers that report on the same axes are ignored, see Pads)
            float ry = Pads.ry(e);
            int vd = !resumed ? 0 : ry < -0.6f ? 1 : ry > 0.6f ? -1 : 0;
            if (vd != volDir) {
                stopVol();
                if (vd != 0) {
                    volDir = vd; volDevice = e.getDeviceId(); volSince = android.os.SystemClock.uptimeMillis();
                    volStep(); ui.postDelayed(volRepeat, 400);
                }
            }
            // the D-pad often arrives as hat axes rather than key presses; the left stick as X/Y
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float x = Math.abs(hx) > 0.5f ? hx : e.getAxisValue(MotionEvent.AXIS_X);
            float y = Math.abs(hy) > 0.5f ? hy : e.getAxisValue(MotionEvent.AXIS_Y);
            int d = 0;
            if (Math.abs(x) > 0.6f || Math.abs(y) > 0.6f) d = Math.abs(y) > Math.abs(x) ? (y < 0 ? 1 : 2) : (x < 0 ? 3 : 4);
            if (d != stickDir) {
                stickDir = d;
                if (d != 0) startHold(d); else stopHold();
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    // ---- categories ----------------------------------------------------------------------

    /** SD card inserted / removed: rebuild Photos, Music and Videos. */
    private final BroadcastReceiver mounts = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { ui.postDelayed(() -> xmb.refresh(), 500); }
    };

    private void buildCategories() {
        xmb.cats.clear();
        xmb.cats.add(new XmbView.Category("Settings", XmbView.G_SETTINGS, dynamic("Settings", this::settingsItems)));
        xmb.cats.add(new XmbView.Category("Photos", XmbView.G_PHOTOS, dynamic("Photos", () -> mediaItems(IMAGES, this::openPhoto))));
        xmb.cats.add(new XmbView.Category("Music", XmbView.G_MUSIC, dynamic("Music", this::musicItems)));
        xmb.cats.add(new XmbView.Category("Videos", XmbView.G_VIDEOS, dynamic("Videos", () -> mediaItems(VIDEO, this::openVideo))));
        xmb.cats.add(new XmbView.Category("Apps", XmbView.G_GAMES, dynamic("Apps", this::gameItems)));
        // The built-in browser needs Android 5.0+; older devices (e.g. Nexus 7 on 4.1) just don't get the tab.
        if (Compat.hasBrowser())
            xmb.cats.add(new XmbView.Category("Internet", XmbView.G_INTERNET, dynamic("Internet", this::internetItems)));
    }

    private Level dynamic(String title, Supplier<List<Item>> f) {
        Level l = new Level(title, f.get());
        l.rebuild = f;
        return l;
    }

    void menu(Object... labelsAndActions) {
        List<String> l = new ArrayList<>(); List<Runnable> a = new ArrayList<>();
        for (int i = 0; i + 1 < labelsAndActions.length; i += 2) { l.add((String) labelsAndActions[i]); a.add((Runnable) labelsAndActions[i + 1]); }
        xmb.openMenu(l, a);
    }

    // ---- Monitor (USB-C / dock): Mirror, Extend, External only --------------------------------

    private Item monitorItem() {
        return new Item("Monitor").glyph(XmbView.G_FOLDER)
                .sub(() -> Dock.monitor(this) == null ? "Not connected · Mirror, Extend or External only when one is plugged in"
                        : "Connected · " + Dock.name(Dock.mode(this)))
                .a(() -> subMenu("Monitor", this::monitorItems));
    }

    private List<Item> monitorItems() {
        List<Item> out = new ArrayList<>();
        boolean connected = Dock.monitor(this) != null;
        String now = Dock.mode(this);
        String[][] modes = {
                {Dock.MIRROR, "The monitor shows the tablet screen"},
                {Dock.EXTEND, "ClassicDesk on the monitor, PocketBar stays on the tablet"},
                {Dock.ONLY, "ClassicDesk on the monitor, tablet screen off"}};
        for (String[] m : modes) {
            out.add(new Item(Dock.name(m[0])).glyph(XmbView.G_TOGGLE)
                    .sub(() -> (Dock.mode(this).equals(m[0]) ? "● Now · " : "") + m[1])
                    .a(() -> {
                        if (Dock.monitor(this) == null) { toast("Plug in a monitor first"); return; }
                        if (Dock.ONLY.equals(m[0]) && Privileged.how() == null && Privileged.shizukuRunning()) {
                            // ask once; the screen goes fully off as soon as it's allowed
                            Privileged.askShizuku(() -> ui.post(() -> Dock.panel(this, false)));
                        }
                        Dock.apply(this, m[0]);
                        ui.postDelayed(xmb::refresh, 500);
                    }));
        }
        if (!connected) out.add(0, new Item("No monitor connected").glyph(XmbView.G_SETTINGS)
                .sub("Plug one into the USB-C port or dock; PocketBar asks what to do"));
        out.add(new Item("Turning the tablet screen off").glyph(XmbView.G_SETTINGS).sub(Dock::offMethod).a(() -> {
            if (Privileged.how() != null) { toast("Ready: " + Privileged.how()); return; }
            if (Privileged.shizukuRunning()) { Privileged.askShizuku(() -> ui.post(xmb::refresh)); return; }
            Intent shizuku = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (shizuku != null) { startSafe(shizuku); toast("Start Shizuku, then come back"); return; }
            startSafe(new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")));
        }));
        out.add(new Item("Mouse pointer on the monitor").glyph(XmbView.G_TOGGLE)
                .sub(() -> (Dock.forceDesktop(this) ? "On" : "Off")
                        + " · Android's desktop mode for monitors. Only needed if the pointer stays on the tablet. Restart after")
                .a(() -> Dock.setForceDesktop(this, !Dock.forceDesktop(this), xmb::refresh)));
        return out;
    }

    /** A monitor was plugged in: ask how to use it. */
    private void monitorPopup() {
        menu("Monitor: Mirror (show the tablet)", (Runnable) () -> Dock.apply(this, Dock.MIRROR),
                "Monitor: Extend (ClassicDesk on the monitor)", (Runnable) () -> Dock.apply(this, Dock.EXTEND),
                "Monitor: External only (tablet screen off)", (Runnable) () -> {
                    if (Privileged.how() == null && Privileged.shizukuRunning())
                        Privileged.askShizuku(() -> ui.post(() -> Dock.panel(this, false)));
                    Dock.apply(this, Dock.ONLY);
                });
    }

    private void watchMonitor() {
        if (!Dock.supported()) return;
        android.hardware.display.DisplayManager dm = (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
        dm.registerDisplayListener(new android.hardware.display.DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {
                ui.postDelayed(() -> {
                    xmb.refresh();
                    if (resumed && !Dock.active(MainActivity.this) && Dock.monitor(MainActivity.this) != null) monitorPopup();
                }, 1200);
            }
            @Override public void onDisplayRemoved(int id) { ui.postDelayed(xmb::refresh, 1600); }
            @Override public void onDisplayChanged(int id) { }
        }, ui);
    }

    /** Opens Android's own cast / wireless display screen (apps can't start mirroring by themselves). */
    private void castScreen() {
        String[] screens = {"android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS", "android.settings.WFD_SETTINGS"};
        for (String a : screens) {
            Intent i = new Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) != null) {
                try { startActivity(i); return; } catch (Exception ignored) { }
            }
        }
        // no built-in cast screen: offer Google Home, which can mirror to Chromecasts
        Intent home = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.chromecast.app");
        if (home != null) { startSafe(home); toast("Tap your TV, then Cast my screen"); return; }
        toast("This Retroid has no screen mirroring built in. Install Google Home to cast to a Chromecast.");
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void startSafe(Intent i) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { toast("This device doesn't have that screen"); }
    }

    // ---- Games ---------------------------------------------------------------------------

    private List<String> games() {
        String s = prefs.getString("games", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }

    private void saveGames(List<String> g) { prefs.edit().putString("games", Compat.join("\n", g)).apply(); xmb.refresh(); }

    private App app(String key) {
        for (App a : apps) if ((a.pkg + "/" + a.cls).equals(key)) return a;
        return null;
    }

    // A Games list holds app keys ("pkg/cls") and folders ("@Name"); a folder's games live in pref "gf_Name".
    private List<String> list(String pref) {
        String s = prefs.getString(pref, "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }
    private void saveList(String pref, List<String> g) { prefs.edit().putString(pref, Compat.join("\n", g)).apply(); xmb.refresh(); }
    private static String folderPref(String name) { return "gf_" + name; }
    private List<String> folderNames() {
        List<String> f = new ArrayList<>();
        for (String k : games()) if (k.startsWith("@")) f.add(k.substring(1));
        return f;
    }

    /** Resolves a saved key to an installed app, following renamed start screens. Fixes the key in place. */
    private App resolve(List<String> g, int gi, boolean[] fixed) {
        String k0 = g.get(gi);
        App a = app(k0);
        if (a != null) return a;
        String pkg = k0.contains("/") ? k0.substring(0, k0.indexOf('/')) : k0;
        for (App x : apps) if (x.pkg.equals(pkg)) { a = x; break; }
        if (a == null) return null;               // not installed right now (or mid-update): kept, just hidden
        String nk = a.pkg + "/" + a.cls;
        if (g.contains(nk)) return null;
        g.set(gi, nk); fixed[0] = true;
        return a;
    }

    private List<Item> gameItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("File Manager").sub("Two-pane file browser: copy, move, zip").glyph(XmbView.G_FOLDER)
                .a(() -> startSafe(new Intent(this, FilesActivity.class))));
        if (Compat.hasRecents())   // needs Usage access, which only exists from Android 5.0
            out.add(new Item("Running apps").sub("A opens · X closes · B backs out").glyph(XmbView.G_GAMES).a(this::runningApps));
        List<String> g = games();
        boolean[] fixed = {false};
        for (int gi = 0; gi < g.size(); gi++) {
            String k = g.get(gi);
            if (k.startsWith("@")) {
                final String name = k.substring(1);
                out.add(new Item(name).glyph(XmbView.G_FOLDER)
                        .sub(() -> { int n = list(folderPref(name)).size(); return n == 1 ? "1 game" : n + " games"; })
                        .a(() -> openFolder(name)).opts(() -> menu(
                        "Open", (Runnable) () -> openFolder(name),
                        "Rename", (Runnable) () -> renameFolder(name),
                        "Move up", (Runnable) () -> moveGame(k, -1),
                        "Move down", (Runnable) () -> moveGame(k, 1),
                        "Delete folder (games stay)", (Runnable) () -> deleteFolder(name))));
                continue;
            }
            App a = resolve(g, gi, fixed);
            if (a == null) continue;
            final App app = a; final String key = a.pkg + "/" + a.cls;
            out.add(new Item(app.label).icon(app.icon).a(() -> launch(app)).opts(() -> menu(
                    "Start", (Runnable) () -> launch(app),
                    "Move to folder", (Runnable) () -> pickFolder(key, "games"),
                    "Move up", (Runnable) () -> moveGame(key, -1),
                    "Move down", (Runnable) () -> moveGame(key, 1),
                    "Remove from Games", (Runnable) () -> { List<String> n = games(); n.remove(key); saveGames(n); },
                    "App info", (Runnable) () -> appInfo(app))));
        }
        if (fixed[0]) prefs.edit().putString("games", Compat.join("\n", g)).apply();
        out.add(new Item("Add a game").sub("Pick any app or emulator to show here").glyph(XmbView.G_ADD).a(() -> pickGame(null)));
        out.add(new Item("New folder").sub("Group games together").glyph(XmbView.G_ADD).a(() -> newFolder(null)));
        out.add(new Item("All apps").sub(apps.size() + " apps").glyph(XmbView.G_FOLDER).a(this::allApps));
        return out;
    }

    private List<Item> folderItems(String name) {
        String pref = folderPref(name);
        List<Item> out = new ArrayList<>();
        List<String> g = list(pref);
        boolean[] fixed = {false};
        for (int gi = 0; gi < g.size(); gi++) {
            App a = resolve(g, gi, fixed);
            if (a == null) continue;
            final App app = a; final String key = a.pkg + "/" + a.cls;
            out.add(new Item(app.label).icon(app.icon).a(() -> launch(app)).opts(() -> menu(
                    "Start", (Runnable) () -> launch(app),
                    "Move up", (Runnable) () -> moveIn(pref, key, -1),
                    "Move down", (Runnable) () -> moveIn(pref, key, 1),
                    "Move to another folder", (Runnable) () -> pickFolder(key, pref),
                    "Take out of folder", (Runnable) () -> takeOut(key, pref),
                    "Remove from Games", (Runnable) () -> { List<String> n = list(pref); n.remove(key); saveList(pref, n); },
                    "App info", (Runnable) () -> appInfo(app))));
        }
        if (fixed[0]) prefs.edit().putString(pref, Compat.join("\n", g)).apply();
        out.add(new Item("Add a game").sub("Put another game in " + name).glyph(XmbView.G_ADD).a(() -> pickGame(name)));
        return out;
    }

    private void openFolder(String name) {
        Level l = new Level(name, folderItems(name));
        l.rebuild = () -> folderItems(name);
        xmb.push(l);
    }

    /** Every game already on the Games bar or in a folder. */
    private List<String> allGameKeys() {
        List<String> all = new ArrayList<>();
        for (String k : games()) if (k.startsWith("@")) all.addAll(list(folderPref(k.substring(1)))); else all.add(k);
        return all;
    }

    private void newFolder(String moveKey) { newFolder(moveKey, "games"); }
    private void newFolder(String moveKey, String fromPref) {
        osk.open("Folder name", "", false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (n.isEmpty()) return;
                if (folderNames().contains(n)) { toast("There's already a folder called " + n); return; }
                List<String> g = games(); g.add("@" + n); saveGames(g);
                if (moveKey != null) moveToFolder(moveKey, fromPref, n);
                toast("Made folder " + n);
            }
            @Override public void onCancel() { }
        });
    }

    private void pickFolder(String key, String fromPref) {
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        for (String f : folderNames()) {
            if (folderPref(f).equals(fromPref)) continue;
            names.add(f); acts.add(() -> moveToFolder(key, fromPref, f));
        }
        names.add("New folder…"); acts.add(() -> newFolder(key, fromPref));
        xmb.openMenu(names, acts);
    }

    private void moveToFolder(String key, String fromPref, String folder) {
        List<String> from = fromPref.equals("games") ? games() : list(fromPref);
        from.remove(key); saveList(fromPref, from);
        List<String> to = list(folderPref(folder));
        if (!to.contains(key)) to.add(key);
        saveList(folderPref(folder), to);
        toast("Moved to " + folder);
    }

    private void takeOut(String key, String pref) {
        List<String> f = list(pref); f.remove(key); saveList(pref, f);
        List<String> g = games(); if (!g.contains(key)) g.add(key); saveGames(g);
    }

    private void renameFolder(String name) {
        osk.open("Rename folder", name, false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (n.isEmpty() || n.equals(name)) return;
                if (folderNames().contains(n)) { toast("There's already a folder called " + n); return; }
                List<String> g = games(); int i = g.indexOf("@" + name);
                if (i >= 0) g.set(i, "@" + n);
                prefs.edit().putString(folderPref(n), prefs.getString(folderPref(name), "")).remove(folderPref(name)).apply();
                saveGames(g);
            }
            @Override public void onCancel() { }
        });
    }

    private void deleteFolder(String name) {
        List<String> g = games(); int i = g.indexOf("@" + name);
        if (i < 0) return;
        g.remove(i);
        List<String> inside = list(folderPref(name));
        for (String k : inside) if (!g.contains(k)) g.add(i++, k);
        prefs.edit().remove(folderPref(name)).apply();
        saveGames(g);
        toast("Folder removed, its games are back on the list");
    }

    private void moveIn(String pref, String key, int d) {
        List<String> g = list(pref); int i = g.indexOf(key), j = i + d;
        if (i < 0 || j < 0 || j >= g.size()) return;
        Collections.swap(g, i, j); saveList(pref, g);
        xmb.level().sel = j; xmb.invalidate();
    }

    private void moveGame(String key, int d) {
        List<String> g = games(); int i = g.indexOf(key), j = i + d;
        if (i < 0 || j < 0 || j >= g.size()) return;
        Collections.swap(g, i, j); saveGames(g);
        xmb.level().sel = j; xmb.invalidate();
    }

    private void pickGame(String folder) {
        List<Item> l = new ArrayList<>();
        List<String> have = allGameKeys();
        String pref = folder == null ? "games" : folderPref(folder);
        for (App a : apps) {
            String key = a.pkg + "/" + a.cls;
            if (have.contains(key) || a.pkg.equals(getPackageName())) continue;
            l.add(new Item(a.label).icon(a.icon).sub(folder == null ? "A: add to Games" : "A: add to " + folder).a(() -> {
                List<String> g = list(pref); g.add(key); saveList(pref, g);
                toast(a.label + " added to " + (folder == null ? "Games" : folder));
                xmb.back();
            }));
        }
        xmb.push(new Level("Add a game", l));
    }

    // ---- Running apps --------------------------------------------------------------------------
    // Android doesn't tell launchers which apps are open, so this uses Usage access: every app opened
    // since the device started, newest first, minus the ones closed from here (until they're opened again).

    private final Map<String, Long> closedAt = new HashMap<>();

    private boolean hasUsageAccess() {
        android.app.AppOpsManager ops = (android.app.AppOpsManager) getSystemService(APP_OPS_SERVICE);
        int m = android.os.Build.VERSION.SDK_INT >= 29
                ? ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName())
                : ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName());
        return m == android.app.AppOpsManager.MODE_ALLOWED;
    }

    private void runningApps() {
        if (!hasUsageAccess()) {
            menu("PocketBar needs Usage access to see which apps are open. Turn it on for PocketBar, then come back.", (Runnable) null,
                    "Open Usage access", (Runnable) () -> startSafe(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)),
                    "Not now", (Runnable) null);
            return;
        }
        Level l = new Level("Running apps", runningItems());
        l.rebuild = this::runningItems;
        xmb.push(l);
    }

    private List<Item> runningItems() {
        List<Item> out = new ArrayList<>();
        android.app.usage.UsageStatsManager um = (android.app.usage.UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        long now = System.currentTimeMillis(), boot = now - android.os.SystemClock.elapsedRealtime();
        Map<String, Long> last = new HashMap<>();
        try {
            android.app.usage.UsageEvents ev = um.queryEvents(boot, now);
            android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == 1) last.put(e.getPackageName(), e.getTimeStamp());   // ACTIVITY_RESUMED (MOVE_TO_FOREGROUND before Android 10)
            }
        } catch (Exception ignored) { }
        List<String> pkgs = new ArrayList<>(last.keySet());
        Collections.sort(pkgs, (a, b) -> last.get(b).compareTo(last.get(a)));
        String home = getPackageName();
        for (String pkg : pkgs) {
            if (pkg.equals(home)) continue;
            Long c = closedAt.get(pkg);
            if (c != null && c >= last.get(pkg)) continue;           // closed here and not opened since
            App a = null;
            for (App x : apps) if (x.pkg.equals(pkg)) { a = x; break; }
            if (a == null) continue;                                  // not a launchable app (system UI and the like)
            final App app = a;
            out.add(new Item(app.label).icon(app.icon).sub(agoText(now - last.get(pkg)))
                    .a(() -> launch(app))
                    .x(() -> closeApp(app))
                    .opts(() -> menu("Open", (Runnable) () -> launch(app),
                            "Close", (Runnable) () -> closeApp(app),
                            "App info (Force stop)", (Runnable) () -> appInfo(app))));
        }
        if (out.isEmpty()) out.add(new Item("Nothing else is open").glyph(XmbView.G_GAMES).sub("Apps you open show up here"));
        return out;
    }

    private static String agoText(long ms) {
        long m = ms / 60000;
        if (m < 1) return "Used just now";
        if (m < 60) return "Used " + m + " min ago";
        long h = m / 60;
        return "Used " + h + (h == 1 ? " hour ago" : " hours ago");
    }

    private void closeApp(App a) {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        try { am.killBackgroundProcesses(a.pkg); } catch (Exception ignored) { }
        closedAt.put(a.pkg, System.currentTimeMillis());
        int sel = xmb.level().sel;
        xmb.refresh();
        xmb.level().sel = Math.max(0, Math.min(sel, xmb.level().items.size() - 1));
        xmb.invalidate();
        toast("Closed " + a.label);
    }

    private void allApps() {
        List<Item> l = new ArrayList<>();
        for (App a : apps) {
            if (a.pkg.equals(getPackageName())) continue;
            String key = a.pkg + "/" + a.cls;
            l.add(new Item(a.label).icon(a.icon).a(() -> launch(a)).opts(() -> menu(
                    "Start", (Runnable) () -> launch(a),
                    "Add to Games", (Runnable) () -> { List<String> g = games(); if (!allGameKeys().contains(key)) { g.add(key); saveGames(g); toast("Added to Games"); } },
                    "App info", (Runnable) () -> appInfo(a),
                    "Uninstall", (Runnable) () -> startSafe(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))))));
        }
        Level al = new Level("All apps", l);
        al.grid = true;                 // shown as an icon grid in portrait
        xmb.push(al);
    }

    private void launch(App a) {
        startSafe(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(a.pkg, a.cls)).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
    }

    private void appInfo(App a) { startSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))); }

    private void loadApps() {
        bg.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ResolveInfo> ri = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            List<App> list = new ArrayList<>();
            int sz = (int) (72 * getResources().getDisplayMetrics().density);
            for (ResolveInfo r : ri) {
                App a = new App();
                a.label = String.valueOf(r.loadLabel(pm));
                a.pkg = r.activityInfo.packageName; a.cls = r.activityInfo.name;
                try { a.icon = toBitmap(r.loadIcon(pm), sz); } catch (Exception ignored) { }
                list.add(a);
            }
            Collections.sort(list, (x, y) -> x.label.compareToIgnoreCase(y.label));
            ui.post(() -> { apps.clear(); apps.addAll(list); xmb.refresh(); });
        });
    }

    static Bitmap toBitmap(Drawable d, int sz) {
        Bitmap b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, sz, sz); d.draw(c);
        return b;
    }

    // ---- folders (Photos, Music, Videos) ----------------------------------------------------

    interface FileOpen { void open(List<File> filesInFolder, int index); }

    /** Just the storage devices: internal storage and any SD card or USB drive. */
    private List<Item> storageRoots(Set<String> exts, FileOpen open) {
        List<Item> out = new ArrayList<>();
        Map<String, File> roots = new LinkedHashMap<>();
        roots.put("Internal storage", Environment.getExternalStorageDirectory());
        for (File sdcard : removableRoots()) roots.put("SD card (" + sdcard.getName() + ")", sdcard);
        for (Map.Entry<String, File> e : roots.entrySet()) {
            File f = e.getValue();
            out.add(new Item(e.getKey()).sub("Browse · Y on anything adds it to a folder").glyph(XmbView.G_FOLDER).a(() -> browse(e.getKey(), f, exts, open)));
        }
        return out;
    }

    // ---- your own folders in Photos, Music and Videos (like Games folders) ------------------
    // Pref "mf_<kind>" lists folder names; "mi_<kind>_<name>" lists the paths (files or folders) put in it.

    private static String kind(Set<String> exts) { return exts == IMAGES ? "photos" : exts == AUDIO ? "music" : "videos"; }
    private static String mfPref(Set<String> exts) { return "mf_" + kind(exts); }
    private static String miPref(Set<String> exts, String name) { return "mi_" + kind(exts) + "_" + name; }

    private List<Item> mediaItems(Set<String> exts, FileOpen open) {
        List<Item> out = new ArrayList<>();
        List<String> names = list(mfPref(exts));
        for (String name : names) {
            out.add(new Item(name).glyph(XmbView.G_FOLDER)
                    .sub(() -> { int n = list(miPref(exts, name)).size(); return n == 1 ? "1 item" : n + " items"; })
                    .a(() -> openMediaFolder(name, exts, open)).opts(() -> menu(
                    "Open", (Runnable) () -> openMediaFolder(name, exts, open),
                    "Rename", (Runnable) () -> renameMediaFolder(name, exts),
                    "Move up", (Runnable) () -> moveIn(mfPref(exts), name, -1),
                    "Move down", (Runnable) () -> moveIn(mfPref(exts), name, 1),
                    "Delete folder (files stay)", (Runnable) () -> deleteMediaFolder(name, exts))));
        }
        out.addAll(storageRoots(exts, open));
        return out;
    }

    private List<Item> mediaFolderItems(String name, Set<String> exts, FileOpen open) {
        String pref = miPref(exts, name);
        List<Item> out = new ArrayList<>();
        List<String> paths = list(pref);
        List<File> files = new ArrayList<>();
        for (String p : paths) { File f = new File(p); if (f.isFile()) files.add(f); }
        if (exts == AUDIO && !paths.isEmpty()) {
            out.add(new Item("Play this folder").glyph(XmbView.G_MUSIC).a(() -> playMusic(collectAll(paths, exts), 0, false)));
            out.add(new Item("Shuffle this folder").glyph(XmbView.G_MUSIC).a(() -> playMusic(collectAll(paths, exts), 0, true)));
        }
        for (String p : paths) {
            File f = new File(p);
            Item it;
            if (f.isDirectory()) it = new Item(f.getName()).glyph(XmbView.G_FOLDER).sub(p).a(() -> browse(f.getName(), f, exts, open));
            else if (f.isFile()) {
                int idx = files.indexOf(f);
                it = new Item(exts == IMAGES ? f.getName() : stripExt(f.getName()))
                        .glyph(exts == AUDIO ? XmbView.G_MUSIC : exts == VIDEO ? XmbView.G_VIDEOS : XmbView.G_PHOTOS)
                        .sub(sizeText(f.length())).a(() -> open.open(files, idx));
            } else it = new Item(f.getName()).glyph(XmbView.G_FOLDER).sub("Not found (SD card out?)");
            if (exts == AUDIO) { it.opts(() -> menu(
                    "Add to playlist", (Runnable) () -> pickPlaylist(f.isDirectory() ? collect(f, exts) : Collections.singletonList(f)),
                    "Move up", (Runnable) () -> moveIn(pref, p, -1),
                    "Move down", (Runnable) () -> moveIn(pref, p, 1),
                    "Move to another folder", (Runnable) () -> pickMediaFolder(p, exts, name),
                    "Take out of " + name, (Runnable) () -> { List<String> n = list(pref); n.remove(p); saveList(pref, n); })); }
            else it.opts(() -> menu(
                    "Move up", (Runnable) () -> moveIn(pref, p, -1),
                    "Move down", (Runnable) () -> moveIn(pref, p, 1),
                    "Move to another folder", (Runnable) () -> pickMediaFolder(p, exts, name),
                    "Take out of " + name, (Runnable) () -> { List<String> n = list(pref); n.remove(p); saveList(pref, n); }));
            out.add(it);
        }
        if (paths.isEmpty()) out.add(new Item("Empty").sub("Browse a storage device and press Y on a file or folder to add it here").glyph(XmbView.G_FOLDER));
        return out;
    }

    private List<File> collectAll(List<String> paths, Set<String> exts) {
        List<File> out = new ArrayList<>();
        for (String p : paths) {
            File f = new File(p);
            if (f.isDirectory()) out.addAll(collect(f, exts)); else if (f.isFile()) out.add(f);
        }
        return out;
    }

    private void openMediaFolder(String name, Set<String> exts, FileOpen open) {
        Level l = new Level(name, mediaFolderItems(name, exts, open));
        l.rebuild = () -> mediaFolderItems(name, exts, open);
        xmb.push(l);
    }

    /** Y → "Add to folder": pick one of your folders or make a new one. fromFolder is set when moving between folders. */
    private void pickMediaFolder(String path, Set<String> exts, String fromFolder) {
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        for (String f : list(mfPref(exts))) {
            if (f.equals(fromFolder)) continue;
            names.add(f); acts.add(() -> addToMediaFolder(path, exts, f, fromFolder));
        }
        names.add("New folder…"); acts.add(() -> newMediaFolder(path, exts, fromFolder));
        xmb.openMenu(names, acts);
    }

    private void addToMediaFolder(String path, Set<String> exts, String folder, String fromFolder) {
        if (fromFolder != null) { List<String> from = list(miPref(exts, fromFolder)); from.remove(path); saveList(miPref(exts, fromFolder), from); }
        List<String> to = list(miPref(exts, folder));
        if (!to.contains(path)) to.add(path);
        saveList(miPref(exts, folder), to);
        toast((fromFolder != null ? "Moved to " : "Added to ") + folder);
    }

    private void newMediaFolder(String path, Set<String> exts, String fromFolder) {
        osk.open("Folder name", "", false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (n.isEmpty()) return;
                List<String> names = list(mfPref(exts));
                if (names.contains(n)) { toast("There's already a folder called " + n); return; }
                names.add(n); saveList(mfPref(exts), names);
                if (path != null) addToMediaFolder(path, exts, n, fromFolder);
            }
            @Override public void onCancel() { }
        });
    }

    private void renameMediaFolder(String name, Set<String> exts) {
        osk.open("Rename folder", name, false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (n.isEmpty() || n.equals(name)) return;
                List<String> names = list(mfPref(exts));
                if (names.contains(n)) { toast("There's already a folder called " + n); return; }
                names.set(names.indexOf(name), n);
                prefs.edit().putString(miPref(exts, n), prefs.getString(miPref(exts, name), "")).remove(miPref(exts, name)).apply();
                saveList(mfPref(exts), names);
            }
            @Override public void onCancel() { }
        });
    }

    private void deleteMediaFolder(String name, Set<String> exts) {
        menu("Delete the folder " + name + "? Your files aren't touched.", (Runnable) null,
                "Yes, delete it", (Runnable) () -> {
                    List<String> names = list(mfPref(exts)); names.remove(name);
                    prefs.edit().remove(miPref(exts, name)).apply();
                    saveList(mfPref(exts), names);
                    toast("Folder " + name + " removed");
                },
                "No", (Runnable) null);
    }

    /** SD cards and USB drives: the storage roots above each app-specific external dir. */
    private List<File> removableRoots() {
        List<File> out = new ArrayList<>();
        File[] dirs = Compat.externalFilesDirs(this);
        for (int i = 1; i < dirs.length; i++) {
            if (dirs[i] == null) continue;
            String p = dirs[i].getAbsolutePath();
            int cut = p.indexOf("/Android/");
            if (cut > 0) out.add(new File(p.substring(0, cut)));
        }
        if (Compat.SDK >= 24) try {
            android.os.storage.StorageManager sm = (android.os.storage.StorageManager) getSystemService(STORAGE_SERVICE);
            for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
                if (!v.isRemovable() || !"mounted".equals(v.getState())) continue;
                File f = android.os.Build.VERSION.SDK_INT >= 30 ? v.getDirectory() : (v.getUuid() != null ? new File("/storage/" + v.getUuid()) : null);
                if (f != null && !out.contains(f)) out.add(f);
            }
        } catch (Exception ignored) { }
        File storage = new File("/storage");
        File[] more = storage.listFiles();
        if (more != null) for (File f : more) {
            if (f.getName().matches("[0-9A-F]{4}-[0-9A-F]{4}") && !out.contains(f)) out.add(f);
        }
        return out;
    }

    private static String ext(File f) {
        String n = f.getName(); int d = n.lastIndexOf('.');
        return d < 0 ? "" : n.substring(d + 1).toLowerCase(Locale.ROOT);
    }

    private void browse(String title, File dir, Set<String> exts, FileOpen open) {
        if (!Compat.granted(this, Manifest.permission.READ_EXTERNAL_STORAGE)) {
            askPermissions(); toast("Allow storage access to browse your files"); return;
        }
        File[] list = dir.listFiles();
        if (list == null) { toast("Can't open " + dir.getName()); return; }
        List<File> folders = new ArrayList<>(), files = new ArrayList<>();
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) folders.add(f);
            else if (exts.contains(ext(f))) files.add(f);
        }
        Collections.sort(folders, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        Collections.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        List<Item> items = new ArrayList<>();
        if (exts == AUDIO && !files.isEmpty()) {
            items.add(new Item("Play this folder").sub(files.size() + " songs").glyph(XmbView.G_MUSIC).a(() -> playMusic(files, 0, false)));
            items.add(new Item("Shuffle this folder").sub("Random order").glyph(XmbView.G_MUSIC).a(() -> playMusic(files, 0, true)));
        }
        for (File d : folders) {
            Item it = new Item(d.getName()).glyph(XmbView.G_FOLDER).a(() -> browse(d.getName(), d, exts, open));
            String dp = d.getAbsolutePath();
            if (exts == AUDIO) it.opts(() -> menu(
                    "Open", (Runnable) () -> browse(d.getName(), d, exts, open),
                    "Add to folder", (Runnable) () -> pickMediaFolder(dp, exts, null),
                    "Add songs to playlist", (Runnable) () -> pickPlaylist(collect(d, exts)),
                    "Play folder and subfolders", (Runnable) () -> playMusic(collect(d, exts), 0, false),
                    "Shuffle folder and subfolders", (Runnable) () -> playMusic(collect(d, exts), 0, true)));
            else it.opts(() -> menu(
                    "Open", (Runnable) () -> browse(d.getName(), d, exts, open),
                    "Add to folder", (Runnable) () -> pickMediaFolder(dp, exts, null)));
            items.add(it);
        }
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i); final int idx = i;
            String name = f.getName();
            Item it = new Item(exts == IMAGES ? name : stripExt(name)).glyph(exts == AUDIO ? XmbView.G_MUSIC : exts == VIDEO ? XmbView.G_VIDEOS : XmbView.G_PHOTOS)
                    .sub(sizeText(f.length())).a(() -> open.open(files, idx));
            String verb = exts == AUDIO ? "Play" : exts == VIDEO ? "Play" : "View";
            String fp = f.getAbsolutePath();
            if (exts == IMAGES) it.opts(() -> menu(verb, (Runnable) () -> open.open(files, idx),
                    "Add to folder", (Runnable) () -> pickMediaFolder(fp, exts, null),
                    "Set as wallpaper", (Runnable) () -> setWallpaper(f),
                    "Delete", (Runnable) () -> confirmDelete(f, title, dir, exts, open)));
            else if (exts == AUDIO) it.opts(() -> menu(verb, (Runnable) () -> open.open(files, idx),
                    "Add to playlist", (Runnable) () -> pickPlaylist(Collections.singletonList(f)),
                    "Songs like this", (Runnable) () -> songsLike(f),
                    "Add to folder", (Runnable) () -> pickMediaFolder(fp, exts, null),
                    "Delete", (Runnable) () -> confirmDelete(f, title, dir, exts, open)));
            else it.opts(() -> menu(verb, (Runnable) () -> open.open(files, idx),
                    "Add to folder", (Runnable) () -> pickMediaFolder(fp, exts, null),
                    "Delete", (Runnable) () -> confirmDelete(f, title, dir, exts, open)));
            items.add(it);
        }
        Level l = new Level(title, items);
        xmb.push(l);
        if (exts != AUDIO) loadThumbs(items, folders.size() + (exts == AUDIO && !files.isEmpty() ? 2 : 0), files, exts == VIDEO);
    }

    // ---- deleting media ----------------------------------------------------------------------

    private Runnable pendingDelete;   // reopens the folder once Android confirms the delete

    private void confirmDelete(File f, String title, File dir, Set<String> exts, FileOpen open) {
        menu("Delete " + f.getName() + "?", (Runnable) null,
                "Yes, delete it", (Runnable) () -> delete(f, title, dir, exts, open),
                "No", (Runnable) null);
    }

    private void delete(File f, String title, File dir, Set<String> exts, FileOpen open) {
        int sel = xmb.level().sel;
        pendingDelete = () -> {
            if (MusicService.instance != null && f.getName().equals(MusicService.instance.title() + "." + ext(f))) MusicService.instance.next();
            xmb.back();
            browse(title, dir, exts, open);
            xmb.level().sel = Math.max(0, Math.min(sel, xmb.level().items.size() - 1));
            xmb.invalidate();
            toast("Deleted " + f.getName());
        };
        if (f.delete() || !f.exists()) {
            try { getContentResolver().delete(android.provider.MediaStore.Files.getContentUri("external"),
                    android.provider.MediaStore.MediaColumns.DATA + "=?", new String[]{f.getAbsolutePath()}); } catch (Exception ignored) { }
            afterDelete();
            return;
        }
        // Newer Android won't let apps delete other apps' media directly: ask it to, with its own confirm box.
        Uri u = mediaUri(f);
        if (u != null && android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                android.app.PendingIntent pi = android.provider.MediaStore.createDeleteRequest(getContentResolver(), Collections.singletonList(u));
                startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
                return;
            } catch (Exception ignored) { }
        }
        pendingDelete = null;
        toast("Android wouldn't let PocketBar delete " + f.getName());
    }

    private void afterDelete() {
        Runnable r = pendingDelete; pendingDelete = null;
        if (r != null) r.run();
    }

    private Uri mediaUri(File f) {
        Uri base = android.provider.MediaStore.Files.getContentUri("external");
        try (android.database.Cursor c = getContentResolver().query(base, new String[]{android.provider.BaseColumns._ID},
                android.provider.MediaStore.MediaColumns.DATA + "=?", new String[]{f.getAbsolutePath()}, null)) {
            if (c != null && c.moveToFirst()) return android.content.ContentUris.withAppendedId(base, c.getLong(0));
        } catch (Exception ignored) { }
        return null;
    }

    private static String stripExt(String n) { int d = n.lastIndexOf('.'); return d > 0 ? n.substring(0, d) : n; }

    private static String sizeText(long b) {
        if (b > 1 << 30) return String.format(Locale.US, "%.1f GB", b / (double) (1 << 30));
        if (b > 1 << 20) return String.format(Locale.US, "%.1f MB", b / (double) (1 << 20));
        return Math.max(1, b / 1024) + " KB";
    }

    private List<File> collect(File dir, Set<String> exts) {
        List<File> out = new ArrayList<>();
        File[] l = dir.listFiles();
        if (l == null) return out;
        Arrays.sort(l, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : l) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) out.addAll(collect(f, exts)); else if (exts.contains(ext(f))) out.add(f);
        }
        return out;
    }

    private void loadThumbs(List<Item> items, int offset, List<File> files, boolean video) {
        int sz = (int) (96 * getResources().getDisplayMetrics().density);
        bg.execute(() -> {
            for (int i = 0; i < files.size() && i < 300; i++) {
                Bitmap t = null;
                try {
                    if (video) t = android.media.ThumbnailUtils.createVideoThumbnail(files.get(i).getAbsolutePath(), android.provider.MediaStore.Video.Thumbnails.MINI_KIND);
                    else t = decodeSampled(files.get(i), sz);
                } catch (Throwable ignored) { }
                if (t == null) continue;
                final Bitmap bm = t; final int idx = offset + i;
                ui.post(() -> { if (idx < items.size()) { items.get(idx).icon = bm; xmb.invalidate(); } });
            }
        });
    }

    static Bitmap decodeSampled(File f, int target) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int s = 1;
        while (o.outWidth / (s * 2) >= target && o.outHeight / (s * 2) >= target) s *= 2;
        o = new BitmapFactory.Options(); o.inSampleSize = s;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    private void openPhoto(List<File> files, int i) { photo.open(files, i, this::setWallpaper); }

    private void openVideo(List<File> files, int i) {
        if (MusicService.instance != null) MusicService.instance.pause();
        ArrayList<String> paths = new ArrayList<>();
        for (File f : files) paths.add(f.getAbsolutePath());
        startActivity(new Intent(this, VideoActivity.class).putStringArrayListExtra("files", paths).putExtra("index", i));
    }

    // ---- Music -------------------------------------------------------------------------------

    private void playMusic(List<File> files, int start, boolean shuffle) {
        if (files.isEmpty()) { toast("No songs there"); return; }
        Intent i = new Intent(this, MusicService.class);
        startService(i);
        ui.postDelayed(new Runnable() {
            int tries;
            @Override public void run() {
                MusicService m = MusicService.instance;
                if (m == null) { if (tries++ < 20) ui.postDelayed(this, 50); return; }
                m.shuffle = shuffle; m.playList(files, start);
                toast(shuffle ? "Shuffling " + files.size() + " songs" : "Playing " + files.get(start).getName());
            }
        }, 30);
    }

    private Hero hero;

    private void updateNowPlaying() {
        MusicService m = MusicService.instance;
        xmb.nowPlaying = m != null && m.hasQueue() ? (m.isPlaying() ? "" : "Paused · ") + m.title() : null;
        xmb.invalidate();
        home.musicChanged();
    }

    private List<Item> musicItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Now playing").glyph(XmbView.G_MUSIC).sub(() -> {
            MusicService m = MusicService.instance;
            if (m == null || !m.hasQueue()) return "Nothing playing — pick something below";
            return (m.isPlaying() ? "▶ " : "❚❚ ") + m.title() + (m.shuffle ? "  · shuffle" : "");
        }).a(() -> { MusicService m = MusicService.instance; if (m != null && m.hasQueue()) np.open(); else toast("Pick a folder below to start"); })
                .opts(() -> {
                    MusicService m = MusicService.instance;
                    if (m == null || !m.hasQueue()) return;
                    menu("Open Now Playing", (Runnable) np::open,
                            m.isPlaying() ? "Pause" : "Play", (Runnable) m::toggle,
                            "Next song", (Runnable) m::next,
                            "Previous song", (Runnable) m::prev,
                            m.shuffle ? "Shuffle: on" : "Shuffle: off", (Runnable) () -> m.setShuffle(!m.shuffle),
                            m.repeatName(), (Runnable) m::cycleRepeat,
                            "Add to playlist", (Runnable) () -> { File c = m.current(); if (c != null) pickPlaylist(Collections.singletonList(c)); },
                            "Songs like this", (Runnable) () -> { File c = m.current(); if (c != null) songsLike(c); },
                            "Stop", (Runnable) m::stopAll);
                }));
        int pls = hero.store.playlists().size();
        out.add(new Item("Playlists").glyph(XmbView.G_FOLDER)
                .sub((pls == 0 ? "Your own playlists" : pls == 1 ? "1 playlist" : pls + " playlists") + " · mixes made for you")
                .a(this::openPlaylists));
        out.addAll(mediaItems(AUDIO, (files, i) -> playMusic(files, i, false)));
        return out;
    }

    // ---- Playlists (from Local Hero) ------------------------------------------------------------
    // Your own playlists plus mixes made from what you listen to and how each song sounds.

    private void openPlaylists() {
        if (!Compat.granted(this, Manifest.permission.READ_EXTERNAL_STORAGE)) { askPermissions(); toast("Allow storage access to find your music"); return; }
        hero.refresh();   // picks up new songs; the list redraws when it's done
        subMenu("Playlists", this::playlistItems);
    }

    private List<Item> playlistItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("New playlist").glyph(XmbView.G_ADD).sub("Then press Y on any song or folder → Add to playlist")
                .a(() -> newPlaylist(Collections.emptyList())));
        List<HeroStore.Playlist> pls = hero.store.playlists();
        List<Long> order = new ArrayList<>();
        for (HeroStore.Playlist p : pls) order.add(p.id);
        for (HeroStore.Playlist p : pls) {
            out.add(new Item(p.name).glyph(XmbView.G_MUSIC).sub(songsText(p.songs))
                    .a(() -> openPlaylist(p.id)).opts(() -> menu(
                    "Play", (Runnable) () -> playSongs(p.songs, 0, false),
                    "Shuffle", (Runnable) () -> playSongs(p.songs, 0, true),
                    "Open", (Runnable) () -> openPlaylist(p.id),
                    "Rename", (Runnable) () -> renamePlaylist(p),
                    "Move up", (Runnable) () -> movePlaylist(order, p.id, -1),
                    "Move down", (Runnable) () -> movePlaylist(order, p.id, 1),
                    "Delete playlist", (Runnable) () -> menu("Delete the playlist " + p.name + "? Your songs aren't touched.", (Runnable) null,
                            "Yes, delete it", (Runnable) () -> { hero.store.delete(p.id); xmb.refresh(); toast("Playlist " + p.name + " deleted"); },
                            "No", (Runnable) null))));
        }
        if (!hero.scanned) {
            out.add(new Item("Made for you").glyph(XmbView.G_MUSIC).sub("Looking through your music…"));
        } else if (hero.tracks.isEmpty()) {
            out.add(new Item("Made for you").glyph(XmbView.G_MUSIC).sub("No songs found in Android's music library yet"));
        } else if (hero.mixes() == null) {
            out.add(new Item("Made for you").glyph(XmbView.G_MUSIC).sub("Making mixes…"));
        } else if (hero.mixes().isEmpty()) {
            out.add(new Item("Made for you").glyph(XmbView.G_MUSIC).sub("Mixes show up as PocketBar learns your songs and what you play"));
        } else {
            for (com.pocketbar.launcher.hero.Mix m : hero.mixes()) {
                String key = m.getKey();
                out.add(new Item(m.getTitle()).glyph(XmbView.G_MUSIC).sub(m.getSubtitle() + " · " + m.getTracks().size() + " songs")
                        .a(() -> openMix(key)).opts(() -> menu(
                        "Play", (Runnable) () -> playMix(key, false),
                        "Shuffle", (Runnable) () -> playMix(key, true),
                        "Open", (Runnable) () -> openMix(key),
                        "Save as playlist", (Runnable) () -> saveMix(key),
                        "Make new mixes", (Runnable) () -> { hero.remakeMixes(); toast("Making fresh mixes…"); })));
            }
        }
        out.add(new Item("Mood sorting").glyph(XmbView.G_TOGGLE).sub(() -> {
            if (hero.analysing && !hero.analysisPaused) return "Listening to your songs: " + hero.analysisDone + " of " + hero.analysisTotal + " · A pauses";
            if (hero.analysisPaused) return "Paused · A starts it again (mood mixes need it)";
            return hero.features.isEmpty() ? "Waiting for songs" : hero.features.size() + " songs sorted by how they sound";
        }).a(() -> { hero.setAnalysisPaused(!hero.analysisPaused); xmb.invalidate(); }));
        return out;
    }

    private String songsText(List<Long> ids) {
        long ms = 0; for (long id : ids) ms += hero.durationMs(id);
        String n = ids.size() == 1 ? "1 song" : ids.size() + " songs";
        return ms > 0 ? n + " · " + timeText(ms) : n;
    }

    private static String timeText(long ms) {
        long m = ms / 60_000;
        return m >= 60 ? (m / 60) + " h " + (m % 60) + " min" : Math.max(1, m) + " min";
    }

    /** Plays a list of songs; start is the position in ids (missing files are skipped). */
    private void playSongs(List<Long> ids, int start, boolean shuffle) {
        List<File> files = hero.files(ids);
        if (files.isEmpty()) { toast("None of these songs can be found (SD card out?)"); return; }
        String want = start < ids.size() ? hero.path(ids.get(start)) : null;
        int at = 0;
        if (want != null) for (int i = 0; i < files.size(); i++) if (files.get(i).getAbsolutePath().equals(want)) { at = i; break; }
        playMusic(files, at, shuffle);
    }

    private void openPlaylist(long id) {
        Level l = new Level("", null);
        l.rebuild = () -> {
            HeroStore.Playlist p = hero.store.playlist(id);
            if (p == null) return new ArrayList<>();
            l.title = p.name;
            return playlistSongItems(p);
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private List<Item> playlistSongItems(HeroStore.Playlist p) {
        List<Item> out = new ArrayList<>();
        if (p.songs.isEmpty()) {
            out.add(new Item("Empty").glyph(XmbView.G_MUSIC).sub("Browse your music and press Y on a song or folder → Add to playlist"));
            return out;
        }
        out.add(new Item("Play").glyph(XmbView.G_MUSIC).sub(songsText(p.songs)).a(() -> playSongs(p.songs, 0, false)));
        out.add(new Item("Shuffle").glyph(XmbView.G_MUSIC).sub("Random order").a(() -> playSongs(p.songs, 0, true)));
        for (int i = 0; i < p.songs.size(); i++) {
            final int idx = i; long song = p.songs.get(i);
            String path = hero.path(song);
            boolean there = path != null && new File(path).isFile();
            String mood = hero.moodOf(song);
            out.add(new Item(hero.label(song)).glyph(XmbView.G_MUSIC)
                    .sub(!there ? "Not found (SD card out?)" : mood != null ? mood : "")
                    .a(() -> playSongs(p.songs, idx, false)).opts(() -> menu(
                    "Play from here", (Runnable) () -> playSongs(p.songs, idx, false),
                    "Move up", (Runnable) () -> moveSong(p, idx, -1),
                    "Move down", (Runnable) () -> moveSong(p, idx, 1),
                    "Add to another playlist", (Runnable) () -> pickPlaylistIds(Collections.singletonList(song), p.id),
                    "Take out of " + p.name, (Runnable) () -> {
                        List<Long> n = new ArrayList<>(p.songs); n.remove(idx); hero.store.setSongs(p.id, n); xmb.refresh(); })));
        }
        return out;
    }

    private void moveSong(HeroStore.Playlist p, int i, int d) {
        int j = i + d;
        if (j < 0 || j >= p.songs.size()) return;
        List<Long> n = new ArrayList<>(p.songs);
        Collections.swap(n, i, j);
        hero.store.setSongs(p.id, n);
        xmb.refresh();
        xmb.level().sel = j + 2;   // + Play and Shuffle at the top
        xmb.invalidate();
    }

    private void movePlaylist(List<Long> order, long id, int d) {
        int i = order.indexOf(id), j = i + d;
        if (i < 0 || j < 0 || j >= order.size()) return;
        List<Long> n = new ArrayList<>(order);
        Collections.swap(n, i, j);
        hero.store.reorder(n);
        xmb.refresh();
        xmb.level().sel = j + 1;   // + New playlist at the top
        xmb.invalidate();
    }

    private void openMix(String key) {
        com.pocketbar.launcher.hero.Mix first = hero.mix(key);
        if (first == null) { toast("That mix has changed, have a look again"); return; }
        Level l = new Level(first.getTitle(), null);
        l.rebuild = () -> mixItems(key);
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private List<Item> mixItems(String key) {
        List<Item> out = new ArrayList<>();
        com.pocketbar.launcher.hero.Mix m = hero.mix(key);
        if (m == null) { out.add(new Item("This mix is empty now").glyph(XmbView.G_MUSIC)); return out; }
        List<Long> ids = Hero.ids(m.getTracks());
        out.add(new Item("Play").glyph(XmbView.G_MUSIC).sub(songsText(ids)).a(() -> playSongs(ids, 0, false)));
        out.add(new Item("Shuffle").glyph(XmbView.G_MUSIC).sub("Random order").a(() -> playSongs(ids, 0, true)));
        out.add(new Item("Save as playlist").glyph(XmbView.G_ADD).sub("Keep this mix as one of your playlists").a(() -> saveMix(key)));
        for (int i = 0; i < ids.size(); i++) {
            final int idx = i; long song = ids.get(i);
            String mood = hero.moodOf(song);
            out.add(new Item(hero.label(song)).glyph(XmbView.G_MUSIC).sub(mood != null ? mood : "")
                    .a(() -> playSongs(ids, idx, false)).opts(() -> menu(
                    "Play from here", (Runnable) () -> playSongs(ids, idx, false),
                    "Add to playlist", (Runnable) () -> pickPlaylistIds(Collections.singletonList(song), -1))));
        }
        return out;
    }

    private void playMix(String key, boolean shuffle) {
        com.pocketbar.launcher.hero.Mix m = hero.mix(key);
        if (m != null) playSongs(Hero.ids(m.getTracks()), 0, shuffle);
    }

    private void saveMix(String key) {
        com.pocketbar.launcher.hero.Mix m = hero.mix(key);
        if (m == null) return;
        List<Long> ids = Hero.ids(m.getTracks());
        askName("Save mix as playlist", m.getTitle(), n -> { hero.store.createPlaylist(n, ids); xmb.refresh(); toast("Saved " + n); });
    }

    /** "Songs like this": a quick mix of songs that sound like this one. */
    private void songsLike(File f) {
        com.pocketbar.launcher.hero.Mix m = hero.scanned ? hero.soundsLike(f) : null;
        if (m == null) { toast("This song isn't in Android's music library yet"); return; }
        List<Long> ids = Hero.ids(m.getTracks());
        String note = hero.features.isEmpty() ? "Mood sorting hasn't listened to your songs yet" : m.getSubtitle();
        List<Item> items = new ArrayList<>();
        items.add(new Item("Play").glyph(XmbView.G_MUSIC).sub(note).a(() -> playSongs(ids, 0, false)));
        items.add(new Item("Save as playlist").glyph(XmbView.G_ADD).a(() ->
                askName("Save as playlist", m.getTitle(), n -> { hero.store.createPlaylist(n, ids); xmb.refresh(); toast("Saved " + n); })));
        for (int i = 0; i < ids.size(); i++) {
            final int idx = i; long song = ids.get(i);
            items.add(new Item(hero.label(song)).glyph(XmbView.G_MUSIC).a(() -> playSongs(ids, idx, false))
                    .opts(() -> menu("Play from here", (Runnable) () -> playSongs(ids, idx, false),
                            "Add to playlist", (Runnable) () -> pickPlaylistIds(Collections.singletonList(song), -1))));
        }
        xmb.push(new Level(m.getTitle(), items));
    }

    /** Y → "Add to playlist": pick one of your playlists or make a new one. */
    private void pickPlaylist(List<File> files) {
        if (files.isEmpty()) { toast("No songs there"); return; }
        List<Long> ids = new ArrayList<>();
        for (File f : files) ids.add(hero.idFor(f));
        pickPlaylistIds(ids, -1);
    }

    private void pickPlaylistIds(List<Long> ids, long except) {
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        names.add("New playlist…"); acts.add(() -> newPlaylist(ids));
        for (HeroStore.Playlist p : hero.store.playlists()) {
            if (p.id == except) continue;
            names.add(p.name); acts.add(() -> {
                List<Long> n = new ArrayList<>(p.songs);
                int added = 0;
                for (long id : ids) if (!n.contains(id)) { n.add(id); added++; }
                hero.store.setSongs(p.id, n); xmb.refresh();
                toast(added == 0 ? "Already in " + p.name : (added == 1 ? "Added to " : "Added " + added + " songs to ") + p.name);
            });
        }
        xmb.openMenu(names, acts);
    }

    private void newPlaylist(List<Long> ids) {
        askName("Playlist name", "", n -> {
            hero.store.createPlaylist(n, ids); xmb.refresh();
            toast(ids.isEmpty() ? "Made " + n : "Saved " + n + " (" + (ids.size() == 1 ? "1 song" : ids.size() + " songs") + ")");
        });
    }

    private void renamePlaylist(HeroStore.Playlist p) {
        askName("Rename playlist", p.name, n -> { hero.store.rename(p.id, n); xmb.refresh(); });
    }

    private void askName(String title, String start, Consumer<String> done) {
        osk.open(title, start, false, new OskView.Listener() {
            @Override public void onDone(String t) {
                String n = t.trim().replace("\n", " ");
                if (!n.isEmpty()) done.accept(n);
            }
            @Override public void onCancel() { }
        });
    }

    // ---- Internet ------------------------------------------------------------------------------

    private List<Item> internetItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Web browser").sub("Opens the home page").glyph(XmbView.G_INTERNET).a(() -> browser(null)).opts(() -> menu(
                "Open", (Runnable) () -> browser(null),
                "Open private browsing", (Runnable) () -> privateBrowser(null))));
        out.add(new Item("Private browsing").sub("Nothing is kept: no history, cookies or logins").glyph(XmbView.G_INTERNET).a(() -> privateBrowser(null)));
        out.add(new Item("Enter address").sub("Type a web address or a search").glyph(XmbView.G_INTERNET).a(() -> browser("ASK")));
        String bm = prefs.getString("bookmarks", "");
        if (!bm.isEmpty()) for (String line : bm.split("\n")) {
            String[] p = line.split("\t", 2);
            if (p.length < 2) continue;
            out.add(new Item(p[0]).sub(p[1]).glyph(XmbView.G_INTERNET).a(() -> browser(p[1])).opts(() -> menu(
                    "Open", (Runnable) () -> browser(p[1]),
                    "Open in private browsing", (Runnable) () -> privateBrowser(p[1]),
                    "Delete bookmark", (Runnable) () -> {
                        List<String> lines = new ArrayList<>(Arrays.asList(prefs.getString("bookmarks", "").split("\n")));
                        lines.remove(line);
                        prefs.edit().putString("bookmarks", Compat.join("\n", lines)).apply(); xmb.refresh();
                    })));
        }
        return out;
    }

    /** Only when the built-in browser can't run here (no WebView): hand web links to another browser. */
    private boolean systemBrowser(String url) {
        if (Compat.hasBrowser()) return false;   // built-in browser in landscape and portrait alike
        try {
            Intent i;
            if (url != null && !url.isEmpty()) {
                i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url.contains("://") ? url : "https://" + url));
            } else {
                i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER);
                android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(
                        new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://")), 0);
                if (r != null && r.activityInfo != null && !"android".equals(r.activityInfo.packageName)) {
                    Intent l = getPackageManager().getLaunchIntentForPackage(r.activityInfo.packageName);
                    if (l != null) i = l;
                }
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) { return false; }   // no browser installed: fall back to the built-in one
    }

    private void privateBrowser(String url) {
        if (systemBrowser(url) || !Compat.hasBrowser()) return;
        Intent i = new Intent(this, PrivateBrowserActivity.class);
        if (url != null) i.putExtra("url", url);
        startActivity(i);
    }

    private void browser(String url) {
        if (systemBrowser(url)) return;
        if (!Compat.hasBrowser()) { toast("No web browser on this device"); return; }
        Intent i = new Intent(this, BrowserActivity.class);
        if (url != null) i.putExtra("url", url);
        startActivity(i);
    }

    // ---- Settings -------------------------------------------------------------------------------

    private List<Item> settingsItems() {
        List<Item> out = new ArrayList<>();
        if (Dock.supported()) out.add(monitorItem());
        out.add(new Item("Check for updates").glyph(XmbView.G_ADD).sub("PocketBar 1." + Updater.currentVersion(this)).a(this::checkUpdate));
        out.add(new Item("Display").glyph(XmbView.G_FOLDER).sub("Screen mirroring, lock screen, brightness, wallpaper").a(() -> subMenu("Display", this::displayItems)));
        out.add(new Item("Audio").glyph(XmbView.G_FOLDER).sub("Volume, output, menu sounds, music while gaming").a(() -> subMenu("Audio", this::audioItems)));
        out.add(new Item("Pocket Bar").glyph(XmbView.G_FOLDER).sub("Home screen, PSP keyboard, ad blocker").a(() -> subMenu("Pocket Bar", this::pocketBarItems)));
        out.add(new Item("Android settings").glyph(XmbView.G_SETTINGS).sub("Display, sound, apps and everything else").a(this::androidSettings));
        out.add(new Item("Network").glyph(XmbView.G_FOLDER).sub("Wi-Fi and Bluetooth").a(() -> subMenu("Network", this::networkSettingsItems)));
        return out;
    }

    private void subMenu(String title, Supplier<List<Item>> f) {
        Level l = new Level(title, f.get());
        l.rebuild = f;
        xmb.push(l);
    }

    private List<Item> displayItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Screen mirroring").glyph(XmbView.G_SETTINGS).sub("Show the screen on a TV or Chromecast").a(this::castScreen));
        out.add(new Item("Lock screen settings").glyph(XmbView.G_FOLDER).sub("When to dim and sleep the screen, PSP lock screen").a(this::displayMenu));
        out.add(new Item("Screen orientation").glyph(XmbView.G_TOGGLE).sub(() -> ORIENT_NAMES[prefs.getInt("orient", 0)])
                .a(() -> { prefs.edit().putInt("orient", (prefs.getInt("orient", 0) + 1) % ORIENT_NAMES.length).apply(); applyOrientation(); xmb.invalidate(); }));
        out.add(new Item("Android bars in portrait").glyph(XmbView.G_TOGGLE)
                .sub(() -> prefs.getBoolean("portraitBars", true) ? "Always shown" : "Hidden (swipe down to show)")
                .a(() -> { prefs.edit().putBoolean("portraitBars", !prefs.getBoolean("portraitBars", true)).apply(); barsShown = false; hideBars(); xmb.invalidate(); }));
        out.add(new Item("Brightness").glyph(XmbView.G_SETTINGS).sub(() -> brightness() + "%").a(this::brightnessMenu));
        out.add(new Item("Wallpaper & theme").glyph(XmbView.G_PHOTOS).sub(() -> prefs.contains("wallpaper") ? "Your picture" : "Wave · " + colorName()).a(this::themeMenu));
        return out;
    }

    private static final String[] ORIENT_NAMES = {
            "Landscape only (PSP bar)",
            "Auto-rotate: portrait uses the phone layout",
            "Portrait always (phone layout)"};

    private void applyOrientation() {
        int o = prefs.getInt("orient", 0);
        xmb.portraitAllowed = o != 0;
        setRequestedOrientation(o == 0 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : o == 1 ? Compat.fullUserOrientation()
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    private List<Item> audioItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Volume").glyph(XmbView.G_MUSIC).sub(() -> volume() + "%").a(this::volumeMenu));
        out.add(new Item("Output devices").glyph(XmbView.G_MUSIC).sub(this::outputText).a(this::outputMenu));
        out.add(new Item("Menu sounds").glyph(XmbView.G_MUSIC).sub(() -> Sounds.on ? "On" : "Off").a(() -> {
            Sounds.on = !Sounds.on; prefs.edit().putBoolean("sounds", Sounds.on).apply(); xmb.invalidate(); }));
        out.add(new Item("Music while gaming").glyph(XmbView.G_MUSIC)
                .sub(() -> MusicService.keepPlayingOverGames ? "Keep playing (quieter) over games" : "Pause when a game makes sound").a(() -> {
                    MusicService.keepPlayingOverGames = !MusicService.keepPlayingOverGames;
                    prefs.edit().putBoolean("musicOverGames", MusicService.keepPlayingOverGames).apply(); xmb.invalidate(); }));
        return out;
    }

    private List<Item> pocketBarItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Set PocketBar as home screen").glyph(XmbView.G_GAMES).sub("Choose which launcher the Home button opens")
                .a(() -> startSafe(new Intent(Settings.ACTION_HOME_SETTINGS))));
        out.add(new Item("PSP keyboard for all apps").glyph(XmbView.G_SETTINGS).sub(this::keyboardText).a(this::keyboardSetup));
        if (Compat.hasBrowser()) out.add(new Item("Browser ad blocker").glyph(XmbView.G_INTERNET).sub(() -> prefs.getBoolean("adblock", true) ? "On" : "Off").a(() -> {
            prefs.edit().putBoolean("adblock", !prefs.getBoolean("adblock", true)).apply(); xmb.invalidate(); }));
        return out;
    }

    private List<Item> networkSettingsItems() {
        List<Item> out = new ArrayList<>();
        out.add(new Item("Wi-Fi").glyph(XmbView.G_INTERNET).sub(this::wifiText).a(this::wifiMenu)
                .opts(() -> menu(wifi.isWifiEnabled() ? "Turn off" : "Turn on", (Runnable) () -> setWifi(!wifi.isWifiEnabled()))));
        out.add(new Item("Bluetooth").glyph(XmbView.G_TOGGLE).sub(this::btText).a(this::btMenu));
        return out;
    }

    // Audio output: show what's connected; Android picks the route itself, so switching opens its own output panel.

    private static String outputName(android.media.AudioDeviceInfo d) {
        switch (d.getType()) {
            case android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "Speaker";
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET: return "Headphones";
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "Bluetooth: " + d.getProductName();
            case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_USB_DEVICE: return "USB: " + d.getProductName();
            case android.media.AudioDeviceInfo.TYPE_HDMI: return "HDMI (TV)";
            default: return null;
        }
    }

    private List<String> outputs() {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        List<String> out = new ArrayList<>();
        if (Compat.SDK < 23) {   // Android 5 and older can't list devices; ask the simple questions instead
            out.add("Speaker");
            if (am.isWiredHeadsetOn()) out.add("Headphones");
            if (am.isBluetoothA2dpOn()) out.add("Bluetooth");
            return out;
        }
        for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
            String n = outputName(d);
            if (n != null && !out.contains(n)) out.add(n);
        }
        return out;
    }

    private String outputText() {
        List<String> o = outputs();
        if (o.isEmpty()) return "Speaker";
        // Android sends sound to the newest thing plugged in or connected, so list those first
        Collections.reverse(o);
        return Compat.join(" · ", o);
    }

    private void outputMenu() {
        List<Item> l = new ArrayList<>();
        for (String n : outputs()) l.add(new Item(n).glyph(XmbView.G_MUSIC).sub("Connected"));
        l.add(new Item("Switch output").glyph(XmbView.G_SETTINGS).sub("Opens Android's output picker").a(this::outputPicker));
        l.add(new Item("Connect Bluetooth headphones or speaker").glyph(XmbView.G_TOGGLE).a(this::btMenu));
        l.add(new Item("Android sound settings").glyph(XmbView.G_SETTINGS).a(() -> startSafe(new Intent(Settings.ACTION_SOUND_SETTINGS))));
        xmb.push(new Level("Output devices", l));
    }

    private void outputPicker() {
        String[] actions = {"com.android.settings.panel.action.MEDIA_OUTPUT", "com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG"};
        for (String a : actions) {
            Intent i = new Intent(a).putExtra("com.android.settings.panel.extra.PACKAGE_NAME", getPackageName())
                    .putExtra("package_name", getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) != null) { try { startActivity(i); return; } catch (Exception ignored) { } }
        }
        startSafe(new Intent(Settings.ACTION_SOUND_SETTINGS));
    }

    private void androidSettings() {
        String[][] s = {
                {"All settings", Settings.ACTION_SETTINGS}, {"Wi-Fi", Settings.ACTION_WIFI_SETTINGS},
                {"Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS}, {"Display", Settings.ACTION_DISPLAY_SETTINGS},
                {"Sound", Settings.ACTION_SOUND_SETTINGS}, {"Apps", Settings.ACTION_APPLICATION_SETTINGS},
                {"Date & time", Settings.ACTION_DATE_SETTINGS}, {"Language & keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS},
                {"Battery saver", Settings.ACTION_BATTERY_SAVER_SETTINGS}, {"Developer options", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS},
                {"About device", Settings.ACTION_DEVICE_INFO_SETTINGS}};
        List<Item> l = new ArrayList<>();
        for (String[] e : s) l.add(new Item(e[0]).glyph(XmbView.G_SETTINGS).a(() -> startSafe(new Intent(e[1]))));
        xmb.push(new Level("Android settings", l));
    }

    // System-wide PSP keyboard

    private String keyboardId() { return new ComponentName(this, PspKeyboardService.class).flattenToShortString(); }

    private boolean keyboardEnabled() {
        String on = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_INPUT_METHODS);
        return on != null && (on.contains(keyboardId()) || on.contains(new ComponentName(this, PspKeyboardService.class).flattenToString()));
    }

    private boolean keyboardInUse() {
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return cur != null && cur.contains(PspKeyboardService.class.getName());
    }

    private String keyboardText() {
        if (keyboardInUse()) return "In use everywhere";
        return keyboardEnabled() ? "Turned on · A: switch to it" : "Off · A: turn it on in Android settings";
    }

    private void keyboardSetup() {
        if (!keyboardEnabled()) {
            toast("Turn on \"PocketBar PSP Keyboard\", then come back and press A again");
            startSafe(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } else {
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showInputMethodPicker();
        }
    }

    // Wi-Fi

    private String wifiText() {
        if (!wifi.isWifiEnabled()) return "Off";
        WifiInfo i = wifi.getConnectionInfo();
        String ssid = i != null ? i.getSSID() : null;
        if (ssid == null || ssid.contains("unknown") || i.getNetworkId() == -1) return "On · not connected";
        return "On · " + ssid.replace("\"", "");
    }

    private void setWifi(boolean on) {
        boolean ok = false;
        try { ok = wifi.setWifiEnabled(on); } catch (Exception ignored) { }
        if (!ok) { toast("Android didn't allow that here — opening Wi-Fi settings"); startSafe(new Intent(Settings.Panel.ACTION_WIFI)); }
        ui.postDelayed(xmb::refresh, 800);
    }

    private void wifiMenu() {
        Level l = new Level("Wi-Fi", null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            out.add(new Item("Wi-Fi").glyph(XmbView.G_TOGGLE).sub(() -> wifi.isWifiEnabled() ? "On" : "Off").a(() -> setWifi(!wifi.isWifiEnabled())));
            out.add(new Item("Search for networks").glyph(XmbView.G_INTERNET).sub("Refresh the list below").a(this::scanWifi));
            if (wifi.isWifiEnabled()) out.addAll(networkItems());
            out.add(new Item("Android Wi-Fi settings").glyph(XmbView.G_SETTINGS).a(() -> startSafe(new Intent(Settings.ACTION_WIFI_SETTINGS))));
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
        scanWifi();
    }

    private boolean scanRegistered;
    private final BroadcastReceiver scanDone = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { xmb.refresh(); }
    };

    private void scanWifi() {
        if (!Compat.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            Compat.request(this, new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERMS);
            toast("Android needs location permission to list Wi-Fi networks");
            return;
        }
        if (!scanRegistered) { registerReceiver(scanDone, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)); scanRegistered = true; }
        try { wifi.startScan(); } catch (Exception ignored) { }
    }

    private List<Item> networkItems() {
        List<Item> out = new ArrayList<>();
        List<ScanResult> res;
        try { res = wifi.getScanResults(); } catch (Exception e) { return out; }
        if (res == null) return out;
        Map<String, ScanResult> best = new HashMap<>();
        for (ScanResult r : res) {
            if (r.SSID == null || r.SSID.isEmpty()) continue;
            ScanResult o = best.get(r.SSID);
            if (o == null || r.level > o.level) best.put(r.SSID, r);
        }
        List<ScanResult> sorted = new ArrayList<>(best.values());
        Collections.sort(sorted, (a, b) -> b.level - a.level);
        WifiInfo info = wifi.getConnectionInfo();
        String cur = info != null && info.getSSID() != null ? info.getSSID().replace("\"", "") : "";
        for (ScanResult r : sorted) {
            boolean secured = r.capabilities.contains("WPA") || r.capabilities.contains("WEP") || r.capabilities.contains("SAE");
            int bars = WifiManager.calculateSignalLevel(r.level, 5);
            boolean connected = r.SSID.equals(cur);
            String sub = (connected ? "Connected · " : "") + (secured ? "Secured" : "Open") + " · signal " + bars + "/4";
            out.add(new Item(r.SSID).glyph(XmbView.G_INTERNET).sub(sub).a(() -> connectWifi(r, secured)).opts(() -> menu(
                    "Connect", (Runnable) () -> connectWifi(r, secured),
                    "Connect with a new password", (Runnable) () -> askPassword(r),
                    "Forget network", (Runnable) () -> forget(r.SSID))));
        }
        return out;
    }

    private WifiConfiguration saved(String ssid) {
        try {
            List<WifiConfiguration> l = wifi.getConfiguredNetworks();
            if (l != null) for (WifiConfiguration c : l) if (("\"" + ssid + "\"").equals(c.SSID)) return c;
        } catch (Exception ignored) { }
        return null;
    }

    private void connectWifi(ScanResult r, boolean secured) {
        WifiConfiguration c = saved(r.SSID);
        if (c != null) { joinId(c.networkId, r.SSID); return; }
        if (!secured) {
            WifiConfiguration n = new WifiConfiguration();
            n.SSID = "\"" + r.SSID + "\"";
            n.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            joinId(wifi.addNetwork(n), r.SSID);
            return;
        }
        askPassword(r);
    }

    private void askPassword(ScanResult r) {
        osk.open("Password for " + r.SSID, "", true, new OskView.Listener() {
            @Override public void onDone(String pw) {
                WifiConfiguration n = new WifiConfiguration();
                n.SSID = "\"" + r.SSID + "\"";
                if (r.capabilities.contains("WEP")) {
                    n.wepKeys[0] = "\"" + pw + "\""; n.wepTxKeyIndex = 0;
                    n.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                } else n.preSharedKey = "\"" + pw + "\"";
                WifiConfiguration old = saved(r.SSID);
                if (old != null) wifi.removeNetwork(old.networkId);
                joinId(wifi.addNetwork(n), r.SSID);
            }
            @Override public void onCancel() { }
        });
    }

    private void joinId(int id, String ssid) {
        if (id == -1) { toast("Couldn't add " + ssid + " here — opening Wi-Fi settings"); startSafe(new Intent(Settings.ACTION_WIFI_SETTINGS)); return; }
        wifi.disconnect();
        boolean ok = wifi.enableNetwork(id, true);
        wifi.reconnect();
        toast(ok ? "Connecting to " + ssid + "…" : "Couldn't connect to " + ssid);
        ui.postDelayed(xmb::refresh, 3000);
    }

    private void forget(String ssid) {
        WifiConfiguration c = saved(ssid);
        if (c != null && wifi.removeNetwork(c.networkId)) toast("Forgot " + ssid);
        else toast("Android only lets this app forget networks it added");
        xmb.refresh();
    }

    // Bluetooth

    private BluetoothAdapter bt() { return BluetoothAdapter.getDefaultAdapter(); }

    private String btText() {
        BluetoothAdapter a = bt();
        if (a == null) return "Not available";
        return a.isEnabled() ? "On" : "Off";
    }

    private void setBt(boolean on) {
        BluetoothAdapter a = bt();
        boolean ok = false;
        try { ok = on ? a.enable() : a.disable(); } catch (Exception ignored) { }
        if (!ok) { toast("Android didn't allow that here — opening Bluetooth settings"); startSafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
        ui.postDelayed(xmb::refresh, 1200);
    }

    private void btMenu() {
        if (bt() == null) { toast("No Bluetooth on this device"); return; }
        Level l = new Level("Bluetooth", null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            BluetoothAdapter a = bt();
            out.add(new Item("Bluetooth").glyph(XmbView.G_TOGGLE).sub(() -> a.isEnabled() ? "On" : "Off").a(() -> setBt(!a.isEnabled())));
            if (a.isEnabled()) {
                Set<BluetoothDevice> devs = null;
                try { devs = a.getBondedDevices(); } catch (Exception ignored) { }
                if (devs != null) for (BluetoothDevice d : devs) {
                    String name = d.getName() != null ? d.getName() : d.getAddress();
                    out.add(new Item(name).glyph(XmbView.G_GAMES).sub("Paired · A: connect").a(() -> btConnect(d, name))
                            .opts(() -> menu("Connect", (Runnable) () -> btConnect(d, name),
                                    "Disconnect", (Runnable) () -> btDisconnect(d, name))));
                }
            }
            out.add(new Item("Pair a new device").glyph(XmbView.G_ADD).sub("Opens Android's Bluetooth screen").a(() -> startSafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))));
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    // Android hides "connect" from ordinary apps; try it through the audio and controller profiles.
    private static final int[] PROFILES = {BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 4 /* HID host */};

    private void btConnect(BluetoothDevice d, String name) { btProfiles(d, name, "connect"); }
    private void btDisconnect(BluetoothDevice d, String name) { btProfiles(d, name, "disconnect"); }

    private void btProfiles(BluetoothDevice d, String name, String method) {
        BluetoothAdapter a = bt();
        final boolean[] any = {false};
        final int[] left = {PROFILES.length};
        for (int prof : PROFILES) {
            boolean asked = a.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int p, BluetoothProfile proxy) {
                    try {
                        Method m = proxy.getClass().getMethod(method, BluetoothDevice.class);
                        Object r = m.invoke(proxy, d);
                        if (Boolean.TRUE.equals(r)) any[0] = true;
                    } catch (Throwable ignored) { }
                    a.closeProfileProxy(p, proxy);
                    if (--left[0] == 0) done();
                }
                @Override public void onServiceDisconnected(int p) { }
                void done() {
                    if (any[0]) toast((method.equals("connect") ? "Connecting to " : "Disconnecting ") + name + "…");
                    else { toast("Android wouldn't let the launcher do that — opening Bluetooth settings"); startSafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
                }
            }, prof);
            if (!asked && --left[0] == 0 && !any[0]) startSafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    // Brightness, volume, storage

    private int brightness() {
        try { return Math.round(Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) * 100 / 255f); }
        catch (Exception e) { return 50; }
    }

    // ---- Display: dim / sleep while PocketBar is on screen, and the PSP lock screen ------------

    private static final int[] TIMES = {-1, 15, 30, 60, 120, 300, 600, 1800, 0};   // seconds; -1 = system, 0 = never
    private static final String[] DISP_PROFILES = {"idle", "music", "charge"};
    private static final String[] DISP_PROFILE_NAMES = {"Normally", "While music is playing", "While charging and playing music"};
    private long lastInput = android.os.SystemClock.uptimeMillis();
    private boolean dimmed;

    private static String timeName(int sec, boolean dim) {
        if (sec == -1) return dim ? "Off" : "System default";
        if (sec == 0) return dim ? "Off" : "Never";
        return sec < 60 ? sec + " seconds" : sec / 60 + (sec == 60 ? " minute" : " minutes");
    }

    private int profile() {
        MusicService m = MusicService.instance;
        boolean playing = m != null && m.isPlaying();
        if (playing && xmb.charging) return 2;
        return playing ? 1 : 0;
    }

    private int dimAfter(int p) { return prefs.getInt("disp_" + DISP_PROFILES[p] + "_dim", -1); }
    private int sleepAfter(int p) { return prefs.getInt("disp_" + DISP_PROFILES[p] + "_sleep", -1); }

    private boolean isAdmin() {
        return ((android.app.admin.DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE)).isAdminActive(new ComponentName(this, AdminReceiver.class));
    }

    /** Any button or touch: reset the timer. Returns true if it only woke a dimmed screen. */
    private boolean poke() {
        lastInput = android.os.SystemClock.uptimeMillis();
        boolean was = dimmed;
        undim();
        ui.removeCallbacks(displayTick); ui.post(displayTick);
        return was;
    }

    private void undim() {
        if (!dimmed) return;
        dimmed = false;
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE; getWindow().setAttributes(lp);
    }

    private final Runnable displayTick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            int p = profile(), dim = dimAfter(p), sleep = sleepAfter(p);
            android.view.Window win = getWindow();
            if (Dock.active(MainActivity.this)) {   // working on the monitor: Android's own timeout only
                win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); undim();
                ui.postDelayed(this, 5000); return;
            }
            if (dim <= 0 && sleep == -1) {          // all system default: let Android handle it
                win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); undim();
                ui.postDelayed(this, 5000); return;
            }
            win.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (sleep == -1) sleep = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 60000) / 1000;
            long idle = (android.os.SystemClock.uptimeMillis() - lastInput) / 1000;
            if (sleep > 0 && idle >= sleep) {
                if (isAdmin()) { undim(); ((android.app.admin.DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE)).lockNow(); }
                else win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);   // Android's own timer finishes the job
            } else if (dim > 0 && idle >= dim && !dimmed) {
                dimmed = true;
                android.view.WindowManager.LayoutParams lp = win.getAttributes(); lp.screenBrightness = 0.03f; win.setAttributes(lp);
            }
            ui.postDelayed(this, 1000);
        }
    };

    /** The home screen as it looks right now, at half size, for under the lock screen's peel. */
    private Bitmap snapshot() {
        try {
            View v = getWindow().getDecorView();
            if (v.getWidth() == 0) return null;
            Bitmap b = Bitmap.createBitmap(v.getWidth() / 2, v.getHeight() / 2, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(b); c.scale(0.5f, 0.5f);
            v.draw(c);
            return b;
        } catch (Throwable t) { return null; }
    }

    private void screenChanged(boolean on) {
        if (on) { poke(); return; }
        // screen went off: have the PSP lock screen ready for when it wakes up
        if (!prefs.getBoolean("pspLock", true)) return;
        if (Dock.active(this)) return;   // ClassicDesk is on the monitor: no PSP lock on the dark tablet
        prefs.edit().putInt("lockColor", xmb.themeColor).apply();
        // start it right away, while PocketBar is still in front (Android holds back later launches until the
        // user swipes); it waits on top so it's the first thing seen on wake, with Swipe or with None
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km.isKeyguardSecure()) return;
        LockActivity.behind = snapshot();
        LockActivity.homeBehind = resumed;
        try { startActivity(new Intent(this, LockActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)); } catch (Exception ignored) { }
    }

    private void displayMenu() {
        Level l = new Level("Display & lock screen", null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                final int pi = i;
                out.add(new Item(DISP_PROFILE_NAMES[i] + ": dim").glyph(XmbView.G_SETTINGS).sub(() -> "Dim after " + timeName(dimAfter(pi), true).toLowerCase())
                        .a(() -> timePicker(DISP_PROFILE_NAMES[pi] + ": dim the screen after", "disp_" + DISP_PROFILES[pi] + "_dim", true)));
                out.add(new Item(DISP_PROFILE_NAMES[i] + ": sleep").glyph(XmbView.G_SETTINGS).sub(() -> "Screen off after " + timeName(sleepAfter(pi), false).toLowerCase())
                        .a(() -> timePicker(DISP_PROFILE_NAMES[pi] + ": turn the screen off after", "disp_" + DISP_PROFILES[pi] + "_sleep", false)));
            }
            out.add(new Item("PSP lock screen").glyph(XmbView.G_TOGGLE)
                    .sub(() -> prefs.getBoolean("pspLock", true) ? "On: peel the corner, or press one face button 4 times" : "Off: Android's own lock screen")
                    .a(() -> prefs.edit().putBoolean("pspLock", !prefs.getBoolean("pspLock", true)).apply()));
            out.add(new Item("Lock screen wallpaper").glyph(XmbView.G_PHOTOS).sub(this::lockWallName).a(this::lockWallMenu));
            out.add(new Item("Let PocketBar turn the screen off").glyph(XmbView.G_TOGGLE)
                    .sub(() -> isAdmin() ? "Allowed" : "Needed for sleep times shorter than Android's, and for L2+R2+Select+Start to lock")
                    .a(() -> {
                        if (isAdmin()) { toast("Already allowed. To undo: Android settings → Security → Device admin apps"); return; }
                        startSafe(new Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                                .putExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, new ComponentName(this, AdminReceiver.class))
                                .putExtra(android.app.admin.DevicePolicyManager.EXTRA_ADD_EXPLANATION, "PocketBar only uses this to turn the screen off."));
                    }));
            out.add(new Item("Android screen lock").glyph(XmbView.G_SETTINGS).sub("The PSP lock screen needs this set to Swipe or None")
                    .a(() -> startSafe(new Intent("android.app.action.SET_NEW_PASSWORD"))));
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private void timePicker(String title, String key, boolean dim) {
        Level l = new Level(title, null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            for (int t : TIMES) {
                if (dim && t == 0) continue;           // "Off" covers it
                out.add(new Item(timeName(t, dim)).glyph(XmbView.G_TOGGLE).sub(() -> prefs.getInt(key, -1) == t ? "In use" : null)
                        .a(() -> { prefs.edit().putInt(key, t).apply(); poke(); xmb.back(); }));
            }
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private void brightnessMenu() {
        if (Compat.SDK >= 23 && !Settings.System.canWrite(this)) {
            toast("Allow PocketBar to change system settings, then come back");
            startSafe(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName())));
            return;
        }
        xmb.push(percentLevel("Brightness", brightness(), v -> {
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.max(3, v * 255 / 100));
        }, 10));
    }

    private int volume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / Math.max(1, max));
    }

    private void volumeMenu() {
        xmb.push(percentLevel("Volume", volume(), v -> {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max / 100f), AudioManager.FLAG_SHOW_UI);
        }, 0));
    }

    interface IntSet { void set(int v); }

    /** 100% at the top down to the minimum; moving the selection applies it straight away. */
    private Level percentLevel(String title, int current, IntSet set, int min) {
        List<Item> l = new ArrayList<>();
        int sel = 0;
        for (int v = 100, i = 0; v >= min; v -= 10, i++) {
            final int val = v;
            l.add(new Item(v + "%").glyph(XmbView.G_TOGGLE).a(() -> { set.set(val); xmb.back(); xmb.invalidate(); }));
            if (Math.abs(v - current) < 5) sel = i;
        }
        Level lv = new Level(title, l);
        lv.sel = sel;
        return lv;
    }

    private String storageText() {
        try {
            StatFs s = new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath());
            return sizeText(Compat.freeBytes(s)) + " free of " + sizeText(Compat.totalBytes(s));
        } catch (Exception e) { return "—"; }
    }

    // ---- Wallpaper & theme --------------------------------------------------------------------------

    private static final String[] COLOR_NAMES = {"Month color", "Blue", "Purple", "Green", "Red", "Orange", "Pink", "Teal", "Gold", "Black"};
    private static final int[] COLORS = {0, 0xFF1C3D8C, 0xFF5A2D8C, 0xFF1E7A3C, 0xFF9A1E2A, 0xFFB5651D, 0xFFB0407A, 0xFF13777A, 0xFF8C7A1C, 0xFF151515};
    // a different color each month, January to December
    private static final int[] MONTHS = {0xFF8C8C8C, 0xFF8C7A1C, 0xFF3C8C2D, 0xFFB0407A, 0xFF1E7A3C, 0xFF5A2D8C,
            0xFF13777A, 0xFF1C3D8C, 0xFF5A2D8C, 0xFFB5651D, 0xFF7A4A1E, 0xFF9A1E2A};

    private String colorName() { return COLOR_NAMES[Math.max(0, Math.min(COLOR_NAMES.length - 1, prefs.getInt("color", 0)))]; }

    private void applyLook() {
        int ci = prefs.getInt("color", 0);
        xmb.themeColor = ci == 0 ? MONTHS[java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)] : COLORS[ci];
        xmb.waveOn = prefs.getBoolean("wave", true);
        xmb.waveLite = prefs.getBoolean("waveLite", Compat.SDK < 21);   // older, slower devices start on the lighter wave
        xmb.wallpaper = null;
        if (prefs.contains("wallpaper")) {
            File f = new File(getFilesDir(), "wallpaper.jpg");
            if (f.exists()) xmb.wallpaper = BitmapFactory.decodeFile(f.getAbsolutePath());
        }
        xmb.invalidate();
    }

    private void themeMenu() {
        Level l = new Level("Wallpaper & theme", null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            out.add(new Item("Choose from gallery").glyph(XmbView.G_PHOTOS).sub("Pick a picture in your Photos or Gallery app").a(this::pickWallpaper));
            out.add(new Item("Browse my photos").glyph(XmbView.G_FOLDER).sub("Then press triangle (Y) on a photo: Set as wallpaper").a(() -> { xmb.back(); xmb.back(); xmb.cat = 1; xmb.invalidate(); }));
            if (prefs.contains("wallpaper")) out.add(new Item("Remove wallpaper").glyph(XmbView.G_TOGGLE).sub("Go back to the wave").a(() -> {
                prefs.edit().remove("wallpaper").apply(); new File(getFilesDir(), "wallpaper.jpg").delete(); applyLook(); xmb.refresh(); }));
            // On → Lite (fewer frames, for slower devices) → Off → On
            out.add(new Item("Wave").glyph(XmbView.G_TOGGLE).sub(() -> !prefs.getBoolean("wave", true) ? "Off"
                    : prefs.getBoolean("waveLite", Compat.SDK < 21) ? "Lite (smoother on slower devices)" : "On").a(() -> {
                boolean on = prefs.getBoolean("wave", true), lite = prefs.getBoolean("waveLite", Compat.SDK < 21);
                if (on && !lite) prefs.edit().putBoolean("waveLite", true).apply();
                else if (on) prefs.edit().putBoolean("wave", false).apply();
                else prefs.edit().putBoolean("wave", true).putBoolean("waveLite", false).apply();
                applyLook(); }));
            for (int i = 0; i < COLOR_NAMES.length; i++) {
                final int ci = i;
                out.add(new Item("Color: " + COLOR_NAMES[i]).glyph(XmbView.G_SETTINGS).sub(() -> prefs.getInt("color", 0) == ci ? "In use" : null)
                        .a(() -> { prefs.edit().putInt("color", ci).apply(); applyLook(); }));
            }
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private boolean pickForLock = false;

    private String lockWallName() {
        String w = prefs.getString("lockWall", "wave");
        return "own".equals(w) ? "Its own picture" : "home".equals(w) ? "Same as the home screen" : "Wave";
    }

    private void lockWallMenu() {
        Level l = new Level("Lock screen wallpaper", null);
        l.rebuild = () -> {
            List<Item> out = new ArrayList<>();
            out.add(new Item("Wave").glyph(XmbView.G_TOGGLE).sub("The default, in your theme color")
                    .a(() -> { prefs.edit().putString("lockWall", "wave").apply(); toast("Lock screen: wave"); xmb.back(); }));
            out.add(new Item("Same as the home screen").glyph(XmbView.G_PHOTOS).sub(() -> prefs.contains("wallpaper") ? "Use your home wallpaper" : "No home wallpaper set yet: shows the wave")
                    .a(() -> { prefs.edit().putString("lockWall", "home").apply(); toast("Lock screen: home wallpaper"); xmb.back(); }));
            out.add(new Item("Choose from gallery").glyph(XmbView.G_PHOTOS).sub("A picture just for the lock screen")
                    .a(() -> { pickForLock = true; pickWallpaper(); }));
            return out;
        };
        l.items = l.rebuild.get();
        xmb.push(l);
    }

    private void setLockWallpaper(File f) {
        bg.execute(() -> {
            int target = Math.max(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels);
            Bitmap b = decodeSampled(f, target / 2);
            if (b == null) { ui.post(() -> toast("Couldn't use that picture")); return; }
            try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "lockwall.jpg"))) {
                b.compress(Bitmap.CompressFormat.JPEG, 92, out);
            } catch (Exception e) { return; }
            ui.post(() -> { pickForLock = false; prefs.edit().putString("lockWall", "own").apply(); xmb.refresh(); toast("Lock screen wallpaper set"); });
        });
    }

    private void pickWallpaper() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(Intent.createChooser(i, "Choose a wallpaper"), REQ_WALLPAPER); }
        catch (Exception e) { toast("No gallery app found"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (widgets.onResult(req, res)) return;
        if (req == REQ_DELETE) { if (res == RESULT_OK) afterDelete(); else pendingDelete = null; return; }
        if (req == REQ_WALLPAPER && (res != RESULT_OK || data == null)) pickForLock = false;
        if (req == REQ_WALLPAPER && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            bg.execute(() -> {
                try {
                    File tmp = new File(getCacheDir(), "pick.img");
                    try (InputStream in = getContentResolver().openInputStream(u); FileOutputStream out = new FileOutputStream(tmp)) {
                        byte[] b = new byte[65536]; int n;
                        while ((n = in.read(b)) > 0) out.write(b, 0, n);
                    }
                    final boolean lock = pickForLock;
                    ui.post(() -> { if (lock) setLockWallpaper(tmp); else setWallpaper(tmp); });
                } catch (Exception e) { ui.post(() -> toast("Couldn't open that picture")); }
            });
        }
    }

    void setWallpaper(File f) {
        bg.execute(() -> {
            int target = Math.max(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels);
            Bitmap b = decodeSampled(f, target / 2);
            if (b == null) { ui.post(() -> toast("Couldn't use that picture")); return; }
            try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "wallpaper.jpg"))) {
                b.compress(Bitmap.CompressFormat.JPEG, 92, out);
            } catch (Exception e) { return; }
            ui.post(() -> { prefs.edit().putBoolean("wallpaper", true).apply(); applyLook(); xmb.refresh(); toast("Wallpaper set"); });
        });
    }

    // ---- updates ----------------------------------------------------------------------------------

    private void checkUpdate() {
        toast("Checking for updates…");
        Updater.check(this, (msg, install) -> {
            if (install == null) { toast(msg); return; }
            menu(msg, (Runnable) null,
                    "Download and install", (Runnable) () -> {
                        if (!Updater.canInstall(this)) {
                            toast("Allow PocketBar to install apps, then choose Check for updates again");
                            startSafe(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                        } else install.run();
                    },
                    "Not now", (Runnable) null);
        });
    }
}
