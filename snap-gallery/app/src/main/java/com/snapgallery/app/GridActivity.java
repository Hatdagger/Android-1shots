package com.snapgallery.app;

import android.app.Activity;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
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
 * A grid of photos and videos: one album, everything ("All"), or the Trash.
 * Tap to open, long-press to start selecting, then Delete (or Restore in Trash).
 */
public class GridActivity extends Activity {

    static final long ALL = Long.MIN_VALUE;

    private long bucket;
    private boolean trash;
    private String name;

    private List<Media.Item> items = new ArrayList<>();
    private final Set<Long> selected = new HashSet<>();
    private boolean selecting;

    private LinearLayout topBar, selectBar;
    private TextView title, selCount, empty;
    private GridView grid;
    private int thumb;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ContentObserver watcher = new ContentObserver(handler) {
        @Override public void onChange(boolean self) {
            handler.removeCallbacks(reload);
            handler.postDelayed(reload, 300);   // a burst of changes = one reload
        }
    };
    private final Runnable reload = this::reload;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        bucket = getIntent().getLongExtra("bucket", ALL);
        trash = getIntent().getBooleanExtra("trash", false);
        name = getIntent().getStringExtra("name");
        if (name == null) name = trash ? "Trash" : "All";
        thumb = Ui.dp(this, 128);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        // normal top bar
        topBar = Ui.bar(this);
        TextView back = Ui.button(this, "‹", Ui.TEXT);
        back.setTextSize(26);
        back.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 4));
        back.setOnClickListener(v -> finish());
        title = Ui.text(this, name, 20, Ui.TEXT);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        topBar.addView(back);
        topBar.addView(title, Ui.grow());
        if (trash) {
            TextView emptyAll = Ui.button(this, "Empty Trash", Ui.RED);
            emptyAll.setOnClickListener(v -> {
                Ui.change(this, Ui.REQ_DELETE, items, true,
                        "Delete everything in Trash (" + Media.count(items) + ") for good?\n\nThis can't be undone.");
            });
            topBar.addView(emptyAll);
        }
        TextView select = Ui.button(this, "Select", Ui.ACCENT);
        select.setOnClickListener(v -> startSelecting(null));
        topBar.addView(select);
        root.addView(topBar);

        // selection bar (replaces the top bar while selecting)
        selectBar = Ui.bar(this);
        TextView cancel = Ui.button(this, "✕", Ui.TEXT);
        cancel.setOnClickListener(v -> stopSelecting());
        selCount = Ui.text(this, "", 18, Ui.TEXT);
        TextView all = Ui.button(this, "All", Ui.ACCENT);
        all.setOnClickListener(v -> {
            if (selected.size() == items.size()) selected.clear();
            else for (Media.Item it : items) selected.add(it.id);
            refresh();
        });
        selectBar.addView(cancel);
        selectBar.addView(selCount, Ui.grow());
        selectBar.addView(all);
        if (trash) {
            TextView restore = Ui.button(this, "Restore", Ui.ACCENT);
            restore.setOnClickListener(v -> Ui.change(this, Ui.REQ_RESTORE, chosen(), false));
            selectBar.addView(restore);
            TextView del = Ui.button(this, "Delete", Ui.RED);
            del.setOnClickListener(v -> Ui.change(this, Ui.REQ_DELETE, chosen(), false));
            selectBar.addView(del);
        } else {
            TextView del = Ui.button(this, "Delete", Ui.RED);
            del.setOnClickListener(v -> Ui.change(this, Ui.REQ_TRASH, chosen(), false));
            selectBar.addView(del);
        }
        selectBar.setVisibility(View.GONE);
        root.addView(selectBar);

        if (trash) {
            TextView hint = Ui.text(this, "Android deletes things in Trash for good after 30 days.", 14, Ui.DIM);
            hint.setSingleLine(false);
            hint.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
            root.addView(hint);
        }

        empty = Ui.text(this, trash ? "Trash is empty." : "Nothing here.", 18, Ui.DIM);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        root.addView(empty, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(this, 110));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(Ui.dp(this, 2));
        grid.setVerticalSpacing(Ui.dp(this, 2));
        grid.setPadding(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
        grid.setClipToPadding(false);
        grid.setFastScrollEnabled(true);
        grid.setSelector(android.R.color.transparent);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (selecting) { toggle(items.get(pos)); return; }
            Media.viewing = new ArrayList<>(items);
            startActivity(new Intent(this, ViewerActivity.class)
                    .putExtra("pos", pos).putExtra("trash", trash));
        });
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            if (selecting) toggle(items.get(pos)); else startSelecting(items.get(pos));
            return true;
        });
        root.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        fill();
    }

    @Override protected void onStart() {
        super.onStart();
        getContentResolver().registerContentObserver(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher);
        fill();
        reload();
    }

    @Override protected void onStop() {
        super.onStop();
        getContentResolver().unregisterContentObserver(watcher);
        handler.removeCallbacks(reload);
    }

    @Override public void onBackPressed() {
        if (selecting) stopSelecting(); else super.onBackPressed();
    }

    /** Reads the list again in the background (quick: it only asks Android's media index). */
    private void reload() {
        new Thread(() -> {
            List<Media.Item> got = Media.load(getContentResolver(), trash);
            runOnUiThread(() -> {
                if (trash) Media.trash = got; else Media.all = got;
                fill();
            });
        }).start();
    }

    /** Picks this screen's items out of the shared list. */
    private void fill() {
        List<Media.Item> src = trash ? Media.trash : Media.all;
        List<Media.Item> out = new ArrayList<>();
        if (bucket == ALL) out.addAll(src);
        else for (Media.Item it : src) if (it.bucket == bucket) out.add(it);
        items = out;

        // forget selections for things that are gone
        Set<Long> ids = new HashSet<>();
        for (Media.Item it : items) ids.add(it.id);
        selected.retainAll(ids);
        if (selecting && items.isEmpty()) stopSelecting();

        title.setText(name + "  ·  " + items.size());
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        grid.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        refresh();
    }

    private void refresh() {
        selCount.setText(selected.size() + " selected");
        adapter.notifyDataSetChanged();
    }

    private void startSelecting(Media.Item first) {
        if (items.isEmpty()) return;
        selecting = true;
        selected.clear();
        if (first != null) selected.add(first.id);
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

    private void toggle(Media.Item it) {
        if (!selected.remove(it.id)) selected.add(it.id);
        refresh();
    }

    private List<Media.Item> chosen() {
        List<Media.Item> out = new ArrayList<>();
        for (Media.Item it : items) if (selected.contains(it.id)) out.add(it);
        return out;
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result == RESULT_OK && (req == Ui.REQ_TRASH || req == Ui.REQ_RESTORE || req == Ui.REQ_DELETE)) {
            stopSelecting();
            reload();
            if (req == Ui.REQ_RESTORE) {   // what came back belongs in the main list again
                new Thread(() -> {
                    List<Media.Item> got = Media.load(getContentResolver(), false);
                    runOnUiThread(() -> Media.all = got);
                }).start();
            }
        }
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return items.get(i).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            Cell cell = old instanceof Cell ? (Cell) old : new Cell(GridActivity.this);
            Media.Item it = items.get(i);
            Thumbs.show(GridActivity.this, cell, it, thumb);
            String corner = null;
            if (trash && it.expires > 0) {
                long days = Math.max(0, (it.expires - System.currentTimeMillis() / 1000) / 86400);
                corner = days == 1 ? "1 day" : days + " days";
            } else if (it.video) {
                corner = "▶ " + Media.duration(it.durationMs);
            }
            cell.set(corner, selecting, selected.contains(it.id));
            return cell;
        }
    };
}
