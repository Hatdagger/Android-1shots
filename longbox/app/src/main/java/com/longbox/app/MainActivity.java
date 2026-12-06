package com.longbox.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** The library: recently read comics, and a folder browser for finding new ones. */
public class MainActivity extends Activity {

    private static final int TAB_RECENT = 0, TAB_FOLDERS = 1;

    private Store store;
    private int tab;
    private File dir;              // null = list of storage drives

    private TextView tabRecent, tabFolders, pathLabel, emptyText;
    private ListView list;
    private LinearLayout permissionPanel;
    private final List<Item> items = new ArrayList<>();
    private Adapter adapter;

    private static final class Item {
        File file;
        String label;
        boolean folder, up;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        buildUi();
        String last = store.lastDir();
        if (last != null && new File(last).isDirectory()) dir = new File(last);
        tab = store.recents().isEmpty() ? TAB_FOLDERS : store.tab();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override public void onBackPressed() {
        if (tab == TAB_FOLDERS && dir != null && hasAccess()) {
            goUp();
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ storage access

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23)
            return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        return true;
    }

    private void askAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        refresh();
    }

    // ------------------------------------------------------------------ lists

    private void refresh() {
        boolean ok = hasAccess();
        permissionPanel.setVisibility(ok ? View.GONE : View.VISIBLE);
        list.setVisibility(ok ? View.VISIBLE : View.GONE);
        styleTab(tabRecent, tab == TAB_RECENT);
        styleTab(tabFolders, tab == TAB_FOLDERS);
        items.clear();
        emptyText.setVisibility(View.GONE);
        if (!ok) {
            pathLabel.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }
        if (tab == TAB_RECENT) {
            pathLabel.setVisibility(View.GONE);
            for (String p : store.recents()) {
                File f = new File(p);
                if (!f.exists()) continue;
                Item it = new Item();
                it.file = f;
                it.label = Util.baseName(f.getName());
                items.add(it);
            }
            if (items.isEmpty()) {
                emptyText.setText("Nothing read yet.\nOpen the Folders tab to find your comics.");
                emptyText.setVisibility(View.VISIBLE);
            }
        } else {
            pathLabel.setVisibility(View.VISIBLE);
            if (dir == null) {
                pathLabel.setText("Choose a drive");
                List<File> roots = Util.storageRoots(this);
                for (int i = 0; i < roots.size(); i++) {
                    Item it = new Item();
                    it.file = roots.get(i);
                    it.folder = true;
                    it.label = i == 0 ? "Internal storage" : "SD card / USB (" + roots.get(i).getName() + ")";
                    items.add(it);
                }
            } else {
                pathLabel.setText(dir.getAbsolutePath());
                Item up = new Item();
                up.up = true;
                up.folder = true;
                up.label = "‹  Up";
                items.add(up);
                File[] all = dir.listFiles();
                List<File> folders = new ArrayList<>(), comics = new ArrayList<>();
                if (all != null) {
                    for (File f : all) {
                        if (f.getName().startsWith(".")) continue;
                        if (f.isDirectory()) folders.add(f);
                        else if (Util.isComic(f.getName())) comics.add(f);
                    }
                }
                Comparator<File> byName = new Comparator<File>() {
                    @Override public int compare(File a, File b) { return Util.natural(a.getName(), b.getName()); }
                };
                Collections.sort(folders, byName);
                Collections.sort(comics, byName);
                for (File f : folders) {
                    Item it = new Item();
                    it.file = f;
                    it.folder = true;
                    it.label = f.getName();
                    items.add(it);
                }
                for (File f : comics) {
                    Item it = new Item();
                    it.file = f;
                    it.label = Util.baseName(f.getName());
                    items.add(it);
                }
                if (folders.isEmpty() && comics.isEmpty()) {
                    emptyText.setText("No folders or comics here.");
                    emptyText.setVisibility(View.VISIBLE);
                }
            }
        }
        adapter.notifyDataSetChanged();
        list.setSelection(0);
    }

    private void goUp() {
        if (dir == null) return;
        if (Util.isRoot(this, dir)) dir = null;
        else dir = dir.getParentFile();
        store.lastDir(dir == null ? null : dir.getAbsolutePath());
        refresh();
    }

