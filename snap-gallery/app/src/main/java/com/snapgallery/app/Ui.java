package com.snapgallery.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Small shared helpers: sizes, buttons, permissions and the delete / trash requests. */
final class Ui {

    static final int BG = 0xFF111418, BAR = 0xFF1A1F26, CELL = 0xFF222831,
            TEXT = 0xFFFFFFFF, DIM = 0xFFAAB4C0, ACCENT = 0xFF4FC3F7, RED = 0xFFEF5350;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** A flat tappable word in a bar, e.g. "Delete". */
    static TextView button(Context c, String s, int color) {
        TextView t = text(c, s, 17, color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        int p = dp(c, 14);
        t.setPadding(p, dp(c, 12), p, dp(c, 12));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(c, 8));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    static LinearLayout bar(Context c) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(BAR);
        bar.setPadding(dp(c, 4), dp(c, 2), dp(c, 4), dp(c, 2));
        bar.setMinimumHeight(dp(c, 56));
        return bar;
    }

    static LinearLayout.LayoutParams grow() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
    }

    // ---------------- permissions ----------------

    static String[] wanted() {
        if (Build.VERSION.SDK_INT >= 34) return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    /** True when the app may see every photo. */
    static boolean full(Context c) {
        String p = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    /** True when the person only allowed some photos (Android 14+). */
    static boolean partial(Context c) {
        return !full(c) && Build.VERSION.SDK_INT >= 34
                && c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                == PackageManager.PERMISSION_GRANTED;
    }

    static void openAppSettings(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName())));
        } catch (Exception ignored) { }
    }

    // ---------------- deleting ----------------

    static final int REQ_TRASH = 50, REQ_RESTORE = 51, REQ_DELETE = 52;

    /** True when "Media management" is on, so Android won't show its own "Allow?" box. */
    static boolean quiet(Context c) {
        return Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(c);
    }

    /**
     * Moves to Trash (REQ_TRASH), takes back out (REQ_RESTORE) or deletes for good (REQ_DELETE).
     * The answer comes back in the activity's onActivityResult with the same request code.
     * askFirst: show our own "are you sure?" even when Android will also ask.
     */
    static void change(Activity a, int req, List<Media.Item> items, boolean askFirst) {
        change(a, req, items, askFirst, null);
    }

    /** Same, with our own wording for the "are you sure?" box (used for whole albums). */
    static void change(Activity a, int req, List<Media.Item> items, boolean askFirst, String question) {
        if (items.isEmpty()) return;
        Runnable go = () -> {
            try {
                List<Uri> uris = Media.uris(items);
                PendingIntent pi;
                if (req == REQ_TRASH) pi = MediaStore.createTrashRequest(a.getContentResolver(), uris, true);
                else if (req == REQ_RESTORE) pi = MediaStore.createTrashRequest(a.getContentResolver(), uris, false);
                else pi = MediaStore.createDeleteRequest(a.getContentResolver(), uris);
                a.startIntentSenderForResult(pi.getIntentSender(), req, null, 0, 0, 0);
            } catch (Exception e) {
                Toast.makeText(a, "Couldn't do that: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        };
        // Restoring is harmless, so it never asks. Otherwise ask when Android won't (or when asked to).
        if (req == REQ_RESTORE || (!askFirst && !quiet(a))) { go.run(); return; }

        String what = Media.count(items);
        String msg = question != null ? question : req == REQ_TRASH
                ? "Move " + what + " to Trash?\n\nYou can bring them back from Trash for 30 days."
                : "Delete " + what + " for good?\n\nThis can't be undone.";
        new AlertDialog.Builder(a)
                .setMessage(msg)
                .setPositiveButton(req == REQ_TRASH ? "Move to Trash" : "Delete", (d, w) -> go.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private Ui() { }
}
