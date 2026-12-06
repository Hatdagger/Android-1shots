package com.longbox.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/** Shows one comic. When it's finished, carries on into the next comic in the same folder. */
public class ReaderActivity extends Activity implements ReadView.Listener {

    static final String EXTRA_PATH = "path";

    private final Handler main = new Handler(Looper.getMainLooper());
    private Store store;

    private FrameLayout stage;
    private LinearLayout loading;
    private TextView loadingText;
    private LinearLayout topBar, bottomBar;
    private TextView title, pageLabel;
    private SeekBar slider;
    private TextView modeLtr, modeRtl, modeStrip, fitButton;
    private boolean menuShown;

    private File file;
    private Book book;
    private int[][] sizes;
    private ReadView view;
    private int mode;
    private int loadToken;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        File f = resolve(getIntent());
        if (f == null) {
            showError("Couldn't open this file.");
            return;
        }
        open(f);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        File f = resolve(intent);
        if (f != null) open(f);
    }

    @Override protected void onPause() {
        super.onPause();
        saveProgress(false);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loadToken++;
        if (view != null) view.release();
        if (book != null) book.close();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !menuShown) immersive(true);
    }

    // ------------------------------------------------------------------ which file

    private File resolve(Intent in) {
        String path = in.getStringExtra(EXTRA_PATH);
        if (path != null) return new File(path);
        Uri uri = in.getData();
        if (uri == null) return null;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) return new File(uri.getPath());

        // A real path lets us find the next comic in the folder.
        File real = realFile(uri);
        if (real != null) return real;

        // Otherwise read a private copy (no "next comic" in that case).
        try {
            String name = "comic.cbz";
            try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
            }
            File dir = new File(getCacheDir(), "incoming");
            Util.deleteTree(dir);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File out = new File(dir, name.replace('/', '_'));
            try (InputStream is = getContentResolver().openInputStream(uri);
                 OutputStream os = new FileOutputStream(out)) {
                if (is == null) return null;
                Util.copy(is, os);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private File realFile(Uri uri) {
        try {
            if (DocumentsContract.isDocumentUri(this, uri)
                    && "com.android.externalstorage.documents".equals(uri.getAuthority())) {
                String id = DocumentsContract.getDocumentId(uri);
                int colon = id.indexOf(':');
                if (colon > 0) {
                    String vol = id.substring(0, colon), rel = id.substring(colon + 1);
                    File f = "primary".equalsIgnoreCase(vol)
                            ? new File(Environment.getExternalStorageDirectory(), rel)
                            : new File("/storage/" + vol, rel);
                    if (f.canRead()) return f;
                }
            }
        } catch (Exception ignored) {}
        // Many file managers put the real path inside the address.
        String p = uri.getPath();
        if (p != null) {
            int at = p.indexOf("/storage/");
            if (at < 0) at = p.indexOf("/sdcard/");
            if (at >= 0) {
                File f = new File(p.substring(at));
                if (f.canRead()) return f;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ loading

    private void open(final File f) {
        final int token = ++loadToken;
        if (view != null) { view.release(); stage.removeView(view); view = null; }
        if (book != null) { book.close(); book = null; }
        file = f;
        title.setText(Util.baseName(f.getName()));
        setMenu(false);
        loading.setVisibility(View.VISIBLE);
        loading.getChildAt(0).setVisibility(View.VISIBLE);
        loadingText.setText("Opening " + Util.baseName(f.getName()) + "…");
        store.addRecent(f.getAbsolutePath());

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final Book b = Book.open(ReaderActivity.this, f, new Book.Progress() {
                        @Override public void onProgress(final int done, final int total) {
                            if (done % 4 != 0 && done != total) return;
                            main.post(new Runnable() {
                                @Override public void run() {
                                    if (token == loadToken)
                                        loadingText.setText("Unpacking… " + (100 * done / Math.max(1, total)) + "%");
                                }
                            });
                        }
                    });
                    if (b.count() == 0) {
                        b.close();
                        fail(token, "No pictures were found inside this file.");
                        return;
                    }
                    final int[][] s = new int[b.count()][];
                    for (int i = 0; i < s.length; i++) s[i] = b.size(i);
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (token != loadToken || isFinishing()) { b.close(); return; }
                            book = b;
                            sizes = s;
                            loading.setVisibility(View.GONE);
                            mode = chooseMode();
                            int start = store.page(f.getAbsolutePath());
                            if (start >= b.count() - 1 && store.finished(f.getAbsolutePath())) start = 0;
                            showView(start);
                        }
                    });
                } catch (Throwable t) {
                    String why = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    fail(token, "Couldn't open this comic.\n\n" + why);
                }
            }
        }, "open-comic").start();
    }

    private void fail(final int token, final String msg) {
        main.post(new Runnable() {
            @Override public void run() { if (token == loadToken) showError(msg); }
        });
    }

    private void showError(String msg) {
        loading.setVisibility(View.VISIBLE);
        loadingText.setText(msg);
        loading.getChildAt(0).setVisibility(View.GONE);
        setMenu(true);
    }

    /** Reading direction: your choice for this comic, then the comic's own info, then the folder, then a guess. */
    private int chooseMode() {
        String path = file.getAbsolutePath();
        int m = store.mode(path);
        if (m != Store.MODE_AUTO) return m;
        if (book.webtoon) return Store.MODE_STRIP;
        if (book.manga) return Store.MODE_RTL;
        File dir = file.getParentFile();
        if (dir != null) {
            m = store.mode("dir:" + dir.getAbsolutePath());
            if (m != Store.MODE_AUTO) return m;
        }
        // Long-strip pictures are much taller than they are wide.
        float[] ratio = new float[sizes.length];
        for (int i = 0; i < sizes.length; i++) ratio[i] = sizes[i][1] / (float) sizes[i][0];
        Arrays.sort(ratio);
        if (ratio[ratio.length / 2] > 2.2f) return Store.MODE_STRIP;
        return Store.MODE_LTR;
    }

    private void showView(int start) {
        if (view != null) { view.release(); stage.removeView(view); }
        File next = Util.nextComic(file);
        String nextName = next == null ? null : next.getName();
        if (mode == Store.MODE_STRIP) {
            view = new StripView(this, book, sizes, nextName, this, start);
        } else {
            view = new PageView(this, book, sizes, nextName, this, mode == Store.MODE_RTL, store.fitWidth(), start);
        }
        stage.addView(view, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.requestFocus();
        slider.setMax(Math.max(0, book.count() - 1));
        // RTL comics: slider runs right to left too.
        slider.setLayoutDirection(mode == Store.MODE_RTL ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        onPage(Math.min(start, book.count() - 1));
        if (view instanceof PageView) ((PageView) view).goTo(start);
        updateModeButtons();
    }

    private void setMode(int m) {
        if (book == null) return;
        int at = view == null ? 0 : view.page();
        mode = m;
        store.mode(file.getAbsolutePath(), m);
        File dir = file.getParentFile();
        if (dir != null) store.mode("dir:" + dir.getAbsolutePath(), m);
        showView(at);
    }

    private void saveProgress(boolean finished) {
        if (book == null || view == null || file == null) return;
        int p = view.page();
        store.progress(file.getAbsolutePath(), p, book.count(), finished || p >= book.count() - 1);
    }

    // ------------------------------------------------------------------ ReadView.Listener

    @Override public void onMenu() { setMenu(!menuShown); }

    @Override public void onPage(int page) {
        if (book == null) return;
        pageLabel.setText((page + 1) + " / " + book.count());
        if (slider.getProgress() != page) slider.setProgress(page);
        if (page >= book.count() - 1) saveProgress(true);
    }

    @Override public void onNext() {
        // Runs after the current touch is finished, since the reading view gets replaced.
        main.post(new Runnable() {
            @Override public void run() { openNext(); }
        });
    }

    private void openNext() {
        if (book == null) return;
        File next = Util.nextComic(file);
        if (next == null) return;
        saveProgress(true);
        store.progress(file.getAbsolutePath(), book.count() - 1, book.count(), true);
        open(next);
    }

    // ------------------------------------------------------------------ keys (volume, D-pad, controller)

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (view == null) return super.onKeyDown(code, e);
        boolean rtl = mode == Store.MODE_RTL;
        Boolean fwd = null;
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_R2:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                fwd = true; break;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_L2:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_DPAD_UP:
                fwd = false; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                fwd = !rtl; break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                fwd = rtl; break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_START:
                onMenu();
                return true;
        }
        if (fwd == null) return super.onKeyDown(code, e);
        if (view instanceof PageView) ((PageView) view).keyDown(fwd);
        else if (fwd) view.forward(); else view.back();
        return true;
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) return view != null;
        return super.onKeyUp(code, e);
    }

    // ------------------------------------------------------------------ screen

    private void buildUi() {
        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);

        loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(Util.dp(32), 0, Util.dp(32), 0);
        ProgressBar spin = new ProgressBar(this);
        loading.addView(spin);
        loadingText = new TextView(this);
        loadingText.setTextColor(0xFFDDDDDD);
        loadingText.setTextSize(16);
        loadingText.setGravity(Gravity.CENTER);
        loadingText.setPadding(0, Util.dp(16), 0, 0);
        loading.addView(loadingText);
        stage.addView(loading, new FrameLayout.LayoutParams(-1, -1));

        // top bar
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xE015131A);
        topBar.setPadding(Util.dp(4), Util.dp(28), Util.dp(16), Util.dp(8));
        TextView backBtn = barText("‹", 30);
        backBtn.setPadding(Util.dp(12), 0, Util.dp(16), Util.dp(4));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        topBar.addView(backBtn);
        title = barText("", 17);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topBar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        pageLabel = barText("", 15);
        pageLabel.setTextColor(0xFFFFB300);
        topBar.addView(pageLabel);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        stage.addView(topBar, tp);

        // bottom bar
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(0xE015131A);
        bottomBar.setPadding(Util.dp(12), Util.dp(8), Util.dp(12), Util.dp(24));
        slider = new SeekBar(this);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && view != null) view.goTo(p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        bottomBar.addView(slider, new LinearLayout.LayoutParams(-1, Util.dp(40)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Util.dp(6), 0, 0);
        modeLtr = chip("Left → right");
        modeRtl = chip("Right ← left (manga)");
        modeStrip = chip("↓ Long strip");
        fitButton = chip("");
        modeLtr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Store.MODE_LTR); }
        });
        modeRtl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Store.MODE_RTL); }
        });
        modeStrip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Store.MODE_STRIP); }
        });
        fitButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                store.fitWidth(!store.fitWidth());
                if (view instanceof PageView) ((PageView) view).setFitWidth(store.fitWidth());
                updateModeButtons();
            }
        });
        row.addView(modeLtr);
        row.addView(modeRtl);
        row.addView(modeStrip);
        row.addView(fitButton);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(row);
        bottomBar.addView(hs);
        stage.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        setContentView(stage);
        setMenu(false);
    }

    private TextView barText(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        return t;
    }

    private TextView chip(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        t.setTextColor(Color.WHITE);
        t.setPadding(Util.dp(14), Util.dp(9), Util.dp(14), Util.dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Util.dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private void styleChip(TextView t, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Util.dp(18));
        g.setColor(on ? 0xFFFFB300 : 0xFF2A2733);
        t.setBackground(g);
        t.setTextColor(on ? Color.BLACK : Color.WHITE);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private void updateModeButtons() {
        styleChip(modeLtr, mode == Store.MODE_LTR);
        styleChip(modeRtl, mode == Store.MODE_RTL);
        styleChip(modeStrip, mode == Store.MODE_STRIP);
        fitButton.setVisibility(mode == Store.MODE_STRIP ? View.GONE : View.VISIBLE);
        fitButton.setText(store.fitWidth() ? "Fit: width" : "Fit: screen");
        styleChip(fitButton, false);
    }

    private void setMenu(boolean show) {
        menuShown = show;
        topBar.setVisibility(show ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(show && book != null ? View.VISIBLE : View.GONE);
        immersive(!show);
    }

    @SuppressWarnings("deprecation")
    private void immersive(boolean on) {
        View d = getWindow().getDecorView();
        if (on) {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }
}
