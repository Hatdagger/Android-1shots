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
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Simple browser with three colored tabs (red, yellow, blue) and an ad blocker.
 * Left stick moves the mouse · D-pad jumps to the nearest link that way · A clicks ·
 * Y (triangle) shows the PSP menu: address, tabs, bookmarks, history, tools, help · B back (closes at the first page) · L1/R1 page back/forward ·
 * hold X (square) + L1/R1 switch tabs · right stick scrolls · Select bookmark · Start reload.
 */
public class BrowserActivity extends Activity implements PspBrowserMenu.Host {

    public static final String HOME = "https://www.google.com";
    private static final int[] TAB_COLORS = {0xFFD8343C, 0xFFE8B820, 0xFF2D6FD8};
    private static final String[] TAB_NAMES = {"Red", "Yellow", "Blue"};

    private final WebView[] tabs = new WebView[3];
    private final int[] blocked = new int[3];
    private int cur;
    private WebView web;                 // the tab on screen
    private FrameLayout webBox;
    private TabStrip strip;
    private TextView bar;
    private ProgressBar prog;
    private OskView osk;
    private SharedPreferences prefs;
    private CursorView cursor;
    private boolean squareHeld;
    private boolean adBlock, desktop;
    private PspBrowserMenu menu;
    private static final int[] TEXT_SIZES = {75, 100, 125, 150};
    private static java.util.HashSet<String> adHosts;

