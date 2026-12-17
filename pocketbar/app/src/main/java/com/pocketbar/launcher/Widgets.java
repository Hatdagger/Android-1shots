package com.pocketbar.launcher;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import com.pocketbar.launcher.XmbView.Item;
import com.pocketbar.launcher.XmbView.Level;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Android home screen widgets on PocketBar's portrait home screen.
 * They sit in a column under the big clock / music controls; the app shortcuts move down below them.
 * Long-press empty home space → "Add a widget". Long-press a widget → resize, move, remove.
 */
final class Widgets {
    static final int REQ_BIND = 20, REQ_CONFIG = 21, REQ_RECONFIG = 22;
    private static final int HOST_ID = 0x5042;   // "PB"
    private static final int STEP_DP = 40, MIN_DP = 40;

    private final MainActivity act;
    private final XmbView xmb;
    private final SharedPreferences prefs;
    private final AppWidgetManager mgr;
    private final AppWidgetHost host;
    private final ScrollView scroll;
    private final LinearLayout column;
    private final float dp;
    private boolean show;

    Widgets(MainActivity act, XmbView xmb, FrameLayout root) {
        this.act = act; this.xmb = xmb;
        prefs = act.getSharedPreferences("pocketbar", Context.MODE_PRIVATE);
        mgr = AppWidgetManager.getInstance(act);
        host = new AppWidgetHost(act.getApplicationContext(), HOST_ID);
        dp = act.getResources().getDisplayMetrics().density;

        scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFocusable(false);
        // keep D-pad / controller focus on PocketBar itself; widgets are touch-only
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        column = new LinearLayout(act);
        column.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(column, new FrameLayout.LayoutParams(-1, -2));
        scroll.setVisibility(View.GONE);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -2));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            float h = column.getChildCount() == 0 ? 0 : scroll.getHeight();
            if (h != xmb.widgetsH) { xmb.widgetsH = h; xmb.invalidate(); }
        });

        load();
    }

    // ---- lifecycle ---------------------------------------------------------------------------

    void start() { try { host.startListening(); } catch (Exception ignored) { } }
    void stop() { try { host.stopListening(); } catch (Exception ignored) { } }

    /** Called by XmbView: show the widgets only on the portrait home screen (not under a tab, menu or landscape). */
    void place(boolean show, int top, int bottomGap) {
        this.show = show;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) scroll.getLayoutParams();
        if (lp.topMargin != top || lp.bottomMargin != bottomGap) {
            lp.topMargin = top; lp.bottomMargin = bottomGap;
            scroll.setLayoutParams(lp);
        }
        updateVisibility();
    }

    private void updateVisibility() {
        // INVISIBLE (not GONE) while a tab or menu covers home, so the app grid below doesn't jump
        int v = column.getChildCount() == 0 ? View.GONE : show ? View.VISIBLE : View.INVISIBLE;
        if (scroll.getVisibility() != v) scroll.setVisibility(v);
    }

    // ---- saved widgets -----------------------------------------------------------------------

    private List<String> ids() {
        String s = prefs.getString("widgets", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }
    private void saveIds(List<String> l) { prefs.edit().putString("widgets", Compat.join("\n", l)).apply(); }

    private void load() {
        column.removeAllViews();
        List<String> keep = new ArrayList<>();
        for (String s : ids()) {
            int id;
            try { id = Integer.parseInt(s); } catch (NumberFormatException e) { continue; }
            AppWidgetProviderInfo info = mgr.getAppWidgetInfo(id);
            if (info == null) { try { host.deleteAppWidgetId(id); } catch (Exception ignored) { } continue; }   // its app was uninstalled
            keep.add(s);
            addView(id, info);
        }
        saveIds(keep);
        // clean up ids left behind by a cancelled add
        if (Compat.SDK >= 26) {
            try {
                for (int id : host.getAppWidgetIds()) if (!keep.contains(String.valueOf(id))) host.deleteAppWidgetId(id);
            } catch (Exception ignored) { }
        }
        updateVisibility();
    }

    private int heightDp(int id, AppWidgetProviderInfo info) {
        int def = Math.max(MIN_DP, Math.round(info.minHeight / dp));
        return prefs.getInt("wh_" + id, def);
    }

    private int widthDp() {
        android.util.DisplayMetrics m = act.getResources().getDisplayMetrics();
        return Math.round(Math.min(m.widthPixels, m.heightPixels) / dp) - 16;   // portrait width minus side margins
    }

    private void addView(int id, AppWidgetProviderInfo info) {
        AppWidgetHostView v;
        try { v = host.createView(act, id, info); } catch (Exception e) { return; }
        int hDp = heightDp(id, info), wDp = widthDp();
        try { v.updateAppWidgetSize(null, wDp, hDp, wDp, hDp); } catch (Exception ignored) { }
        Cell cell = new Cell(act, id);
        cell.addView(v, new FrameLayout.LayoutParams(-1, Math.round(hDp * dp)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(Math.round(8 * dp), Math.round(4 * dp), Math.round(8 * dp), Math.round(4 * dp));
        column.addView(cell, lp);
    }

    private Cell cellFor(int id) {
        for (int i = 0; i < column.getChildCount(); i++) { Cell c = (Cell) column.getChildAt(i); if (c.id == id) return c; }
        return null;
    }

    // ---- adding ------------------------------------------------------------------------------

    /** Lists every widget installed apps offer, in the portrait panel. */
    void pick() {
        PackageManager pm = act.getPackageManager();
        List<AppWidgetProviderInfo> all;
        try { all = mgr.getInstalledProviders(); } catch (Exception e) { all = new ArrayList<>(); }
        List<Object[]> rows = new ArrayList<>();
        int iconPx = Math.round(48 * dp);
        for (AppWidgetProviderInfo info : all) {
            String pkg = info.provider.getPackageName();
            String app;
            try { app = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); } catch (Exception e) { app = pkg; }
            String label = Compat.SDK >= 21 ? info.loadLabel(pm) : info.label;
            if (label == null || label.isEmpty()) label = app;
            Bitmap icon = null;
            try {
                Drawable d = Compat.SDK >= 21 ? info.loadIcon(act, act.getResources().getDisplayMetrics().densityDpi)
                        : pm.getDrawable(pkg, info.icon, null);
                if (d == null) d = pm.getApplicationIcon(pkg);
                icon = MainActivity.toBitmap(d, iconPx);
            } catch (Exception ignored) { }
            int cw = Math.max(1, (int) Math.ceil((info.minWidth / dp + 30) / 70f));
            int ch = Math.max(1, (int) Math.ceil((info.minHeight / dp + 30) / 70f));
            rows.add(new Object[]{app, label, icon, info, cw + " × " + ch});
        }
        Collections.sort(rows, (a, b) -> {
            int c = ((String) a[0]).compareToIgnoreCase((String) b[0]);
            return c != 0 ? c : ((String) a[1]).compareToIgnoreCase((String) b[1]);
        });
        List<Item> items = new ArrayList<>();
        for (Object[] r : rows) {
            AppWidgetProviderInfo info = (AppWidgetProviderInfo) r[3];
            String title = r[1].equals(r[0]) ? (String) r[0] : r[0] + " · " + r[1];
            items.add(new Item(title).sub("Size " + r[4]).icon((Bitmap) r[2]).a(() -> { xmb.closePanel(); bind(info); }));
        }
        if (items.isEmpty()) items.add(new Item("No widgets found").sub("Installed apps don't offer any widgets"));
        xmb.openPanel(4, new Level("Add a widget", items));
    }

    private void bind(AppWidgetProviderInfo info) {
        int id;
        try { id = host.allocateAppWidgetId(); } catch (Exception e) { act.toast("Couldn't add that widget"); return; }
        boolean ok;
        try {
            ok = Compat.SDK >= 21 ? mgr.bindAppWidgetIdIfAllowed(id, info.getProfile(), info.provider, null)
                    : mgr.bindAppWidgetIdIfAllowed(id, info.provider);
        } catch (Exception e) { ok = false; }
        if (ok) { configure(id); return; }
        // first time: Android asks once whether PocketBar may add widgets
        pending(id);
        Intent i = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider);
        if (Compat.SDK >= 21) i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.getProfile());
        try { act.startActivityForResult(i, REQ_BIND); }
        catch (Exception e) { drop(id); act.toast("This device won't let PocketBar add widgets"); }
    }

    private void configure(int id) {
        AppWidgetProviderInfo info = mgr.getAppWidgetInfo(id);
        if (info == null) { drop(id); return; }
        if (info.configure == null) { finish(id); return; }
        pending(id);
        if (!startConfigure(id, info, REQ_CONFIG)) finish(id);   // no settings screen we can open: add it as is
    }

    private boolean startConfigure(int id, AppWidgetProviderInfo info, int req) {
        try {
            if (Compat.SDK >= 21) host.startAppWidgetConfigureActivityForResult(act, id, 0, req, null);
            else act.startActivityForResult(new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                    .setComponent(info.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), req);
            return true;
        } catch (Exception e) { return false; }
    }

    private void pending(int id) { prefs.edit().putInt("widgetPending", id).apply(); }
    private int takePending() { int id = prefs.getInt("widgetPending", -1); prefs.edit().remove("widgetPending").apply(); return id; }

    /** MainActivity forwards activity results here; true when it was one of ours. */
    boolean onResult(int req, int res) {
        if (req == REQ_RECONFIG) return true;
        if (req != REQ_BIND && req != REQ_CONFIG) return false;
        int id = takePending();
        if (id == -1) return true;
        if (res != android.app.Activity.RESULT_OK) { drop(id); return true; }
        if (req == REQ_BIND) configure(id); else finish(id);
        return true;
    }

    private void finish(int id) {
        AppWidgetProviderInfo info = mgr.getAppWidgetInfo(id);
        if (info == null) { drop(id); return; }
        List<String> l = ids(); l.add(String.valueOf(id)); saveIds(l);
        addView(id, info);
        updateVisibility();
        xmb.invalidate();
    }

    private void drop(int id) { try { host.deleteAppWidgetId(id); } catch (Exception ignored) { } }

    // ---- per-widget menu ---------------------------------------------------------------------

    private void options(int id) {
        AppWidgetProviderInfo info = mgr.getAppWidgetInfo(id);
        if (info == null) { remove(id); return; }
        List<Object> m = new ArrayList<>(Arrays.asList(
                "Make taller", (Runnable) () -> resize(id, STEP_DP),
                "Make shorter", (Runnable) () -> resize(id, -STEP_DP),
                "Move up", (Runnable) () -> move(id, -1),
                "Move down", (Runnable) () -> move(id, 1)));
        if (info.configure != null) { m.add("Widget settings"); m.add((Runnable) () -> startConfigure(id, info, REQ_RECONFIG)); }
        m.add("Remove widget"); m.add((Runnable) () -> remove(id));
        act.menu(m.toArray());
    }

    private void resize(int id, int byDp) {
        AppWidgetProviderInfo info = mgr.getAppWidgetInfo(id);
        Cell c = cellFor(id);
        if (info == null || c == null) return;
        int h = Math.max(MIN_DP, heightDp(id, info) + byDp);
        prefs.edit().putInt("wh_" + id, h).apply();
        View v = c.getChildAt(0);
        ViewGroup.LayoutParams lp = v.getLayoutParams(); lp.height = Math.round(h * dp); v.setLayoutParams(lp);
        int w = widthDp();
        if (v instanceof AppWidgetHostView) try { ((AppWidgetHostView) v).updateAppWidgetSize(null, w, h, w, h); } catch (Exception ignored) { }
    }

    private void move(int id, int d) {
        List<String> l = ids(); String k = String.valueOf(id);
        int i = l.indexOf(k), j = i + d;
        if (i < 0 || j < 0 || j >= l.size()) return;
        Collections.swap(l, i, j); saveIds(l);
        Cell c = cellFor(id);
        if (c == null) return;
        int at = column.indexOfChild(c);
        ViewGroup.LayoutParams lp = c.getLayoutParams();
        column.removeView(c);
        column.addView(c, Math.max(0, Math.min(column.getChildCount(), at + d)), lp);
    }

    private void remove(int id) {
        List<String> l = ids(); l.remove(String.valueOf(id)); saveIds(l);
        prefs.edit().remove("wh_" + id).apply();
        drop(id);
        Cell c = cellFor(id);
        if (c != null) column.removeView(c);
        updateVisibility();
        xmb.invalidate();
    }

    /** Holds one widget; a long press anywhere on it opens PocketBar's menu instead of reaching the widget. */
    private final class Cell extends FrameLayout {
        final int id;
        private float downX, downY;
        private boolean fired, cancelled;
        private final int slop;
        private final Runnable longPress = this::longPressed;
        private void longPressed() {
            fired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            options(id);
        }

        Cell(Context c, int id) { super(c); this.id = id; slop = ViewConfiguration.get(c).getScaledTouchSlop(); }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fired = cancelled = false; downX = e.getX(); downY = e.getY();
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) removeCallbacks(longPress);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    break;
            }
            if (fired) {
                // the long press was ours: tell the widget its touch is over, then swallow the rest
                if (!cancelled) {
                    cancelled = true;
                    MotionEvent c = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, e.getX(), e.getY(), 0);
                    super.dispatchTouchEvent(c);
                    c.recycle();
                }
                return true;
            }
            super.dispatchTouchEvent(e);
            return true;   // keep getting the gesture even over parts of the widget that aren't buttons
        }
    }
}
