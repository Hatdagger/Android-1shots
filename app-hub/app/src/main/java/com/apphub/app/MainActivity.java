package com.apphub.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * App Hub: every one of your apps and games in two tabs, with the newest build of each
 * one a tap away. "Install all" sets up a new device in one go.
 */
public class MainActivity extends Activity implements Installer.Listener {

    private static final int BG = 0xFF15171C, CARD = 0xFF1F232B, ACCENT = 0xFF3D8BFD, TEXT = 0xFFEEF1F6,
            DIM = 0xFF9AA3B2, GOOD = 0xFF5CC98A, WARN = 0xFFF2B84B, BAD = 0xFFE5736B;

    private List<Catalog.App> apps = new ArrayList<>();
    private final List<Catalog.App> shown = new ArrayList<>();
    private final Map<String, Drawable> icons = new HashMap<>();
    private boolean games = true, loading;
    private long checkedAt;
    private String loadError;
    private final List<Catalog.App> waitingForPermission = new ArrayList<>();

    private TextView status;
    private Button gamesTab, appsTab, allButton, refresh, selfUpdate;
    private Adapter adapter;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("hub", MODE_PRIVATE);
        games = prefs.getBoolean("games", true);
        buildUi();
        apps = Catalog.bundled(this);
        Catalog.checkInstalled(this, apps);
        show();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Installer.listener = this;
        Installer.resumed(this);
        Catalog.checkInstalled(this, apps);
        if (!waitingForPermission.isEmpty() && mayInstall()) {
            for (Catalog.App a : waitingForPermission) Installer.add(this, a);
            waitingForPermission.clear();
        }
        show();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (Installer.listener == this) Installer.listener = null;
    }

    // ---------------------------------------------------------------- screen

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(10), dp(12), 0);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("App Hub", 24, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        status = text("", 13, DIM);
        titles.addView(title);
        titles.addView(status);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = button("Check for updates", false);
        refresh.setOnClickListener(v -> refresh());
        head.addView(refresh);
        root.addView(head);

        // Built-in updater: App Hub is in its own list, and this banner shows when a newer build is out
        selfUpdate = button("", true);
        selfUpdate.setVisibility(View.GONE);
        selfUpdate.setOnClickListener(v -> {
            Catalog.App me = self();
            if (me != null && !Installer.busy(me)) { List<Catalog.App> one = new ArrayList<>(); one.add(me); install(one); }
        });
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(-1, dp(44));
        up.topMargin = dp(10);
        root.addView(selfUpdate, up);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(0, dp(10), 0, dp(6));
        gamesTab = button("Games", true);
        appsTab = button("Apps", false);
        gamesTab.setOnClickListener(v -> setTab(true));
        appsTab.setOnClickListener(v -> setTab(false));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(46), 1);
        half.rightMargin = dp(6);
        tabs.addView(gamesTab, half);
        tabs.addView(appsTab, new LinearLayout.LayoutParams(0, dp(46), 1));
        root.addView(tabs);

        allButton = button("", false);
        allButton.setOnClickListener(v -> installAll());
        root.addView(allButton, new LinearLayout.LayoutParams(-1, dp(44)));

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(dp(6));
        list.setCacheColorHint(BG);
        list.setPadding(0, dp(8), 0, dp(12));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> menu(shown.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> { menu(shown.get(pos)); return true; });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String s, boolean strong) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        style(b, strong);
        return b;
    }

    private void style(Button b, boolean strong) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setColor(strong ? ACCENT : CARD);
        b.setBackgroundDrawable(g);
        b.setTextColor(b.isEnabled() ? (strong ? 0xFFFFFFFF : TEXT) : DIM);
    }

    private void setTab(boolean g) {
        games = g;
        prefs.edit().putBoolean("games", g).apply();
        show();
    }

    private void show() {
        shown.clear();
        int nGames = 0, nApps = 0;
        for (Catalog.App a : apps) {
            if (a.isGame()) nGames++; else nApps++;
            if (a.isGame() == games) shown.add(a);
        }
        gamesTab.setText("Games (" + nGames + ")");
        appsTab.setText("Apps (" + nApps + ")");
        style(gamesTab, games);
        style(appsTab, !games);

        int todo = toInstall().size();
        boolean running = Installer.current != null || !Installer.queue.isEmpty();
        if (running) {
            allButton.setText("Stop after this one (" + Installer.queue.size() + " waiting)");
            allButton.setEnabled(true);
        } else {
            allButton.setText(todo == 0 ? (loading ? "Checking GitHub…" : "Everything here is installed and up to date")
                    : "Install / update all " + (games ? "games" : "apps") + " (" + todo + ")");
            allButton.setEnabled(todo > 0);
        }
        style(allButton, !running && todo > 0);

        if (loading) status.setText("Checking GitHub for the newest builds…");
        else if (loadError != null) status.setText(loadError);
        else if (checkedAt > 0) status.setText("Checked " + DateUtils.getRelativeTimeSpanString(checkedAt) + " · Android " + Build.VERSION.RELEASE);
        Catalog.App me = self();
        if (me != null && me.canInstall() && !me.upToDate()) {
            selfUpdate.setText(Installer.busy(me) ? "Updating App Hub…" : "App Hub " + me.version + " is out · tap to update");
            selfUpdate.setVisibility(View.VISIBLE);
        } else selfUpdate.setVisibility(View.GONE);
        refresh.setEnabled(!loading);
        style(refresh, false);
        adapter.notifyDataSetChanged();
    }

    /** App Hub's own entry in the list. */
    private Catalog.App self() {
        for (Catalog.App a : apps) if (getPackageName().equals(a.pkg)) return a;
        return null;
    }

    private List<Catalog.App> toInstall() {
        List<Catalog.App> l = new ArrayList<>();
        for (Catalog.App a : shown)
            if (a.canInstall() && !a.upToDate() && !getPackageName().equals(a.pkg)) l.add(a);
        return l;
    }

    // ---------------------------------------------------------------- actions

    private void refresh() {
        if (loading) return;
        loading = true;
        loadError = null;
        Http.usedSaved = false;
        show();
        new Thread(() -> {
            List<Catalog.App> l = Catalog.load(this);
            Catalog.findReleases(this, l);
            Catalog.checkInstalled(this, l);
            boolean offline = Http.usedSaved;
            runOnUiThread(() -> {
                // keep the objects the installer queue points at
                Map<String, Catalog.App> old = new HashMap<>();
                for (Catalog.App a : apps) old.put(a.name, a);
                for (int i = 0; i < l.size(); i++) {
                    Catalog.App o = old.get(l.get(i).name);
                    if (o != null && Installer.busy(o)) l.set(i, o);
                }
                apps = l;
                loading = false;
                checkedAt = System.currentTimeMillis();
                if (offline) loadError = "Couldn't reach GitHub, showing what it said last time";
                show();
            });
        }).start();
    }

    private void installAll() {
        if (Installer.current != null || !Installer.queue.isEmpty()) { Installer.cancelQueue(); return; }
        List<Catalog.App> l = toInstall();
        if (l.isEmpty()) return;
        long bytes = 0;
        StringBuilder names = new StringBuilder();
        for (Catalog.App a : l) { bytes += a.apkSize; names.append("\n• ").append(a.name); }
        new AlertDialog.Builder(this)
                .setTitle("Install " + l.size() + " " + (games ? "games" : "apps") + "?")
                .setMessage("About " + mb(bytes) + " to download. Android asks you to confirm each one." + names)
                .setPositiveButton("Install", (d, w) -> install(l))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void install(List<Catalog.App> l) {
        if (!mayInstall()) {
            waitingForPermission.addAll(l);
            new AlertDialog.Builder(this)
                    .setTitle("Allow installing apps")
                    .setMessage("Android needs your OK for App Hub to install apps. Turn on \"Allow from this source\", then come back.")
                    .setPositiveButton("Open settings", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                        } catch (ActivityNotFoundException e) { startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); }
                    })
                    .setNegativeButton("Cancel", (d, w) -> waitingForPermission.clear())
                    .show();
            return;
        }
        for (Catalog.App a : l) Installer.add(this, a);
    }

    private boolean mayInstall() {
        return Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls();
    }

    private void primary(Catalog.App a) {
        if (Installer.busy(a)) return;
        if (a.installed && (a.upToDate() || !a.canInstall())) { open(a); return; }
        if (a.canInstall()) { List<Catalog.App> one = new ArrayList<>(); one.add(a); install(one); }
        else menu(a);
    }

    private void open(Catalog.App a) {
        Intent i = getPackageManager().getLaunchIntentForPackage(a.pkg);
        if (i == null) { Toast.makeText(this, a.name + " has no screen to open (it may be a keyboard or a service)", Toast.LENGTH_LONG).show(); return; }
        startActivity(i);
    }

    private void menu(Catalog.App a) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (a.installed) { labels.add("Open"); acts.add(() -> open(a)); }
        if (a.canInstall() && !Installer.busy(a)) {
            labels.add(a.installed ? (a.upToDate() ? "Reinstall " : "Update to ") + a.version : "Install " + a.version);
            acts.add(() -> { List<Catalog.App> one = new ArrayList<>(); one.add(a); install(one); });
        }
        if (a.pageUrl != null || a.repo != null) {
            labels.add("Release page on GitHub");
            acts.add(() -> {
                String u = a.pageUrl != null ? a.pageUrl : "https://github.com/" + a.repo + "/releases";
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); }
                catch (ActivityNotFoundException e) { Toast.makeText(this, u, Toast.LENGTH_LONG).show(); }
            });
        }
        if (a.installed && !getPackageName().equals(a.pkg)) {
            labels.add("Uninstall");
            acts.add(() -> startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))));
        }
        StringBuilder msg = new StringBuilder(a.about);
        if (a.installed) msg.append("\n\nInstalled: ").append(a.installedVersion);
        if (a.version != null) msg.append("\nNewest: ").append(a.version).append(" (").append(date(a.published)).append(", ").append(mb(a.apkSize)).append(")");
        msg.append("\nNeeds Android ").append(androidName(a.minSdk)).append("+").append(a.abi != null ? ", " + a.abi : "");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));
        box.addView(text(msg.toString(), 14, DIM));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(a.name)
                .setView(box)
                .setNegativeButton("Close", null)
                .create();
        for (int i = 0; i < labels.size(); i++) {
            Button b = button(labels.get(i), i == 0);
            Runnable r = acts.get(i);
            b.setOnClickListener(x -> { dialog.dismiss(); r.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
            lp.topMargin = dp(8);
            box.addView(b, lp);
        }
        dialog.show();
    }

    @Override
    public void onInstallerChanged(String message) {
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        Catalog.checkInstalled(this, apps);
        show();
    }

    // ---------------------------------------------------------------- rows

    private static String mb(long bytes) {
        return bytes < 1_000_000 ? Math.max(1, bytes / 1000) + " KB" : String.format(java.util.Locale.US, "%.1f MB", bytes / 1e6);
    }

    private String date(long t) {
        return t == 0 ? "" : DateUtils.formatDateTime(this, t, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH);
    }

    static String androidName(int sdk) {
        switch (sdk) {
            case 16: return "4.1"; case 17: return "4.2"; case 18: return "4.3"; case 19: return "4.4";
            case 21: return "5.0"; case 22: return "5.1"; case 23: return "6"; case 24: return "7";
            case 25: return "7.1"; case 26: return "8"; case 27: return "8.1"; case 28: return "9";
            default: return sdk >= 29 ? String.valueOf(sdk - 19) : "API " + sdk;
        }
    }

    private Drawable icon(Catalog.App a) {
        String key = a.name + (a.installed ? "+" : "-");
        Drawable d = icons.get(key);
        if (d == null) {
            if (a.installed) {
                try { d = getPackageManager().getApplicationIcon(a.pkg); } catch (Exception ignored) { }
            }
            if (d == null) d = new LetterIcon(a.name, a.isGame() ? 0xFF8E5CF7 : 0xFF2F9E8F);
            icons.put(key, d);
        }
        return d;
    }

    private static final class Holder {
        ImageView icon; TextView name, line, about; Button action;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Holder h;
            if (v == null) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(10), dp(10), dp(10));
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(dp(12));
                g.setColor(CARD);
                row.setBackgroundDrawable(g);
                h = new Holder();
                h.icon = new ImageView(MainActivity.this);
                row.addView(h.icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
                LinearLayout mid = new LinearLayout(MainActivity.this);
                mid.setOrientation(LinearLayout.VERTICAL);
                mid.setPadding(dp(12), 0, dp(8), 0);
                h.name = text("", 17, TEXT);
                h.name.setTypeface(Typeface.DEFAULT_BOLD);
                h.line = text("", 13, DIM);
                h.about = text("", 12, DIM);
                h.about.setMaxLines(2);
                h.about.setEllipsize(TextUtils.TruncateAt.END);
                mid.addView(h.name);
                mid.addView(h.line);
                mid.addView(h.about);
                row.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
                h.action = button("", true);
                h.action.setFocusable(false);
                row.addView(h.action, new LinearLayout.LayoutParams(dp(104), dp(42)));
                row.setTag(h);
                // ListView rows need to stay clickable even with a button inside
                row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                v = row;
            }
            h = (Holder) v.getTag();
            Catalog.App a = shown.get(i);
            h.icon.setImageDrawable(icon(a));
            h.name.setText(a.name);
            h.about.setText(a.about);

            String line, act;
            int color = DIM;
            boolean strong = false, enabled = true;
            boolean busy = Installer.busy(a);
            if (busy) {
                if (a == Installer.current) {
                    act = Installer.percent < 0 ? "Starting" : Installer.percent < 100 ? Installer.percent + "%" : "Installing";
                    line = Installer.percent < 100 ? "Downloading " + a.version : "Waiting for you to confirm";
                } else { act = "Queued"; line = "Waiting for the ones before it"; }
                color = ACCENT;
                enabled = false;
            } else if (a.installed && a.upToDate()) {
                line = "Installed " + a.installedVersion + " · up to date";
                color = GOOD;
                act = "Open";
            } else if (a.installed && a.canInstall()) {
                line = "Installed " + a.installedVersion + " · new: " + a.version + " (" + date(a.published) + ")";
                color = WARN;
                act = "Update";
                strong = true;
            } else if (a.installed) {
                line = "Installed " + a.installedVersion;
                act = "Open";
            } else if (Build.VERSION.SDK_INT < a.minSdk) {
                line = "Needs Android " + androidName(a.minSdk) + " or newer";
                color = BAD;
                act = "—";
                enabled = false;
            } else if (!a.abiOk()) {
                line = "Not made for this device's processor";
                color = BAD;
                act = "—";
                enabled = false;
            } else if (a.apkUrl == null) {
                line = loading ? "Checking…" : a.error != null ? a.error : "Not found";
                if (!loading) color = BAD;
                act = "—";
                enabled = false;
            } else {
                line = a.version + " · " + date(a.published) + " · " + mb(a.apkSize);
                act = "Install";
                strong = true;
            }
            h.line.setText(line);
            h.line.setTextColor(color);
            h.action.setText(act);
            h.action.setEnabled(enabled);
            style(h.action, strong && enabled);
            h.action.setOnClickListener(x -> primary(a));
            return v;
        }
    }

    /** A round tile with the first letter, for apps that aren't installed yet. */
    private static final class LetterIcon extends Drawable {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String letter;

        LetterIcon(String name, int color) {
            letter = name.substring(0, 1).toUpperCase(java.util.Locale.US);
            bg.setColor(color);
            fg.setColor(0xFFFFFFFF);
            fg.setTypeface(Typeface.DEFAULT_BOLD);
            fg.setTextAlign(Paint.Align.CENTER);
        }

        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height(), r = Math.min(w, h) / 2f;
            c.drawCircle(getBounds().left + w / 2f, getBounds().top + h / 2f, r, bg);
            fg.setTextSize(r);
            c.drawText(letter, getBounds().left + w / 2f, getBounds().top + h / 2f - (fg.descent() + fg.ascent()) / 2f, fg);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
