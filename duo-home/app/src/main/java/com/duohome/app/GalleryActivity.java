package com.duohome.app;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The photo browser: a grid of every photo on the device, newest first, with an album picker. */
public class GalleryActivity extends Activity {

    private static final int BG = 0xFF101828;

    private final ExecutorService loader = Executors.newFixedThreadPool(3);
    private LruCache<Long, Bitmap> cache;

    private List<Photos.Photo> all = new ArrayList<>();
    private List<Photos.Photo> shown = new ArrayList<>();
    private String album;          // null = all photos

    private TextView title, empty;
    private GridView grid;
    private int thumbSize;
    private boolean askedOnce;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        // thumbnails kept in memory: about an eighth of what the app is allowed
        int mb = ((ActivityManager) getSystemService(Context.ACTIVITY_SERVICE)).getMemoryClass();
        cache = new LruCache<Long, Bitmap>(mb * 1024 * 1024 / 8) {
            @Override protected int sizeOf(Long key, Bitmap v) { return v.getByteCount(); }
        };
        thumbSize = dp(110);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // top bar: back to home on the left, album picker in the middle
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));

        TextView back = label("‹ Home", 18, 0xFFFFC629);
        back.setPadding(dp(10), dp(10), dp(14), dp(10));
        back.setFocusable(true);
        back.setOnClickListener(v -> finish());

        title = label("All photos ▾", 20, 0xFFFFFFFF);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(10), dp(10), dp(10), dp(10));
        title.setFocusable(true);
        title.setOnClickListener(v -> pickAlbum());

        bar.addView(back);
        bar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar);

        empty = label("", 18, 0xFFB8C0CC);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(40), dp(24), dp(40));
        empty.setVisibility(View.GONE);
        root.addView(empty, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(104));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(3));
        grid.setVerticalSpacing(dp(3));
        grid.setPadding(dp(3), 0, dp(3), dp(3));
        grid.setClipToPadding(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, v, pos, id) -> {
            Photos.showing = shown;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("pos", pos));
        });
        root.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
    }

    @Override protected void onStart() {
        super.onStart();
        if (allowed()) load();
        else if (!askedOnce) {
            askedOnce = true;
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
        } else showNeedsPermission();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private boolean allowed() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (allowed()) load(); else showNeedsPermission();
    }

    private void showNeedsPermission() {
        grid.setVisibility(View.GONE);
        empty.setVisibility(View.VISIBLE);
        empty.setText("Photos needs permission to see the pictures on this device.\n\nTap here to allow it.");
        empty.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 23 && shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
            } else {
                // Android stopped asking, so open this app's page in Settings instead
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception ignored) { }
            }
        });
    }

    /** Reads the photo list in the background, then fills the grid. */
    private void load() {
        new Thread(() -> {
            List<Photos.Photo> found = Photos.all(getContentResolver());
            runOnUiThread(() -> {
                if (isFinishing()) return;
                all = found;
                show();
            });
        }).start();
    }

    private void show() {
        List<Photos.Photo> list = new ArrayList<>();
        for (Photos.Photo p : all) if (album == null || album.equals(p.album)) list.add(p);
        if (list.isEmpty() && album != null) {   // the album was emptied or removed
            album = null;
            list = new ArrayList<>(all);
        }
        shown = list;
        title.setText((album == null ? "All photos" : album) + " (" + shown.size() + ") ▾");
        empty.setOnClickListener(null);
        empty.setText("No photos on this device yet.");
        empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        grid.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }

    private void pickAlbum() {
        if (all.isEmpty()) return;
        Map<String, Integer> counts = new LinkedHashMap<>();   // newest album first
        for (Photos.Photo p : all) {
            Integer n = counts.get(p.album);
            counts.put(p.album, n == null ? 1 : n + 1);
        }
        List<String> names = new ArrayList<>(counts.keySet());
        String[] items = new String[names.size() + 1];
        items[0] = "All photos (" + all.size() + ")";
        for (int i = 0; i < names.size(); i++) items[i + 1] = names.get(i) + " (" + counts.get(names.get(i)) + ")";
        new AlertDialog.Builder(this)
                .setTitle("Albums")
                .setItems(items, (d, which) -> {
                    album = which == 0 ? null : names.get(which - 1);
                    show();
                    grid.setSelection(0);
                })
                .show();
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return shown.get(i).id; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            ImageView iv = old instanceof ImageView ? (ImageView) old : new SquareImage(GalleryActivity.this);
            Photos.Photo p = shown.get(i);
            Long id = p.id;
            iv.setTag(id);
            Bitmap ready = cache.get(id);
            iv.setImageBitmap(ready);
            if (ready == null) {
                try {
                    loader.execute(() -> {
                        if (!id.equals(iv.getTag())) return;   // scrolled away before its turn came
                        Bitmap b = Photos.thumb(getContentResolver(), p, thumbSize);
                        if (b == null) return;
                        runOnUiThread(() -> {
                            cache.put(id, b);
                            if (id.equals(iv.getTag())) iv.setImageBitmap(b);
                        });
                    });
                } catch (Exception ignored) { }   // the screen is closing
            }
            return iv;
        }
    };

    /** A grid cell that is always as tall as it is wide. */
    private static final class SquareImage extends ImageView {
        SquareImage(Context c) {
            super(c);
            setScaleType(ScaleType.CENTER_CROP);
            setBackgroundColor(0xFF1D2939);
        }
        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, w);
        }
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView label(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }
}
