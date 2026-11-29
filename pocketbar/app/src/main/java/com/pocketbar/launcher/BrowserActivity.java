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
 * Left stick moves the mouse · D-pad jumps to the nearest link that way · A clicks ·
 * Y address bar · B back (closes at the first page) · L1/R1 page back/forward ·
 * right stick scrolls · Select bookmark this page · Start reload.
 */
public class BrowserActivity extends Activity {

    public static final String HOME = "https://www.google.com";
    private WebView web;
    private TextView bar;
    private ProgressBar prog;
    private OskView osk;
    private SharedPreferences prefs;
    private CursorView cursor;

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
        FrameLayout webBox = new FrameLayout(this);
        webBox.addView(web, new FrameLayout.LayoutParams(-1, -1));
        cursor = new CursorView(this);
        webBox.addView(cursor, new FrameLayout.LayoutParams(-1, -1));
        col.addView(webBox, new LinearLayout.LayoutParams(-1, 0, 1));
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
                case KeyEvent.KEYCODE_DPAD_UP: snap(0, -1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: snap(0, 1); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT: snap(-1, 0); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: snap(1, 0); return true;
                case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: click(); return true;
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_SELECT:
                case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                    return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // ---- mouse cursor ------------------------------------------------------------------

    private float lx, ly, rx, ry;        // stick positions
    private int hatX, hatY;
    private boolean looping;

    private final Runnable loop = new Runnable() {
        @Override public void run() {
            float dp = getResources().getDisplayMetrics().density;
            boolean any = false;
            if (Math.abs(lx) > 0.15f || Math.abs(ly) > 0.15f) {
                any = true;
                float sp = 22 * dp;  // full tilt speed per frame; gentle tilts move slowly for precision
                float mx = Math.signum(lx) * lx * lx * sp, my = Math.signum(ly) * ly * ly * sp;
                float nx = cursor.x + mx, ny = cursor.y + my;
                // pushing past an edge scrolls the page
                int sx = 0, sy = 0;
                if (nx < 0) { sx = (int) nx; nx = 0; } else if (nx > cursor.getWidth() - 1) { sx = (int) (nx - cursor.getWidth()); nx = cursor.getWidth() - 1; }
                if (ny < 0) { sy = (int) ny; ny = 0; } else if (ny > cursor.getHeight() - 1) { sy = (int) (ny - cursor.getHeight()); ny = cursor.getHeight() - 1; }
                if (sx != 0 || sy != 0) web.scrollBy(sx * 2, sy * 2);
                cursor.moveTo(nx, ny);
            }
            if (Math.abs(rx) > 0.2f || Math.abs(ry) > 0.2f) {
                any = true;
                web.scrollBy((int) (rx * 40), (int) (ry * 40));
            }
            if (any) web.postDelayed(this, 16); else looping = false;
        }
    };

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && !osk.isOpen()) {
            lx = e.getAxisValue(MotionEvent.AXIS_X); ly = e.getAxisValue(MotionEvent.AXIS_Y);
            rx = e.getAxisValue(MotionEvent.AXIS_Z); ry = e.getAxisValue(MotionEvent.AXIS_RZ);
            // a D-pad that reports as hat axes
            int hx = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), hy = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
            if (hx != hatX || hy != hatY) {
                if (hx != 0 && hx != hatX) snap(hx, 0);
                else if (hy != 0 && hy != hatY) snap(0, hy);
                hatX = hx; hatY = hy;
            }
            if (!looping) { looping = true; web.post(loop); }
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /** A taps the page where the cursor is, like a finger. */
    private void click() {
        long t = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cursor.x, cursor.y, 0);
        MotionEvent up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, cursor.x, cursor.y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN); up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        web.dispatchTouchEvent(down); web.dispatchTouchEvent(up);
        down.recycle(); up.recycle();
        cursor.pulse();
    }

    private static final String LINKS_JS = "(function(){var r=[],W=window.innerWidth,H=window.innerHeight;"
            + "var els=document.querySelectorAll('a[href],button,input,select,textarea,summary,[onclick],[role=button],[role=link],[role=tab],[tabindex]');"
            + "for(var i=0;i<els.length&&r.length<600;i++){var b=els[i].getBoundingClientRect();"
            + "if(b.width<3||b.height<3||b.bottom<0||b.top>H||b.right<0||b.left>W)continue;"
            + "var st=getComputedStyle(els[i]);if(st.visibility=='hidden'||st.display=='none'||st.opacity=='0')continue;"
            + "r.push([b.left,b.top,b.width,b.height]);}return JSON.stringify({w:W,r:r});})()";

    /** Jump the cursor to the closest link in the pressed direction; scroll if there's none. */
    private void snap(int dx, int dy) {
        web.evaluateJavascript(LINKS_JS, json -> {
            float bestScore = Float.MAX_VALUE, bx = 0, by = 0;
            try {
                Object v = new org.json.JSONTokener(json).nextValue();
                org.json.JSONObject o = new org.json.JSONObject(String.valueOf(v));
                float scale = web.getWidth() / (float) Math.max(1, o.getDouble("w"));
                org.json.JSONArray r = o.getJSONArray("r");
                for (int i = 0; i < r.length(); i++) {
                    org.json.JSONArray q = r.getJSONArray(i);
                    float l = (float) q.getDouble(0) * scale, t = (float) q.getDouble(1) * scale;
                    float w = (float) q.getDouble(2) * scale, h = (float) q.getDouble(3) * scale;
                    // nearest point of the link's box to the cursor, and its centre
                    float px = Math.max(l, Math.min(cursor.x, l + w)), py = Math.max(t, Math.min(cursor.y, t + h));
                    float cx = l + w / 2, cy = t + h / 2;
                    float along = (cx - cursor.x) * dx + (cy - cursor.y) * dy;   // how far in the pressed direction
                    if (along <= 4) continue;                                     // behind or level with us
                    float side = dx != 0 ? Math.abs(py - cursor.y) : Math.abs(px - cursor.x);
                    float score = along + side * 2.5f;                            // prefer links straight ahead
                    if (score < bestScore) { bestScore = score; bx = cx; by = cy; }
                }
            } catch (Exception ignored) { }
            if (bestScore < Float.MAX_VALUE) cursor.moveTo(bx, by);
            else web.scrollBy(dx * web.getWidth() / 3, dy * web.getHeight() / 3);   // nothing that way: scroll
        });
    }

    /** Draws the arrow pointer over the page. Touches pass straight through to the page. */
    static class CursorView extends android.view.View {
        float x = -1, y = -1;
        private float pulse;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path arrow = new android.graphics.Path();
        CursorView(android.content.Context c) { super(c); }

        void moveTo(float nx, float ny) { x = nx; y = ny; invalidate(); }
        void pulse() { pulse = 1; invalidate(); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (x < 0) { x = w / 2f; y = h / 2f; } }
        @Override public boolean onTouchEvent(MotionEvent e) { return false; }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float d = getResources().getDisplayMetrics().density, s = 22 * d;
            if (pulse > 0) {
                p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(3 * d);
                p.setColor(Color.argb((int) (200 * pulse), 28, 61, 140));
                c.drawCircle(x, y, (1.4f - pulse) * 30 * d, p);
                pulse -= 0.12f; postInvalidateOnAnimation();
            }
            arrow.reset();
            arrow.moveTo(x, y); arrow.lineTo(x, y + s); arrow.lineTo(x + s * 0.28f, y + s * 0.74f);
            arrow.lineTo(x + s * 0.48f, y + s * 1.12f); arrow.lineTo(x + s * 0.62f, y + s * 1.04f);
            arrow.lineTo(x + s * 0.43f, y + s * 0.67f); arrow.lineTo(x + s * 0.76f, y + s * 0.67f); arrow.close();
            p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(Color.WHITE); c.drawPath(arrow, p);
            p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(1.6f * d); p.setColor(Color.BLACK); c.drawPath(arrow, p);
        }
    }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
