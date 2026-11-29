package com.pocketbar.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Two-pane file manager in the spirit of the UnleashX dashboard on the original Xbox.
 * L1/L2 focus the left pane, R1/R2 the right. A opens, B goes up, Y marks, Start opens the menu.
 * Copy, move and unzip go into the folder shown in the other pane.
 */
public class FilesActivity extends Activity {

    /** One side of the screen. dir == null means the drive list. */
    static class Pane {
        File dir; int cursor, top;
        final Set<String> marked = new HashSet<>();
        final List<Entry> items = new ArrayList<>();
    }

    static class Entry {
        final File f; final String name; final boolean up, drive;
        Entry(File f, String name, boolean up, boolean drive) { this.f = f; this.name = name; this.up = up; this.drive = drive; }
        boolean isDir() { return up || drive || f.isDirectory(); }
    }

    private final Pane[] panes = {new Pane(), new Pane()};
    private int focus = 0;
    private Screen screen;
    private OskView osk;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private int theme = 0xFF1C3D8C;

    // context menu
    private List<String> menuItems; private List<Runnable> menuActions; private String menuTitle; private int menuSel;
    // busy overlay
    private volatile String busy; private volatile boolean cancel;
    private String toast; private long toastUntil;
    private int hatX, hatY;
    private boolean ltDown, rtDown;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // allow handing file:// links to other apps (targetSdk 28 launcher)
        android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
        theme = getSharedPreferences("pocketbar", MODE_PRIVATE).getInt("lockColor", theme);
        FrameLayout root = new FrameLayout(this);
        screen = new Screen(this);
        root.addView(screen);
        osk = new OskView(this);
        root.addView(osk, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        List<Entry> drives = drives();
        panes[0].dir = drives.get(0).f;
        panes[1].dir = drives.size() > 1 ? drives.get(1).f : null;
        load(panes[0]); load(panes[1]);
    }

    // ---- listing -------------------------------------------------------------------------------

    private List<Entry> drives() {
        List<Entry> out = new ArrayList<>();
        out.add(new Entry(android.os.Environment.getExternalStorageDirectory(), "Internal storage", false, true));
        File[] dirs = getExternalFilesDirs(null);
        int n = 1;
        for (int i = 1; i < dirs.length; i++) {
            if (dirs[i] == null) continue;
            String p = dirs[i].getAbsolutePath();
            int cut = p.indexOf("/Android/");
            if (cut > 0) out.add(new Entry(new File(p.substring(0, cut)), n++ == 1 ? "SD card" : "Drive " + n, false, true));
        }
        return out;
    }

    private boolean isDriveRoot(File f) {
        for (Entry d : drives()) if (d.f.equals(f)) return true;
        return false;
    }

    private void load(Pane p) {
        p.items.clear();
        if (p.dir == null) { p.items.addAll(drives()); }
        else {
            p.items.add(new Entry(isDriveRoot(p.dir) ? null : p.dir.getParentFile(), "..", true, false));
            File[] fs = p.dir.listFiles();
            if (fs != null) {
                Arrays.sort(fs, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
                for (File f : fs) p.items.add(new Entry(f, f.getName(), false, false));
            }
        }
        p.marked.retainAll(names(p));
        p.cursor = Math.max(0, Math.min(p.cursor, p.items.size() - 1));
        screen.invalidate();
    }

    private Set<String> names(Pane p) { Set<String> s = new HashSet<>(); for (Entry e : p.items) if (!e.up && !e.drive) s.add(e.name); return s; }

    private void enter(Pane p, File dir, String selectName) {
        p.dir = dir; p.cursor = 0; p.top = 0; p.marked.clear();
        load(p);
        if (selectName != null) for (int i = 0; i < p.items.size(); i++) if (p.items.get(i).name.equals(selectName) || (p.items.get(i).f != null && p.items.get(i).f.getName().equals(selectName))) { p.cursor = i; break; }
    }

    private void goUp(Pane p) {
        if (p.dir == null) { finish(); return; }
        String from = p.dir.getName();
        enter(p, isDriveRoot(p.dir) ? null : p.dir.getParentFile(), from);
        Sounds.back();
    }

    private void open(Pane p) {
        if (p.items.isEmpty()) return;
        Entry e = p.items.get(p.cursor);
        if (e.up) { goUp(p); return; }
        if (e.isDir()) { Sounds.ok(); enter(p, e.f, null); return; }
        Sounds.ok();
        String ext = ext(e.name);
        if (ext.equals("zip")) { unzip(java.util.Collections.singletonList(e.f)); return; }
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null && mime.startsWith("video/")) {
            ArrayList<String> one = new ArrayList<>(); one.add(e.f.getAbsolutePath());
            startActivity(new Intent(this, VideoActivity.class).putStringArrayListExtra("files", one).putExtra("index", 0));
            return;
        }
        if (ext.equals("apk")) mime = "application/vnd.android.package-archive";
        try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(e.f), mime != null ? mime : "*/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception ex) { say("No app can open this file"); }
    }

