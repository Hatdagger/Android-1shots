package com.ferry.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Ferry Browser: a regular phone browser (address bar on top, back / forward / home / tabs /
 * menu along the bottom, as many tabs as you like) with an ad and tracker blocker.
 * Downloads never start right away: each one opens the Queue download form, which asks
 * everything up front, and the queue saves one file at a time.
 */
public class MainActivity extends Activity {

    static final String HOME = "https://www.google.com";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
    private static final int[] TEXT_SIZES = {85, 100, 115, 130, 150};
    private static final int BG = 0xFF202124, BAR = 0xFF2B2C30, FIELD = 0xFF3C3D42, FG = 0xFFE8EAED, DIM = 0xFF9AA0A6, ACCENT = 0xFFFB8C3C;
    private static final int PICK_FILE = 41;

    static final class Tab {
        WebView web;
        int blocked;
        boolean desktop;
    }

    private static HashSet<String> adHosts;

    private final List<Tab> tabs = new ArrayList<>();
    private Tab cur;
    private SharedPreferences prefs;
    private boolean adBlock;

    private FrameLayout root, webBox;
    private LinearLayout findBar;
    private EditText address, findField;
    private TextView reloadBtn, tabsBtn, backBtn, fwdBtn, shield;
    private ProgressBar prog;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> fileCallback;

