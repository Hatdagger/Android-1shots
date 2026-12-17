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
import android.view.View;

import com.pocketbar.launcher.XmbView.Item;
import com.pocketbar.launcher.XmbView.Level;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Android home screen widgets on PocketBar's portrait home screen.
 * This class talks to Android (adding, setting up and removing widgets); HomeGrid places and sizes them.
 * Long-press empty home space → "Add a widget".
 */
final class Widgets {
    static final int REQ_BIND = 20, REQ_CONFIG = 21, REQ_RECONFIG = 22;
    private static final int HOST_ID = 0x5042;   // "PB"

    private final MainActivity act;
    private final XmbView xmb;
    private final SharedPreferences prefs;
    private final AppWidgetManager mgr;
    private final AppWidgetHost host;
    private final float dp;
    /** Run after a widget is added or removed (HomeGrid lays the home screen out again). */
    Runnable onChange;

    Widgets(MainActivity act, XmbView xmb) {
        this.act = act; this.xmb = xmb;
        prefs = act.getSharedPreferences("pocketbar", Context.MODE_PRIVATE);
        mgr = AppWidgetManager.getInstance(act);
        host = new AppWidgetHost(act.getApplicationContext(), HOST_ID);
        dp = act.getResources().getDisplayMetrics().density;
        load();
    }

    // ---- lifecycle ---------------------------------------------------------------------------

    void start() { try { host.startListening(); } catch (Exception ignored) { } }
    void stop() { try { host.stopListening(); } catch (Exception ignored) { } }

    // ---- saved widgets -----------------------------------------------------------------------

    private List<String> ids() {
        String s = prefs.getString("widgets", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }
    private void saveIds(List<String> l) { prefs.edit().putString("widgets", Compat.join("\n", l)).apply(); }

    List<Integer> idList() {
        List<Integer> out = new ArrayList<>();
        for (String s : ids()) try { out.add(Integer.parseInt(s)); } catch (NumberFormatException ignored) { }
        return out;
    }

    private void load() {
        List<String> keep = new ArrayList<>();
        for (String s : ids()) {
            int id;
            try { id = Integer.parseInt(s); } catch (NumberFormatException e) { continue; }
            if (mgr.getAppWidgetInfo(id) == null) { try { host.deleteAppWidgetId(id); } catch (Exception ignored) { } continue; }   // its app was uninstalled
            keep.add(s);
        }
        saveIds(keep);
        // clean up ids left behind by a cancelled add
        if (Compat.SDK >= 26) {
            try {
                for (int id : host.getAppWidgetIds()) if (!keep.contains(String.valueOf(id))) host.deleteAppWidgetId(id);
            } catch (Exception ignored) { }
        }
    }

    AppWidgetProviderInfo info(int id) { try { return mgr.getAppWidgetInfo(id); } catch (Exception e) { return null; } }

    /** The live view of a saved widget, or null when Android no longer knows it. */
    View view(int id) {
        AppWidgetProviderInfo info = info(id);
        if (info == null) return null;
        try {
            AppWidgetHostView v = host.createView(act, id, info);
            v.setPadding(0, 0, 0, 0);
            return v;
        } catch (Exception e) { return null; }
    }

    /** Tell a widget its new size so it can rearrange itself. */
    void resized(View v, int wDp, int hDp) {
        if (v instanceof AppWidgetHostView) try { ((AppWidgetHostView) v).updateAppWidgetSize(null, wDp, hDp, wDp, hDp); } catch (Exception ignored) { }
    }

    boolean configurable(int id) { AppWidgetProviderInfo i = info(id); return i != null && i.configure != null; }

    void reconfigure(int id) { AppWidgetProviderInfo i = info(id); if (i != null && i.configure != null) startConfigure(id, i, REQ_RECONFIG); }

    private void changed() { if (onChange != null) onChange.run(); xmb.invalidate(); }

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
        if (info(id) == null) { drop(id); return; }
        List<String> l = ids(); l.add(String.valueOf(id)); saveIds(l);
        changed();
    }

    private void drop(int id) { try { host.deleteAppWidgetId(id); } catch (Exception ignored) { } }

    void remove(int id) {
        List<String> l = ids(); l.remove(String.valueOf(id)); saveIds(l);
        prefs.edit().remove("wh_" + id).apply();
        drop(id);
        changed();
    }
}
