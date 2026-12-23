package com.rocksync.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** The Rockbox tab: put Rockbox on an iPod, and browse and install themes for the player. */
class RockboxTab {
    interface Host { void askAccess(); void pickDrive(); }

    private final MainActivity a;
    private final Host host;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final FrameLayout root;

    /** Themes that copy Apple's own iPod screens. */
    private static final Pattern STOCK = Pattern.compile("^(ivideo|iclassic|irb_|everypod|ipodos)", Pattern.CASE_INSENSITIVE);

    private TextView sub, modelChip, note, chipAll, chipStock;
    private boolean stockOnly;
    private Button retry, access;
    private final List<ThemeLogic.Theme> all = new ArrayList<>(), shown = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private String loadedFor, loadingFor, query = "";
    private int loadToken;

    private Device.Status status = new Device.Status();
    private boolean visible;

    private ScrollView detail;
    private ThemeLogic.Theme open;
    private Button install;
    private Ui.GlowBar bar;
    private TextView result;

    RockboxTab(MainActivity a, Prefs prefs, Host host) {
        this.a = a;
        this.prefs = prefs;
        this.host = host;
        root = new FrameLayout(a);
        root.addView(buildList(), new FrameLayout.LayoutParams(-1, -1));
    }

    View view() { return root; }

    private int dp(float v) { return Ui.dp(a, v); }

    // ------------------------------------------------------------------ list

