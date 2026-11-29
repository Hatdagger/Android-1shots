package com.pocketbar.launcher;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Simple browser. Touch works as normal; on the buttons:
 * Y address bar · B back (closes at the first page) · L1/R1 page back/forward ·
 * D-pad up/down or right stick scroll · Select bookmark this page · Start reload.
 */
public class BrowserActivity extends Activity {

    public static final String HOME = "https://www.google.com";
    private WebView web;
    private TextView bar;
    private ProgressBar prog;
    private OskView osk;
    private SharedPreferences prefs;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("pocketbar", MODE_PRIVATE);
        FrameLayout root = new FrameLayout(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        bar = new TextView(this);
        bar.setTextColor(Color.WHITE); bar.setBackgroundColor(0xFF1C3D8C); bar.setTextSize(15);
        bar.setPadding(24, 14, 24, 14); bar.setSingleLine(true);
        bar.setOnClickListener(v -> openAddress());
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        prog = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        prog.setMax(100);
        col.addView(prog, new LinearLayout.LayoutParams(-1, 6));
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, Bitmap f) { bar.setText(url); }
            @Override public void onPageFinished(WebView v, String url) { bar.setText((v.getTitle() != null ? v.getTitle() + "  —  " : "") + url); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) { prog.setProgress(p); prog.setVisibility(p >= 100 ? android.view.View.INVISIBLE : android.view.View.VISIBLE); }
        });
        col.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(col);
        osk = new OskView(this);
        root.addView(osk, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);

        String url = getIntent().getStringExtra("url");
        if ("ASK".equals(url)) { web.loadUrl(HOME); openAddress(); }
        else web.loadUrl(url != null ? url : HOME);
    }

    private void openAddress() {
        osk.open("Web address or search", "", false, new OskView.Listener() {
            @Override public void onDone(String t) { go(t); }
            @Override public void onCancel() { }
        });
    }

    private void go(String t) {
        t = t.trim();
        if (t.isEmpty()) return;
        if (!t.contains(" ") && t.contains(".")) { if (!t.startsWith("http")) t = "https://" + t; web.loadUrl(t); }
        else web.loadUrl("https://www.google.com/search?q=" + android.net.Uri.encode(t));
    }

    private void bookmark() {
        String list = prefs.getString("bookmarks", "");
        String line = (web.getTitle() != null ? web.getTitle() : web.getUrl()).replace("\t", " ") + "\t" + web.getUrl();
        prefs.edit().putString("bookmarks", list.isEmpty() ? line : list + "\n" + line).apply();
        Toast.makeText(this, "Bookmarked — it's in the Internet list", Toast.LENGTH_SHORT).show();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (osk.isOpen()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) return osk.key(e.getKeyCode(), e);
            if (e.getAction() == KeyEvent.ACTION_UP) return osk.keyUp(e.getKeyCode());
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_Y: openAddress(); return true;
                case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK:
                    if (web.canGoBack()) web.goBack(); else finish(); return true;
                case KeyEvent.KEYCODE_BUTTON_L1: if (web.canGoBack()) web.goBack(); return true;
                case KeyEvent.KEYCODE_BUTTON_R1: if (web.canGoForward()) web.goForward(); return true;
                case KeyEvent.KEYCODE_BUTTON_SELECT: bookmark(); return true;
                case KeyEvent.KEYCODE_BUTTON_START: web.reload(); return true;
                case KeyEvent.KEYCODE_DPAD_UP: web.scrollBy(0, -web.getHeight() / 5); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: web.scrollBy(0, web.getHeight() / 5); return true;
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_SELECT:
                case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // right stick scrolls the page
    private final Runnable scroller = new Runnable() {
        @Override public void run() {
            if (Math.abs(sx) > 0.2f || Math.abs(sy) > 0.2f) {
                web.scrollBy((int) (sx * 40), (int) (sy * 40));
                web.postDelayed(this, 16);
            } else scrolling = false;
        }
    };
    private float sx, sy; private boolean scrolling;

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && !osk.isOpen()) {
            sx = e.getAxisValue(MotionEvent.AXIS_Z); sy = e.getAxisValue(MotionEvent.AXIS_RZ);
            if (!scrolling && (Math.abs(sx) > 0.2f || Math.abs(sy) > 0.2f)) { scrolling = true; web.post(scroller); }
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
