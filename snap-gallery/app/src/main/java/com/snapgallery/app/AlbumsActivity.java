package com.snapgallery.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The first screen: every album (folder) as a tile, plus "All" at the start.
 * Long-press albums to select them and delete them (everything inside goes to Trash).
 */
public class AlbumsActivity extends Activity {

    private List<Media.Album> albums = new ArrayList<>();
    private final Set<Long> selected = new HashSet<>();
    private boolean selecting, askedOnce;

    private LinearLayout topBar, selectBar;
    private TextView trashBtn, selCount, banner, message;
    private GridView grid;
    private int thumb;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ContentObserver watcher = new ContentObserver(handler) {
        @Override public void onChange(boolean self) {
            handler.removeCallbacks(reload);
            handler.postDelayed(reload, 300);
        }
    };
    private final Runnable reload = this::reload;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Thumbs.init(this);
        thumb = Ui.dp(this, 160);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        topBar = Ui.bar(this);
        TextView title = Ui.text(this, "Albums", 22, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(Ui.dp(this, 12), 0, 0, 0);
        trashBtn = Ui.button(this, "Trash", Ui.DIM);
        trashBtn.setOnClickListener(v -> startActivity(new Intent(this, GridActivity.class).putExtra("trash", true)));
        TextView more = Ui.button(this, "⋮", Ui.TEXT);
        more.setTextSize(22);
        more.setOnClickListener(v -> settings());
        topBar.addView(title, Ui.grow());
        topBar.addView(trashBtn);
        topBar.addView(more);
        root.addView(topBar);

        selectBar = Ui.bar(this);
        TextView cancel = Ui.button(this, "✕", Ui.TEXT);
        cancel.setOnClickListener(v -> stopSelecting());
        selCount = Ui.text(this, "", 18, Ui.TEXT);
        TextView del = Ui.button(this, "Delete", Ui.RED);
        del.setOnClickListener(v -> deleteSelected());
        selectBar.addView(cancel);
        selectBar.addView(selCount, Ui.grow());
        selectBar.addView(del);
        selectBar.setVisibility(View.GONE);
        root.addView(selectBar);

        // shown when only some photos were allowed (Android 14)
        banner = Ui.text(this, "Only some photos are allowed. Tap here to allow all.", 15, 0xFF111418);
        banner.setSingleLine(false);
        banner.setBackgroundColor(Ui.ACCENT);
        banner.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        banner.setOnClickListener(v -> requestPermissions(Ui.wanted(), 1));
        banner.setVisibility(View.GONE);
        root.addView(banner);

        message = Ui.text(this, "", 18, Ui.DIM);
        message.setSingleLine(false);
        message.setGravity(Gravity.CENTER);
        message.setPadding(Ui.dp(this, 32), 0, Ui.dp(this, 32), 0);
        message.setVisibility(View.GONE);
        root.addView(message, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(this, 150));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(Ui.dp(this, 10));
        grid.setVerticalSpacing(Ui.dp(this, 14));
        int p = Ui.dp(this, 10);
        grid.setPadding(p, p, p, p);
        grid.setClipToPadding(false);
        grid.setSelector(android.R.color.transparent);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, v, pos, id) -> {
            if (pos == 0) {
                if (!selecting) startActivity(new Intent(this, GridActivity.class).putExtra("name", "All"));
                return;
            }
            Media.Album a = albums.get(pos - 1);
            if (selecting) { toggle(a); return; }
            startActivity(new Intent(this, GridActivity.class)
                    .putExtra("bucket", a.bucket).putExtra("name", a.name));
        });
        grid.setOnItemLongClickListener((parent, v, pos, id) -> {
            if (pos == 0) return true;   // "All" can't be deleted as an album
            Media.Album a = albums.get(pos - 1);
            if (selecting) toggle(a); else startSelecting(a);
            return true;
        });
        root.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
    }

    @Override protected void onStart() {
        super.onStart();
        if (Ui.full(this) || Ui.partial(this)) {
            getContentResolver().registerContentObserver(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher);
            fill();
            reload();
        } else if (!askedOnce) {
            askedOnce = true;
            requestPermissions(Ui.wanted(), 1);
        } else {
            needPermission();
        }
    }

    @Override protected void onStop() {
        super.onStop();
        try { getContentResolver().unregisterContentObserver(watcher); } catch (Exception ignored) { }
        handler.removeCallbacks(reload);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (Ui.full(this) || Ui.partial(this)) {
            Thumbs.forget();
            onStart();
        } else needPermission();
    }

    @Override public void onBackPressed() {
        if (selecting) stopSelecting(); else super.onBackPressed();
    }

    private void needPermission() {
        grid.setVisibility(View.GONE);
        banner.setVisibility(View.GONE);
        message.setVisibility(View.VISIBLE);
        message.setText("Snap Gallery needs permission to see your photos and videos.\n\nTap here to allow it.");
        message.setOnClickListener(v -> {
            if (shouldShowRequestPermissionRationale(Ui.wanted()[0])) requestPermissions(Ui.wanted(), 1);
            else Ui.openAppSettings(this);   // Android stopped asking, so open this app's Settings page
        });
    }

    private void reload() {
        new Thread(() -> {
            List<Media.Item> all = Media.load(getContentResolver(), false);
            List<Media.Item> trash = Media.load(getContentResolver(), true);
            runOnUiThread(() -> {
                Media.all = all;
                Media.trash = trash;
                fill();
            });
        }).start();
    }

    private void fill() {
        albums = Media.albums(Media.all);
        Set<Long> ids = new HashSet<>();
        for (Media.Album a : albums) ids.add(a.bucket);
        selected.retainAll(ids);
        if (selecting && albums.isEmpty()) stopSelecting();

        trashBtn.setText(Media.trash.isEmpty() ? "Trash" : "Trash (" + Media.trash.size() + ")");
        banner.setVisibility(Ui.partial(this) ? View.VISIBLE : View.GONE);
        boolean none = Media.all.isEmpty();
        message.setOnClickListener(null);
        message.setText("No photos or videos yet.");
        message.setVisibility(none ? View.VISIBLE : View.GONE);
        grid.setVisibility(none ? View.GONE : View.VISIBLE);
        refresh();
    }

    private void refresh() {
        selCount.setText(selected.size() == 1 ? "1 album selected" : selected.size() + " albums selected");
        adapter.notifyDataSetChanged();
    }

    private void startSelecting(Media.Album first) {
        selecting = true;
        selected.clear();
        selected.add(first.bucket);
        topBar.setVisibility(View.GONE);
        selectBar.setVisibility(View.VISIBLE);
        refresh();
    }

    private void stopSelecting() {
        selecting = false;
        selected.clear();
        selectBar.setVisibility(View.GONE);
        topBar.setVisibility(View.VISIBLE);
        refresh();
    }

    private void toggle(Media.Album a) {
        if (!selected.remove(a.bucket)) selected.add(a.bucket);
        if (selected.isEmpty()) stopSelecting(); else refresh();
    }

    private void deleteSelected() {
        List<Media.Item> items = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Media.Album a : albums) {
            if (!selected.contains(a.bucket)) continue;
            items.addAll(a.items);
            names.add(a.name);
        }
        if (items.isEmpty()) return;
        String which = names.size() == 1 ? "the album \"" + names.get(0) + "\"" : names.size() + " albums";
        Ui.change(this, Ui.REQ_TRASH, items, true,
                "Delete " + which + "?\n\n" + Media.count(items)
                        + " will go to Trash. You can bring them back from Trash for 30 days.");
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == Ui.REQ_TRASH && result == RESULT_OK) {
            stopSelecting();
            reload();
        }
    }

    private void settings() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            labels.add(Ui.quiet(this)
                    ? "Quick delete: ON (Android doesn't ask again)"
                    : "Quick delete: OFF (Android also asks \"Allow?\")");
            actions.add(() -> new AlertDialog.Builder(this)
                    .setTitle("Quick delete")
                    .setMessage("Android normally shows its own \"Allow Snap Gallery to…\" box every time you delete. "
                            + "Turning on \"Media management\" for Snap Gallery skips that box; Snap Gallery still asks you once itself.\n\n"
                            + "Open the switch now?")
                    .setPositiveButton("Open", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) { Ui.openAppSettings(this); }
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }
        if (Ui.partial(this)) {
            labels.add("Allow all photos");
            actions.add(() -> requestPermissions(Ui.wanted(), 1));
        }
        labels.add("App info");
        actions.add(() -> Ui.openAppSettings(this));
        new AlertDialog.Builder(this)
                .setTitle("Snap Gallery")
                .setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run())
                .show();
    }

    // ---------------- album tiles ----------------

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return albums.isEmpty() ? 0 : albums.size() + 1; }
        @Override public Object getItem(int i) { return i; }
        @Override public long getItemId(int i) { return i == 0 ? Long.MIN_VALUE : albums.get(i - 1).bucket; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            Tile t = old instanceof Tile ? (Tile) old : new Tile(AlbumsActivity.this);
            if (i == 0) {
                t.bind(Media.all.get(0), "All", Media.count(Media.all), false, false);
            } else {
                Media.Album a = albums.get(i - 1);
                t.bind(a.items.get(0), a.name, Media.count(a.items), selecting, selected.contains(a.bucket));
            }
            return t;
        }
    };

    /** An album tile: newest picture as the cover, then the name and how many are inside. */
    private final class Tile extends LinearLayout {
        final Cell cover;
        final TextView name, count;

        Tile(Context c) {
            super(c);
            setOrientation(VERTICAL);
            cover = new Cell(c);
            cover.setClipToOutline(true);
            cover.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(c, 10));
                }
            });
            name = Ui.text(c, "", 16, Ui.TEXT);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setPadding(Ui.dp(c, 2), Ui.dp(c, 6), 0, 0);
            count = Ui.text(c, "", 13, Ui.DIM);
            count.setPadding(Ui.dp(c, 2), 0, 0, 0);
            addView(cover, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            addView(name);
            addView(count);
        }

        void bind(Media.Item coverItem, String n, String c, boolean selecting, boolean sel) {
            Thumbs.show(AlbumsActivity.this, cover, coverItem, thumb);
            cover.set(null, selecting, sel);
            name.setText(n);
            count.setText(c);
        }
    }
}