    private void onItem(Item it) {
        if (it.up) { goUp(); return; }
        if (it.folder) {
            dir = it.file;
            store.lastDir(dir.getAbsolutePath());
            refresh();
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra(ReaderActivity.EXTRA_PATH, it.file.getAbsolutePath());
        startActivity(i);
    }

    private void onLongItem(final Item it) {
        if (it.folder) return;
        List<String> opts = new ArrayList<>();
        opts.add("Start from the beginning");
        if (tab == TAB_RECENT) opts.add("Remove from Recent");
        opts.add("Show its folder");
        final String[] arr = opts.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle(it.label)
                .setItems(arr, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        String pick = arr[which];
                        String p = it.file.getAbsolutePath();
                        if (pick.startsWith("Start")) {
                            store.progress(p, 0, store.pages(p), false);
                            onItem(it);
                        } else if (pick.startsWith("Remove")) {
                            store.removeRecent(p);
                            refresh();
                        } else {
                            dir = it.file.getParentFile();
                            store.lastDir(dir == null ? null : dir.getAbsolutePath());
                            setTab(TAB_FOLDERS);
                        }
                    }
                }).show();
    }

    private void setTab(int t) {
        tab = t;
        store.tab(t);
        refresh();
    }

    // ------------------------------------------------------------------ screen

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Util.dp(8), 0, 0);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Util.dp(20), Util.dp(12), Util.dp(12), Util.dp(8));
        TextView title = new TextView(this);
        title.setText("LongBox");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView make = pill("＋ Make a comic", true);
        make.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, MakerActivity.class));
            }
        });
        header.addView(make);
        root.addView(header);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(Util.dp(16), Util.dp(4), Util.dp(16), Util.dp(8));
        tabRecent = pill("Recent", false);
        tabFolders = pill("Folders", false);
        tabRecent.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setTab(TAB_RECENT); }
        });
        tabFolders.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setTab(TAB_FOLDERS); }
        });
        tabs.addView(tabRecent);
        tabs.addView(tabFolders);
        root.addView(tabs);

        pathLabel = new TextView(this);
        pathLabel.setTextColor(0xFF9A96A6);
        pathLabel.setTextSize(13);
        pathLabel.setSingleLine(true);
        pathLabel.setEllipsize(android.text.TextUtils.TruncateAt.START);
        pathLabel.setPadding(Util.dp(20), 0, Util.dp(20), Util.dp(6));
        root.addView(pathLabel);

        FrameLayout body = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setFastScrollEnabled(true);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) { onItem(items.get(pos)); }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                onLongItem(items.get(pos));
                return true;
            }
        });
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));

        emptyText = new TextView(this);
        emptyText.setTextColor(0xFF9A96A6);
        emptyText.setTextSize(16);
        emptyText.setGravity(Gravity.CENTER);
        body.addView(emptyText, new FrameLayout.LayoutParams(-1, -1));

        permissionPanel = new LinearLayout(this);
        permissionPanel.setOrientation(LinearLayout.VERTICAL);
        permissionPanel.setGravity(Gravity.CENTER);
        permissionPanel.setPadding(Util.dp(32), 0, Util.dp(32), 0);
        TextView why = new TextView(this);
        why.setText("LongBox needs to see your files to find your comics, open the next one in a folder when you finish, and save comics you make.");
        why.setTextColor(Color.WHITE);
        why.setTextSize(16);
        why.setGravity(Gravity.CENTER);
        permissionPanel.addView(why);
        TextView allow = pill("Allow access to files", true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
        alp.topMargin = Util.dp(24);
        allow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askAccess(); }
        });
        permissionPanel.addView(allow, alp);
        body.addView(permissionPanel, new FrameLayout.LayoutParams(-1, -1));

        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private TextView pill(String s, boolean accent) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setPadding(Util.dp(16), Util.dp(9), Util.dp(16), Util.dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Util.dp(8);
        t.setLayoutParams(lp);
        styleTab(t, accent);
        return t;
    }

    private void styleTab(TextView t, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Util.dp(20));
        g.setColor(on ? 0xFFFFB300 : 0xFF2A2733);
        t.setBackground(g);
        t.setTextColor(on ? Color.BLACK : Color.WHITE);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            Row row = convert instanceof Row ? (Row) convert : new Row();
            row.bind(items.get(pos));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final ImageView cover;
        final TextView icon, name, sub;

        Row() {
            super(MainActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Util.dp(16), Util.dp(6), Util.dp(16), Util.dp(6));
            FrameLayout art = new FrameLayout(getContext());
            GradientDrawable g = new GradientDrawable();
            g.setColor(0xFF221F2A);
            g.setCornerRadius(Util.dp(4));
            art.setBackground(g);
            cover = new ImageView(getContext());
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            icon = new TextView(getContext());
            icon.setGravity(Gravity.CENTER);
            icon.setTextSize(26);
            art.addView(icon, new FrameLayout.LayoutParams(-1, -1));
            addView(art, new LayoutParams(Util.dp(48), Util.dp(68)));

            LinearLayout texts = new LinearLayout(getContext());
            texts.setOrientation(VERTICAL);
            texts.setPadding(Util.dp(14), 0, 0, 0);
            name = new TextView(getContext());
            name.setTextColor(Color.WHITE);
            name.setTextSize(16);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub = new TextView(getContext());
            sub.setTextColor(0xFF9A96A6);
            sub.setTextSize(13);
            texts.addView(name);
            texts.addView(sub);
            addView(texts, new LayoutParams(0, -2, 1f));
        }

        void bind(Item it) {
            name.setText(it.label);
            if (it.folder) {
                cover.setTag(null);
                cover.setImageDrawable(null);
                icon.setText(it.up ? "↰" : "📁");
                icon.setVisibility(VISIBLE);
                sub.setVisibility(it.up ? GONE : VISIBLE);
                sub.setText(it.up ? "" : "Folder");
                return;
            }
            icon.setVisibility(GONE);
            sub.setVisibility(VISIBLE);
            Images.cover(MainActivity.this, it.file, cover);
            String p = it.file.getAbsolutePath();
            String type = Util.ext(it.file.getName()).toUpperCase(Locale.ROOT);
            String size = String.format(Locale.US, "%.1f MB", it.file.length() / 1048576f);
            int n = store.pages(p), at = store.page(p);
            if (store.finished(p)) sub.setText("Finished ✓  ·  " + type);
            else if (n > 0 && at > 0) sub.setText("Page " + (at + 1) + " of " + n + "  ·  " + type);
            else sub.setText("New  ·  " + type + "  ·  " + size);
        }
    }
}
