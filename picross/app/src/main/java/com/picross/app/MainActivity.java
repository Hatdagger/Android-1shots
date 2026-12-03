package com.picross.app;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * Full-screen shell that runs the game page bundled in assets/index.html. Works offline.
 * Progress is kept in the page's localStorage.
 */
public class MainActivity extends Activity {
    private WebView web;

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        web.setBackgroundColor(0xFF1D2228);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);   // saves the puzzle in progress
        s.setDatabaseEnabled(true);
        if (Build.VERSION.SDK_INT < 19) // Android 4.1-4.3 need a path for localStorage to survive restarts
            s.setDatabasePath(getDir("webstore", MODE_PRIVATE).getPath());
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        hideBars();
    }

    private void hideBars() {
        View d = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 19)
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        else
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE); // dims the buttons on 4.1-4.3
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) hideBars();
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        hideBars();
    }
}