    private View buildList() {
        LinearLayout page = Ui.col(a);
        LinearLayout head = Ui.col(a);
        head.setPadding(dp(20), dp(20), dp(20), 0);
        head.addView(Ui.title(a, "Rockbox", 26));
        sub = Ui.text(a, "", 13, Ui.DIM);
        head.addView(sub);
        page.addView(head);

        access = Ui.button(a, "", true);
        access.setVisibility(View.GONE);
        access.setOnClickListener(v -> { if (status.needsAccess != null) host.askAccess(); else host.pickDrive(); });
        LinearLayout.LayoutParams al = Ui.lp(-1, dp(48));
        al.setMargins(dp(16), dp(12), dp(16), 0);
        page.addView(access, al);

        LinearLayout ipod = Ui.row(a);
        ipod.setBackground(Ui.pressable(Ui.round(Ui.CARD, Ui.LINE, 16, a), a));
        ipod.setPadding(dp(16), dp(10), dp(12), dp(10));
        ipod.setMinimumHeight(dp(56));
        LinearLayout w = Ui.col(a);
        TextView it = Ui.text(a, "Install Rockbox on an iPod", 15, Ui.TEXT);
        it.setTypeface(Ui.medium());
        w.addView(it);
        w.addView(Ui.text(a, "1G to 5.5G Video, Mini, Photo/Color, Nano 1G", 12, Ui.DIM));
        ipod.addView(w, Ui.lp(0, -2, 1));
        ImageView chev = new ImageView(a);
        chev.setImageDrawable(new Ui.Icon(a, Ui.IC_CHEVRON, Ui.DIM, 18));
        ipod.addView(chev, Ui.lp(dp(18), dp(18)));
        ipod.setOnClickListener(v -> {
            if (ThemeInstaller.busy) { a.toast("Wait for the theme to finish first"); return; }
            a.startActivity(new Intent(a, IpodActivity.class));
        });
        LinearLayout.LayoutParams il = Ui.lp(-1, -2);
        il.setMargins(dp(16), dp(12), dp(16), 0);
        page.addView(ipod, il);

        LinearLayout th = Ui.row(a);
        th.setPadding(dp(20), dp(16), dp(16), dp(8));
        th.addView(Ui.title(a, "Themes", 20), Ui.lp(0, -2, 1));
        modelChip = Ui.text(a, "", 13, Ui.ACCENT);
        modelChip.setGravity(Gravity.CENTER);
        modelChip.setPadding(dp(14), 0, dp(14), 0);
        modelChip.setBackground(Ui.pressable(Ui.round(Ui.ACCENT_BG, Ui.ACCENT_LINE, 20, a), a));
        modelChip.setOnClickListener(v -> pickModel());
        th.addView(modelChip, Ui.lp(-2, dp(40)));
        page.addView(th);

        LinearLayout field = Ui.row(a);
        field.setBackground(Ui.round(Ui.CARD, Ui.LINE, 22, a));
        field.setPadding(dp(14), 0, dp(10), 0);
        ImageView mag = new ImageView(a);
        mag.setImageDrawable(new Ui.Icon(a, Ui.IC_SEARCH, Ui.DIM, 18));
        field.addView(mag, Ui.lp(dp(18), dp(18)));
        final EditText search = new EditText(a);
        search.setHint("Search themes, like iPod or dark");
        search.setHintTextColor(Ui.DIM);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setBackground(null);
        search.setPadding(dp(8), 0, 0, 0);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { query = e.toString(); filter(); }
        });
        field.addView(search, Ui.lp(0, -1, 1));
        LinearLayout.LayoutParams fl = Ui.lp(-1, dp(44));
        fl.setMargins(dp(16), 0, dp(16), dp(4));
        page.addView(field, fl);

        LinearLayout chips = Ui.row(a);
        chips.setPadding(dp(16), dp(6), dp(16), dp(2));
        chipAll = Ui.text(a, "All themes", 13, Ui.SOFT);
        chipStock = Ui.text(a, "Looks like a stock iPod", 13, Ui.SOFT);
        for (final TextView c : new TextView[]{chipAll, chipStock}) {
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(14), 0, dp(14), 0);
            c.setOnClickListener(v -> { stockOnly = c == chipStock; filter(); });
            LinearLayout.LayoutParams cl = Ui.lp(-2, dp(40));
            cl.rightMargin = dp(8);
            chips.addView(c, cl);
        }
        page.addView(chips);

        FrameLayout box = new FrameLayout(a);
        GridView grid = new GridView(a);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(156));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setPadding(dp(16), dp(8), dp(16), dp(16));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> showDetail(shown.get(pos)));
        box.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout msg = Ui.col(a);
        msg.setGravity(Gravity.CENTER_HORIZONTAL);
        msg.setPadding(dp(32), dp(32), dp(32), 0);
        note = Ui.text(a, "", 14, Ui.DIM);
        note.setGravity(Gravity.CENTER);
        msg.addView(note);
        retry = Ui.button(a, "Try again", false);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> load());
        LinearLayout.LayoutParams rl = Ui.lp(-2, dp(48));
        rl.topMargin = dp(12);
        msg.addView(retry, rl);
        box.addView(msg, new FrameLayout.LayoutParams(-1, -2));
        page.addView(box, Ui.lp(-1, 0, 1));
        return page;
    }

    private String target() {
        Device.Player p = status.player;
        if (p != null && p.rockbox && p.target != null) return p.target.toLowerCase(Locale.ROOT);
        return prefs.themeTarget();
    }

    private void pickModel() {
        if (status.player != null && status.player.target != null) {
            a.toast("Showing themes for the connected " + status.player.name);
            return;
        }
        final List<String[]> models = Device.models();
        String[] names = new String[models.size()];
        for (int i = 0; i < names.length; i++) names[i] = models.get(i)[1] + "  ·  " + models.get(i)[2].replace("x", "×");
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Themes for which player?")
                .setItems(names, (d, i) -> { prefs.setThemeTarget(models.get(i)[0]); refresh(); })
                .show();
    }

    void onShow() { visible = true; refresh(); }

    void onHide() { visible = false; }

    void onStatus(Device.Status s) {
        status = s;
        if (s.player != null && s.player.rockbox && s.player.target != null) prefs.setThemeTarget(s.player.target.toLowerCase(Locale.ROOT));
        if (visible) refresh();
    }

    private void refresh() {
        Device.Player p = status.player;
        if (p != null) sub.setText(p.name + (p.rockbox ? " connected" + (p.rockboxVersion == null ? "" : " · Rockbox " + p.rockboxVersion)
                : " connected · Rockbox isn't on it"));
        else sub.setText(status.needsAccess != null ? "RockSync needs your OK to use the player" : "Plug in your player to install themes");
        boolean ask = p == null || !p.rockbox;
        setText(access, status.needsAccess != null ? "Allow access to " + status.needsAccessName : "Choose the player's drive myself");
        // Only offer the manual picker when Android sees some drive, or there is nothing to pick
        access.setVisibility(ask && (status.needsAccess != null || status.otherDrives) ? View.VISIBLE : View.GONE);
        setText(modelChip, Device.modelName(target()));
        if (!target().equals(loadedFor) && !target().equals(loadingFor)) load();
        refreshInstall();
    }

    private static void setText(TextView t, String s) { if (!s.contentEquals(t.getText())) t.setText(s); }

    private void load() {
        final String tgt = target();
        final String version = status.player == null ? null : status.player.rockboxVersion;
        final int token = ++loadToken;
        loadingFor = tgt;
        loadedFor = null;
        all.clear();
        filter();
        note.setText("Getting the theme list…");
        retry.setVisibility(View.GONE);
        // not on "io": the list shouldn't wait for a theme that's being copied
        new Thread(() -> {
            List<ThemeLogic.Theme> got = null;
            String err = null;
            try { got = ThemeInstaller.list(tgt, version); }
            catch (Exception e) { err = WorkService.shortError(e); }
            final List<ThemeLogic.Theme> list = got;
            final String problem = err;
            main.post(() -> {
                if (token != loadToken) return;
                if (list == null) {
                    // keep loadingFor set, so it isn't retried by itself every second
                    note.setText("Couldn't get the theme list.\n" + problem);
                    retry.setVisibility(View.VISIBLE);
                    return;
                }
                loadingFor = null;
                loadedFor = tgt;
                all.addAll(list);
                filter();
            });
        }, "theme-list").start();
    }

    private void filter() {
        shown.clear();
        String[] words = query.trim().toLowerCase(Locale.ROOT).split("\\s+");
        List<ThemeLogic.Theme> rest = new ArrayList<>();
        boolean anyStock = false;
        for (ThemeLogic.Theme t : all) anyStock |= STOCK.matcher(t.name).find();
        boolean stock = stockOnly && anyStock;
        chipStock.setVisibility(anyStock ? View.VISIBLE : View.GONE);
        chipAll.setBackground(Ui.round(stock ? Ui.CARD : Ui.ACCENT_BG, stock ? Ui.LINE : Ui.ACCENT_LINE, 20, a));
        chipAll.setTextColor(stock ? Ui.SOFT : Ui.ACCENT);
        chipStock.setBackground(Ui.round(stock ? Ui.ACCENT_BG : Ui.CARD, stock ? Ui.ACCENT_LINE : Ui.LINE, 20, a));
        chipStock.setTextColor(stock ? Ui.ACCENT : Ui.SOFT);
        for (ThemeLogic.Theme t : all) {
            if (stock && !STOCK.matcher(t.name).find()) continue;
            String name = t.name.toLowerCase(Locale.ROOT), hay = name + " " + t.author.toLowerCase(Locale.ROOT) + " " + t.about.toLowerCase(Locale.ROOT);
            boolean in = true, inName = true;
            for (String w : words) { in &= hay.contains(w); inName &= name.contains(w); }
            if (inName) shown.add(t); else if (in) rest.add(t);   // name matches come first
        }
        shown.addAll(rest);
        adapter.notifyDataSetChanged();
        if (loadedFor != null) note.setText(!shown.isEmpty() ? "" : all.isEmpty() ? "The theme site has no themes for this player." : "No theme matches that.");
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            LinearLayout card = (LinearLayout) v;
            if (card == null) {
                card = Ui.col(a);
                card.setBackground(Ui.pressable(Ui.round(Ui.CARD, Ui.LINE, 14, a), a));
                card.setPadding(dp(8), dp(8), dp(8), dp(10));
                ImageView iv = new ImageView(a);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setBackgroundColor(Ui.BG);
                card.addView(iv, Ui.lp(-1, dp(112)));
                for (int k = 0; k < 2; k++) {
                    TextView t = Ui.text(a, "", k == 0 ? 14 : 12, k == 0 ? Ui.TEXT : Ui.DIM);
                    if (k == 0) { t.setTypeface(Ui.medium()); t.setPadding(dp(2), dp(8), 0, 0); } else t.setPadding(dp(2), 0, 0, 0);
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    card.addView(t);
                }
            }
            ThemeLogic.Theme t = shown.get(i);
            Thumbs.loadUrl(a, ThemeLogic.fileUrl(t.image), (ImageView) card.getChildAt(0));
            ((TextView) card.getChildAt(1)).setText(t.name);
            ((TextView) card.getChildAt(2)).setText(t.author.isEmpty() ? " " : "by " + t.author);
            return card;
        }
    }

    // ------------------------------------------------------------------ one theme

    private void showDetail(ThemeLogic.Theme t) {
        a.hideKeyboard();
        if (ThemeInstaller.busy) return;
        if (detail != null) root.removeView(detail);
        open = t;
        detail = new ScrollView(a);
        detail.setBackgroundColor(Ui.BG);
        detail.setClickable(true);
        LinearLayout f = Ui.col(a);
        f.setPadding(dp(16), dp(12), dp(16), dp(24));
        detail.addView(f);
        LinearLayout top = Ui.row(a);
        ImageButton back = new ImageButton(a);
        back.setImageDrawable(new Ui.Icon(a, Ui.IC_BACK, Ui.TEXT, 20));
        back.setBackground(Ui.pressable(Ui.round(Ui.CARD, Ui.LINE, 22, a), a));
        back.setContentDescription("Back to themes");
        back.setOnClickListener(v -> onBack());
        top.addView(back, Ui.lp(dp(44), dp(44)));
        TextView name = Ui.title(a, t.name, 20);
        name.setPadding(dp(12), 0, 0, 0);
        top.addView(name, Ui.lp(0, -2, 1));
        f.addView(top);

        // playing screen and menu, side by side
        LinearLayout shots = Ui.row(a);
        for (String path : new String[]{t.image, t.menuImage}) {
            String url = ThemeLogic.fileUrl(path);
            if (url == null) continue;
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setBackground(Ui.round(Ui.CARD, Ui.LINE, 16, a));
            iv.setPadding(dp(8), dp(8), dp(8), dp(8));
            LinearLayout.LayoutParams ivl = Ui.lp(0, -1, 1);
            if (shots.getChildCount() > 0) ivl.leftMargin = dp(10);
            shots.addView(iv, ivl);
            Thumbs.loadUrl(a, url, iv);
        }
        int each = (a.getResources().getDisplayMetrics().widthPixels - dp(42)) / 2;
        LinearLayout.LayoutParams sl = Ui.lp(-1, Math.min(dp(300), Math.max(dp(130), each * 3 / 4 + dp(4))));
        sl.topMargin = dp(14);
        f.addView(shots, sl);

        install = Ui.button(a, "", true);
        LinearLayout.LayoutParams bl = Ui.lp(-1, dp(52));
        bl.topMargin = dp(14);
        f.addView(install, bl);
        install.setOnClickListener(v -> startInstall());
        bar = new Ui.GlowBar(a);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams gl = Ui.lp(-1, dp(22));
        gl.topMargin = dp(12);
        f.addView(bar, gl);
        result = Ui.text(a, "", 14, Ui.SOFT);
        result.setLineSpacing(dp(2), 1f);
        result.setPadding(0, dp(8), 0, 0);
        f.addView(result);

        StringBuilder facts = new StringBuilder();
        if (!t.author.isEmpty()) facts.append("By ").append(t.author);
        if (t.size > 0) facts.append(facts.length() > 0 ? " · " : "").append(Ui.size(t.size));
        TextView ft = Ui.text(a, facts.toString(), 13, Ui.DIM);
        ft.setPadding(0, dp(10), 0, 0);
        f.addView(ft);
        if (!t.about.isEmpty()) {
            TextView ab = Ui.text(a, t.about, 14, Ui.SOFT);
            ab.setPadding(0, dp(8), 0, 0);
            f.addView(ab);
        }
        root.addView(detail, new FrameLayout.LayoutParams(-1, -1));
        refreshInstall();
    }

    /** Back button: closes the open theme. False when there was none. */
    boolean onBack() {
        if (detail == null) return false;
        if (ThemeInstaller.busy) { a.toast("Wait for the theme to finish"); return true; }
        root.removeView(detail);
        detail = null;
        open = null;
        return true;
    }

    private void refreshInstall() {
        if (detail == null || ThemeInstaller.busy) return;
        Device.Player p = status.player;
        boolean ready = p != null && p.rockbox;
        install.setEnabled(ready);
        install.setAlpha(ready ? 1f : 0.45f);
        setText(install, ready ? "Install on " + p.name : p != null ? "Rockbox isn't on this player" : "Plug in your player to install");
    }

    private void startInstall() {
        final Device.Player p = status.player;
        final ThemeLogic.Theme t = open;
        if (p == null || t == null || ThemeInstaller.busy) return;
        if (WorkService.SYNC.running) { a.toast("Wait for the sync to finish first"); return; }
        ThemeInstaller.busy = true;
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        install.setEnabled(false);
        install.setAlpha(0.45f);
        install.setText("Installing…");
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(-1);
        result.setTextColor(Ui.SOFT);
        result.setText("Starting…");
        io.execute(() -> {
            String n = null, err = null;
            try {
                n = ThemeInstaller.install(a.getApplicationContext(), p, t, (what, pct) -> main.post(() -> {
                    if (!ThemeInstaller.busy) return;
                    bar.setProgress(pct);
                    result.setText(what + (pct >= 0 ? " · " + pct + "%" : "…"));
                }));
            } catch (Exception e) { err = WorkService.shortError(e); }
            final String extra = n, problem = err;
            main.post(() -> {
                ThemeInstaller.busy = false;
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                bar.setVisibility(View.GONE);
                refreshInstall();
                if (problem != null) {
                    result.setTextColor(Ui.BAD);
                    result.setText("Couldn't install it. " + problem);
                    return;
                }
                boolean ipod = p.target != null && p.target.toLowerCase(Locale.ROOT).startsWith("ipod");
                result.setTextColor(Ui.GOOD);
                result.setText(t.name + " is on your player.\n\n1. Eject the player in Android's notifications, then unplug it.\n"
                        + (ipod ? "2. Hold MENU and SELECT until it restarts. It comes back with the new theme."
                                : "2. Restart the player. It comes back with the new theme.")
                        + "\n\nIf it still shows the old look, pick the theme under Settings › Theme Settings › Browse Theme Files."
                        + (extra == null ? "" : "\n\n" + extra));
            });
        });
    }
}