    /** PrivateBrowserActivity says yes: nothing gets saved and the bar turns dark. */
    @Override public boolean isPrivate() { return false; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("pocketbar", MODE_PRIVATE);
        adBlock = prefs.getBoolean("adblock", true);
        if (!isPrivate()) new Thread(() -> DownloadQueue.pump(getApplicationContext())).start();   // catch up on the download queue
        loadAdHosts();
        FrameLayout root = new FrameLayout(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        bar = new TextView(this);
        bar.setTextColor(Color.WHITE); bar.setTextSize(15);
        bar.setPadding(24, 14, 24, 14); bar.setSingleLine(true);
        bar.setOnClickListener(v -> openAddress());
        bar.setVisibility(android.view.View.GONE);
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        strip = new TabStrip(this);
        strip.setVisibility(android.view.View.GONE);
        col.addView(strip, new LinearLayout.LayoutParams(-1, (int) (30 * getResources().getDisplayMetrics().density)));
        prog = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        prog.setMax(100);
        col.addView(prog, new LinearLayout.LayoutParams(-1, 4));
        webBox = new FrameLayout(this);
        cursor = new CursorView(this);
        col.addView(webBox, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(col);
        menu = new PspBrowserMenu(this, this);
        root.addView(menu, new FrameLayout.LayoutParams(-1, -1));
        osk = new OskView(this);
        root.addView(osk, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);

        tabs[0] = newTab();
        showTab(0);
        String url = getIntent().getStringExtra("url");
        if ("ASK".equals(url)) { web.loadUrl(HOME); openAddress(); }
        else web.loadUrl(url != null ? url : HOME);
    }

    private WebView newTab() {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setTextZoom(prefs.getInt("textZoom", 100));
        if (isPrivate()) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE); s.setSaveFormData(false);
            s.setGeolocationEnabled(false);
        }
        w.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, Bitmap f) {
                int t = indexOf(v); if (t >= 0) blocked[t] = 0;
                if (v == web) updateBar();
            }
            @Override public void onPageFinished(WebView v, String url) { if (v == web) updateBar(); strip.invalidate(); menu.invalidate(); remember(v); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (adBlock && isAd(req.getUrl())) {
                    int t = indexOf(v); if (t >= 0) blocked[t]++;
                    return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
                return null;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                if (v != web) return;
                prog.setProgress(p); prog.setVisibility(p >= 100 ? android.view.View.INVISIBLE : android.view.View.VISIBLE);
                if (p >= 100) updateBar();
            }
        });
        w.setDownloadListener((url, ua, disposition, mime, length) -> download(url, ua, disposition, mime, length));
        // finger long press on a link or picture
        w.setOnLongClickListener(v -> {
            WebView.HitTestResult h = w.getHitTestResult();
            int t = h.getType();
            if (t == WebView.HitTestResult.SRC_ANCHOR_TYPE) { linkMenu(h.getExtra(), null); return true; }
            if (t == WebView.HitTestResult.IMAGE_TYPE) { linkMenu(null, h.getExtra()); return true; }
            if (t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                android.os.Message m = new android.os.Handler(getMainLooper()).obtainMessage();
                w.requestFocusNodeHref(m);
                String href = m.getData().getString("url");
                linkMenu(href, h.getExtra()); return true;
            }
            return false;
        });
        webBox.addView(w, 0, new FrameLayout.LayoutParams(-1, -1));
        return w;
    }

    private int indexOf(WebView v) { for (int i = 0; i < 3; i++) if (tabs[i] == v) return i; return -1; }

    private void showTab(int i) {
        if (tabs[i] == null) { tabs[i] = newTab(); tabs[i].loadUrl(HOME); }
        cur = i; web = tabs[i];
        for (WebView w : tabs) if (w != null) w.setVisibility(w == web ? android.view.View.VISIBLE : android.view.View.GONE);
        if (cursor.getParent() != null) webBox.removeView(cursor);
        webBox.addView(cursor, new FrameLayout.LayoutParams(-1, -1));
        bar.setBackgroundColor(isPrivate() ? 0xFF2A2140 : darker(TAB_COLORS[i]));
        updateBar(); strip.invalidate();
        if (menu != null) menu.peek();
    }

    private static int darker(int c) { return Color.rgb(Color.red(c) * 6 / 10, Color.green(c) * 6 / 10, Color.blue(c) * 6 / 10); }

    private void updateBar() {
        String url = web.getUrl() != null ? web.getUrl() : "";
        String title = web.getTitle();
        String ads = adBlock && blocked[cur] > 0 ? "   ·   " + blocked[cur] + " ads blocked" : "";
        bar.setText((isPrivate() ? "🕶 Private  ·  " : "") + (title != null && !title.isEmpty() && !title.equals(url) ? title + "  —  " : "") + url + ads);
    }

    private void switchTab(int d) { showTab((cur + d + 3) % 3); Sounds.tick(); }

    // ---- ad blocker ------------------------------------------------------------------

    private void loadAdHosts() {
        if (adHosts != null) return;
        java.util.HashSet<String> h = new java.util.HashSet<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("adhosts.txt")))) {
            String l;
            while ((l = r.readLine()) != null) { l = l.trim(); if (!l.isEmpty() && !l.startsWith("#")) h.add(l); }
        } catch (Exception ignored) { }
        adHosts = h;
    }

    /** Blocks a request when its host, or any parent domain of it, is on the list. */
    private static boolean isAd(android.net.Uri u) {
        String host = u.getHost();
        if (host == null || adHosts == null) return false;
        host = host.toLowerCase(java.util.Locale.ROOT);
        while (true) {
            if (adHosts.contains(host)) return true;
            int dot = host.indexOf('.');
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false;
            host = host.substring(dot + 1);
        }
    }

    private void openAddress() {
        osk.open("Address", web.getUrl() != null && !web.getUrl().startsWith("data:") ? web.getUrl() : "", false, new OskView.Listener() {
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
        if (isPrivate()) { Toast.makeText(this, "Bookmarks are off in private browsing", Toast.LENGTH_SHORT).show(); return; }
        String list = prefs.getString("bookmarks", "");
        String line = (web.getTitle() != null ? web.getTitle() : web.getUrl()).replace("\t", " ") + "\t" + web.getUrl();
        prefs.edit().putString("bookmarks", list.isEmpty() ? line : list + "\n" + line).apply();
        Toast.makeText(this, "Bookmarked — it's in the Internet list", Toast.LENGTH_SHORT).show();
    }

    private void addBookmark(String u) {
        String list = prefs.getString("bookmarks", "");
        String line = u.replace("\t", " ") + "\t" + u;
        prefs.edit().putString("bookmarks", list.isEmpty() ? line : list + "\n" + line).apply();
        Toast.makeText(this, "Link bookmarked", Toast.LENGTH_SHORT).show();
    }

    /** True while the system keyboard is on screen: then the buttons belong to it, not the browser. */
    private boolean keyboardUp() {
        try {
            android.view.WindowInsets in = getWindow().getDecorView().getRootWindowInsets();
            return in != null && in.isVisible(android.view.WindowInsets.Type.ime());
        } catch (Throwable t) { return false; }
    }

    @Override protected void onPause() { LockCombo.reset(); lx = ly = rx = ry = 0; super.onPause(); }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Keys.drop(e, osk != null && osk.isOpen())) return true;
        LockCombo.feed(this, e);
        if (osk.isOpen()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) return osk.key(e.getKeyCode(), e);
            if (e.getAction() == KeyEvent.ACTION_UP) return osk.keyUp(e.getKeyCode());
            return true;
        }
        if (keyboardUp()) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        if (menu.busy() && code != KeyEvent.KEYCODE_BUTTON_X) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && menu.key(code)) return true;
            if (e.getAction() == KeyEvent.ACTION_UP && (menu.listOpen() || menu.helpOpen() || menu.menuOpen())) {
                if (code != KeyEvent.KEYCODE_BUTTON_L1 && code != KeyEvent.KEYCODE_BUTTON_R1) return true;
            }
        }
        if (code == KeyEvent.KEYCODE_BUTTON_X) { squareHeld = e.getAction() == KeyEvent.ACTION_DOWN; return true; }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (code) {
                case KeyEvent.KEYCODE_BUTTON_Y: menu.toggleMenu(); return true;
                case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK:
                    if (web.canGoBack()) web.goBack(); else finish(); return true;
                case KeyEvent.KEYCODE_BUTTON_L1:
                    if (squareHeld) switchTab(-1); else if (web.canGoBack()) web.goBack(); return true;
                case KeyEvent.KEYCODE_BUTTON_R1:
                    if (squareHeld) switchTab(1); else if (web.canGoForward()) web.goForward(); return true;
                case KeyEvent.KEYCODE_BUTTON_SELECT: bookmark(); return true;
                case KeyEvent.KEYCODE_BUTTON_START: web.reload(); return true;
                case KeyEvent.KEYCODE_DPAD_UP: snap(0, -1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: snap(0, 1); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT: snap(-1, 0); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: snap(1, 0); return true;
                case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER:
                    if (e.getRepeatCount() == 0) { aHeld = true; cursor.postDelayed(aHold, 550); }
                    return true;
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            if ((code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER) && aHeld) {
                aHeld = false; cursor.removeCallbacks(aHold); click(); return true;
            }
            switch (code) {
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

    /** Red, yellow, blue: the current tab is stretched wide and shows its page title. */
    class TabStrip extends android.view.View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float anim = 0;
        TabStrip(android.content.Context c) { super(c); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float w = getWidth(), small = w * 0.12f, big = w - small * 2;
                float x = e.getX(); int i;
                float[] starts = new float[3]; float pos = 0;
                for (int k = 0; k < 3; k++) { starts[k] = pos; pos += k == cur ? big : small; }
                i = x < starts[1] ? 0 : x < starts[2] ? 1 : 2;
                if (i != cur) { showTab(i); Sounds.tick(); }
            }
            return true;
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            anim += (cur - anim) * 0.3f;
            if (Math.abs(cur - anim) > 0.01f) postInvalidateOnAnimation(); else anim = cur;
            float small = w * 0.12f, big = w - small * 2, x = 0;
            c.drawColor(0xFF101010);
            for (int k = 0; k < 3; k++) {
                float closeness = Math.max(0, 1 - Math.abs(k - anim));       // 1 for the current tab
                float tw = small + (big - small) * closeness;
                // keep the three widths adding up to the full strip
                if (k == 2) tw = w - x;
                p.setColor(TAB_COLORS[k]);
                p.setAlpha(closeness > 0.5f ? 255 : 150);
                float inset = 2 * d, top = closeness > 0.5f ? 0 : h * 0.2f;
                c.drawRoundRect(new android.graphics.RectF(x + inset, top + inset, x + tw - inset, h), 6 * d, 6 * d, p);
                p.setColor(k == 1 ? 0xFF222222 : Color.WHITE); p.setAlpha(255);
                p.setTextSize(h * 0.48f);
                String label = TAB_NAMES[k];
                if (k == cur && tabs[k] != null && tabs[k].getTitle() != null) label = tabs[k].getTitle();
                if (tabs[k] == null && k != cur) label = "+";
                CharSequence fit = android.text.TextUtils.ellipsize(label, new android.text.TextPaint(p), tw - 16 * d, android.text.TextUtils.TruncateAt.END);
                p.setTextAlign(android.graphics.Paint.Align.CENTER);
                c.drawText(fit.toString(), x + tw / 2, h * 0.68f + top / 2, p);
                x += tw;
            }
            if (cur != Math.round(anim)) postInvalidateOnAnimation();
        }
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
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && (menu.listOpen() || menu.helpOpen() || menu.menuOpen()) && !osk.isOpen()) {
            // the D-pad steers the menu while it's up; sticks keep working on the page
            int hx = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), hy = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
            if (hx != hatX || hy != hatY) {
                if (hx != 0 && hx != hatX) menu.key(hx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                else if (hy != 0 && hy != hatY) menu.key(hy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
                hatX = hx; hatY = hy;
            }
            if (menu.listOpen() || menu.helpOpen()) return true;
            hatX = hx; hatY = hy;
            lx = e.getAxisValue(MotionEvent.AXIS_X); ly = e.getAxisValue(MotionEvent.AXIS_Y);
            rx = Pads.rx(e); ry = Pads.ry(e);
            if (!looping) { looping = true; web.post(loop); }
            return true;
        }
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && !osk.isOpen() && !keyboardUp()) {
            lx = e.getAxisValue(MotionEvent.AXIS_X); ly = e.getAxisValue(MotionEvent.AXIS_Y);
            rx = Pads.rx(e); ry = Pads.ry(e);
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
    private boolean aHeld;
    /** Holding A over a link or picture opens the long-press menu instead of clicking. */
    private final Runnable aHold = () -> { aHeld = false; pointerMenu(); };

    private void pointerMenu() {
        float scale = web.getScale();
        float x = cursor.x / scale, y = cursor.y / scale;
        String js = "(function(){var e=document.elementFromPoint(" + x + "," + y + ");if(!e)return '';"
                + "var a=e.closest('a[href]'),i=e.closest('img')||(e.querySelector&&e.querySelector('img'));"
                + "return JSON.stringify({a:a?a.href:'',i:i&&i.src?i.src:''});})()";
        web.evaluateJavascript(js, r -> {
            String href = null, img = null;
            try {
                Object v = new org.json.JSONTokener(r).nextValue();
                if (v instanceof String && !((String) v).isEmpty()) {
                    org.json.JSONObject o = new org.json.JSONObject((String) v);
                    href = o.optString("a", ""); img = o.optString("i", "");
                    if (href.isEmpty()) href = null;
                    if (img.isEmpty()) img = null;
                }
            } catch (Exception ignored) { }
            if (href == null && img == null) { pageMenu(); return; }
            linkMenu(href, img);
        });
    }

    /** Long press on nothing special: page actions. */
    private void pageMenu() {
        java.util.List<String> n = new java.util.ArrayList<>(); java.util.List<Runnable> a = new java.util.ArrayList<>();
        n.add("Bookmark this page"); a.add(this::bookmark);
        n.add("Copy page address"); a.add(() -> copy(url()));
        n.add("Reload"); a.add(web::reload);
        showActions(web.getTitle() != null ? web.getTitle() : "This page", n, a);
    }

    private void linkMenu(String href, String img) {
        java.util.List<String> n = new java.util.ArrayList<>(); java.util.List<Runnable> a = new java.util.ArrayList<>();
        if (href != null) {
            n.add("Open link"); a.add(() -> web.loadUrl(href));
            n.add("Open in new tab"); a.add(() -> openInNewTab(href));
            n.add("Download link"); a.add(() -> download(href, s(web), null, null, -1));
            n.add("Copy link address"); a.add(() -> copy(href));
            if (!isPrivate()) { n.add("Bookmark link"); a.add(() -> addBookmark(href)); }
        }
        if (img != null) {
            n.add("Open image"); a.add(() -> web.loadUrl(img));
            n.add("Save image"); a.add(() -> download(img, s(web), null, null, -1));
            n.add("Copy image address"); a.add(() -> copy(img));
        }
        showActions(href != null ? href : img, n, a);
    }

    private static String s(WebView w) { return w.getSettings().getUserAgentString(); }

    private void showActions(String title, java.util.List<String> names, java.util.List<Runnable> acts) {
        Sounds.ok();
        menu.showList(title, names, null, 0, i -> { menu.closeList(); acts.get(i).run(); });
    }

    private void copy(String t) {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("link", t));
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
    }

    private void openInNewTab(String u) {
        int t = -1;
        for (int i = 1; i <= 3; i++) { int k = (cur + i) % 3; if (tabs[k] == null) { t = k; break; } }
        if (t < 0) t = (cur + 1) % 3;                      // all three in use: reuse the next one
        if (tabs[t] == null) tabs[t] = newTab();
        tabs[t].loadUrl(u);
        showTab(t);
        Toast.makeText(this, TAB_NAMES[t] + " tab", Toast.LENGTH_SHORT).show();
    }

    // ---- download queue ---------------------------------------------------------------------
    // Downloads don't start right away: everything is asked here, then the file joins the queue
    // and the queue saves one file at a time, so it can be left running unattended.

    private void download(String u, String ua, String disposition, String mime, long length) {
        if (u == null) return;
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            Toast.makeText(this, "This site's download can't be saved here", Toast.LENGTH_LONG).show();
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 23 && android.os.Build.VERSION.SDK_INT < 29 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
            Toast.makeText(this, "Allow storage, then try again", Toast.LENGTH_LONG).show();
            return;
        }
        final DownloadQueue.Item it = new DownloadQueue.Item();
        it.url = u;
        it.userAgent = ua;
        it.cookie = android.webkit.CookieManager.getInstance().getCookie(u);
        String ref = web.getUrl();
        if (ref != null && ref.startsWith("http")) it.referer = ref;
        it.mime = mime;
        it.size = length;
        it.folder = DownloadQueue.lastFolder(this);
        it.wifiOnly = DownloadQueue.lastWifi(this);
        it.keepBoth = DownloadQueue.lastKeepBoth(this);
        if (disposition != null || mime != null) {
            it.name = DownloadQueue.cleanName(android.webkit.URLUtil.guessFileName(u, disposition, mime));
            queuePrompt(it, 0);
            return;
        }
        // Picked from the link menu: ask the server for the real file name and size first
        Toast.makeText(this, "Checking the file…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String[] p = DownloadQueue.probe(u, it.userAgent, it.cookie, it.referer);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                it.name = p[0];
                if (it.mime == null) it.mime = p[1];
                try { it.size = Long.parseLong(p[2]); } catch (Exception ignored) { }
                queuePrompt(it, 0);
            });
        }).start();
    }

    /** Every question for the download, asked now, so nothing has to be answered later. */
    private void queuePrompt(DownloadQueue.Item it, int sel) {
        menu.closeMenu();
        int ahead = DownloadQueue.pending(this);
        java.util.List<String> n = PspBrowserMenu.list("Add to queue", "File name", "Save in", "If the name is taken", "Network", "Cancel");
        java.util.List<String> sub = PspBrowserMenu.list(
                ahead == 0 ? "Starts right away" : ahead + (ahead == 1 ? " download" : " downloads") + " ahead of it",
                it.name + (it.size > 0 ? "  ·  " + DownloadQueue.size(it.size) : ""),
                it.folder.isEmpty() ? "Download" : "Download/" + it.folder,
                it.keepBoth ? "Keep both (adds a number)" : "Skip this download",
                it.wifiOnly ? "Wi-Fi only (waits for Wi-Fi)" : "Any connection",
                "Don't download");
        menu.showList("Queue download", n, sub, sel, i -> {
            switch (i) {
                case 0:
                    menu.closeList();
                    java.util.List<DownloadQueue.Item> one = new java.util.ArrayList<>();
                    one.add(it);
                    DownloadQueue.send(this, one);
                    Sounds.ok();
                    Toast.makeText(this, ahead == 0 ? "Downloading " + it.name : "Queued " + it.name + " (" + ahead + " ahead)", Toast.LENGTH_LONG).show();
                    break;
                case 1:
                    menu.closeList();
                    osk.open("File name", it.name, false, new OskView.Listener() {
                        @Override public void onDone(String t) {
                            if (!t.trim().isEmpty()) it.name = DownloadQueue.cleanName(t);
                            queuePrompt(it, 1);
                        }
                        @Override public void onCancel() { queuePrompt(it, 1); }
                    });
                    break;
                case 2: pickFolder(it); break;
                case 3: it.keepBoth = !it.keepBoth; queuePrompt(it, 3); break;
                case 4: it.wifiOnly = !it.wifiOnly; queuePrompt(it, 4); break;
                default: menu.closeList(); break;
            }
        });
    }

    private void pickFolder(DownloadQueue.Item it) {
        final java.util.List<String> names = new java.util.ArrayList<>(), dirs = new java.util.ArrayList<>();
        names.add("Download"); dirs.add("");
        java.io.File[] fs = DownloadQueue.downloadDir().listFiles();
        if (fs != null) {
            java.util.Arrays.sort(fs, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            for (java.io.File f : fs) if (f.isDirectory() && !f.getName().startsWith(".")) { names.add("Download/" + f.getName()); dirs.add(f.getName()); }
        }
        if (!it.folder.isEmpty() && !dirs.contains(it.folder)) { names.add("Download/" + it.folder); dirs.add(it.folder); }
        names.add("New folder…"); dirs.add(null);
        int sel = Math.max(0, dirs.indexOf(it.folder));
        menu.showList("Save in", names, null, sel, i -> {
            if (dirs.get(i) != null) { it.folder = dirs.get(i); queuePrompt(it, 2); return; }
            menu.closeList();
            osk.open("New folder in Download", "", false, new OskView.Listener() {
                @Override public void onDone(String t) {
                    String f = DownloadQueue.cleanName(t);
                    if (!t.trim().isEmpty()) it.folder = f;
                    queuePrompt(it, 2);
                }
                @Override public void onCancel() { queuePrompt(it, 2); }
            });
        });
    }

    /** The queue itself: what's downloading, what's next, what failed. */
    private void showQueue(int sel) {
        final java.util.List<DownloadQueue.Item> items = DownloadQueue.load(this);
        android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        boolean paused = DownloadQueue.isPaused(this);
        java.util.List<String> n = new java.util.ArrayList<>(), sub = new java.util.ArrayList<>();
        n.add("Refresh"); sub.add(items.isEmpty() ? "The queue is empty" : DownloadQueue.pending(this) + " left to download");
        n.add(paused ? "Resume queue" : "Pause after this download"); sub.add(paused ? "Queue is paused" : "Queue is running");
        n.add("Clear finished"); sub.add("Removes done, failed and skipped from the list");
        int pos = 0;
        for (DownloadQueue.Item it : items) {
            String st;
            if (DownloadQueue.RUNNING.equals(it.status)) {
                long[] q = DownloadQueue.queryLong(dm, it.dmId);
                if (q != null && q[0] == android.app.DownloadManager.STATUS_PAUSED) st = "Waiting for the network";
                else if (q != null && q[3] > 0) st = "Downloading " + (q[2] * 100 / q[3]) + "%  ·  " + DownloadQueue.size(q[2]) + " of " + DownloadQueue.size(q[3]);
                else if (q != null && q[2] > 0) st = "Downloading  ·  " + DownloadQueue.size(q[2]);
                else st = "Starting";
            } else if (DownloadQueue.WAITING.equals(it.status)) {
                pos++;
                st = "#" + pos + " in line" + (it.tries > 0 ? "  ·  retrying: " + it.error : "") + (it.wifiOnly ? "  ·  Wi-Fi only" : "");
            } else if (DownloadQueue.DONE.equals(it.status)) {
                st = "Done  ·  " + it.relPath();
            } else if (DownloadQueue.SKIPPED.equals(it.status)) {
                st = "Skipped: " + it.error;
            } else {
                st = "Failed: " + it.error;
            }
            n.add(it.shownName()); sub.add(st);
        }
        menu.showList("Download queue", n, sub, sel, i -> {
            if (i == 0) { DownloadQueue.pump(this); showQueue(0); return; }
            if (i == 1) { DownloadQueue.setPaused(this, !paused); showQueue(1); return; }
            if (i == 2) { DownloadQueue.clearFinished(this); showQueue(2); return; }
            queueItemMenu(items.get(i - 3), i);
        });
    }

    private void queueItemMenu(DownloadQueue.Item it, int back) {
        java.util.List<String> n = new java.util.ArrayList<>(); java.util.List<Runnable> a = new java.util.ArrayList<>();
        boolean finished = !DownloadQueue.WAITING.equals(it.status) && !DownloadQueue.RUNNING.equals(it.status);
        if (DownloadQueue.DONE.equals(it.status)) {
            n.add("Open"); a.add(() -> {
                android.net.Uri uri = ((android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE)).getUriForDownloadedFile(it.dmId);
                if (uri == null) { Toast.makeText(this, "The file isn't there any more", Toast.LENGTH_SHORT).show(); return; }
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, it.mime != null ? it.mime : "*/*")
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (Exception e) { Toast.makeText(this, "No app opens this file", Toast.LENGTH_SHORT).show(); }
            });
        }
        if (DownloadQueue.FAILED.equals(it.status) || DownloadQueue.SKIPPED.equals(it.status)) {
            n.add("Try again"); a.add(() -> { DownloadQueue.retry(this, it.id); showQueue(back); });
        }
        if (DownloadQueue.WAITING.equals(it.status)) {
            n.add("Move up"); a.add(() -> { DownloadQueue.move(this, it.id, -1); showQueue(Math.max(3, back - 1)); });
            n.add("Move down"); a.add(() -> { DownloadQueue.move(this, it.id, 1); showQueue(back + 1); });
        }
        n.add("Copy link address"); a.add(() -> { copy(it.url); showQueue(back); });
        n.add(DownloadQueue.RUNNING.equals(it.status) ? "Cancel download" : finished ? "Remove from list" : "Take out of queue");
        a.add(() -> { DownloadQueue.remove(this, it.id); showQueue(Math.max(0, back - 1)); });
        n.add("Back"); a.add(() -> showQueue(back));
        Sounds.ok();
        menu.showList(it.shownName(), n, null, 0, i -> a.get(i).run());
    }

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

    // ---- PSP menu --------------------------------------------------------------------------

    @Override public String title() { return web.getTitle(); }
    @Override public String url() { return web.getUrl() != null ? web.getUrl() : ""; }
    @Override public int tab() { return cur; }
    @Override public int[] tabColors() { return TAB_COLORS; }
    @Override public boolean tabOpen(int i) { return tabs[i] != null; }
    @Override public void address() { menu.closeMenu(); openAddress(); }

    @Override public void icon(int which) {
        switch (which) {
            case PspBrowserMenu.I_TABS: {
                java.util.List<String> names = new java.util.ArrayList<>(), subs = new java.util.ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    names.add(TAB_NAMES[i] + " tab");
                    subs.add(tabs[i] == null ? "Empty" : tabs[i].getTitle() != null ? tabs[i].getTitle() : tabs[i].getUrl());
                }
                menu.showList("Tab list", names, subs, cur, i -> { if (i != cur) showTab(i); });
                break;
            }
            case PspBrowserMenu.I_BACK: if (web.canGoBack()) web.goBack(); break;
            case PspBrowserMenu.I_FWD: if (web.canGoForward()) web.goForward(); break;
            case PspBrowserMenu.I_RELOAD: web.reload(); break;
            case PspBrowserMenu.I_HOME: web.loadUrl(HOME); menu.closeMenu(); break;
            case PspBrowserMenu.I_BOOKMARKS: showBookmarks(); break;
            case PspBrowserMenu.I_HISTORY: showHistory(); break;
            case PspBrowserMenu.I_SEARCH:
                menu.closeMenu();
                osk.open("Search", "", false, new OskView.Listener() {
                    @Override public void onDone(String t) { if (!t.trim().isEmpty()) web.loadUrl("https://www.google.com/search?q=" + android.net.Uri.encode(t.trim())); }
                    @Override public void onCancel() { }
                });
                break;
            case PspBrowserMenu.I_TEXT: {
                int z = prefs.getInt("textZoom", 100), k = 0;
                for (int i = 0; i < TEXT_SIZES.length; i++) if (TEXT_SIZES[i] == z) k = i;
                z = TEXT_SIZES[(k + 1) % TEXT_SIZES.length];
                prefs.edit().putInt("textZoom", z).apply();
                for (WebView w : tabs) if (w != null) w.getSettings().setTextZoom(z);
                Toast.makeText(this, "Text size " + (z == 75 ? "small" : z == 100 ? "normal" : z == 125 ? "large" : "extra large"), Toast.LENGTH_SHORT).show();
                break;
            }
            case PspBrowserMenu.I_TOOLS: showTools(); break;
            case PspBrowserMenu.I_HELP: menu.showHelp(); break;
        }
    }

    private void remember(WebView v) {
        if (isPrivate() || v.getUrl() == null || !v.getUrl().startsWith("http")) return;
        String line = (v.getTitle() != null ? v.getTitle() : v.getUrl()).replace("\t", " ").replace("\n", " ") + "\t" + v.getUrl();
        java.util.List<String> h = new java.util.ArrayList<>();
        String old = prefs.getString("history", "");
        if (!old.isEmpty()) h.addAll(java.util.Arrays.asList(old.split("\n")));
        if (!h.isEmpty() && h.get(0).endsWith("\t" + v.getUrl())) h.remove(0);
        h.add(0, line);
        while (h.size() > 100) h.remove(h.size() - 1);
        prefs.edit().putString("history", String.join("\n", h)).apply();
    }

    private void showHistory() {
        java.util.List<String> names = new java.util.ArrayList<>(), urls = new java.util.ArrayList<>();
        if (isPrivate()) { menu.showList("History", names, null, 0, i -> { }); Toast.makeText(this, "History is off in private browsing", Toast.LENGTH_SHORT).show(); return; }
        String h = prefs.getString("history", "");
        if (!h.isEmpty()) {
            names.add("Clear history"); urls.add("");
            for (String l : h.split("\n")) { String[] q = l.split("\t", 2); if (q.length == 2) { names.add(q[0]); urls.add(q[1]); } }
        }
        menu.showList("History", names, urls, 1, i -> {
            if (i == 0) { prefs.edit().remove("history").apply(); Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show(); }
            else { web.loadUrl(urls.get(i)); menu.closeMenu(); }
        });
    }

    private void showBookmarks() {
        java.util.List<String> names = new java.util.ArrayList<>(), urls = new java.util.ArrayList<>();
        names.add("♥  Add this page"); urls.add("");
        String bm = prefs.getString("bookmarks", "");
        if (!bm.isEmpty()) for (String l : bm.split("\n")) { String[] q = l.split("\t", 2); if (q.length == 2) { names.add(q[0]); urls.add(q[1]); } }
        menu.showList("Bookmarks", names, urls, names.size() > 1 ? 1 : 0, i -> {
            if (i == 0) bookmark(); else { web.loadUrl(urls.get(i)); menu.closeMenu(); }
        });
    }

    private void showTools() {
        java.util.List<String> names = new java.util.ArrayList<>(), subs = new java.util.ArrayList<>();
        int left = DownloadQueue.pending(this);
        if (!isPrivate()) { names.add("Download queue"); subs.add(left == 0 ? "Nothing waiting" : left + " left to download"); }
        names.add("Ad blocker"); subs.add(adBlock ? "On" : "Off");
        names.add("Display mode"); subs.add(desktop ? "Desktop site" : "Mobile site");
        if (!isPrivate()) { names.add("Open private browsing"); subs.add("Nothing is saved"); }
        names.add("Delete cookies and cache"); subs.add("Signs you out of sites");
        menu.showList("Tools", names, subs, 0, i -> {
            String n = names.get(i);
            if (n.equals("Download queue")) { showQueue(0); return; }
            if (n.equals("Ad blocker")) {
                adBlock = !adBlock; prefs.edit().putBoolean("adblock", adBlock).apply();
                Toast.makeText(this, "Ad blocker " + (adBlock ? "on" : "off"), Toast.LENGTH_SHORT).show(); web.reload();
            } else if (n.equals("Display mode")) {
                desktop = !desktop;
                for (WebView w : tabs) if (w != null) w.getSettings().setUserAgentString(desktop
                        ? "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36" : null);
                web.reload();
            } else if (n.equals("Open private browsing")) {
                startActivity(new android.content.Intent(this, PrivateBrowserActivity.class).putExtra("url", url()));
            } else {
                android.webkit.CookieManager.getInstance().removeAllCookies(null);
                android.webkit.WebStorage.getInstance().deleteAllData();
                for (WebView w : tabs) if (w != null) w.clearCache(true);
                Toast.makeText(this, "Cookies and cache deleted", Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override protected void onDestroy() {
        for (WebView w : tabs) if (w != null) { if (isPrivate()) { w.clearCache(true); w.clearHistory(); w.clearFormData(); } w.destroy(); }
        super.onDestroy();
    }
}