    // ---- setup ------------------------------------------------------------------------------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("browser", MODE_PRIVATE);
        adBlock = prefs.getBoolean("adblock", true);
        new Thread(() -> loadAdHosts(getApplicationContext())).start();
        new Thread(() -> DownloadQueue.pump(getApplicationContext())).start();
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BAR);
        buildUi();

        // put back the tabs from last time
        String saved = prefs.getString("tabs", "");
        if (!saved.isEmpty()) for (String u : saved.split("\n")) if (!u.isEmpty()) newTab(u, false);
        int want = prefs.getInt("tab", 0);
        String url = urlFrom(getIntent());
        if (url != null) newTab(url, true);
        else if (tabs.isEmpty()) newTab(HOME, true);
        else showTab(tabs.get(Math.max(0, Math.min(want, tabs.size() - 1))));
        if (prefs.getBoolean("firstRun", true)) {
            prefs.edit().putBoolean("firstRun", false).apply();
            askStorage(this);
        }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String url = urlFrom(i);
        if (url != null) newTab(url, true);
    }

    private static String urlFrom(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) return i.getData().toString();
        if (Intent.ACTION_WEB_SEARCH.equals(i.getAction())) {
            String q = i.getStringExtra("query");
            return q == null ? null : searchUrl(q);
        }
        return null;
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // top: shield, address, reload
        LinearLayout top = new LinearLayout(this);
        top.setBackgroundColor(BAR);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(6), dp(6), dp(6));
        shield = button("🛡", v -> shieldMenu());
        top.addView(shield, new LinearLayout.LayoutParams(dp(44), dp(44)));
        address = new EditText(this);
        address.setSingleLine(true);
        address.setTextColor(FG);
        address.setHintTextColor(DIM);
        address.setHint("Search or type a web address");
        address.setTextSize(15);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setSelectAllOnFocus(true);
        address.setPadding(dp(14), 0, dp(14), 0);
        address.setBackground(round(FIELD, dp(22)));
        address.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_GO || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                go(address.getText().toString());
                return true;
            }
            return false;
        });
        address.setOnFocusChangeListener((v, has) -> {
            if (has && cur != null && cur.web.getUrl() != null) { address.setText(cur.web.getUrl()); address.selectAll(); }
            if (!has) updateBar();
        });
        top.addView(address, new LinearLayout.LayoutParams(0, dp(44), 1));
        reloadBtn = button("⟳", v -> { if (cur == null) return; if (prog.getVisibility() == View.VISIBLE) cur.web.stopLoading(); else cur.web.reload(); });
        top.addView(reloadBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));

        prog = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        prog.setMax(100);
        prog.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        col.addView(prog, new LinearLayout.LayoutParams(-1, dp(3)));

        // find in page (hidden until asked)
        findBar = new LinearLayout(this);
        findBar.setBackgroundColor(BAR);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setPadding(dp(8), dp(4), dp(4), dp(4));
        findBar.setVisibility(View.GONE);
        findField = new EditText(this);
        findField.setSingleLine(true); findField.setTextColor(FG); findField.setHintTextColor(DIM); findField.setHint("Find in page");
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        findField.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            public void onTextChanged(CharSequence s, int a, int b2, int c) { if (cur != null) cur.web.findAllAsync(s.toString()); }
            public void afterTextChanged(android.text.Editable s) { }
        });
        findBar.addView(findField, new LinearLayout.LayoutParams(0, -2, 1));
        findBar.addView(button("▲", v -> cur.web.findNext(false)), new LinearLayout.LayoutParams(dp(44), dp(44)));
        findBar.addView(button("▼", v -> cur.web.findNext(true)), new LinearLayout.LayoutParams(dp(44), dp(44)));
        findBar.addView(button("✕", v -> closeFind()), new LinearLayout.LayoutParams(dp(44), dp(44)));
        col.addView(findBar, new LinearLayout.LayoutParams(-1, -2));

        webBox = new FrameLayout(this);
        col.addView(webBox, new LinearLayout.LayoutParams(-1, 0, 1));

        // bottom: back, forward, home, tabs, menu
        LinearLayout bottom = new LinearLayout(this);
        bottom.setBackgroundColor(BAR);
        backBtn = button("‹", v -> { if (cur != null && cur.web.canGoBack()) cur.web.goBack(); });
        backBtn.setTextSize(30);
        fwdBtn = button("›", v -> { if (cur != null && cur.web.canGoForward()) cur.web.goForward(); });
        fwdBtn.setTextSize(30);
        TextView home = button("⌂", v -> { if (cur != null) cur.web.loadUrl(homePage()); });
        home.setTextSize(24);
        tabsBtn = button("1", v -> showTabs());
        tabsBtn.setTextSize(14);
        tabsBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView more = button("⋮", this::showMenu);
        more.setTextSize(24);
        // the tab count sits in a small square, centred in its slot
        FrameLayout tabsCell = new FrameLayout(this);
        tabsCell.setOnClickListener(v -> showTabs());
        tabsBtn.setClickable(false);
        tabsCell.addView(tabsBtn, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        for (View t : new View[]{backBtn, fwdBtn, home, tabsCell, more})
            bottom.addView(t, new LinearLayout.LayoutParams(0, dp(52), 1));
        col.addView(bottom, new LinearLayout.LayoutParams(-1, -2));

        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private TextView button(String label, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(FG);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        t.setBackgroundResource(tv.resourceId);
        t.setOnClickListener(l);
        return t;
    }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---- tabs -------------------------------------------------------------------------------

    private Tab newTab(String url, boolean show) {
        Tab t = new Tab();
        t.web = makeWebView(t);
        tabs.add(t);
        webBox.addView(t.web, new FrameLayout.LayoutParams(-1, -1));
        t.web.setVisibility(View.GONE);
        if (url != null) t.web.loadUrl(url);
        if (show || cur == null) showTab(t);
        updateTabCount();
        return t;
    }

    private void showTab(Tab t) {
        cur = t;
        for (Tab x : tabs) x.web.setVisibility(x == t ? View.VISIBLE : View.GONE);
        t.web.requestFocus();
        updateBar();
        updateTabCount();
    }

    private void closeTab(Tab t) {
        int i = tabs.indexOf(t);
        tabs.remove(t);
        webBox.removeView(t.web);
        t.web.destroy();
        if (tabs.isEmpty()) { newTab(homePage(), true); return; }
        if (t == cur) showTab(tabs.get(Math.max(0, Math.min(i, tabs.size() - 1))));
        updateTabCount();
    }

    private void updateTabCount() { tabsBtn.setText(tabs.size() > 99 ? ":D" : String.valueOf(tabs.size())); tabsBtn.setBackground(tabBox()); }

    private GradientDrawable tabBox() {
        GradientDrawable g = new GradientDrawable();
        g.setStroke(dp(2), FG);
        g.setCornerRadius(dp(5));
        g.setColor(Color.TRANSPARENT);
        return g;
    }

    private void showTabs() {
        final AlertDialog[] dlg = new AlertDialog[1];
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        for (final Tab t : tabs) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(4), dp(10));
            row.setBackground(round(t == cur ? 0xFF45464C : FIELD, dp(10)));
            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(titleOf(t.web));
            title.setTextColor(FG); title.setSingleLine(true); title.setEllipsize(TextUtils.TruncateAt.END);
            TextView url = new TextView(this);
            url.setText(t.web.getUrl() != null ? t.web.getUrl() : "");
            url.setTextColor(DIM); url.setTextSize(12); url.setSingleLine(true); url.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(title); text.addView(url);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            TextView x = button("✕", v -> { closeTab(t); dlg[0].dismiss(); if (tabs.size() > 1) showTabs(); });
            row.addView(x, new LinearLayout.LayoutParams(dp(44), dp(44)));
            row.setOnClickListener(v -> { showTab(t); dlg[0].dismiss(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            list.addView(row, lp);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        dlg[0] = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tabs.size() + (tabs.size() == 1 ? " tab" : " tabs"))
                .setView(sv)
                .setPositiveButton("New tab", (a, w) -> { newTab(homePage(), true); })
                .setNeutralButton("Close all", (a, w) -> {
                    for (Tab t : new ArrayList<>(tabs)) { webBox.removeView(t.web); t.web.destroy(); }
                    tabs.clear(); cur = null; newTab(homePage(), true);
                })
                .create();
        dlg[0].show();
    }

    // ---- web views --------------------------------------------------------------------------

    private WebView makeWebView(final Tab t) {
        final WebView w = new WebView(this);
        w.setBackgroundColor(Color.WHITE);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);   // pop-ups land in onCreateWindow -> new tab
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setTextZoom(prefs.getInt("textZoom", 100));
        // look like a normal phone browser to sites (no "wv" marker)
        s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")").replaceAll("Version/[0-9.]+ ", ""));
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, !prefs.getBoolean("block3p", true));

        w.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, Bitmap f) {
                t.blocked = 0;
                if (t == cur) { updateBar(); setLoading(true); }
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (t == cur) { updateBar(); setLoading(false); }
                remember(v);
                saveTabs();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String to = r.getUrl().toString();
                if (r.isForMainFrame() && hijack(v, r)) {
                    blockedRedirect(t, to);
                    return true;
                }
                return otherApp(to);
            }
            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return otherApp(url); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (adBlock && isAd(r.getUrl())) {
                    t.blocked++;
                    if (t == cur) runOnUiThread(MainActivity.this::updateShield);
                    return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
                return null;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                if (t != cur) return;
                prog.setProgress(p);
                setLoading(p < 100);
            }
            @Override public void onReceivedTitle(WebView v, String title) { if (t == cur && !address.hasFocus()) updateBar(); }
            @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean user, Message msg) {
                // window.open and target=_blank always get their own tab, so the page you're on stays put.
                // Ones you tapped open in front; ones a script opened on its own wait in the background.
                Tab nt = newTab(null, user);
                if (!user) Toast.makeText(MainActivity.this, "A pop-up opened in a background tab", Toast.LENGTH_SHORT).show();
                ((WebView.WebViewTransport) msg.obj).setWebView(nt.web);
                msg.sendToTarget();
                return true;
            }
            @Override public void onCloseWindow(WebView v) { if (tabs.contains(t)) closeTab(t); }
            @Override public void onShowCustomView(View view, CustomViewCallback cb) { enterFullscreen(view, cb); }
            @Override public void onHideCustomView() { exitFullscreen(); }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(p.createIntent(), PICK_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, android.webkit.GeolocationPermissions.Callback cb) {
                cb.invoke(origin, false, false);
            }
        });
        w.setDownloadListener((url, ua, disposition, mime, length) -> queueDownload(url, ua, disposition, mime, length));
        w.setOnLongClickListener(v -> {
            WebView.HitTestResult h = w.getHitTestResult();
            int type = h.getType();
            if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) { linkMenu(h.getExtra(), null); return true; }
            if (type == WebView.HitTestResult.IMAGE_TYPE) { linkMenu(null, h.getExtra()); return true; }
            if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                Message m = new android.os.Handler(getMainLooper()).obtainMessage();
                w.requestFocusNodeHref(m);
                linkMenu(m.getData().getString("url"), h.getExtra());
                return true;
            }
            return false;
        });
        return w;
    }

    /**
     * Ad scripts send the whole tab to another site without you tapping anything. A main-page
     * load to a different site with no tap behind it is stopped. Server redirects (sign-in
     * pages, link shorteners) still go through, unless they lead to a known ad host.
     */
    private boolean hijack(WebView v, WebResourceRequest r) {
        Uri to = r.getUrl();
        String scheme = to.getScheme() == null ? "" : to.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return false;   // app links: otherApp() decides
        if (adBlock && isAd(to)) return true;            // never navigate the tab to an ad network
        if (r.hasGesture() || r.isRedirect()) return false;
        String from = v.getUrl();
        if (from == null || !from.startsWith("http")) return false;   // first page of a new tab
        return !sameSite(Uri.parse(from).getHost(), to.getHost());
    }

    /** Same site = same registrable domain (news.example.co.uk and www.example.co.uk match). */
    static boolean sameSite(String a, String b) {
        if (a == null || b == null) return false;
        return site(a).equals(site(b));
    }

    static String site(String host) {
        String[] p = host.toLowerCase(Locale.ROOT).split("\\.");
        if (p.length <= 2) return host.toLowerCase(Locale.ROOT);
        String last = p[p.length - 1], second = p[p.length - 2];
        // country domains like co.uk, com.au, ne.jp keep three parts
        int keep = last.length() == 2 && second.length() <= 3 ? 3 : 2;
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, p.length - keep); i < p.length; i++) { if (b.length() > 0) b.append('.'); b.append(p[i]); }
        return b.toString();
    }

    private void blockedRedirect(Tab t, final String to) {
        t.blocked++;
        if (t != cur) return;
        updateShield();
        String host = Uri.parse(to).getHost();
        android.widget.Toast.makeText(this, "Stopped this page from sending you to " + (host != null ? host : "another site"),
                Toast.LENGTH_SHORT).show();
    }

    /** Links like mailto:, tel:, intent: and market: go to the app that handles them. */
    private boolean otherApp(String url) {
        if (url == null) return false;
        String l = url.toLowerCase(Locale.ROOT);
        if (l.startsWith("http://") || l.startsWith("https://") || l.startsWith("about:") || l.startsWith("data:")
                || l.startsWith("blob:") || l.startsWith("javascript:") || l.startsWith("file:")) return false;
        try {
            Intent i = l.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.setComponent(null);
            i.setSelector(null);
            if (getPackageManager().resolveActivity(i, 0) != null) { startActivity(i); return true; }
            String fallback = i.getStringExtra("browser_fallback_url");
            if (fallback != null && cur != null) { cur.web.loadUrl(fallback); return true; }
        } catch (Exception ignored) { }
        Toast.makeText(this, "No app on this device opens that link", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void setLoading(boolean loading) {
        prog.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        reloadBtn.setText(loading ? "✕" : "⟳");
    }

    private void updateBar() {
        if (cur == null) return;
        String url = cur.web.getUrl();
        if (!address.hasFocus()) address.setText(url == null ? "" : pretty(url));
        backBtn.setAlpha(cur.web.canGoBack() ? 1f : 0.35f);
        fwdBtn.setAlpha(cur.web.canGoForward() ? 1f : 0.35f);
        updateShield();
    }

    private void updateShield() {
        if (cur == null) return;
        shield.setText(adBlock ? (cur.blocked > 0 ? (cur.blocked > 99 ? "99+" : String.valueOf(cur.blocked)) : "🛡") : "🛡");
        shield.setTextSize(adBlock && cur.blocked > 0 ? 13 : 20);
        shield.setTextColor(adBlock ? ACCENT : DIM);
        shield.setAlpha(adBlock ? 1f : 0.5f);
    }

    /** Address bar text when not editing: drop https:// and www. like other phone browsers. */
    private static String pretty(String u) {
        String s = u;
        if (s.startsWith("https://")) s = s.substring(8);
        if (s.startsWith("www.")) s = s.substring(4);
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String titleOf(WebView w) {
        String t = w.getTitle();
        return t != null && !t.isEmpty() ? t : w.getUrl() != null ? w.getUrl() : "New tab";
    }

    private void go(String text) {
        String t = text.trim();
        if (t.isEmpty() || cur == null) return;
        String url;
        if (t.matches("(?i)^[a-z][a-z0-9+.-]*://.*") || t.startsWith("about:")) url = t;
        else if (!t.contains(" ") && (t.contains(".") || t.startsWith("localhost")) ) url = (t.matches("^[0-9.:]+(/.*)?$") || t.startsWith("localhost") ? "http://" : "https://") + t;
        else url = searchUrl(t);
        cur.web.loadUrl(url);
        address.clearFocus();
        hideKeyboard();
        cur.web.requestFocus();
    }

    static String searchUrl(String q) { return "https://www.google.com/search?q=" + Uri.encode(q.trim()); }

    private String homePage() { return prefs.getString("home", HOME); }

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(address.getWindowToken(), 0);
    }

    // ---- fullscreen video -------------------------------------------------------------------

    private void enterFullscreen(View v, WebChromeClient.CustomViewCallback cb) {
        if (customView != null) { cb.onCustomViewHidden(); return; }
        customView = v;
        customCallback = cb;
        v.setBackgroundColor(Color.BLACK);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR);
    }

    private void exitFullscreen() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
        getWindow().getDecorView().setSystemUiVisibility(0);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    // ---- menus ------------------------------------------------------------------------------

    private void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        final List<Runnable> acts = new ArrayList<>();
        int left = DownloadQueue.pending(this);
        add(m, acts, "New tab", () -> { newTab(homePage(), true); address.requestFocus(); showKeyboard(); });
        add(m, acts, "Downloads" + (left > 0 ? " (" + left + " left)" : ""), () -> startActivity(new Intent(this, QueueActivity.class)));
        add(m, acts, "Bookmarks", this::showBookmarks);
        add(m, acts, "Add bookmark", this::bookmarkPage);
        add(m, acts, "History", this::showHistory);
        add(m, acts, "Find in page", this::openFind);
        add(m, acts, "Share page", this::sharePage);
        add(m, acts, (cur != null && cur.desktop ? "✓ " : "") + "Desktop site", this::toggleDesktop);
        add(m, acts, "Text size", this::pickTextSize);
        add(m, acts, "Settings", this::showSettings);
        m.setOnMenuItemClickListener(it -> { acts.get(it.getItemId()).run(); return true; });
        m.show();
    }

    private static void add(PopupMenu m, List<Runnable> acts, String title, Runnable r) {
        m.getMenu().add(0, acts.size(), acts.size(), title);
        acts.add(r);
    }

    private void showKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        address.postDelayed(() -> { if (im != null) im.showSoftInput(address, 0); }, 150);
    }

    private void shieldMenu() {
        if (cur == null) return;
        String host = cur.web.getUrl() != null ? Uri.parse(cur.web.getUrl()).getHost() : null;
        String msg = adBlock
                ? cur.blocked + (cur.blocked == 1 ? " ad or tracker" : " ads and trackers") + " blocked on this page."
                : "The ad and tracker blocker is off.";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(host != null ? host : "Blocker")
                .setMessage(msg)
                .setPositiveButton(adBlock ? "Turn off" : "Turn on", (a, w) -> {
                    adBlock = !adBlock;
                    prefs.edit().putBoolean("adblock", adBlock).apply();
                    updateShield();
                    cur.web.reload();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void linkMenu(final String href, final String img) {
        List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (href != null) {
            names.add("Open in new tab"); acts.add(() -> newTab(href, true));
            names.add("Open in background tab"); acts.add(() -> { newTab(href, false); Toast.makeText(this, "Opened in the background", Toast.LENGTH_SHORT).show(); });
            names.add("Download link"); acts.add(() -> queueDownload(href, cur.web.getSettings().getUserAgentString(), null, null, -1));
            names.add("Copy link address"); acts.add(() -> copy(href));
            names.add("Share link"); acts.add(() -> share(href));
        }
        if (img != null && img.startsWith("http")) {
            names.add("Open image in new tab"); acts.add(() -> newTab(img, true));
            names.add("Download image"); acts.add(() -> queueDownload(img, cur.web.getSettings().getUserAgentString(), null, null, -1));
            names.add("Copy image address"); acts.add(() -> copy(img));
        }
        if (names.isEmpty()) return;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(href != null ? href : img)
                .setItems(names.toArray(new String[0]), (a, i) -> acts.get(i).run())
                .show();
    }

    private void copy(String t) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("link", t));
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
    }

    private void share(String t) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Share"));
    }

    private void sharePage() { if (cur != null && cur.web.getUrl() != null) share(cur.web.getUrl()); }

    private void openFind() {
        findBar.setVisibility(View.VISIBLE);
        findField.setText("");
        findField.requestFocus();
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.showSoftInput(findField, 0);
    }

    private void closeFind() {
        findBar.setVisibility(View.GONE);
        if (cur != null) cur.web.clearMatches();
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(findField.getWindowToken(), 0);
    }

    private void toggleDesktop() {
        if (cur == null) return;
        cur.desktop = !cur.desktop;
        WebSettings s = cur.web.getSettings();
        if (cur.desktop) s.setUserAgentString(DESKTOP_UA);
        else { s.setUserAgentString(null); s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")").replaceAll("Version/[0-9.]+ ", "")); }
        cur.web.reload();
    }

    private void pickTextSize() {
        String[] names = {"Small", "Normal", "Large", "Larger", "Largest"};
        int z = prefs.getInt("textZoom", 100), sel = 1;
        for (int i = 0; i < TEXT_SIZES.length; i++) if (TEXT_SIZES[i] == z) sel = i;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Text size")
                .setSingleChoiceItems(names, sel, (d, i) -> {
                    prefs.edit().putInt("textZoom", TEXT_SIZES[i]).apply();
                    for (Tab t : tabs) t.web.getSettings().setTextZoom(TEXT_SIZES[i]);
                    d.dismiss();
                })
                .show();
    }

    private void showSettings() {
        final boolean block3p = prefs.getBoolean("block3p", true);
        String[] items = {
                "Home page: " + homePage(),
                "Ad and tracker blocker: " + (adBlock ? "On" : "Off"),
                "Block third-party cookies: " + (block3p ? "On" : "Off"),
                "Send downloads to PC: " + (PcLink.paired(this) ? PcLink.name(this) : "not set up"),
                "Make Ferry the default browser",
                "Clear history",
                "Delete cookies and site data",
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Settings")
                .setItems(items, (d, i) -> {
                    switch (i) {
                        case 0: editHome(); break;
                        case 1: adBlock = !adBlock; prefs.edit().putBoolean("adblock", adBlock).apply(); updateShield(); if (cur != null) cur.web.reload(); showSettings(); break;
                        case 2:
                            prefs.edit().putBoolean("block3p", !block3p).apply();
                            for (Tab t : tabs) CookieManager.getInstance().setAcceptThirdPartyCookies(t.web, block3p);
                            showSettings();
                            break;
                        case 3: pcSettings(); break;
                        case 4: openDefaultBrowserSettings(); break;
                        case 5: prefs.edit().remove("history").apply(); Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show(); break;
                        case 6:
                            CookieManager.getInstance().removeAllCookies(null);
                            android.webkit.WebStorage.getInstance().deleteAllData();
                            for (Tab t : tabs) t.web.clearCache(true);
                            Toast.makeText(this, "Cookies and site data deleted", Toast.LENGTH_SHORT).show();
                            break;
                    }
                })
                .show();
    }

    private void pcSettings() {
        if (!PcLink.paired(this)) { PcLink.setup(this, null); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Send downloads to PC")
                .setMessage("Paired with " + PcLink.name(this) + ". When you download, pick \"My PC\" and the PC saves the file, "
                        + "one at a time, while Ferry Dock is running there.")
                .setPositiveButton("Pair another PC", (d, w) -> PcLink.setup(this, null))
                .setNeutralButton("Unpair", (d, w) -> { PcLink.forget(this); Toast.makeText(this, "Unpaired", Toast.LENGTH_SHORT).show(); })
                .setNegativeButton("Close", null)
                .show();
    }

    private void editHome() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setText(homePage());
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Home page")
                .setView(e)
                .setPositiveButton("Save", (d, w) -> {
                    String u = e.getText().toString().trim();
                    if (u.isEmpty()) u = HOME;
                    if (!u.contains("://")) u = "https://" + u;
                    prefs.edit().putString("home", u).apply();
                })
                .setNeutralButton("Use this page", (d, w) -> { if (cur != null && cur.web.getUrl() != null) prefs.edit().putString("home", cur.web.getUrl()).apply(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openDefaultBrowserSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.app.role.RoleManager rm = getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                    if (rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) { Toast.makeText(this, "Ferry is already the default browser", Toast.LENGTH_SHORT).show(); return; }
                    startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER), 42);
                    return;
                }
            }
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (Exception e) {
            startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
        }
    }

    // ---- bookmarks and history (one "title<TAB>url" per line) --------------------------------

    private List<String[]> lines(String key) {
        List<String[]> out = new ArrayList<>();
        String s = prefs.getString(key, "");
        if (!s.isEmpty()) for (String l : s.split("\n")) { String[] q = l.split("\t", 2); if (q.length == 2) out.add(q); }
        return out;
    }

    private void putLines(String key, List<String[]> l) {
        StringBuilder b = new StringBuilder();
        for (String[] q : l) { if (b.length() > 0) b.append('\n'); b.append(q[0]).append('\t').append(q[1]); }
        prefs.edit().putString(key, b.toString()).apply();
    }

    private static String clean(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' '); }

    private void bookmarkPage() {
        if (cur == null || cur.web.getUrl() == null) return;
        List<String[]> l = lines("bookmarks");
        for (String[] q : l) if (q[1].equals(cur.web.getUrl())) { Toast.makeText(this, "Already bookmarked", Toast.LENGTH_SHORT).show(); return; }
        l.add(new String[]{clean(titleOf(cur.web)), cur.web.getUrl()});
        putLines("bookmarks", l);
        Toast.makeText(this, "Bookmarked", Toast.LENGTH_SHORT).show();
    }

    private void showBookmarks() {
        final List<String[]> l = lines("bookmarks");
        if (l.isEmpty()) { Toast.makeText(this, "No bookmarks yet. Use Add bookmark in the menu.", Toast.LENGTH_LONG).show(); return; }
        String[] names = new String[l.size()];
        for (int i = 0; i < l.size(); i++) names[i] = l.get(i)[0];
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Bookmarks  (hold one to remove it)")
                .setItems(names, (a, i) -> cur.web.loadUrl(l.get(i)[1]))
                .create();
        d.getListView().setOnItemLongClickListener((p, v, i, id) -> {
            l.remove(i);
            putLines("bookmarks", l);
            d.dismiss();
            Toast.makeText(this, "Bookmark removed", Toast.LENGTH_SHORT).show();
            return true;
        });
        d.show();
    }

    private void remember(WebView v) {
        String url = v.getUrl();
        if (url == null || !url.startsWith("http")) return;
        List<String[]> h = lines("history");
        if (!h.isEmpty() && h.get(0)[1].equals(url)) h.remove(0);
        h.add(0, new String[]{clean(titleOf(v)), url});
        while (h.size() > 300) h.remove(h.size() - 1);
        putLines("history", h);
    }

    private void showHistory() {
        final List<String[]> h = lines("history");
        if (h.isEmpty()) { Toast.makeText(this, "No history yet", Toast.LENGTH_SHORT).show(); return; }
        String[] names = new String[h.size()];
        for (int i = 0; i < h.size(); i++) names[i] = h.get(i)[0] + "\n" + pretty(h.get(i)[1]);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("History")
                .setItems(names, (a, i) -> cur.web.loadUrl(h.get(i)[1]))
                .setNeutralButton("Clear history", (a, w) -> prefs.edit().remove("history").apply())
                .show();
    }

    private void saveTabs() {
        StringBuilder b = new StringBuilder();
        for (Tab t : tabs) {
            String u = t.web.getUrl();
            if (u != null && u.startsWith("http")) { if (b.length() > 0) b.append('\n'); b.append(u); }
        }
        prefs.edit().putString("tabs", b.toString()).putInt("tab", Math.max(0, tabs.indexOf(cur))).apply();
    }

    // ---- downloads go to the queue ----------------------------------------------------------

    private void queueDownload(String url, String ua, String disposition, String mime, long length) {
        if (url == null) return;
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, "This site makes the file inside the page, so it can't be queued", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, QueueShareActivity.class)
                .putExtra("url", url)
                .putExtra("ua", ua)
                .putExtra("cookie", CookieManager.getInstance().getCookie(url))
                .putExtra("size", length);
        if (cur != null && cur.web.getUrl() != null && cur.web.getUrl().startsWith("http")) i.putExtra("referer", cur.web.getUrl());
        if (disposition != null || mime != null) {
            i.putExtra("name", DownloadQueue.cleanName(android.webkit.URLUtil.guessFileName(url, disposition, mime)));
            i.putExtra("mime", mime);
        }
        startActivity(i);
    }

    /** Old Android needs storage permission to save into Download, and the full view of it lets "skip if taken" see every file. */
    static void askStorage(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        List<String> want = new ArrayList<>();
        for (String p : new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.READ_EXTERNAL_STORAGE})
            if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) want.add(p);
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            want.add("android.permission.POST_NOTIFICATIONS");
        if (!want.isEmpty()) a.requestPermissions(want.toArray(new String[0]), 7);
    }

    // ---- ad blocker -------------------------------------------------------------------------

    static synchronized void loadAdHosts(Context c) {
        if (adHosts != null) return;
        HashSet<String> h = new HashSet<>(120000);
        for (String file : new String[]{"adhosts.txt", "popups.txt"}) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(file)))) {
                String l;
                while ((l = r.readLine()) != null) { l = l.trim().toLowerCase(Locale.ROOT); if (!l.isEmpty() && !l.startsWith("#")) h.add(l); }
            } catch (Exception ignored) { }
        }
        adHosts = h;
    }

    /** Blocks a request when its host, or any parent domain of it, is on the list. */
    static boolean isAd(Uri u) {
        HashSet<String> set = adHosts;
        String host = u.getHost();
        if (host == null || set == null) return false;
        host = host.toLowerCase(Locale.ROOT);
        while (true) {
            if (set.contains(host)) return true;
            int dot = host.indexOf('.');
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false;
            host = host.substring(dot + 1);
        }
    }

    // ---- system -----------------------------------------------------------------------------

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCallback = null;
        }
    }

    @Override public void onBackPressed() {
        if (customView != null) { exitFullscreen(); return; }
        if (findBar.getVisibility() == View.VISIBLE) { closeFind(); return; }
        if (address.hasFocus()) { address.clearFocus(); hideKeyboard(); if (cur != null) cur.web.requestFocus(); return; }
        if (cur != null && cur.web.canGoBack()) { cur.web.goBack(); return; }
        if (tabs.size() > 1) { closeTab(cur); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() {
        saveTabs();
        CookieManager.getInstance().flush();
        for (Tab t : tabs) t.web.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        for (Tab t : tabs) t.web.onResume();
    }

    @Override protected void onDestroy() {
        for (Tab t : tabs) t.web.destroy();
        super.onDestroy();
    }
}
