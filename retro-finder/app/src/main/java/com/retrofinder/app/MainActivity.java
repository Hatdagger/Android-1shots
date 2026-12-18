package com.retrofinder.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * GameStop's own site in a WebView, with the Retro Finder script added to every page.
 * The finder has to run inside gamestop.com: its stock lookups are same-site calls that use the site's cookies.
 * Links the finder opens in a new tab ("Open on GameStop") show in a second view on top, so the finder keeps its list.
 */
public class MainActivity extends Activity {
    private static final String HOME = "https://www.gamestop.com/";
    private static final int BG = Color.rgb(0x14, 0x18, 0x1e);

    private FrameLayout root;
    private WebView web;
    private ProgressBar progress;
    private LinearLayout popupBox;
    private WebView popup;
    private String finderJs;
    private boolean openFinderOnLoad = true;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        finderJs = buildFinderJs();

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        web = newWebView();
        web.setWebViewClient(new MainClient());
        web.setWebChromeClient(new Chrome());
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.rgb(0xff, 0x5a, 0x6e)));
        root.addView(progress, new FrameLayout.LayoutParams(-1, dp(4), Gravity.TOP));
        setContentView(root);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        if (saved != null) {
            web.restoreState(saved);
            openFinderOnLoad = false;
        }
        if (web.getUrl() == null) web.loadUrl(HOME);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView newWebView() {
        WebView v = new WebView(this);
        v.setBackgroundColor(BG);
        WebSettings s = v.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);   // the finder saves ZIP, radius and filters in localStorage
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        // Look like regular Chrome rather than an app's WebView, which some shop sites treat as a bot.
        String ua = s.getUserAgentString().replace("; wv)", ")").replace("Version/4.0 ", "");
        s.setUserAgentString(ua);
        return v;
    }

    private String buildFinderJs() {
        String grid = readAsset("zipgrid.txt").trim();
        return "window.__GRF_ZIPGRID = \"" + grid + "\";\n" + readAsset("app.js");
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isGameStop(Uri u) {
        if (u == null || u.getHost() == null) return false;
        String s = u.getScheme();
        if (!"https".equals(s) && !"http".equals(s)) return false;
        String h = u.getHost().toLowerCase();
        return h.equals("gamestop.com") || h.endsWith(".gamestop.com");
    }

    /** Phone numbers, directions and any other site open in the phone's own apps. */
    private boolean openOutside(Uri u) {
        String s = u.getScheme();
        if (s == null || "about".equals(s) || "javascript".equals(s) || "data".equals(s) || "blob".equals(s)) return false;
        try {
            Intent i;
            if ("intent".equals(s)) {
                i = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
            } else {
                i = new Intent(Intent.ACTION_VIEW, u);
            }
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
        return true;
    }

    private void injectFinder(final WebView v) {
        if (finderJs.isEmpty()) return;
        v.evaluateJavascript(finderJs, ignored -> {
            if (openFinderOnLoad && v == web) {
                openFinderOnLoad = false;
                v.evaluateJavascript("window.__GRF && !window.__GRF.isOpen() && window.__GRF.open();", null);
            }
        });
    }

    private class MainClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            if (!r.isForMainFrame()) return false;
            Uri u = r.getUrl();
            if (isGameStop(u)) return false;
            return openOutside(u);
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            if (isGameStop(Uri.parse(url))) injectFinder(v);
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView v, int p) {
            progress.setProgress(p);
            progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
        }

        @Override
        public boolean onCreateWindow(WebView v, boolean dialog, boolean userGesture, Message resultMsg) {
            openPopup();
            WebView.WebViewTransport t = (WebView.WebViewTransport) resultMsg.obj;
            t.setWebView(popup);
            resultMsg.sendToTarget();
            return true;
        }
    }

    // ------------------------------------------------------------ "new tab" view on top of the finder

    private void openPopup() {
        closePopup();
        popupBox = new LinearLayout(this);
        popupBox.setOrientation(LinearLayout.VERTICAL);
        popupBox.setBackgroundColor(BG);
        popupBox.setClickable(true);

        TextView bar = new TextView(this);
        bar.setText("✕   Back to Retro Finder");
        bar.setTextColor(Color.WHITE);
        bar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), 0, dp(16), 0);
        bar.setBackgroundColor(Color.rgb(0xc8, 0x10, 0x2e));
        bar.setOnClickListener(x -> closePopup());
        popupBox.addView(bar, new LinearLayout.LayoutParams(-1, dp(48)));

        popup = newWebView();
        CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
        popup.setWebChromeClient(new WebChromeClient());
        popup.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return false;
                Uri u = r.getUrl();
                if (isGameStop(u)) return false;
                boolean handled = openOutside(u);
                // A directions or other outside link opened straight into this view: nothing left to show here.
                if (handled && v.copyBackForwardList().getSize() == 0) closePopup();
                return handled;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap favicon) {
                Uri u = Uri.parse(url);
                if (u.getScheme() != null && u.getScheme().startsWith("http") && !isGameStop(u)) {
                    v.stopLoading();
                    openOutside(u);
                    if (!v.canGoBack()) closePopup();
                }
            }
        });
        popupBox.addView(popup, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(popupBox, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closePopup() {
        if (popupBox == null) return;
        final WebView p = popup;
        root.removeView(popupBox);
        popupBox = null;
        popup = null;
        if (p != null) root.post(p::destroy);
    }

    // ------------------------------------------------------------ Back: store sheet, then finder, then the site

    @Override
    public void onBackPressed() {
        if (popup != null) {
            if (popup.canGoBack()) popup.goBack();
            else closePopup();
            return;
        }
        web.evaluateJavascript("!!(window.__GRF && window.__GRF.back())", value -> {
            if ("true".equals(value)) return;
            if (web.canGoBack()) web.goBack();
            else finish();
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onDestroy() {
        closePopup();
        if (web != null) {
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
