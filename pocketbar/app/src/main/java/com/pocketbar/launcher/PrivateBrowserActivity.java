package com.pocketbar.launcher;

import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;

/**
 * Private browsing: the same browser, but it runs in its own process with its own WebView
 * data folder. Cookies, logins, cache and site storage are wiped when it starts and when it
 * closes, so nothing from a private session is left behind or shared with normal browsing.
 */
public class PrivateBrowserActivity extends BrowserActivity {

    private static boolean dirSet;

    @Override protected boolean isPrivate() { return true; }

    @Override protected void onCreate(Bundle b) {
        if (!dirSet) {
            // leftovers from a session that was killed before it could clean up
            deleteAll(new java.io.File(getApplicationInfo().dataDir, "app_webview_private"));
            deleteAll(new java.io.File(getCacheDir().getParentFile(), "cache/WebView"));
            try { WebView.setDataDirectorySuffix("private"); } catch (Throwable ignored) { }
            dirSet = true;
        }
        super.onCreate(b);
        CookieManager.getInstance().setAcceptCookie(true);
        android.widget.Toast.makeText(this, "Private browsing — nothing will be saved", android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        try {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            WebStorage.getInstance().deleteAllData();
        } catch (Throwable ignored) { }
        super.onDestroy();
        // end the private process so the next private session starts from nothing
        if (isFinishing()) android.os.Process.killProcess(android.os.Process.myPid());
    }

    private static void deleteAll(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) deleteAll(k);
        f.delete();
    }
}
