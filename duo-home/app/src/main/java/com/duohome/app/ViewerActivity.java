package com.duohome.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One photo, full screen. Swipe (or D-pad left/right) for the next one, pinch or double-tap to zoom.
 * The Delete button removes the photo from the device after asking first.
 */
public class ViewerActivity extends Activity implements ZoomImageView.Listener {

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private List<Photos.Photo> photos;
    private int pos;
    private int turn;          // counts loads, so a slow old photo can't replace a newer one
    private int maxSize;

    private ZoomImageView image;
    private TextView counter, back, delete;

    private static final int ASK_WRITE = 2, ASK_SYSTEM_DELETE = 3, ASK_ALLOW_THEN_DELETE = 4;
    private Photos.Photo deleting;   // the photo a delete is in progress for

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Photos.showing == null || Photos.showing.isEmpty()) { finish(); return; }
        photos = new ArrayList<>(Photos.showing);   // own copy: deleting here must not disturb the grid's list
        pos = b != null ? b.getInt("pos") : getIntent().getIntExtra("pos", 0);
        pos = Math.max(0, Math.min(photos.size() - 1, pos));

        // load photos a bit larger than the screen so zooming stays sharp, without eating all the memory
        DisplayMetrics dm = getResources().getDisplayMetrics();
        maxSize = Math.min(2048, Math.max(dm.widthPixels, dm.heightPixels) * 3 / 2);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        image = new ZoomImageView(this);
        image.setListener(this);
        root.addView(image, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        float d = dm.density;
        int pad = Math.round(12 * d);

        back = chip("‹ Back");
        back.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        bl.setMargins(pad, pad, pad, pad);
        root.addView(back, bl);

        counter = chip("");
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cl.setMargins(pad, pad, pad, pad);
        root.addView(counter, cl);

        delete = chip("Delete");
        delete.setTextColor(0xFFFF8A80);
        delete.setOnClickListener(v -> askDelete());
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        dl.setMargins(pad, pad, pad, pad);
        root.addView(delete, dl);

        setContentView(root);
        show(pos);
    }

    private TextView chip(String s) {
        float d = getResources().getDisplayMetrics().density;
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setTextColor(0xFFFFFFFF);
        t.setBackgroundColor(0x99000000);
        t.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(8 * d));
        return t;
    }

    private void show(int p) {
        pos = p;
        counter.setText((p + 1) + " / " + photos.size());
        final int mine = ++turn;
        final Photos.Photo photo = photos.get(p);
        loader.execute(() -> {
            if (mine != turn) return;   // already flipped past this one
            Bitmap bmp = Photos.full(getContentResolver(), photo, maxSize);
            runOnUiThread(() -> {
                if (mine != turn || isFinishing()) return;
                image.setBitmap(bmp);
                if (bmp == null) counter.setText((pos + 1) + " / " + photos.size() + "  (can't open this one)");
            });
        });
    }

    @Override public boolean onSwipe(int direction) {
        int next = pos + direction;
        if (next < 0 || next >= photos.size()) return false;
        show(next);
        return true;
    }

    /** A tap hides or shows the Back button and the counter. */
    @Override public void onTap() {
        int v = back.getVisibility() == View.VISIBLE ? View.INVISIBLE : View.VISIBLE;
        back.setVisibility(v);
        counter.setVisibility(v);
        delete.setVisibility(v);
    }

    // ---------------------------------------------------------------- deleting

    private void askDelete() {
        if (photos.isEmpty()) return;
        final Photos.Photo target = photos.get(pos);
        new AlertDialog.Builder(this)
                .setTitle("Delete this photo?")
                .setMessage("It will be removed from this device for good. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> { deleting = target; deleteNow(); })
                .setNegativeButton("Keep", null)
                .show();
    }

    private void deleteNow() {
        if (deleting == null) return;
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, ASK_WRITE);
            return;
        }
        Uri uri = deleting.uri();
        try {
            if (getContentResolver().delete(uri, null, null) > 0) deleted();
            else failed();
        } catch (SecurityException e) {
            // newer Android wants to ask the person itself before another app's photo is deleted
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    PendingIntent ask = MediaStore.createDeleteRequest(getContentResolver(), Collections.singletonList(uri));
                    startIntentSenderForResult(ask.getIntentSender(), ASK_SYSTEM_DELETE, null, 0, 0, 0);
                } else if (Build.VERSION.SDK_INT >= 29 && e instanceof RecoverableSecurityException) {
                    startIntentSenderForResult(((RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender(),
                            ASK_ALLOW_THEN_DELETE, null, 0, 0, 0);
                } else failed();
            } catch (Exception e2) { failed(); }
        } catch (Exception e) { failed(); }
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != ASK_WRITE) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) deleteNow();
        else {
            deleting = null;
            Toast.makeText(this, "Duo Home needs storage permission to delete photos", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == ASK_SYSTEM_DELETE) {
            if (result == RESULT_OK) deleted(); else deleting = null;
        } else if (code == ASK_ALLOW_THEN_DELETE) {
            if (result == RESULT_OK) {
                try {
                    if (deleting != null && getContentResolver().delete(deleting.uri(), null, null) > 0) deleted();
                    else failed();
                } catch (Exception e) { failed(); }
            } else deleting = null;
        }
    }

    private void failed() {
        deleting = null;
        Toast.makeText(this, "Couldn't delete this photo", Toast.LENGTH_LONG).show();
    }

    /** The photo is gone: move on to the one that took its place, or close if that was the last. */
    private void deleted() {
        Photos.Photo gone = deleting;
        deleting = null;
        if (gone == null) return;
        photos.remove(gone);
        Toast.makeText(this, "Photo deleted", Toast.LENGTH_SHORT).show();
        if (photos.isEmpty()) { finish(); return; }
        image.setBitmap(null);
        show(Math.min(pos, photos.size() - 1));
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { onSwipe(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { onSwipe(-1); return true; }
        return super.onKeyDown(code, e);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pos", pos);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }
}
