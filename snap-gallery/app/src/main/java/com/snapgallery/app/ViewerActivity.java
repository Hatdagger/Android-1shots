package com.snapgallery.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.graphics.drawable.GradientDrawable;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One photo or video, full screen. Swipe for the next one, pinch or double-tap to zoom,
 * tap to hide or show the buttons. Videos show a big play button.
 */
public class ViewerActivity extends Activity implements ZoomImageView.Listener {

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    /** The full-size pictures for this photo and its neighbours, so swiping is instant. */
    private final Map<Long, Bitmap> ready = Collections.synchronizedMap(new LinkedHashMap<Long, Bitmap>());

    private List<Media.Item> items;
    private int pos, maxSize, gridThumb;
    private volatile int turn;   // counts page changes, so a slow old load cannot replace a newer one
    private boolean trash, barsShown = true;

    private ZoomImageView image;
    private TextView counter, play;
    private LinearLayout top, bottom;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        items = new ArrayList<>(Media.viewing);
        if (items.isEmpty()) { finish(); return; }
        trash = getIntent().getBooleanExtra("trash", false);
        pos = b != null ? b.getInt("pos") : getIntent().getIntExtra("pos", 0);
        pos = Math.max(0, Math.min(items.size() - 1, pos));
        gridThumb = Ui.dp(this, 128);

        // a bit bigger than the screen so zooming stays sharp, without eating all the memory
        DisplayMetrics dm = getResources().getDisplayMetrics();
        maxSize = Math.min(2560, Math.max(dm.widthPixels, dm.heightPixels) * 3 / 2);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        image = new ZoomImageView(this);
        image.setListener(this);
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));

        play = Ui.text(this, "▶", 40, 0xFFFFFFFF);
        play.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x99000000);
        play.setBackground(circle);
        play.setPadding(Ui.dp(this, 6), 0, 0, 0);
        play.setOnClickListener(v -> playVideo());
        int ps = Ui.dp(this, 88);
        root.addView(play, new FrameLayout.LayoutParams(ps, ps, Gravity.CENTER));

        top = Ui.bar(this);
        top.setBackgroundColor(0x99000000);
        TextView back = Ui.button(this, "‹", 0xFFFFFFFF);
        back.setTextSize(26);
        back.setOnClickListener(v -> finish());
        counter = Ui.text(this, "", 16, 0xFFFFFFFF);
        top.addView(back);
        top.addView(counter, Ui.grow());
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        bottom = Ui.bar(this);
        bottom.setBackgroundColor(0x99000000);
        bottom.setGravity(Gravity.CENTER);
        if (trash) {
            TextView restore = Ui.button(this, "Restore", Ui.ACCENT);
            restore.setOnClickListener(v -> Ui.change(this, Ui.REQ_RESTORE, current(), false));
            TextView del = Ui.button(this, "Delete for good", Ui.RED);
            del.setOnClickListener(v -> Ui.change(this, Ui.REQ_DELETE, current(), false));
            bottom.addView(restore, Ui.grow());
            bottom.addView(del, Ui.grow());
        } else {
            TextView share = Ui.button(this, "Share", 0xFFFFFFFF);
            share.setOnClickListener(v -> share());
            TextView del = Ui.button(this, "Delete", Ui.RED);
            del.setOnClickListener(v -> Ui.change(this, Ui.REQ_TRASH, current(), false));
            bottom.addView(share, Ui.grow());
            bottom.addView(del, Ui.grow());
        }
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        // bars sit inside the safe area; the photo uses the whole screen
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets s = in.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars());
            top.setPadding(s.left, s.top, s.right, 0);
            bottom.setPadding(s.left, 0, s.right, s.bottom);
            return in;
        });
        getWindow().setDecorFitsSystemWindows(false);

        setContentView(root);
        show();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pos", pos);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private List<Media.Item> current() {
        List<Media.Item> l = new ArrayList<>();
        l.add(items.get(pos));
        return l;
    }

    private void show() {
        final Media.Item it = items.get(pos);
        final int myTurn = ++turn;
        counter.setText((pos + 1) + " / " + items.size() + (it.video ? "   ·   " + Media.duration(it.durationMs) : ""));
        play.setVisibility(it.video ? View.VISIBLE : View.GONE);

        Bitmap now = ready.get(it.id);
        image.setBitmap(now != null ? now : Thumbs.peek(it, gridThumb));   // something right away
        if (now == null) loader.execute(() -> {
            Bitmap big = decode(it);
            if (big != null) ready.put(it.id, big);
            runOnUiThread(() -> { if (myTurn == turn && big != null) image.setBitmap(big); });
        });

        // get the neighbours ready, and drop anything further away
        final List<Media.Item> near = new ArrayList<>();
        for (int i = pos - 1; i <= pos + 1; i++) if (i >= 0 && i < items.size()) near.add(items.get(i));
        loader.execute(() -> {
            List<Long> keep = new ArrayList<>();
            for (Media.Item n : near) {
                keep.add(n.id);
                if (myTurn != turn) return;   // moved on already
                if (!ready.containsKey(n.id)) {
                    Bitmap b = decode(n);
                    if (b != null) ready.put(n.id, b);
                }
            }
            synchronized (ready) { ready.keySet().retainAll(keep); }
        });
    }

    /** Photos at about screen size; videos as a large preview frame. */
    private Bitmap decode(Media.Item it) {
        try {
            if (it.video) return getContentResolver().loadThumbnail(it.uri(), new Size(maxSize, maxSize), null);
            ImageDecoder.Source src = ImageDecoder.createSource(getContentResolver(), it.uri());
            return ImageDecoder.decodeBitmap(src, (dec, info, s) -> {
                int longSide = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                int sample = 1;
                while (longSide / (sample * 2) >= maxSize) sample *= 2;
                dec.setTargetSampleSize(sample);
            });
        } catch (Throwable t) {   // includes a picture too big for memory
            return null;
        }
    }

    @Override public boolean onSwipe(int dir) {
        int next = pos + dir;
        if (next < 0 || next >= items.size()) return false;
        pos = next;
        show();
        return true;
    }

    @Override public void onTap() {
        barsShown = !barsShown;
        top.setVisibility(barsShown ? View.VISIBLE : View.GONE);
        bottom.setVisibility(barsShown ? View.VISIBLE : View.GONE);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (barsShown) c.show(WindowInsets.Type.systemBars()); else c.hide(WindowInsets.Type.systemBars());
        }
    }

    private void playVideo() {
        startActivity(new Intent(this, VideoActivity.class).setData(items.get(pos).uri()));
    }

    private void share() {
        Media.Item it = items.get(pos);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(it.video ? "video/*" : "image/*")
                .putExtra(Intent.EXTRA_STREAM, it.uri())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(send, "Share")); } catch (Exception ignored) { }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK) return;
        if (req == Ui.REQ_TRASH || req == Ui.REQ_RESTORE || req == Ui.REQ_DELETE) {
            // it's gone from this list: show the next one (or close if that was the last)
            Media.Item gone = items.remove(pos);
            ready.remove(gone.id);
            if (items.isEmpty()) { finish(); return; }
            if (pos >= items.size()) pos = items.size() - 1;
            show();
        }
    }
}