    private static String ext(String n) { int i = n.lastIndexOf('.'); return i < 0 ? "" : n.substring(i + 1).toLowerCase(Locale.ROOT); }

    /** Marked files, or the one under the cursor if nothing is marked. */
    private List<File> targets(Pane p) {
        List<File> out = new ArrayList<>();
        for (Entry e : p.items) if (!e.up && !e.drive && p.marked.contains(e.name)) out.add(e.f);
        if (out.isEmpty() && !p.items.isEmpty()) { Entry e = p.items.get(p.cursor); if (!e.up && !e.drive) out.add(e.f); }
        return out;
    }

    // ---- the Start menu ------------------------------------------------------------------------

    private void openMenu() {
        Pane p = panes[focus], other = panes[1 - focus];
        List<File> t = targets(p);
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        if (p.dir != null) {
            names.add("Select all"); acts.add(() -> { p.marked.addAll(names(p)); });
            names.add("Select none"); acts.add(() -> p.marked.clear());
        }
        if (t.size() == 1) { names.add("Rename"); acts.add(() -> rename(t.get(0))); }
        if (!t.isEmpty() && other.dir != null) {
            names.add("Copy to other side"); acts.add(() -> transfer(t, other.dir, false));
            names.add("Move to other side"); acts.add(() -> transfer(t, other.dir, true));
        }
        if (!t.isEmpty()) { names.add("Delete"); acts.add(() -> confirmDelete(t)); }
        boolean allZip = !t.isEmpty();
        for (File f : t) if (!ext(f.getName()).equals("zip")) allZip = false;
        if (allZip) { names.add(other.dir != null ? "Unzip to other side" : "Unzip here"); acts.add(() -> unzip(t)); }
        else if (!t.isEmpty()) { names.add("Zip"); acts.add(() -> zip(t)); }
        if (p.dir != null) {
            names.add("New folder"); acts.add(this::newFolder);
            names.add("Refresh"); acts.add(() -> { load(panes[0]); load(panes[1]); });
        }
        if (names.isEmpty()) return;
        String what = t.isEmpty() ? (p.dir == null ? "Drives" : p.dir.getName()) : t.size() == 1 ? t.get(0).getName() : t.size() + " items";
        showMenu(what, names, acts);
    }

    private void showMenu(String title, List<String> names, List<Runnable> acts) {
        menuTitle = title; menuItems = names; menuActions = acts; menuSel = 0;
        Sounds.ok(); screen.invalidate();
    }

    private void closeMenu() { menuItems = null; screen.invalidate(); }

    private void confirmDelete(List<File> t) {
        showMenu("Delete " + (t.size() == 1 ? t.get(0).getName() : t.size() + " items") + "?",
                Arrays.asList("No", "Yes, delete"),
                Arrays.<Runnable>asList(() -> { }, () -> run("Deleting", () -> { for (File f : t) { if (cancel) break; step(f.getName()); deleteTree(f); } })));
    }

    private void rename(File f) {
        osk.open("Rename " + f.getName(), f.getName(), false, new OskView.Listener() {
            @Override public void onDone(String text) {
                text = text.trim();
                if (text.isEmpty() || text.contains("/") || text.equals(f.getName())) return;
                File to = new File(f.getParentFile(), text);
                if (to.exists()) { say("Something with that name is already there"); return; }
                if (f.renameTo(to)) { say("Renamed"); panes[focus].marked.clear(); load(panes[0]); load(panes[1]); }
                else say("Couldn't rename (the SD card may be read-only for apps)");
            }
            @Override public void onCancel() { }
        });
    }

    private void newFolder() {
        File dir = panes[focus].dir;
        osk.open("New folder name", "New folder", false, new OskView.Listener() {
            @Override public void onDone(String text) {
                text = text.trim();
                if (text.isEmpty() || text.contains("/")) return;
                File f = new File(dir, text);
                if (f.mkdirs()) { load(panes[0]); load(panes[1]); enter(panes[focus], dir, text); }
                else say("Couldn't make the folder");
            }
            @Override public void onCancel() { }
        });
    }

