package com.forceuninstall.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Force Uninstall: removes, switches off and brings back any app, system apps included,
 * using the tablet's own Wireless debugging (no computer, no Play Store, no Shizuku).
 */
public class MainActivity extends Activity implements PairingService.Listener {

    private static final int BG = 0xFF15171C, CARD = 0xFF1F232B, ACCENT = 0xFF3D8BFD, TEXT = 0xFFEEF1F6,
            DIM = 0xFF9AA3B2, GOOD = 0xFF5CC98A, WARN = 0xFFF2B84B, BAD = 0xFFE5736B;

    private static final Pattern PKG = Pattern.compile("[A-Za-z0-9_.]+");

    /** Parts of Android that can leave the tablet unable to start if removed. */
    private static final Set<String> CORE = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui", "com.android.settings", "com.android.phone",
            "com.android.providers.settings", "com.android.providers.media", "com.android.providers.media.module",
            "com.android.providers.downloads", "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.shell",
            "com.android.networkstack", "com.google.android.networkstack", "com.android.networkstack.tethering",
            "com.android.se", "com.android.bluetooth", "com.android.server.telecom", "com.android.inputdevices",
            "com.android.location.fused", "com.android.keychain", "com.android.ext.services",
            "com.google.android.ext.services", "com.android.wifi.resources", "com.android.extservices",
            "com.android.externalstorage", "com.android.documentsui", "com.google.android.documentsui",
            "com.android.adbd", "com.google.android.adbd", "com.android.nfc", "com.android.webview",
            "com.google.android.webview", "com.android.providers.telephony", "com.android.vpndialogs"));

    enum Filter { ALL, GOOGLE, SYSTEM, USER, OFF }

    static final class AppEntry {
        String pkg, label;
        boolean system, installed, enabled;
        Drawable icon;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService iconLoader = Executors.newSingleThreadExecutor();
    private final Set<String> iconsLoading = new HashSet<>();

    private SharedPreferences prefs;
    private List<AppEntry> all = new ArrayList<>();
    private final List<AppEntry> shown = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private Filter filter = Filter.ALL;
    private String query = "";

    private TextView status, pairStatus, selCount;
    private Button connectBtn, setupBtn;
    private LinearLayout setup, selBar;
    private final Map<Filter, Button> filterButtons = new HashMap<>();
    private Adapter adapter;
    private boolean connecting;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("fu", MODE_PRIVATE);
        buildUi();
        loadApps();
    }

    @Override
    protected void onResume() {
        super.onResume();
        PairingService.listener = this;
        loadApps();
        refreshStatus();
        if (prefs.getBoolean("paired", false)) connect(false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (PairingService.listener == this) PairingService.listener = null;
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(14);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(8));
        b.setBackground(g);
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams wrap(int marginEnd) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMarginEnd(dp(marginEnd));
        return p;
    }

    private GradientDrawable card() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(12));
        return g;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(14), dp(14), dp(8));

        // Title row
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Force Uninstall", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(button("History", CARD, v -> showHistory()), wrap(8));
        setupBtn = button("Set up", CARD, v -> setup.setVisibility(setup.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        top.addView(setupBtn, wrap(0));
        root.addView(top);

        // Connection row
        LinearLayout conn = new LinearLayout(this);
        conn.setGravity(Gravity.CENTER_VERTICAL);
        conn.setPadding(0, dp(8), 0, dp(8));
        status = text("", 14, DIM);
        conn.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        connectBtn = button("Connect", ACCENT, v -> connect(true));
        conn.addView(connectBtn, wrap(0));
        root.addView(conn);

        root.addView(buildSetup());

        // Search + filters
        EditText search = new EditText(this);
        search.setHint("Search apps or package names");
        search.setHintTextColor(DIM);
        search.setTextColor(TEXT);
        search.setSingleLine(true);
        search.setBackground(card());
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable e) {
                query = e.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(8);
        root.addView(search, sp);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout filters = new LinearLayout(this);
        filters.setPadding(0, dp(8), 0, dp(8));
        String[] names = {"All", "Google", "System", "Added by me", "Removed / off"};
        Filter[] fs = Filter.values();
        for (int i = 0; i < fs.length; i++) {
            final Filter f = fs[i];
            Button fb = button(names[i], CARD, v -> {
                filter = f;
                applyFilter();
            });
            filterButtons.put(f, fb);
            filters.addView(fb, wrap(8));
        }
        filters.addView(button("Select all shown", CARD, v -> {
            for (AppEntry e : shown) if (!e.pkg.equals(getPackageName())) selected.add(e.pkg);
            updateSelection();
        }), wrap(0));
        hs.addView(filters);
        root.addView(hs);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(dp(6));
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showActions(shown.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Selection bar
        selBar = new LinearLayout(this);
        selBar.setGravity(Gravity.CENTER_VERTICAL);
        selBar.setPadding(dp(10), dp(8), dp(10), dp(8));
        selBar.setBackground(card());
        selCount = text("", 14, TEXT);
        selBar.addView(selCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        HorizontalScrollView bs = new HorizontalScrollView(this);
        LinearLayout btns = new LinearLayout(this);
        btns.addView(button("Uninstall", BAD, v -> batch("uninstall")), wrap(6));
        btns.addView(button("Disable", WARN, v -> batch("disable")), wrap(6));
        btns.addView(button("Restore", GOOD, v -> batch("restore")), wrap(6));
        btns.addView(button("Clear", CARD, v -> {
            selected.clear();
            updateSelection();
        }), wrap(0));
        bs.addView(btns);
        selBar.addView(bs);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(6);
        root.addView(selBar, bp);

        setContentView(root);
        if (Build.VERSION.SDK_INT >= 21) getWindow().setStatusBarColor(BG);
        setup.setVisibility(prefs.getBoolean("paired", false) ? View.GONE : View.VISIBLE);
        updateFilterButtons();
        updateSelection();
    }

    private View buildSetup() {
        ScrollView sv = new ScrollView(this);
        setup = new LinearLayout(this);
        setup.setOrientation(LinearLayout.VERTICAL);
        setup.setBackground(card());
        setup.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView h = text("One-time setup (about a minute, needs Wi-Fi, no computer)", 16, TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        setup.addView(h);

        step("1. Turn on Developer options: Settings › About tablet › tap \"Build number\" 7 times "
                + "(on Lenovo it can be under About tablet › Software info).", "Open About tablet", v -> {
            if (!open(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) open(new Intent(Settings.ACTION_SETTINGS));
        });
        step("2. Turn on Wireless debugging: Settings › System › Developer options › Wireless debugging. "
                + "Allow it on this Wi-Fi network when asked.", "Open Developer options", v -> {
            if (!open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) open(new Intent(Settings.ACTION_SETTINGS));
        });
        step("3. Tap Start pairing, go back to Wireless debugging and tap \"Pair device with pairing code\". "
                + "Pull down your notifications: type the 6-digit code into the Force Uninstall notification.",
                "Start pairing", v -> startPairing());

        pairStatus = text("", 14, WARN);
        pairStatus.setPadding(0, dp(6), 0, 0);
        setup.addView(pairStatus);

        // Manual pairing for split screen, or if the notification doesn't show up
        TextView m = text("Or by hand (split screen): type the port and code shown in the pairing dialog.", 13, DIM);
        m.setPadding(0, dp(12), 0, dp(4));
        setup.addView(m);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final EditText port = numberField("Port", 5);
        final EditText code = numberField("Code", 6);
        row.addView(port, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(code, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(button("Pair", ACCENT, v -> manualPair(port.getText().toString(), code.getText().toString())), wrap(0));
        setup.addView(row);

        TextView m2 = text("Already paired but it won't find the port? Type the port after the colon in \"IP address & Port\".", 13, DIM);
        m2.setPadding(0, dp(10), 0, dp(4));
        setup.addView(m2);
        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        final EditText cport = numberField("Port", 5);
        row2.addView(cport, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(button("Connect", ACCENT, v -> manualConnect(cport.getText().toString())), wrap(0));
        setup.addView(row2);

        sv.addView(setup);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sv.setLayoutParams(p);
        // Keep the setup card from pushing the list off small screens
        LinearLayout holder = new LinearLayout(this) {
            @Override
            protected void onMeasure(int w, int h) {
                int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            }
        };
        holder.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return holder;
    }

    private EditText numberField(String hint, int len) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(DIM);
        e.setTextColor(TEXT);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setSingleLine(true);
        return e;
    }

    private void step(String s, String label, View.OnClickListener l) {
        TextView t = text(s, 14, TEXT);
        t.setPadding(0, dp(10), 0, dp(4));
        setup.addView(t);
        LinearLayout r = new LinearLayout(this);
        r.addView(button(label, ACCENT, l), wrap(0));
        setup.addView(r);
    }

    private boolean open(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void refreshStatus() {
        boolean ok = false;
        try {
            ok = Adb.get(this).isConnected();
        } catch (Exception ignored) {
        }
        if (ok) {
            status.setText("✔ Connected: ready to remove apps");
            status.setTextColor(GOOD);
            connectBtn.setText("Reconnect");
        } else if (connecting) {
            status.setText("Connecting…");
            status.setTextColor(DIM);
        } else if (prefs.getBoolean("paired", false)) {
            status.setText(Adb.canToggleDebugging(this)
                    ? "Not connected. Connect turns Wireless debugging on by itself (needs Wi-Fi)."
                    : "Not connected. Turn Wireless debugging on, then tap Connect.");
            status.setTextColor(WARN);
            connectBtn.setText("Connect");
        } else {
            status.setText("Not set up yet: follow the steps below once.");
            status.setTextColor(WARN);
            connectBtn.setText("Connect");
        }
    }

    // ------------------------------------------------------------------ connecting & pairing

    private void connect(boolean loud) {
        if (connecting) return;
        connecting = true;
        refreshStatus();
        worker.execute(() -> {
            String err = null;
            try {
                Adb adb = Adb.get(this);
                if (loud && adb.isConnected()) adb.disconnect();
                adb.ensureConnected();
            } catch (Throwable e) {
                err = message(e);
            }
            final String error = err;
            main.post(() -> {
                connecting = false;
                refreshStatus();
                if (error == null) {
                    setup.setVisibility(View.GONE);
                } else if (loud) {
                    dialog("Couldn't connect", error + "\n\nIf you haven't paired yet, do the setup steps first.");
                }
            });
        });
    }

    private void startPairing() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            return;
        }
        Intent i = new Intent(this, PairingService.class).setAction(PairingService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        pairStatus.setText("Now open Wireless debugging and tap \"Pair device with pairing code\".");
        pairStatus.setTextColor(WARN);
        open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == 1) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startPairing();
            else dialog("Notifications are off",
                    "Without notifications the code box can't appear. Use the \"by hand\" pairing below with split screen instead.");
        }
    }

    @Override
    public void onPairingStatus(String text, boolean done, boolean ok) {
        pairStatus.setText(text);
        pairStatus.setTextColor(ok ? GOOD : (done ? DIM : WARN));
        if (done && ok) connect(false);
    }

    private void manualPair(String port, String code) {
        final int p;
        try {
            p = Integer.parseInt(port.trim());
        } catch (Exception e) {
            toast("Type the port number from the pairing dialog");
            return;
        }
        if (code.trim().length() != 6) {
            toast("The pairing code has 6 digits");
            return;
        }
        pairStatus.setText("Pairing…");
        worker.execute(() -> {
            String err = null;
            try {
                Adb.get(this).pairWith(p, code);
                Adb.get(this).ensureConnected();
            } catch (Throwable e) {
                err = message(e);
            }
            final String error = err;
            main.post(() -> {
                pairStatus.setText(error == null ? "Paired and connected!" : "Didn't work: " + error);
                pairStatus.setTextColor(error == null ? GOOD : BAD);
                refreshStatus();
            });
        });
    }

    private void manualConnect(String port) {
        final int p;
        try {
            p = Integer.parseInt(port.trim());
        } catch (Exception e) {
            toast("Type the port number");
            return;
        }
        connecting = true;
        refreshStatus();
        worker.execute(() -> {
            String err = null;
            try {
                Adb.get(this).connectPort(p);
            } catch (Throwable e) {
                err = message(e);
            }
            final String error = err;
            main.post(() -> {
                connecting = false;
                refreshStatus();
                if (error != null) dialog("Couldn't connect", error);
                else setup.setVisibility(View.GONE);
            });
        });
    }

    // ------------------------------------------------------------------ app list

    private void loadApps() {
        final Context c = this;
        worker.execute(() -> {
            PackageManager pm = c.getPackageManager();
            int flags = PackageManager.MATCH_UNINSTALLED_PACKAGES | PackageManager.MATCH_DISABLED_COMPONENTS;
            List<ApplicationInfo> infos;
            try {
                infos = pm.getInstalledApplications(flags);
            } catch (Exception e) {
                infos = new ArrayList<>();
            }
            Map<String, AppEntry> old = new HashMap<>();
            for (AppEntry e : all) old.put(e.pkg, e);
            List<AppEntry> list = new ArrayList<>();
            for (ApplicationInfo ai : infos) {
                AppEntry e = new AppEntry();
                e.pkg = ai.packageName;
                AppEntry prev = old.get(e.pkg);
                e.label = prev != null ? prev.label : String.valueOf(ai.loadLabel(pm));
                e.icon = prev != null ? prev.icon : null;
                e.system = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                e.installed = (ai.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
                e.enabled = ai.enabled;
                list.add(e);
            }
            Collections.sort(list, (a, b) -> a.label.compareToIgnoreCase(b.label));
            main.post(() -> {
                all = list;
                applyFilter();
            });
        });
    }

    private boolean matches(AppEntry e) {
        switch (filter) {
            case GOOGLE:
                if (!(e.pkg.startsWith("com.google.") || e.pkg.startsWith("com.android.vending")
                        || e.label.toLowerCase(Locale.ROOT).contains("google"))) return false;
                break;
            case SYSTEM:
                if (!e.system) return false;
                break;
            case USER:
                if (e.system) return false;
                break;
            case OFF:
                if (e.installed && e.enabled) return false;
                break;
            default:
        }
        return query.isEmpty() || e.label.toLowerCase(Locale.ROOT).contains(query) || e.pkg.toLowerCase(Locale.ROOT).contains(query);
    }

    private void applyFilter() {
        shown.clear();
        for (AppEntry e : all) if (matches(e)) shown.add(e);
        adapter.notifyDataSetChanged();
        updateFilterButtons();
    }

    private void updateFilterButtons() {
        for (Map.Entry<Filter, Button> en : filterButtons.entrySet()) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(en.getKey() == filter ? ACCENT : CARD);
            g.setCornerRadius(dp(8));
            en.getValue().setBackground(g);
        }
    }

    private void updateSelection() {
        selBar.setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);
        selCount.setText(selected.size() + " selected");
        adapter.notifyDataSetChanged();
    }

    private AppEntry find(String pkg) {
        for (AppEntry e : all) if (e.pkg.equals(pkg)) return e;
        return null;
    }

    private String state(AppEntry e) {
        if (!e.installed) return "Removed";
        if (!e.enabled) return "Disabled";
        return e.system ? "System app" : "Added by you";
    }

    private class Adapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int pos, View v, ViewGroup parent) {
            Holder h;
            if (v == null) {
                h = new Holder();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(6), dp(8), dp(12), dp(8));
                row.setBackground(card());
                h.check = new CheckBox(MainActivity.this);
                h.check.setFocusable(false);
                row.addView(h.check, wrap(4));
                h.icon = new ImageView(MainActivity.this);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(40), dp(40));
                ip.setMarginEnd(dp(12));
                row.addView(h.icon, ip);
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                h.label = text("", 16, TEXT);
                h.label.setSingleLine(true);
                h.label.setEllipsize(TextUtils.TruncateAt.END);
                h.pkg = text("", 12, DIM);
                h.pkg.setSingleLine(true);
                h.pkg.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(h.label);
                col.addView(h.pkg);
                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                h.badge = text("", 12, DIM);
                row.addView(h.badge);
                v = row;
                v.setTag(h);
            } else {
                h = (Holder) v.getTag();
            }
            final AppEntry e = shown.get(pos);
            h.label.setText(e.label);
            h.pkg.setText(e.pkg);
            String st = state(e);
            h.badge.setText(st);
            h.badge.setTextColor(!e.installed ? BAD : !e.enabled ? WARN : DIM);
            h.label.setAlpha(e.installed && e.enabled ? 1f : 0.6f);
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(selected.contains(e.pkg));
            h.check.setEnabled(!e.pkg.equals(getPackageName()));
            h.check.setOnCheckedChangeListener((b, on) -> {
                if (on) selected.add(e.pkg);
                else selected.remove(e.pkg);
                selBar.setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);
                selCount.setText(selected.size() + " selected");
            });
            if (e.icon != null) h.icon.setImageDrawable(e.icon);
            else {
                h.icon.setImageDrawable(null);
                loadIcon(e);
            }
            return v;
        }
    }

    private static class Holder {
        CheckBox check;
        ImageView icon;
        TextView label, pkg, badge;
    }

    private void loadIcon(AppEntry e) {
        if (!iconsLoading.add(e.pkg)) return;
        iconLoader.execute(() -> {
            Drawable d;
            try {
                d = getPackageManager().getApplicationIcon(getPackageManager().getApplicationInfo(e.pkg,
                        PackageManager.MATCH_UNINSTALLED_PACKAGES | PackageManager.MATCH_DISABLED_COMPONENTS));
            } catch (Exception ex) {
                d = getPackageManager().getDefaultActivityIcon();
            }
            final Drawable icon = d;
            main.post(() -> {
                e.icon = icon;
                iconsLoading.remove(e.pkg);
                adapter.notifyDataSetChanged();
            });
        });
    }

    // ------------------------------------------------------------------ actions

    private void showActions(AppEntry e) {
        List<String> labels = new ArrayList<>();
        final List<String> actions = new ArrayList<>();
        if (e.installed) {
            labels.add(e.system ? "Uninstall (can be restored later)" : "Uninstall completely");
            actions.add("uninstall");
            if (e.enabled) {
                labels.add("Disable (keeps it, switches it off)");
                actions.add("disable");
            } else {
                labels.add("Enable again");
                actions.add("enable");
            }
            labels.add("Force stop");
            actions.add("stop");
            labels.add("App info in Settings");
            actions.add("info");
        } else {
            labels.add("Restore (reinstall the built-in copy)");
            actions.add("restore");
        }
        new AlertDialog.Builder(this)
                .setTitle(e.label + "\n" + e.pkg + "  ·  " + state(e))
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String a = actions.get(which);
                    if ("info".equals(a)) {
                        open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg)));
                    } else {
                        confirmAndRun(a, Collections.singletonList(e.pkg));
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void batch(String action) {
        confirmAndRun(action, new ArrayList<>(selected));
    }

    private Set<String> corePackages() {
        Set<String> s = new HashSet<>(CORE);
        s.add(getPackageName());
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && !"android".equals(ri.activityInfo.packageName)) {
                s.add(ri.activityInfo.packageName);
            }
        } catch (Exception ignored) {
        }
        try {
            String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null) s.add(ComponentName.unflattenFromString(ime).getPackageName());
        } catch (Exception ignored) {
        }
        return s;
    }

    private void confirmAndRun(String action, List<String> pkgs) {
        final List<String> targets = new ArrayList<>();
        for (String p : pkgs) if (!p.equals(getPackageName()) && PKG.matcher(p).matches()) targets.add(p);
        if (targets.isEmpty()) return;
        if ("stop".equals(action) || "enable".equals(action) || "restore".equals(action)) {
            run(action, targets);
            return;
        }
        Set<String> core = corePackages();
        List<String> risky = new ArrayList<>();
        for (String p : targets) if (core.contains(p)) risky.add(p);

        String verb = "uninstall".equals(action) ? "Uninstall" : "Disable";
        StringBuilder msg = new StringBuilder();
        if (targets.size() == 1) {
            AppEntry e = find(targets.get(0));
            msg.append(verb).append(" ").append(e != null ? e.label : targets.get(0)).append("?\n\n");
        } else {
            msg.append(verb).append(" ").append(targets.size()).append(" apps?\n\n");
        }
        if ("uninstall".equals(action)) {
            msg.append("System apps are removed for you only and can be brought back with Restore. "
                    + "Apps you added yourself are deleted completely.");
        } else {
            msg.append("Disabled apps stay on the tablet but can't run. Enable brings them back.");
        }
        if (!risky.isEmpty()) {
            msg.append("\n\n⚠ Careful: ");
            for (int i = 0; i < risky.size(); i++) {
                AppEntry e = find(risky.get(i));
                msg.append(i == 0 ? "" : ", ").append(e != null ? e.label : risky.get(i));
            }
            msg.append(risky.size() == 1 ? " is" : " are").append(" a core part of Android, your home screen or your keyboard. "
                    + "Removing it can leave the tablet stuck while starting, and the only fix may be a factory reset.");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(verb).setMessage(msg.toString())
                .setNegativeButton("Cancel", null);
        if (!risky.isEmpty() && risky.size() < targets.size()) {
            b.setNeutralButton("Skip the core ones", (d, w) -> {
                List<String> safe = new ArrayList<>(targets);
                safe.removeAll(risky);
                run(action, safe);
            });
        }
        b.setPositiveButton(risky.isEmpty() ? verb : verb + " anyway", (d, w) -> run(action, targets));
        AlertDialog dlg = b.show();
        if (!risky.isEmpty()) dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(BAD);
    }

    private String command(String action, AppEntry e, String pkg) {
        switch (action) {
            case "uninstall":
                return (e == null || e.system) ? "pm uninstall --user 0 " + pkg : "pm uninstall " + pkg;
            case "disable":
                return "pm disable-user --user 0 " + pkg;
            case "enable":
                return "pm enable --user 0 " + pkg;
            case "restore":
                return "cmd package install-existing --user 0 " + pkg + " ; pm enable --user 0 " + pkg;
            case "stop":
                return "am force-stop " + pkg;
            default:
                return null;
        }
    }

    @SuppressWarnings("deprecation")
    private void run(String action, List<String> targets) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("Connecting…");
        pd.setCancelable(false);
        pd.show();
        worker.execute(() -> {
            final StringBuilder report = new StringBuilder();
            int ok = 0;
            String fatal = null;
            try {
                Adb adb = Adb.get(this);
                adb.ensureConnected();
                for (int i = 0; i < targets.size(); i++) {
                    final String pkg = targets.get(i);
                    final AppEntry e = find(pkg);
                    final int n = i + 1;
                    main.post(() -> pd.setMessage("Working " + n + " of " + targets.size() + ": " + (e != null ? e.label : pkg)));
                    String cmd = command(action, e, pkg);
                    String out;
                    try {
                        out = adb.exec(cmd);
                    } catch (Exception ex) {
                        out = "Error: " + message(ex);
                    }
                    boolean good = looksGood(action, out);
                    if (good) ok++;
                    history(action, pkg, good ? "ok" : out.replace('\n', ' '));
                    report.append(good ? "✔ " : "✘ ").append(e != null ? e.label : pkg);
                    if (!good) report.append("\n    ").append(out.isEmpty() ? "(no answer)" : out);
                    report.append('\n');
                }
            } catch (Throwable ex) {
                fatal = message(ex);
            }
            final String f = fatal;
            final int okCount = ok;
            main.post(() -> {
                pd.dismiss();
                refreshStatus();
                if (f != null) {
                    dialog("Not connected", f + "\n\nTap Set up if you haven't paired yet.");
                    return;
                }
                selected.removeAll(targets);
                updateSelection();
                loadApps();
                if (targets.size() == 1 && okCount == 1) {
                    toast(done(action));
                } else {
                    dialog(done(action) + " (" + okCount + " of " + targets.size() + ")", report.toString().trim());
                }
            });
        });
    }

    private static boolean looksGood(String action, String out) {
        String o = out.toLowerCase(Locale.ROOT);
        if (o.startsWith("error") || o.contains("failure") || o.contains("exception") || o.contains("not found")
                || o.contains("unknown package")) return false;
        switch (action) {
            case "uninstall":
                return o.contains("success");
            case "disable":
                return o.contains("disabled");
            case "enable":
                return o.contains("enabled") || o.contains("new state");
            case "restore":
                return o.contains("installed for user") || o.contains("success") || o.contains("new state");
            default:
                return true;
        }
    }

    private static String done(String action) {
        switch (action) {
            case "uninstall": return "Uninstalled";
            case "disable": return "Disabled";
            case "enable": return "Enabled";
            case "restore": return "Restored";
            default: return "Done";
        }
    }

    // ------------------------------------------------------------------ history

    private File historyFile() {
        return new File(getFilesDir(), "history.tsv");
    }

    private synchronized void history(String action, String pkg, String result) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date())
                + "\t" + action + "\t" + pkg + "\t" + result + "\n";
        try (FileOutputStream o = new FileOutputStream(historyFile(), true)) {
            o.write(line.getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    private List<String[]> readHistory() {
        List<String[]> rows = new ArrayList<>();
        try (FileInputStream in = new FileInputStream(historyFile())) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) != -1) o.write(b, 0, n);
            for (String l : o.toString("UTF-8").split("\n")) {
                String[] p = l.split("\t", 4);
                if (p.length == 4) rows.add(p);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private void showHistory() {
        List<String[]> rows = readHistory();
        StringBuilder sb = new StringBuilder();
        final Set<String> removed = new LinkedHashSet<>();
        for (int i = rows.size() - 1; i >= 0; i--) {
            String[] r = rows.get(i);
            AppEntry e = find(r[2]);
            sb.append(r[0]).append("  ").append(done(r[1])).append("  ").append(e != null ? e.label : r[2])
                    .append("ok".equals(r[3]) ? "" : "  (failed)").append('\n');
        }
        for (AppEntry e : all) if (!e.installed || !e.enabled) removed.add(e.pkg);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("History")
                .setMessage(sb.length() == 0 ? "Nothing removed yet." : sb.toString().trim())
                .setNegativeButton("Close", null);
        if (!removed.isEmpty()) {
            b.setPositiveButton("Bring everything back (" + removed.size() + ")", (d, w) ->
                    new AlertDialog.Builder(this).setTitle("Restore all")
                            .setMessage("Restore and enable all " + removed.size() + " removed or disabled apps?")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Restore all", (d2, w2) -> run("restore", new ArrayList<>(removed)))
                            .show());
        }
        b.show();
    }

    // ------------------------------------------------------------------ helpers

    private static String message(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getMessage() == null) t = t.getCause();
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void dialog(String title, String msg) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show();
    }
}
