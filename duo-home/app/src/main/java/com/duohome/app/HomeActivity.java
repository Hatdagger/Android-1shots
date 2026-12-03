package com.duohome.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;

/**
 * The home screen. It does three things: opens AIM, opens the photo browser and opens the camera.
 * Holding the clock opens a small menu (Android settings, change home app, updates).
 */
public class HomeActivity extends Activity {

    /** The AIM apps this can open, best first: the main AIM for Android app, then AIM Lite. */
    private static final String[] AIM_PACKAGES = {"com.hatdagger.aim_for_android", "com.hatdagger.aimlite"};

    private static final int BG = 0xFF101828;
    private static final int AIM_YELLOW = 0xFFFFC629;
    private static final int PHOTO_BLUE = 0xFF2E90FA;
    private static final int CAMERA_GREEN = 0xFF12B76A;

    private TextView clock, date, battery, hint;
    private ImageView aimIcon;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) showBattery(i);
            else showTime();
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(wide ? 6 : 14), dp(16), dp(14));

        // top: clock and date on the left, battery on the right
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout when = new LinearLayout(this);
        when.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        when.setGravity(wide ? Gravity.BOTTOM : Gravity.START);
        clock = text(wide ? 34 : 52, 0xFFFFFFFF, false);
        date = text(16, 0xFFB8C0CC, false);
        if (wide) date.setPadding(dp(12), 0, 0, dp(5));
        when.addView(clock);
        when.addView(date);
        when.setLongClickable(true);
        when.setOnLongClickListener(v -> { showMenu(); return true; });

        battery = text(16, 0xFFB8C0CC, false);
        top.addView(when, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        top.addView(battery);
        root.addView(top);

        // the three buttons
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        aimIcon = new ImageView(this);
        View aim = tile("AIM", AIM_YELLOW, 0xFF101828, aimIcon);
        aim.setOnClickListener(v -> openAim());

        ImageView photoIcon = new ImageView(this);
        photoIcon.setImageDrawable(new PictureIcon());
        View photos = tile("Photos", PHOTO_BLUE, 0xFFFFFFFF, photoIcon);
        photos.setOnClickListener(v -> startActivity(new Intent(this, GalleryActivity.class)));

        ImageView cameraIcon = new ImageView(this);
        cameraIcon.setImageDrawable(new CameraIcon());
        View camera = tile("Camera", CAMERA_GREEN, 0xFFFFFFFF, cameraIcon);
        camera.setOnClickListener(v -> openCamera());

        View[] all = {aim, photos, camera};
        for (int n = 0; n < all.length; n++) {
            LinearLayout.LayoutParams lp = wide
                    ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
            if (n > 0) { if (wide) lp.leftMargin = dp(12); else lp.topMargin = dp(12); }
            tiles.addView(all[n], lp);
        }

        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        tp.topMargin = dp(wide ? 8 : 16);
        root.addView(tiles, tp);

        // shown only until this is the device's home screen
        hint = text(15, 0xFFB8C0CC, false);
        hint.setText("Tap here to make this the home screen");
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(8), dp(12), dp(8), 0);
        hint.setOnClickListener(v -> chooseHome());
        root.addView(hint);

        setContentView(root);
        aim.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        Intent sticky = registerReceiver(tick, f);
        if (sticky != null) showBattery(sticky);
        showTime();
        hint.setVisibility(isHome() ? View.GONE : View.VISIBLE);

        // show the AIM app's own icon when it's installed
        Drawable icon = null;
        String pkg = aimPackage();
        if (pkg != null) {
            try { icon = getPackageManager().getApplicationIcon(pkg); } catch (Exception ignored) { }
        }
        aimIcon.setImageDrawable(icon != null ? icon : new BubbleIcon());
    }

    @Override protected void onPause() {
        super.onPause();
        try { unregisterReceiver(tick); } catch (Exception ignored) { }
    }

    /** Back does nothing here: this is the home screen. */
    @Override public void onBackPressed() { }

    // ---------------------------------------------------------------- the two functions

    private String aimPackage() {
        PackageManager pm = getPackageManager();
        for (String p : AIM_PACKAGES) {
            if (pm.getLaunchIntentForPackage(p) != null) return p;
        }
        return null;
    }

    private void openAim() {
        String pkg = aimPackage();
        if (pkg == null) {
            Toast.makeText(this, "AIM isn't installed on this device yet", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't open AIM", Toast.LENGTH_LONG).show();
        }
    }

    /** Opens the device's own camera app. Pictures taken there show up in Photos. */
    private void openCamera() {
        Intent i = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!open(i)) Toast.makeText(this, "No camera app found on this device", Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------------- hidden menu

    private void showMenu() {
        String[] items = {"Android settings", "Change home screen app", "Check for updates"};
        new AlertDialog.Builder(this)
                .setTitle("Duo Home 1." + Updater.currentVersion(this))
                .setItems(items, (d, which) -> {
                    if (which == 0) open(new Intent(Settings.ACTION_SETTINGS));
                    else if (which == 1) chooseHome();
                    else checkForUpdates();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void chooseHome() {
        if (!open(new Intent(Settings.ACTION_HOME_SETTINGS))) open(new Intent(Settings.ACTION_SETTINGS));
    }

    private boolean open(Intent i) {
        try { startActivity(i); return true; } catch (Exception e) { return false; }
    }

    private boolean isHome() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo r = getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    private void checkForUpdates() {
        Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show();
        Updater.check(this, (message, install) -> {
            if (isFinishing()) return;
            if (install == null) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); return; }
            new AlertDialog.Builder(this)
                    .setMessage(message)
                    .setPositiveButton("Update", (d, w) -> {
                        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                            Toast.makeText(this, "Allow Duo Home to install updates, then check again", Toast.LENGTH_LONG).show();
                            open(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                        } else install.run();
                    })
                    .setNegativeButton("Not now", null)
                    .show();
        });
    }

    // ---------------------------------------------------------------- clock and battery

    private void showTime() {
        Date now = new Date();
        clock.setText(android.text.format.DateFormat.getTimeFormat(this).format(now));
        date.setText(DateFormat.getDateInstance(DateFormat.FULL).format(now));
    }

    private void showBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level < 0 || scale <= 0) { battery.setText(""); return; }
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
        battery.setText((charging ? "⚡ " : "") + (level * 100 / scale) + "%");
    }

    // ---------------------------------------------------------------- drawing helpers

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** One big rounded button with a picture and a label. Works with touch, a trackball or a D-pad. */
    private View tile(String label, int color, int textColor, ImageView icon) {
        // side by side: picture above the name. Stacked three-high: picture beside the name, so it fits small screens.
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(28));
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(true);

        int size = dp(72);
        t.addView(icon, new LinearLayout.LayoutParams(size, size));
        TextView name = text(30, textColor, true);
        name.setText(label);
        if (wide) name.setPadding(0, dp(8), 0, 0); else name.setPadding(dp(16), 0, 0, 0);
        name.setGravity(Gravity.CENTER);
        t.addView(name);

        t.setOnFocusChangeListener((v, has) -> bg.setStroke(has && !v.isInTouchMode() ? dp(4) : 0, 0xFFFFFFFF));
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) v.setAlpha(0.75f);
            else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) v.setAlpha(1f);
            return false;
        });
        return t;
    }

    /** A simple photo symbol: a sun over two hills. */
    private static final class PictureIcon extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            p.setColor(0xFFFFFFFF);
            c.drawCircle(w * 0.70f, h * 0.28f, w * 0.10f, p);
            Path hills = new Path();
            hills.moveTo(w * 0.06f, h * 0.84f);
            hills.lineTo(w * 0.38f, h * 0.36f);
            hills.lineTo(w * 0.60f, h * 0.68f);
            hills.lineTo(w * 0.72f, h * 0.54f);
            hills.lineTo(w * 0.94f, h * 0.84f);
            hills.close();
            c.drawPath(hills, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A simple camera: a body with a bump on top and a lens. */
    private static final class CameraIcon extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(w * 0.08f, h * 0.30f, w * 0.92f, h * 0.82f, w * 0.10f, w * 0.10f, p);
            c.drawRoundRect(w * 0.34f, h * 0.18f, w * 0.66f, h * 0.40f, w * 0.05f, w * 0.05f, p);
            p.setColor(CAMERA_GREEN);
            c.drawCircle(w * 0.50f, h * 0.56f, w * 0.17f, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(w * 0.50f, h * 0.56f, w * 0.09f, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A speech bubble, shown on the AIM button when the AIM app isn't installed. */
    private static final class BubbleIcon extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            p.setColor(0xFF101828);
            c.drawRoundRect(w * 0.10f, h * 0.18f, w * 0.90f, h * 0.70f, w * 0.14f, w * 0.14f, p);
            Path tail = new Path();
            tail.moveTo(w * 0.24f, h * 0.66f);
            tail.lineTo(w * 0.24f, h * 0.92f);
            tail.lineTo(w * 0.50f, h * 0.68f);
            tail.close();
            c.drawPath(tail, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