    private void transfer(List<File> t, File dest, boolean move) {
        for (File f : t) if (dest.getAbsolutePath().startsWith(f.getAbsolutePath() + "/") || dest.equals(f)) { say("Can't put a folder inside itself"); return; }
        run(move ? "Moving" : "Copying", () -> {
            for (File f : t) {
                if (cancel) break;
                File to = freeName(dest, f.getName());
                if (move && f.getParentFile() != null && f.getParentFile().equals(dest)) continue;
                if (move && f.renameTo(to)) { step(f.getName()); continue; }   // same drive: instant
                copyTree(f, to);
                if (move && !cancel) deleteTree(f);
            }
        });
    }

    private void zip(List<File> t) {
        File dir = t.get(0).getParentFile();
        String base = t.size() == 1 ? t.get(0).getName().replaceFirst("\\.[^.]+$", "") : "Archive";
        osk.open("Name of the zip", base, false, new OskView.Listener() {
            @Override public void onDone(String text) {
                text = text.trim(); if (text.isEmpty()) return;
                if (!text.toLowerCase(Locale.ROOT).endsWith(".zip")) text += ".zip";
                File out = freeName(dir, text);
                run("Zipping", () -> {
                    try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
                        for (File f : t) addToZip(z, f, f.getName());
                    }
                    if (cancel) out.delete();
                });
            }
            @Override public void onCancel() { }
        });
    }

    private void unzip(List<File> t) {
        File dest = panes[1 - focus].dir != null ? panes[1 - focus].dir : t.get(0).getParentFile();
        run("Unzipping", () -> {
            for (File zf : t) {
                if (cancel) break;
                File out = freeName(dest, zf.getName().replaceFirst("(?i)\\.zip$", ""));
                out.mkdirs();
                String root = out.getCanonicalPath() + File.separator;
                try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new FileInputStream(zf)))) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null && !cancel) {
                        File f = new File(out, e.getName());
                        if (!f.getCanonicalPath().startsWith(root)) continue;   // ignore entries that try to escape the folder
                        step(e.getName());
                        if (e.isDirectory()) { f.mkdirs(); continue; }
                        f.getParentFile().mkdirs();
                        try (OutputStream o = new FileOutputStream(f)) { pipe(z, o); }
                    }
                }
            }
        });
    }

    // ---- file work (background) ----------------------------------------------------------------

    interface Job { void go() throws Exception; }

    private void run(String what, Job job) {
        cancel = false; busy = what + "…"; screen.invalidate();
        bg.execute(() -> {
            String err = null;
            try { job.go(); } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            ui.post(() -> {
                busy = null;
                for (Pane p : panes) p.marked.clear();
                load(panes[0]); load(panes[1]);
                say(cancel ? "Stopped" : fe != null ? "Failed: " + fe + " (the SD card may be read-only for apps)" : "Done");
            });
        });
    }

    private void step(String name) { busy = busy.split("\n")[0] + "\n" + name; ui.post(screen::invalidate); }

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
            if (!to.mkdirs() && !to.isDirectory()) throw new Exception("can't write " + to.getName());
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(to, k.getName()));
        } else {
            step(from.getName());
            try (InputStream i = new FileInputStream(from); OutputStream o = new FileOutputStream(to)) { pipe(i, o); }
            to.setLastModified(from.lastModified());
        }
    }

    private void deleteTree(File f) {
        if (f.isDirectory()) { File[] kids = f.listFiles(); if (kids != null) for (File k : kids) deleteTree(k); }
        f.delete();
    }

    private void addToZip(ZipOutputStream z, File f, String path) throws Exception {
        if (cancel) return;
        if (f.isDirectory()) {
            z.putNextEntry(new ZipEntry(path + "/")); z.closeEntry();
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) addToZip(z, k, path + "/" + k.getName());
        } else {
            step(f.getName());
            z.putNextEntry(new ZipEntry(path));
            try (InputStream i = new FileInputStream(f)) { pipe(i, z); }
            z.closeEntry();
        }
    }

    private void pipe(InputStream i, OutputStream o) throws Exception {
        byte[] b = new byte[1 << 16]; int n;
        while ((n = i.read(b)) > 0) { if (cancel) throw new Exception("stopped"); o.write(b, 0, n); }
    }

    private void say(String s) { toast = s; toastUntil = System.currentTimeMillis() + 2500; screen.invalidate(); }

    // ---- input ---------------------------------------------------------------------------------

    private void setFocus(int f) { if (focus != f) { focus = f; Sounds.tick(); screen.invalidate(); } }

    private void moveCursor(int d) {
        Pane p = panes[focus];
        if (p.items.isEmpty()) return;
        int n = Math.max(0, Math.min(p.items.size() - 1, p.cursor + d));
        if (n != p.cursor) { p.cursor = n; Sounds.tick(); screen.invalidate(); }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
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
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: goUp(p); break;
            case KeyEvent.KEYCODE_BUTTON_Y: {
                if (p.items.isEmpty()) break;
                Entry en = p.items.get(p.cursor);
                if (en.up || en.drive) break;
                if (!p.marked.remove(en.name)) p.marked.add(en.name);
                Sounds.tick(); screen.invalidate(); break;
            }
            case KeyEvent.KEYCODE_BUTTON_X: {   // jump the other pane to this folder, like UnleashX's "same path"
                Pane o = panes[1 - focus]; enter(o, p.dir, null); Sounds.ok(); break;
            }
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MENU: openMenu(); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: setFocus(1 - focus); break;
        }
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK || e.getAction() != MotionEvent.ACTION_MOVE)
            return super.onGenericMotionEvent(e);
        // D-pad as hat axes, triggers as analog axes
        int hx = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), hy = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
        if (hy != hatY && hy != 0) key(hy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
        if (hx != hatX && hx != 0) key(hx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
        hatX = hx; hatY = hy;
        boolean lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.5f;
        boolean rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.5f;
        if (lt && !ltDown) setFocus(0);
        if (rt && !rtDown) setFocus(1);
        ltDown = lt; rtDown = rt;
        float sy = e.getAxisValue(MotionEvent.AXIS_Y);
        if (Math.abs(sy) > 0.6f) moveCursor(sy < 0 ? -1 : 1);
        return true;
    }

    @Override protected void onResume() { super.onResume(); load(panes[0]); load(panes[1]); }
    @Override protected void onDestroy() { cancel = true; bg.shutdownNow(); super.onDestroy(); }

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
            String path = pn.dir == null ? "Drives" : pretty(pn.dir);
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
                boolean cur = pn.top + i == pn.cursor, mark = pn.marked.contains(e.name) && !e.up && !e.drive;
                if (cur) {
                    p.setColor(on ? theme : 0x55FFFFFF);
                    c.drawRoundRect(new RectF(x + 4 * d, ry + 1 * d, x + pw - 4 * d, ry + rowH - 1 * d), 5 * d, 5 * d, p);
                }
                if (mark) { p.setColor(0xFFFFD040); c.drawRect(x + 4 * d, ry + 3 * d, x + 8 * d, ry + rowH - 3 * d, p); }
                // icon
                float ix = x + ip + 4 * d, iy = ry + rowH * 0.25f, is = rowH * 0.5f;
                if (e.isDir()) {
                    p.setColor(e.up ? 0xFFBBBBBB : e.drive ? 0xFF9FD0FF : 0xFFF5C542);
                    c.drawRoundRect(new RectF(ix, iy + is * 0.15f, ix + is * 1.25f, iy + is), 2 * d, 2 * d, p);
                    c.drawRect(ix, iy, ix + is * 0.55f, iy + is * 0.3f, p);
                } else {
                    p.setColor(0xFFE8E8E8);
                    c.drawRect(ix + is * 0.15f, iy - is * 0.05f, ix + is, iy + is, p);
                }
                // name + size
                p.setTextSize(rowH * 0.5f);
                p.setColor(mark ? 0xFFFFD040 : Color.WHITE);
                String size = e.up ? "" : e.drive ? free(e.f) + " free" : e.f.isDirectory() ? "<DIR>" : bytes(e.f.length());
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
            int files = 0; for (Entry e : pn.items) if (!e.up && !e.drive) files++;
            String foot = pn.dir == null ? pn.items.size() + " drives" :
                    files + " items" + (pn.marked.isEmpty() ? "" : " · " + pn.marked.size() + " marked") + "   ·   " + free(pn.dir) + " free";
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
            float mw = Math.min(w * 0.6f, 460 * d), lh = rowH * 0.8f, mh = lh * (lines.length + 1);
            RectF r = new RectF(w / 2f - mw / 2, h / 2f - mh / 2, w / 2f + mw / 2, h / 2f + mh / 2);
            p.setColor(0xF0202838); c.drawRoundRect(r, 10 * d, 10 * d, p);
            p.setColor(Color.WHITE); p.setTextSize(rowH * 0.5f); p.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < lines.length; i++) c.drawText(ellipsizeStart(lines[i], mw - 30 * d), w / 2f, r.top + lh * (1.1f + i), p);
            postInvalidateDelayed(200);
        }

        private String ellipsizeStart(String s, float max) {
            if (p.measureText(s) <= max) return s;
            while (s.length() > 1 && p.measureText("…" + s) > max) s = s.substring(1);
            return "…" + s;
        }
    }

    private String pretty(File dir) {
        String a = dir.getAbsolutePath();
        for (Entry d : drives()) {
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
