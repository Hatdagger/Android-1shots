package com.rocksync.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** RockSync: browse YouTube, queue music and video, and sync it all to a Rockbox player over USB. */
public class MainActivity extends Activity implements QueueStore.Listener, WorkService.SyncListener, Updater.Listener {
    private static final int TAB_YOUTUBE = 0, TAB_QUEUE = 1, TAB_SYNC = 2, TAB_PLAYER = 3, TAB_ROCKBOX = 4, TABS = 5;
    private static final int REQ_PICK = 1, REQ_TREE = 2, REQ_EXPORT = 3;
    private static final Pattern VIDEO_ID = Pattern.compile("(?:[?&]v=|/shorts/|youtu\\.be/|/live/|/embed/)([A-Za-z0-9_-]{11})");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private QueueStore store;
    private Prefs prefs;
    private FrameLayout content;
    private final View[] pages = new View[TABS];
    private final LinearLayout[] navItems = new LinearLayout[TABS];
    private final Ui.Icon[] navIcons = new Ui.Icon[TABS];
    private final TextView[] navLabels = new TextView[TABS];
    private TextView queueBadge;
    private int tab = TAB_SYNC;
    private RockboxTab rockbox;
    private boolean resumed;

    private Device.Status status = new Device.Status();
    private boolean scanning;

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        store = QueueStore.get(this);
        prefs = new Prefs(this);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.NAV);
        getWindow().getDecorView().setBackgroundColor(Ui.BG);

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        content = new FrameLayout(this);
        root.addView(content, Ui.lp(-1, 0, 1));
        root.addView(buildNav(), Ui.lp(-1, -2));
        setContentView(root);

        pages[TAB_YOUTUBE] = buildYouTube();
        pages[TAB_QUEUE] = buildQueue();
        pages[TAB_SYNC] = buildSync();
        pages[TAB_PLAYER] = buildPlayer();
        rockbox = new RockboxTab(this, prefs, new RockboxTab.Host() {
            @Override public void askAccess() { requestAccess(status.needsAccess); }
            @Override public void pickDrive() { requestAccess(null); }
        });
        pages[TAB_ROCKBOX] = rockbox.view();
        for (View p : pages) { p.setVisibility(View.GONE); content.addView(p, new FrameLayout.LayoutParams(-1, -1)); }
        showTab(store.snapshot().isEmpty() ? TAB_YOUTUBE : TAB_SYNC);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);

        handleShare(getIntent());
        if (store.anyWaiting()) WorkService.kick(this);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleShare(i);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        store.addListener(this);
        WorkService.addSyncListener(this);
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_MEDIA_MOUNTED);
        f.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        f.addAction(Intent.ACTION_MEDIA_EJECT);
        f.addAction(Intent.ACTION_MEDIA_REMOVED);
        f.addDataScheme("file");
        registerReceiver(mediaReceiver, f);
        if (web != null && tab == TAB_YOUTUBE) web.onResume();
        onQueueChanged();
        onSyncProgress();
        scanLoop.run();
        Updater.setListener(this);
        Updater.check(this, true);
        onUpdaterChanged();
    }

    @Override protected void onPause() {
        resumed = false;
        store.removeListener(this);
        WorkService.removeSyncListener(this);
        Updater.setListener(null);
        try { unregisterReceiver(mediaReceiver); } catch (Exception ignored) { }
        main.removeCallbacks(scanLoop);
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    private final BroadcastReceiver mediaReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { scanNow(); }
    };

    private final Runnable scanLoop = new Runnable() {
        @Override public void run() {
            scanNow();
            main.removeCallbacks(this);
            if (resumed) main.postDelayed(this, 1500);
        }
    };

    private void scanNow() {
        if (scanning) return;
        scanning = true;
        io.execute(new Runnable() {
            @Override public void run() {
                final Device.Status s = Device.scan(MainActivity.this);
                main.post(new Runnable() {
                    @Override public void run() {
                        scanning = false;
                        applyStatus(s);
                    }
                });
            }
        });
    }

    private void applyStatus(Device.Status s) {
        String before = status.player == null ? null : status.player.uuid;
        String after = s.player == null ? null : s.player.uuid;
        status = s;
        if (s.player != null && s.player.screen != null) prefs.setLastPlayerScreen(s.player.screen);
        refreshSync();
        refreshQueueBanner();
        rockbox.onStatus(s);
        if (!TextUtils.equals(before, after)) {
            browseStack.clear();
            refreshPlayer();
        } else if (s.player != null) updatePlayerHeader();
    }

    @Override public void onBackPressed() {
        if (tab == TAB_YOUTUBE && web != null && web.canGoBack()) { web.goBack(); return; }
        if (tab == TAB_PLAYER && browseStack.size() > 0) { browseStack.remove(browseStack.size() - 1); loadFolder(); return; }
        if (tab == TAB_ROCKBOX && rockbox.onBack()) return;
        if (tab != TAB_SYNC) { showTab(TAB_SYNC); return; }
        super.onBackPressed();
    }

    // ---------------------------------------------------------------- bottom navigation

    private View buildNav() {
        LinearLayout nav = Ui.row(this);
        nav.setBackgroundColor(Ui.NAV);
        nav.setPadding(dp(6), dp(6), dp(6), dp(8));
        String[] names = {"YouTube", "Queue", "Sync", "Player", "Rockbox"};
        int[] icons = {Ui.IC_YOUTUBE, Ui.IC_QUEUE, Ui.IC_SYNC, Ui.IC_PLAYER, Ui.IC_ROCKBOX};
        for (int i = 0; i < TABS; i++) {
            final int t = i;
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(6), 0, dp(6));
            item.setBackground(Ui.pressable(Ui.round(0, 0, 14, this), this));
            FrameLayout iconBox = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            navIcons[i] = new Ui.Icon(this, icons[i], Ui.DIM, 24);
            iv.setImageDrawable(navIcons[i]);
            iconBox.addView(iv, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
            if (i == TAB_QUEUE) {
                queueBadge = Ui.text(this, "", 10, Ui.ACCENT_DARK);
                queueBadge.setTypeface(Ui.medium());
                queueBadge.setGravity(Gravity.CENTER);
                queueBadge.setMinWidth(dp(18));
                queueBadge.setPadding(dp(4), 0, dp(4), 0);
                queueBadge.setBackground(Ui.round(Ui.ACCENT, 0, 9, this));
                FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, dp(18), Gravity.TOP | Gravity.END);
                iconBox.addView(queueBadge, bl);
                iconBox.setPadding(dp(14), 0, dp(14), 0);
            }
            item.addView(iconBox, Ui.lp(-2, dp(26)));
            navLabels[i] = Ui.text(this, names[i], 12, Ui.DIM);
            navLabels[i].setPadding(0, dp(3), 0, 0);
            navLabels[i].setGravity(Gravity.CENTER);
            item.addView(navLabels[i]);
            item.setContentDescription(names[i]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showTab(t); }
            });
            navItems[i] = item;
            nav.addView(item, Ui.lp(0, -2, 1));
        }
        return nav;
    }

    private void showTab(int t) {
        if (tab == TAB_YOUTUBE && t != TAB_YOUTUBE && web != null) web.onPause();
        tab = t;
        for (int i = 0; i < TABS; i++) {
            pages[i].setVisibility(i == t ? View.VISIBLE : View.GONE);
            int c = i == t ? Ui.ACCENT : Ui.DIM;
            navIcons[i].setColor(c);
            navLabels[i].setTextColor(c);
            navLabels[i].setTypeface(i == t ? Ui.medium() : android.graphics.Typeface.DEFAULT);
        }
        if (t == TAB_YOUTUBE) {
            if (web != null) {
                web.onResume();
                if (web.getUrl() == null) web.loadUrl("https://m.youtube.com/");
            }
        } else hideKeyboard();
        if (t == TAB_PLAYER) refreshPlayer();
        if (t == TAB_SYNC) refreshSync();
        if (t == TAB_ROCKBOX) rockbox.onShow(); else rockbox.onHide();
    }

    // ================================================================ YouTube tab

    private WebView web;
    private EditText search;
    private LinearLayout sheet;
    private TextView sheetTitle, sheetSub;
    private Button sheetMusic, sheetVideo;
    private String sheetUrl, dismissedUrl, pageTitle, listId;
    private boolean wholeList;
    private LinearLayout scopeRow;
    private TextView scopeOne, scopeAll;

    private View buildYouTube() {
        LinearLayout page = Ui.col(this);
        LinearLayout bar = Ui.row(this);
        bar.setPadding(dp(12), dp(12), dp(12), dp(10));
        ImageButton back = roundIconButton(Ui.IC_BACK, Ui.TEXT, "Back");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (web.canGoBack()) web.goBack(); }
        });
        bar.addView(back, Ui.lp(dp(44), dp(44)));

        LinearLayout field = Ui.row(this);
        field.setBackground(Ui.round(Ui.CARD, Ui.LINE, 22, this));
        field.setPadding(dp(14), 0, dp(10), 0);
        ImageView mag = new ImageView(this);
        mag.setImageDrawable(new Ui.Icon(this, Ui.IC_SEARCH, Ui.DIM, 18));
        field.addView(mag, Ui.lp(dp(18), dp(18)));
        search = new EditText(this);
        search.setHint("Search YouTube or paste a link");
        search.setHintTextColor(Ui.DIM);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setBackground(null);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(dp(8), 0, 0, 0);
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) { go(search.getText().toString()); return true; }
        });
        field.addView(search, Ui.lp(0, -1, 1));
        LinearLayout.LayoutParams fl = Ui.lp(0, dp(44), 1);
        fl.leftMargin = dp(8);
        fl.rightMargin = dp(8);
        bar.addView(field, fl);

        ImageButton paste = roundIconButton(Ui.IC_LINK, Ui.DIM, "Paste link");
        paste.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                CharSequence t = null;
                if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) t = cm.getPrimaryClip().getItemAt(0).coerceToText(MainActivity.this);
                if (t == null || t.toString().trim().isEmpty()) { toast("Copy a YouTube link first"); return; }
                go(t.toString().trim());
            }
        });
        bar.addView(paste, Ui.lp(dp(44), dp(44)));
        page.addView(bar);

        FrameLayout frame = new FrameLayout(this);
        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String s = r.getUrl().getScheme();
                return !("http".equals(s) || "https".equals(s));   // stay in the app instead of opening the YouTube app
            }
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { onPageUrl(url); }
            @Override public void onPageFinished(WebView v, String url) { onPageUrl(url); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView v, String title) {
                pageTitle = title;
                updateSheetTitle();
            }
        });
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));

        sheet = Ui.col(this);
        sheet.setBackground(Ui.round(Ui.CARD, Ui.LINE2, 24, this));
        sheet.setElevation(dp(16));
        sheet.setPadding(dp(18), dp(10), dp(18), dp(18));
        sheet.setClickable(true);
        View handle = new View(this);
        handle.setBackground(Ui.round(Ui.LINE2, 0, 2, this));
        LinearLayout.LayoutParams hl = Ui.lp(dp(40), dp(4));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.bottomMargin = dp(8);
        sheet.addView(handle, hl);
        LinearLayout top = Ui.row(this);
        LinearLayout words = Ui.col(this);
        sheetTitle = Ui.title(this, "Save this video", 18);
        sheetTitle.setMaxLines(2);
        sheetTitle.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(sheetTitle);
        sheetSub = Ui.text(this, "Goes into your queue, ready for the next sync", 13, Ui.DIM);
        sheetSub.setPadding(0, dp(2), 0, 0);
        words.addView(sheetSub);
        top.addView(words, Ui.lp(0, -2, 1));
        ImageButton close = new ImageButton(this);
        close.setImageDrawable(new Ui.Icon(this, Ui.IC_CLOSE, Ui.DIM, 20));
        close.setBackground(Ui.pressable(Ui.round(0, 0, 22, this), this));
        close.setContentDescription("Hide");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissedUrl = sheetUrl; showSheet(false); }
        });
        top.addView(close, Ui.lp(dp(44), dp(44)));
        sheet.addView(top);

        // "This video" / "Whole playlist" when the video is playing from a playlist
        scopeRow = Ui.row(this);
        scopeRow.setBackground(Ui.round(Ui.BG, Ui.LINE, 14, this));
        scopeRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        scopeOne = Ui.text(this, "This video", 14, Ui.DIM);
        scopeAll = Ui.text(this, "Whole playlist", 14, Ui.DIM);
        for (final TextView t : new TextView[]{scopeOne, scopeAll}) {
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { wholeList = t == scopeAll; updateScope(); }
            });
            scopeRow.addView(t, Ui.lp(0, dp(38), 1));
        }
        LinearLayout.LayoutParams srl = Ui.lp(-1, -2);
        srl.topMargin = dp(12);
        sheet.addView(scopeRow, srl);

        LinearLayout btns = Ui.row(this);
        btns.setPadding(0, dp(14), 0, 0);
        sheetMusic = bigChoice(Ui.IC_MUSIC, "Music", Ui.ORANGE, Ui.ORANGE_BG, Ui.ORANGE_LINE);
        sheetVideo = bigChoice(Ui.IC_VIDEO, "Video", Ui.ACCENT, Ui.ACCENT_BG, Ui.ACCENT_LINE);
        sheetMusic.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { queueYouTube(Item.MUSIC); }
        });
        sheetVideo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { queueYouTube(Item.VIDEO); }
        });
        LinearLayout.LayoutParams l1 = Ui.lp(0, dp(88), 1);
        l1.rightMargin = dp(5);
        LinearLayout.LayoutParams l2 = Ui.lp(0, dp(88), 1);
        l2.leftMargin = dp(5);
        btns.addView(sheetMusic, l1);
        btns.addView(sheetVideo, l2);
        sheet.addView(btns);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        sl.leftMargin = sl.rightMargin = dp(8);
        sl.bottomMargin = dp(8);
        sheet.setVisibility(View.GONE);
        frame.addView(sheet, sl);

        page.addView(frame, Ui.lp(-1, 0, 1));
        return page;
    }

    private Button bigChoice(int icon, String label, int color, int bg, int line) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextColor(Ui.TEXT);
        b.setTextSize(15);
        b.setTypeface(Ui.medium());
        b.setText(label);
        b.setStateListAnimator(null);
        Ui.Icon ic = new Ui.Icon(this, icon, color, 26);
        ic.setBounds(0, 0, dp(26), dp(26));
        b.setCompoundDrawables(null, ic, null, null);
        b.setCompoundDrawablePadding(dp(4));
        b.setPadding(0, dp(12), 0, dp(10));
        b.setBackground(Ui.pressable(Ui.round(bg, line, 16, this), this));
        return b;
    }

    private void go(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        String url;
        if (q.contains("youtube.com/") || q.contains("youtu.be/")) {
            int at = q.indexOf("http");
            url = at >= 0 ? q.substring(at).split("\\s")[0] : "https://" + q.split("\\s")[0];
        } else {
            try { url = "https://m.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8"); }
            catch (Exception e) { return; }
        }
        showTab(TAB_YOUTUBE);
        web.loadUrl(url);
        hideKeyboard();
        web.requestFocus();
    }

    private void handleShare(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        String t = i.getStringExtra(Intent.EXTRA_TEXT);
        if (t != null && (t.contains("youtube.com") || t.contains("youtu.be"))) {
            go(t);
            setIntent(new Intent());
        }
    }

    private void onPageUrl(String url) {
        if (url == null) return;
        boolean video = VIDEO_ID.matcher(url).find() && (url.contains("youtube.com") || url.contains("youtu.be"));
        boolean list = url.contains("/playlist?") && url.contains("list=");
        Matcher lm = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)").matcher(url);
        String newList = lm.find() ? lm.group(1) : null;
        if ((video || list) && !url.equals(dismissedUrl)) {
            if (!url.equals(sheetUrl)) {
                if (!TextUtils.equals(newList, listId)) wholeList = false;
                listId = newList;
                sheetUrl = url;
                sheetMusic.setEnabled(true);
                sheetVideo.setEnabled(true);
                sheetSub.setTextColor(Ui.DIM);
                sheetSub.setText(list ? "Every video in it, as music or video" : "Goes into your queue, ready for the next sync");
                updateSheetTitle();
                updateChoiceLabels();
                scopeRow.setVisibility(video && listId != null && !list ? View.VISIBLE : View.GONE);
                updateScope();
            }
            showSheet(true);
        } else {
            if (!(video || list)) sheetUrl = null;
            showSheet(false);
        }
    }

    private void updateScope() {
        TextView on = wholeList ? scopeAll : scopeOne, off = wholeList ? scopeOne : scopeAll;
        on.setTextColor(Ui.TEXT);
        on.setTypeface(Ui.medium());
        on.setBackground(Ui.round(Ui.LINE2, 0, 10, this));
        off.setTextColor(Ui.DIM);
        off.setTypeface(android.graphics.Typeface.DEFAULT);
        off.setBackground(null);
        if (sheetUrl != null && !sheetUrl.contains("/playlist?"))
            sheetSub.setText(wholeList ? "Every video in this playlist, in order" : "Goes into your queue, ready for the next sync");
    }

    private void updateChoiceLabels() {
        String mf = prefs.musicFormat().toUpperCase(Locale.US);
        int[] wh = prefs.videoSize();
        sheetMusic.setText(label("Music", mf));
        sheetVideo.setText(label("Video", prefs.rockboxVideo() ? "Rockbox MPG · " + wh[0] + "×" + wh[1] : "MP4"));
    }

    private CharSequence label(String a, String b) {
        android.text.SpannableString s = new android.text.SpannableString(a + "\n" + b);
        s.setSpan(new android.text.style.ForegroundColorSpan(Ui.DIM), a.length() + 1, s.length(), 0);
        s.setSpan(new android.text.style.RelativeSizeSpan(0.8f), a.length() + 1, s.length(), 0);
        return s;
    }

    private void updateSheetTitle() {
        if (sheetUrl == null) return;
        boolean list = sheetUrl.contains("/playlist?");
        String t = pageTitle == null ? "" : pageTitle.replaceAll("\\s*-\\s*YouTube$", "").trim();
        if (t.isEmpty() || t.equalsIgnoreCase("YouTube")) t = list ? "Save this playlist" : "Save this video";
        sheetTitle.setText(t);
    }

    private void showSheet(boolean show) {
        if (show == (sheet.getVisibility() == View.VISIBLE)) return;
        if (show) {
            sheet.setVisibility(View.VISIBLE);
            sheet.setTranslationY(dp(220));
            sheet.animate().translationY(0).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        } else {
            sheet.animate().translationY(dp(260)).setDuration(200).withEndAction(new Runnable() {
                @Override public void run() { sheet.setVisibility(View.GONE); }
            }).start();
        }
    }

    private void queueYouTube(String kind) {
        if (sheetUrl == null) return;
        Item it = new Item();
        it.kind = kind;
        it.source = Item.FROM_YOUTUBE;
        boolean playlistPage = sheetUrl.contains("/playlist?");
        it.playlist = playlistPage || (wholeList && listId != null);
        Matcher m = VIDEO_ID.matcher(sheetUrl);
        if (m.find()) it.videoId = m.group(1);
        if (it.playlist && listId != null) it.url = "https://www.youtube.com/playlist?list=" + listId;
        else if (!it.playlist && it.videoId != null) it.url = "https://www.youtube.com/watch?v=" + it.videoId;
        else it.url = sheetUrl.replace("://m.youtube.com", "://www.youtube.com");
        it.title = playlistPage ? sheetTitle.getText().toString()
                : it.playlist ? "Playlist with " + sheetTitle.getText() : sheetTitle.getText().toString();
        it.ext = Item.VIDEO.equals(kind) ? (prefs.rockboxVideo() ? "mpg" : "mp4") : prefs.musicFormat();
        store.add(it);
        WorkService.kick(this);
        sheetSub.setTextColor(Ui.GOOD);
        sheetSub.setText(it.playlist ? (Item.VIDEO.equals(kind) ? "Playlist added as video. Reading it now…" : "Playlist added as music. Reading it now…")
                : Item.VIDEO.equals(kind) ? "Added as video. Downloading now…" : "Added as music. Downloading now…");
        pulse(navItems[TAB_QUEUE]);
    }

    private void pulse(View v) {
        v.animate().scaleX(1.18f).scaleY(1.18f).setDuration(120).withEndAction(new Runnable() {
            @Override public void run() { navItems[TAB_QUEUE].animate().scaleX(1f).scaleY(1f).setDuration(160).start(); }
        }).start();
    }

    // ================================================================ Queue tab

    private TextView queueSummary;
    private QueueAdapter queueAdapter;
    private String filter = null;
    private TextView[] chips = new TextView[3];
    private View queueEmpty;
    private TextView bannerTitle, bannerSub;
    private Button bannerBtn;
    private LinearLayout saveRow;
    private TextView saveTitle, saveSub;
    private Button saveBtn;
    /** What to save once a folder has been chosen: nothing, the queue, or a folder on the player. */
    private boolean saveAfterPick;
    private String savePlayerFolder;

    private View buildQueue() {
        LinearLayout page = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.setPadding(dp(20), dp(20), dp(16), dp(4));
        LinearLayout words = Ui.col(this);
        words.addView(Ui.title(this, "Queue", 26));
        queueSummary = Ui.text(this, "", 13, Ui.DIM);
        words.addView(queueSummary);
        head.addView(words, Ui.lp(0, -2, 1));
        Button add = new Button(this);
        add.setAllCaps(false);
        add.setText("From phone");
        add.setTextColor(Ui.TEXT);
        add.setTextSize(14);
        add.setStateListAnimator(null);
        Ui.Icon plus = new Ui.Icon(this, Ui.IC_PLUS, Ui.ACCENT, 16);
        plus.setBounds(0, 0, dp(16), dp(16));
        add.setCompoundDrawables(plus, null, null, null);
        add.setCompoundDrawablePadding(dp(6));
        add.setPadding(dp(14), 0, dp(16), 0);
        add.setBackground(Ui.pressable(Ui.round(Ui.CARD, Ui.LINE, 20, this), this));
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFromPhone(); }
        });
        head.addView(add, Ui.lp(-2, dp(42)));
        page.addView(head);

        LinearLayout chipRow = Ui.row(this);
        chipRow.setPadding(dp(20), dp(10), dp(20), dp(4));
        final String[] keys = {null, Item.MUSIC, Item.VIDEO};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            chips[i] = Ui.text(this, "", 13, Ui.SOFT);
            chips[i].setPadding(dp(12), dp(7), dp(12), dp(7));
            chips[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { filter = keys[k]; onQueueChanged(); }
            });
            LinearLayout.LayoutParams cl = Ui.lp(-2, -2);
            cl.rightMargin = dp(8);
            chipRow.addView(chips[i], cl);
        }
        page.addView(chipRow);

        FrameLayout listBox = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setPadding(dp(12), dp(6), dp(12), dp(12));
        list.setClipToPadding(false);
        queueAdapter = new QueueAdapter();
        list.setAdapter(queueAdapter);
        listBox.addView(list, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout empty = Ui.col(this);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(40), 0, dp(40), dp(40));
        ImageView ei = new ImageView(this);
        ei.setImageDrawable(new Ui.Icon(this, Ui.IC_QUEUE, Ui.LINE2, 56));
        empty.addView(ei, Ui.lp(dp(56), dp(56)));
        TextView et = Ui.title(this, "Nothing queued yet", 18);
        et.setPadding(0, dp(12), 0, dp(4));
        empty.addView(et);
        TextView es = Ui.text(this, "Find something on the YouTube tab, or add songs and videos from your phone.", 14, Ui.DIM);
        es.setGravity(Gravity.CENTER);
        empty.addView(es);
        queueEmpty = empty;
        listBox.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        page.addView(listBox, Ui.lp(-1, 0, 1));

        saveRow = Ui.row(this);
        saveRow.setBackground(Ui.round(Ui.CARD, Ui.LINE, 18, this));
        saveRow.setPadding(dp(16), dp(10), dp(12), dp(10));
        LinearLayout sw = Ui.col(this);
        saveTitle = Ui.text(this, "Play on this device", 15, Ui.TEXT);
        saveTitle.setTypeface(Ui.medium());
        saveSub = Ui.text(this, "", 12, Ui.DIM);
        saveSub.setMaxLines(2);
        saveSub.setEllipsize(TextUtils.TruncateAt.END);
        sw.addView(saveTitle);
        sw.addView(saveSub);
        sw.setPadding(0, 0, dp(10), 0);
        saveRow.addView(sw, Ui.lp(0, -2, 1));
        saveBtn = Ui.button(this, "Save", false);
        saveBtn.setMinHeight(dp(44));
        saveBtn.setOnClickListener(v -> {
            if (Exporter.STATE.running) { Exporter.stop = true; return; }
            saveToDevice(null);
        });
        saveRow.addView(saveBtn, Ui.lp(-2, dp(44)));
        LinearLayout.LayoutParams srl = Ui.lp(-1, -2);
        srl.setMargins(dp(14), 0, dp(14), dp(8));
        page.addView(saveRow, srl);

        LinearLayout banner = Ui.row(this);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xFF0F2A33, 0xFF0E1D2B});
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), Ui.ACCENT_LINE);
        banner.setBackground(g);
        banner.setPadding(dp(16), dp(12), dp(12), dp(12));
        LinearLayout bw = Ui.col(this);
        bannerTitle = Ui.text(this, "", 15, Ui.TEXT);
        bannerTitle.setTypeface(Ui.medium());
        bannerSub = Ui.text(this, "", 12, 0xFF9FB6C2);
        bw.addView(bannerTitle);
        bw.addView(bannerSub);
        banner.addView(bw, Ui.lp(0, -2, 1));
        bannerBtn = Ui.button(this, "Sync", true);
        bannerBtn.setBackground(Ui.pressable(Ui.round(Ui.ACCENT, 0, 22, this), this));
        bannerBtn.setMinHeight(dp(44));
        bannerBtn.setTypeface(Ui.displayBold());
        bannerBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showTab(TAB_SYNC);
                if (status.player != null && !WorkService.SYNC.running && !store.readyToSync().isEmpty()) startSync();
            }
        });
        banner.addView(bannerBtn, Ui.lp(-2, dp(44)));
        LinearLayout.LayoutParams bl = Ui.lp(-1, -2);
        bl.setMargins(dp(14), 0, dp(14), dp(10));
        page.addView(banner, bl);
        return page;
    }

    @Override public void onQueueChanged() {
        List<Item> all = store.snapshot();
        List<Item> shown = new ArrayList<>();
        int music = 0, video = 0, removals = 0, pending = 0;
        long bytes = 0;
        for (Item i : all) {
            if (i.isRemoval()) removals++;
            else if (i.isVideo()) video++;
            else music++;
            if (i.state != Item.SENT) pending++;
            if (!i.isRemoval()) bytes += i.size;
            boolean match = filter == null || filter.equals(i.kind);
            if (match) shown.add(i);
        }
        queueAdapter.items = shown;
        queueAdapter.notifyDataSetChanged();
        queueEmpty.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        String sum = (music + video) + " item" + (music + video == 1 ? "" : "s");
        if (bytes > 0) sum += " · " + Ui.size(bytes);
        if (removals > 0) sum += " · " + removals + " removal" + (removals == 1 ? "" : "s");
        queueSummary.setText(all.isEmpty() ? "Empty" : sum);
        String[] labels = {"All " + all.size(), "Music " + music, "Video " + video};
        String[] keys = {null, Item.MUSIC, Item.VIDEO};
        for (int i = 0; i < 3; i++) {
            chips[i].setText(labels[i]);
            boolean on = TextUtils.equals(filter, keys[i]);
            chips[i].setTextColor(on ? Ui.ACCENT_DARK : Ui.SOFT);
            chips[i].setTypeface(on ? Ui.medium() : android.graphics.Typeface.DEFAULT);
            chips[i].setBackground(on ? Ui.round(Ui.ACCENT, 0, 999, this) : Ui.round(Ui.CARD, Ui.LINE, 999, this));
        }
        queueBadge.setText(String.valueOf(pending));
        queueBadge.setVisibility(pending > 0 ? View.VISIBLE : View.GONE);
        refreshQueueBanner();
        refreshSync();
    }

    // ---------------------------------------------------------------- saving on this device

    private void refreshSaveRow() {
        if (saveRow == null) return;
        Exporter.State s = Exporter.STATE;
        String tree = prefs.exportTree();
        int n = Exporter.exportable(store).size();
        if (s.running) {
            saveTitle.setText(s.total == 0 ? "Saving on this device…" : "Saving " + Math.min(s.done + 1, s.total) + " of " + s.total);
            saveSub.setText(s.current);
        } else {
            saveTitle.setText("Play on this device");
            String where = tree == null ? null : Exporter.folderName(tree);
            if (s.message != null) saveSub.setText(s.message + (where == null ? "" : "\nFolder: " + where));
            else if (where == null) saveSub.setText("Save your downloads to a folder here, for any music app");
            else if (n > 0) saveSub.setText(n + (n == 1 ? " download" : " downloads") + " to save in " + where);
            else saveSub.setText(prefs.autoExport() ? "New downloads are saved in " + where : "Everything here is saved in " + where);
        }
        saveBtn.setText(s.running ? "Stop" : tree == null ? "Choose folder" : "Save");
        saveBtn.setEnabled(s.running || tree == null || n > 0);
        saveBtn.setAlpha(saveBtn.isEnabled() ? 1f : 0.4f);
        if (playerSave != null) playerSave.setText(s.running ? "Saving " + Math.min(s.done + 1, Math.max(1, s.total)) + " of " + s.total + " · Stop" : "Save this folder to this device");
        // Tell the person how it went when they started it from the Player tab
        if (saveWasRunning && !s.running && tab == TAB_PLAYER && s.message != null) toast(s.message);
        saveWasRunning = s.running;
    }

    private boolean saveWasRunning;

    /** Saves the queue's downloads (null) or a folder of the player, asking for a place to put them the first time. */
    private void saveToDevice(String playerFolder) {
        if (WorkService.SYNC.running) { toast("Wait for the sync to finish first"); return; }
        if (Exporter.STATE.running) { toast("Already saving. Wait for it to finish."); return; }
        if (prefs.exportTree() == null) {
            saveAfterPick = true;
            savePlayerFolder = playerFolder;
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Choose a folder")
                    .setMessage("Pick where your music should go on this device. The Music folder is a good choice.\n\nOpen it, tap \"Use this folder\", then \"Allow\". Android only asks once.")
                    .setPositiveButton("Choose", (d, w) -> pickExportFolder())
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        if (playerFolder == null) WorkService.export(this); else WorkService.exportFromPlayer(this, playerFolder);
    }

    private void pickExportFolder() {
        Intent i = Device.accessIntent(null);
        if (Build.VERSION.SDK_INT >= 26) {
            String old = prefs.exportTree();
            Uri start = DocumentsContract.buildDocumentUri(Device.AUTHORITY, "primary:Music");
            if (old != null) try {
                Uri t = Uri.parse(old);
                start = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t));
            } catch (Exception ignored) { }
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, start);
        }
        try { startActivityForResult(i, REQ_EXPORT); }
        catch (Exception e) { toast("No folder picker on this device"); }
    }

    private void onExportFolder(Uri tree) {
        if (tree == null) return;
        String uuid = "";
        try { uuid = DocumentsContract.getTreeDocumentId(tree); } catch (Exception ignored) { }
        boolean isPlayer = status.player != null && uuid.toLowerCase(Locale.ROOT).startsWith(status.player.uuid.toLowerCase(Locale.ROOT) + ":");
        if (isPlayer || Device.onPluggedInDrive(this, tree)) {
            toast("That's on the plugged-in drive. Pick a folder on this device.");
            return;
        }
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try { getContentResolver().takePersistableUriPermission(tree, flags); }
        catch (Exception e) { toast("Android didn't give access. Try again."); return; }
        String old = prefs.exportTree();
        if (!tree.toString().equals(old)) {
            if (old != null) try { getContentResolver().releasePersistableUriPermission(Uri.parse(old), flags); } catch (Exception ignored) { }
            prefs.setExportTree(tree.toString());
            // nothing is in the new folder yet
            for (Item it : store.snapshot()) it.exported = false;
            Exporter.STATE.message = null;
            store.changed(true);
        }
        final boolean go = saveAfterPick;
        final String folder = savePlayerFolder;
        saveAfterPick = false;
        savePlayerFolder = null;
        if (old == null) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Save new downloads here too?")
                    .setMessage("Every new download can go into " + Exporter.folderName(tree.toString()) + " by itself, and stays there after a sync. You can change this in Settings.")
                    .setPositiveButton("Yes, always", (d, w) -> prefs.setAutoExport(true))
                    .setNegativeButton("Only when I tap Save", (d, w) -> prefs.setAutoExport(false))
                    .setOnDismissListener(d -> refreshSaveRow())
                    .show();
        }
        if (go && (folder != null || !Exporter.exportable(store).isEmpty())) saveToDevice(folder);
        refreshSaveRow();
    }

    private void refreshQueueBanner() {
        if (bannerTitle == null) return;
        refreshSaveRow();
        List<Item> ready = store.readyToSync();
        long bytes = 0;
        for (Item i : ready) bytes += i.size;
        if (WorkService.SYNC.running) {
            bannerTitle.setText("Syncing now");
            bannerSub.setText("Tap to watch the progress");
            bannerBtn.setText("Open");
        } else if (status.player != null) {
            bannerTitle.setText(status.player.name + " connected");
            bannerSub.setText(ready.isEmpty() ? "Nothing ready to send yet" : ready.size() + " ready · " + Ui.size(bytes));
            bannerBtn.setText("Sync");
        } else {
            bannerTitle.setText("Player not connected");
            bannerSub.setText("Plug it in to send everything that's ready");
            bannerBtn.setText("Sync");
        }
    }

    private class QueueAdapter extends BaseAdapter {
        List<Item> items = new ArrayList<>();
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return items.get(p).id; }

        @Override public View getView(int pos, View v, ViewGroup parent) {
            Holder h;
            if (v == null) { h = new Holder(); v = h.build(); } else h = (Holder) v.getTag();
            h.bind(items.get(pos));
            return v;
        }
    }

    private class Holder {
        LinearLayout card;
        ImageView thumb;
        Ui.Icon thumbIcon;
        TextView title, status, chip;
        LineBar bar;
        ImageButton action;
        Item item;

        View build() {
            FrameLayout wrap = new FrameLayout(MainActivity.this);
            wrap.setPadding(0, dp(5), 0, dp(5));
            card = Ui.row(MainActivity.this);
            card.setPadding(dp(10), dp(10), dp(4), dp(10));
            thumb = new ImageView(MainActivity.this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10)); }
            });
            thumb.setClipToOutline(true);
            card.addView(thumb, Ui.lp(dp(72), dp(48)));
            LinearLayout mid = Ui.col(MainActivity.this);
            mid.setPadding(dp(12), 0, dp(8), 0);
            title = Ui.text(MainActivity.this, "", 14, Ui.TEXT);
            title.setTypeface(Ui.medium());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(title);
            status = Ui.text(MainActivity.this, "", 12, Ui.DIM);
            status.setMaxLines(2);
            status.setEllipsize(TextUtils.TruncateAt.END);
            status.setPadding(0, dp(3), 0, 0);
            mid.addView(status);
            bar = new LineBar(MainActivity.this);
            LinearLayout.LayoutParams bl = Ui.lp(-1, dp(4));
            bl.topMargin = dp(6);
            mid.addView(bar, bl);
            card.addView(mid, Ui.lp(0, -2, 1));
            chip = Ui.text(MainActivity.this, "", 11, Ui.ORANGE);
            chip.setTypeface(Ui.medium());
            chip.setPadding(dp(8), dp(3), dp(8), dp(3));
            card.addView(chip);
            action = new ImageButton(MainActivity.this);
            action.setBackground(Ui.pressable(Ui.round(0, 0, 22, MainActivity.this), MainActivity.this));
            card.addView(action, Ui.lp(dp(44), dp(44)));
            action.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onItemAction(item); }
            });
            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onItemTap(item); }
            });
            wrap.addView(card, new FrameLayout.LayoutParams(-1, -2));
            wrap.setTag(this);
            return wrap;
        }

        void bind(Item it) {
            item = it;
            boolean bad = it.state == Item.FAILED;
            card.setBackground(Ui.pressable(it.isRemoval() || bad ? Ui.round(Ui.BAD_BG, Ui.BAD_LINE, 16, MainActivity.this)
                    : Ui.round(Ui.CARD, Ui.LINE, 16, MainActivity.this), MainActivity.this));
            title.setText(it.isRemoval() ? new File(it.devicePath == null ? it.title : it.devicePath).getName() : it.title);
            if (it.videoId != null) {
                thumb.setBackground(Ui.round(Ui.LINE, 0, 10, MainActivity.this));
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                Thumbs.load(MainActivity.this, it.videoId, thumb);
            } else {
                thumb.setTag(null);
                int ic = it.isRemoval() ? Ui.IC_TRASH : Item.FROM_PHONE.equals(it.source) ? Ui.IC_PHONE : it.isVideo() ? Ui.IC_VIDEO : Ui.IC_MUSIC;
                thumb.setScaleType(ImageView.ScaleType.CENTER);
                thumb.setImageDrawable(new Ui.Icon(MainActivity.this, ic, it.isRemoval() ? Ui.BAD : Ui.DIM, 22));
                thumb.setBackground(Ui.round(it.isRemoval() ? 0xFF2A1A1F : Ui.LINE, 0, 10, MainActivity.this));
            }
            String ext = it.ext == null || it.ext.isEmpty() ? Downloader.extOf(it.title) : it.ext;
            chip.setVisibility(it.isRemoval() || ext.isEmpty() ? View.GONE : View.VISIBLE);
            chip.setText(ext.toUpperCase(Locale.US));
            chip.setTextColor(it.isVideo() ? Ui.ACCENT : Ui.ORANGE);
            chip.setBackground(Ui.round(it.isVideo() ? Ui.ACCENT_BG : Ui.ORANGE_BG, 0, 8, MainActivity.this));

            bar.setVisibility(View.GONE);
            int ac = Ui.IC_CLOSE;
            String from = Item.FROM_PHONE.equals(it.source) ? "From phone · " : "";
            switch (it.state) {
                case Item.WAITING:
                    status.setText(it.playlist ? "Playlist · waiting to read its songs"
                            : from + (Item.FROM_PHONE.equals(it.source) ? "Waiting to convert" : "Waiting to download")
                            + (it.album != null ? " · " + it.album : ""));
                    status.setTextColor(Ui.DIM);
                    break;
                case Item.WORKING:
                    boolean conv = it.stage != null && it.stage.startsWith("Convert");
                    int col = conv ? Ui.PURPLE : Ui.ACCENT;
                    status.setText((it.stage == null || it.stage.isEmpty() ? "Working" : it.stage) + (it.progress >= 0 ? " · " + Math.round(it.progress) + "%" : "…"));
                    status.setTextColor(col);
                    bar.setVisibility(View.VISIBLE);
                    bar.set(it.progress, col);
                    break;
                case Item.READY:
                    if (it.isRemoval()) { status.setText("Remove from player at next sync"); status.setTextColor(Ui.BAD); }
                    else {
                        status.setText(from + "Ready to sync" + (it.size > 0 ? " · " + Ui.size(it.size) : "") + (it.exported ? " · Saved here" : ""));
                        status.setTextColor(Ui.GOOD);
                    }
                    break;
                case Item.SENDING:
                    status.setText(it.isRemoval() ? "Removing…" : "Sending to player · " + Math.round(it.progress) + "%");
                    status.setTextColor(Ui.ACCENT);
                    bar.setVisibility(it.isRemoval() ? View.GONE : View.VISIBLE);
                    bar.set(it.progress, Ui.ACCENT);
                    break;
                case Item.SENT:
                    status.setText("On your player");
                    status.setTextColor(Ui.GOOD);
                    break;
                case Item.FAILED:
                    status.setText((it.error == null ? "Failed" : it.error) + " · Tap to retry");
                    status.setTextColor(Ui.BAD);
                    ac = Ui.IC_CLOSE;
                    break;
            }
            action.setImageDrawable(new Ui.Icon(MainActivity.this, ac, Ui.DIM, 18));
            action.setContentDescription("Remove from queue");
        }
    }

    private void onItemTap(Item it) {
        if (it.state == Item.FAILED) {
            if (it.error != null && it.error.startsWith("Sync:")) it.state = it.localPath != null || it.uri != null || it.isRemoval() ? Item.READY : Item.WAITING;
            else it.state = it.localPath != null ? Item.READY : Item.WAITING;
            it.error = null;
            store.changed(true);
            WorkService.kick(this);
        }
    }

    private void onItemAction(final Item it) {
        if (it.state == Item.SENDING) { toast("It's being sent right now"); return; }
        if (it.state == Item.WORKING) Downloader.cancelCurrent();
        store.remove(it);
        if (it.localPath != null && Item.FROM_YOUTUBE.equals(it.source) || it.localPath != null && Item.FROM_PHONE.equals(it.source)) {
            File f = new File(it.localPath);
            f.delete();
            File dir = f.getParentFile();
            for (int up = 0; up < 2 && dir != null && !dir.equals(Downloader.stagingDir(this)); up++) {
                String[] left = dir.list();
                if (left != null && left.length == 0) dir.delete();
                dir = dir.getParentFile();
            }
        }
        if (it.uri != null && Item.FROM_PHONE.equals(it.source)) {
            try { getContentResolver().releasePersistableUriPermission(Uri.parse(it.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
        }
    }

    private void pickFromPhone() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, REQ_PICK); } catch (Exception e) { toast("No file picker on this device"); }
    }

    private void addPicked(Uri u) {
        ContentResolver cr = getContentResolver();
        try { cr.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
        String[] ns = Downloader.nameAndSize(cr, u);
        String mime = cr.getType(u);
        Item it = new Item();
        it.source = Item.FROM_PHONE;
        it.uri = u.toString();
        it.title = ns[0];
        it.size = Long.parseLong(ns[1]);
        it.ext = Downloader.extOf(ns[0]);
        it.kind = mime != null && mime.startsWith("video/") ? Item.VIDEO : Item.MUSIC;
        boolean needsConvert = it.isVideo() && prefs.rockboxVideo() && !it.ext.equals("mpg") && !it.ext.equals("mpeg");
        it.state = needsConvert ? Item.WAITING : Item.READY;
        if (needsConvert) it.ext = "mpg";
        store.add(it);
    }

    // ================================================================ Sync tab

    private DriveView radar;
    private TextView statusPill, deviceTitle, deviceSub;
    private StorageBar storage;
    private LinearLayout actionCard;
    private int shownCard = -1;
    private TextView cardTitle, cardPct, cardBody, cardFile, cardBytes, cardSpeed;
    private Ui.Icon cardFileIcon;
    private Ui.GlowBar glow;
    private Button cardBtn, cardBtn2;

    private View buildSync() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout page = Ui.col(this);
        page.setPadding(0, 0, 0, dp(16));
        LinearLayout head = Ui.row(this);
        head.setPadding(dp(20), dp(18), dp(16), dp(4));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        head.addView(logo, Ui.lp(dp(34), dp(34)));
        TextView name = Ui.title(this, "RockSync", 22);
        name.setPadding(dp(10), 0, 0, 0);
        head.addView(name, Ui.lp(0, -2, 1));
        ImageButton gear = roundIconButton(Ui.IC_GEAR, Ui.DIM, "Settings");
        gear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        head.addView(gear, Ui.lp(dp(44), dp(44)));
        page.addView(head);

        updBanner = Ui.row(this);
        updBanner.setBackground(Ui.round(Ui.ACCENT_BG, Ui.ACCENT_LINE, 16, this));
        updBanner.setPadding(dp(14), dp(8), dp(8), dp(8));
        updText = Ui.text(this, "", 14, Ui.TEXT);
        updText.setTypeface(Ui.medium());
        updBanner.addView(updText, Ui.lp(0, -2, 1));
        updBtn = Ui.button(this, "Update", true);
        updBtn.setMinHeight(dp(40));
        updBtn.setBackground(Ui.pressable(Ui.round(Ui.ACCENT, 0, 20, this), this));
        updBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Updater.install(MainActivity.this); }
        });
        updBanner.addView(updBtn, Ui.lp(-2, dp(40)));
        updBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ubl = Ui.lp(-1, -2);
        ubl.setMargins(dp(16), dp(8), dp(16), 0);
        page.addView(updBanner, ubl);

        radar = new DriveView(this);
        LinearLayout.LayoutParams rl = Ui.lp(-1, -2);
        rl.setMargins(dp(16), dp(8), dp(16), 0);
        page.addView(radar, rl);

        LinearLayout info = Ui.col(this);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setPadding(dp(24), dp(16), dp(24), 0);
        statusPill = Ui.text(this, "", 13, Ui.GOOD);
        statusPill.setTypeface(Ui.medium());
        statusPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        info.addView(statusPill);
        deviceTitle = Ui.title(this, "", 23);
        deviceTitle.setGravity(Gravity.CENTER);
        deviceTitle.setPadding(0, dp(10), 0, dp(2));
        info.addView(deviceTitle);
        deviceSub = Ui.text(this, "", 14, Ui.DIM);
        deviceSub.setGravity(Gravity.CENTER);
        info.addView(deviceSub);
        storage = new StorageBar(this);
        LinearLayout.LayoutParams stl = Ui.lp(dp(220), dp(6));
        stl.topMargin = dp(10);
        info.addView(storage, stl);
        page.addView(info);

        actionCard = Ui.col(this);
        actionCard.setBackground(Ui.round(Ui.CARD, Ui.LINE, 20, this));
        actionCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams al = Ui.lp(-1, -2);
        al.setMargins(dp(16), dp(18), dp(16), 0);
        page.addView(actionCard, al);
        sv.addView(page);
        return sv;
    }

    private LinearLayout updBanner;
    private TextView updText;
    private Button updBtn;

    @Override public void onUpdaterChanged() {
        if (Updater.message != null) { toast(Updater.message); Updater.message = null; }
        if (updBanner == null) return;
        boolean show = Updater.downloading || Updater.updateAvailable(this);
        updBanner.setVisibility(show ? View.VISIBLE : View.GONE);
        if (Updater.downloading) {
            updText.setText(Updater.percent >= 100 ? "Installing update…" : "Downloading update… " + Math.max(0, Updater.percent) + "%");
            updBtn.setEnabled(false);
            updBtn.setAlpha(0.5f);
        } else {
            updText.setText("RockSync 1." + Updater.latest + " is out" + (Updater.latestSize > 0 ? " · " + Ui.size(Updater.latestSize) : ""));
            updBtn.setEnabled(true);
            updBtn.setAlpha(1f);
        }
    }

    private static final int CARD_SEARCH = 0, CARD_ACCESS = 1, CARD_READY = 2, CARD_SYNCING = 3, CARD_DONE = 4;

    private void buildCard(int kind) {
        if (shownCard == kind) return;
        shownCard = kind;
        actionCard.removeAllViews();
        LinearLayout top = Ui.row(this);
        cardTitle = Ui.title(this, "", 18);
        top.addView(cardTitle, Ui.lp(0, -2, 1));
        cardPct = Ui.title(this, "", 22);
        cardPct.setTextColor(Ui.ACCENT);
        top.addView(cardPct);
        actionCard.addView(top);
        cardBody = Ui.text(this, "", 14, Ui.DIM);
        cardBody.setPadding(0, dp(6), 0, 0);
        cardBody.setLineSpacing(dp(2), 1f);
        actionCard.addView(cardBody);
        cardBtn = null;
        cardBtn2 = null;
        if (kind == CARD_SYNCING) {
            glow = new Ui.GlowBar(this);
            LinearLayout.LayoutParams gl = Ui.lp(-1, dp(22));
            gl.topMargin = dp(6);
            actionCard.addView(glow, gl);
            LinearLayout fr = Ui.row(this);
            fr.setPadding(0, dp(8), 0, 0);
            ImageView fi = new ImageView(this);
            cardFileIcon = new Ui.Icon(this, Ui.IC_MUSIC, Ui.ORANGE, 18);
            fi.setImageDrawable(cardFileIcon);
            fr.addView(fi, Ui.lp(dp(18), dp(18)));
            cardFile = Ui.text(this, "", 14, Ui.TEXT);
            cardFile.setSingleLine(true);
            cardFile.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            cardFile.setPadding(dp(10), 0, 0, 0);
            fr.addView(cardFile, Ui.lp(0, -2, 1));
            actionCard.addView(fr);
            LinearLayout br = Ui.row(this);
            br.setPadding(0, dp(6), 0, 0);
            cardBytes = Ui.text(this, "", 13, Ui.DIM);
            br.addView(cardBytes, Ui.lp(0, -2, 1));
            cardSpeed = Ui.text(this, "", 13, Ui.DIM);
            br.addView(cardSpeed);
            actionCard.addView(br);
            cardBody.setVisibility(View.GONE);
        }
        if (kind != CARD_SEARCH) {
            cardBtn = Ui.button(this, "", kind != CARD_SYNCING);
            LinearLayout.LayoutParams bl = Ui.lp(-1, dp(52));
            bl.topMargin = dp(14);
            actionCard.addView(cardBtn, bl);
            cardBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onCardButton(); }
            });
        }
        if (kind == CARD_READY || kind == CARD_DONE) {
            cardBtn2 = Ui.button(this, kind == CARD_DONE ? "Open Android storage settings (to eject)" : "Browse the player", false);
            LinearLayout.LayoutParams bl = Ui.lp(-1, dp(48));
            bl.topMargin = dp(8);
            actionCard.addView(cardBtn2, bl);
            cardBtn2.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (shownCard == CARD_DONE) {
                        try { startActivity(new Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)); }
                        catch (Exception e) { toast("Open Settings › Storage to eject the player"); }
                    } else showTab(TAB_PLAYER);
                }
            });
        }
        actionCard.setAlpha(0f);
        actionCard.animate().alpha(1f).setDuration(220).start();
    }

    private boolean doneDismissed = true;

    private void refreshSync() {
        if (radar == null) return;
        WorkService.SyncState s = WorkService.SYNC;
        Device.Player p = status.player;
        if (s.finished && !s.running && !doneDismissed) {
            // keep the summary up
        } else if (s.running) doneDismissed = false;

        // header
        if (p != null) {
            statusPill.setText("● Connected");
            statusPill.setTextColor(Ui.GOOD);
            statusPill.setBackground(Ui.round(Ui.GOOD_BG, 0, 999, this));
            deviceTitle.setText(p.rockbox ? p.name + (p.rockboxVersion != null ? " · Rockbox " + shortVersion(p.rockboxVersion) : " · Rockbox") : p.name);
            deviceSub.setText(p.free >= 0 ? Ui.size(p.free) + " free" + (p.capacity > 0 ? " of " + Ui.size(p.capacity) : "") : (p.rockbox ? "Rockbox player" : "No Rockbox folder found, but files can still be copied"));
            storage.setVisibility(p.capacity > 0 ? View.VISIBLE : View.GONE);
            if (p.capacity > 0) storage.set(1f - p.free / (float) p.capacity);
        } else if (status.needsAccess != null) {
            statusPill.setText("● Drive found");
            statusPill.setTextColor(Ui.ORANGE);
            statusPill.setBackground(Ui.round(Ui.ORANGE_BG, 0, 999, this));
            deviceTitle.setText(status.needsAccessName == null ? "USB drive" : status.needsAccessName);
            deviceSub.setText("RockSync needs your OK to use it");
            storage.setVisibility(View.GONE);
        } else {
            statusPill.setText("● Searching");
            statusPill.setTextColor(Ui.ACCENT);
            statusPill.setBackground(Ui.round(Ui.ACCENT_BG, 0, 999, this));
            deviceTitle.setText("Looking for your player…");
            deviceSub.setText("Connect it with a USB OTG cable and put it in disk mode");
            storage.setVisibility(View.GONE);
        }

        if (s.running) {
            radar.setMode(DriveView.SYNCING);
            buildCard(CARD_SYNCING);
            int shown = Math.min(s.done + 1, Math.max(1, s.total));
            cardTitle.setText(s.total == 0 ? "Getting ready…" : "Syncing " + shown + " of " + s.total);
            float pct = s.bytesTotal > 0 ? s.bytesDone * 100f / s.bytesTotal : (s.total > 0 ? s.done * 100f / s.total : 0);
            cardPct.setText(Math.round(pct) + "%");
            glow.setProgress(pct);
            cardFile.setText(s.current);
            boolean vid = Item.VIDEO.equals(s.currentKind);
            cardFileIcon = new Ui.Icon(this, s.current.startsWith("Removing") ? Ui.IC_TRASH : vid ? Ui.IC_VIDEO : Ui.IC_MUSIC,
                    s.current.startsWith("Removing") ? Ui.BAD : vid ? Ui.ACCENT : Ui.ORANGE, 18);
            ((ImageView) ((LinearLayout) cardFile.getParent()).getChildAt(0)).setImageDrawable(cardFileIcon);
            cardBytes.setText(Ui.size(s.bytesDone) + " of " + Ui.size(s.bytesTotal));
            if (s.speed > 0 && s.bytesTotal > s.bytesDone)
                cardSpeed.setText(Ui.size(s.speed) + "/s · " + Ui.duration((s.bytesTotal - s.bytesDone) / s.speed));
            else cardSpeed.setText("");
            cardBtn.setText("Stop sync");
            return;
        }
        if (s.finished && !doneDismissed) {
            radar.setMode(DriveView.DONE);
            buildCard(CARD_DONE);
            cardPct.setText("");
            if (s.message != null && s.sent + s.removed + s.skipped == 0) {
                cardTitle.setText("Sync didn't finish");
                cardBody.setText(s.message);
            } else {
                cardTitle.setText(s.failed > 0 ? "Done, with problems" : "All done");
                StringBuilder b = new StringBuilder();
                b.append(s.sent).append(s.sent == 1 ? " file sent" : " files sent");
                if (s.skipped > 0) b.append(" · ").append(s.skipped).append(" already there");
                if (s.removed > 0) b.append(" · ").append(s.removed).append(" removed");
                if (s.failed > 0) b.append(" · ").append(s.failed).append(" failed (see Queue)");
                if (s.message != null) b.append("\n").append(s.message);
                if (s.where != null) b.append("\nSaved in ").append(s.where);
                b.append("\n\nEject the player in Android's notifications before unplugging it. To play, open Files › ").append(prefs.musicFolder().replace("/", " › "))
                        .append(" on the player. The Database menu shows new songs after Settings › General Settings › Database › Initialize Now.");
                cardBody.setText(b.toString());
            }
            cardBtn.setText("Done");
            return;
        }

        List<Item> ready = store.readyToSync();
        long bytes = 0;
        int removals = 0, files = 0;
        for (Item i : ready) { if (i.isRemoval()) removals++; else { files++; bytes += i.size; } }
        if (p != null) {
            radar.setMode(DriveView.FOUND);
            buildCard(CARD_READY);
            cardPct.setText("");
            if (ready.isEmpty()) {
                cardTitle.setText(store.anyWaiting() ? "Still downloading" : "Nothing to send");
                cardBody.setText(store.anyWaiting() ? "Your items will be ready to sync in a moment." : "Queue songs and videos from the YouTube tab or your phone, then sync them here.");
                cardBtn.setEnabled(false);
                cardBtn.setText("Sync");
                cardBtn.setAlpha(0.4f);
            } else {
                cardTitle.setText("Ready to sync");
                String t = files + (files == 1 ? " file" : " files") + " · " + Ui.size(bytes);
                if (removals > 0) t += " · " + removals + " to remove";
                if (store.anyWaiting()) t += "\nMore are still downloading; they'll go next time.";
                if (p.free >= 0 && bytes > p.free) t += "\nNot enough free space on the player for everything.";
                cardBody.setText(t);
                cardBtn.setEnabled(true);
                cardBtn.setAlpha(1f);
                cardBtn.setText("Sync " + (files + removals) + (files + removals == 1 ? " item" : " items"));
            }
        } else if (status.needsAccess != null) {
            radar.setMode(DriveView.FOUND);
            buildCard(CARD_ACCESS);
            cardPct.setText("");
            cardTitle.setText("Allow access");
            cardBody.setText("Android asks once per player. On the next screen, stay on the drive's top folder and tap \"Use this folder\", then \"Allow\".");
            cardBtn.setText("Allow access to " + (status.needsAccessName == null ? "the drive" : status.needsAccessName));
        } else {
            radar.setMode(DriveView.SEARCHING);
            buildCard(CARD_SEARCH);
            cardPct.setText("");
            cardTitle.setText(ready.isEmpty() ? "Plug in your player" : files + removals + " ready to send");
            cardBody.setText("1. Connect the player to this phone with a USB OTG cable or adapter.\n"
                    + "2. On a Rockbox player, it switches to USB disk mode by itself (hold a button while plugging in if it charges only).\n"
                    + "3. RockSync spots it here automatically.");
        }
    }

    private String shortVersion(String v) {
        // "3.15" or "a1b2c3-221207" style builds
        return v.length() > 14 ? v.substring(0, 14) : v;
    }

    private void onCardButton() {
        switch (shownCard) {
            case CARD_ACCESS:
                requestAccess(status.needsAccess);
                break;
            case CARD_READY: startSync(); break;
            case CARD_SYNCING: WorkService.stopSync(this); break;
            case CARD_DONE:
                doneDismissed = true;
                WorkService.SYNC.finished = false;
                refreshSync();
                break;
        }
    }

    private void requestAccess(android.os.storage.StorageVolume v) {
        try { startActivityForResult(Device.accessIntent(v), REQ_TREE); }
        catch (Exception e) { toast("Couldn't open the access screen"); }
    }

    private void startSync() {
        if (ThemeInstaller.busy) { toast("Wait for the theme to finish first"); return; }
        if (Exporter.STATE.running) { toast("Wait until the music is saved on this device first"); return; }
        doneDismissed = false;
        WorkService.SYNC.running = true;   // show the syncing card straight away
        WorkService.SYNC.total = 0;
        WorkService.SYNC.done = 0;
        WorkService.SYNC.bytesDone = 0;
        WorkService.SYNC.bytesTotal = 0;
        WorkService.SYNC.current = "Starting…";
        WorkService.sync(this);
        refreshSync();
    }

    @Override public void onSyncProgress() {
        refreshSync();
        refreshQueueBanner();
    }

    @Override public void onFileSent(boolean video) {
        if (radar != null) radar.ping(video);
    }

    // ================================================================ Player tab

    private LinearLayout playerConnected, playerNone;
    private TextView playerName, playerSpace, crumbs, folderNote;
    private StorageBar playerBar;
    private TextView[] segs = new TextView[3];
    private int seg = 0;
    private final List<String> browseStack = new ArrayList<>();
    private EntryAdapter entries;
    private ImageButton upBtn;
    private Button playerSave;
    /** The player folder on screen (null while loading or when it doesn't exist). */
    private String shownFolder;
    private int loadToken;

    private View buildPlayer() {
        FrameLayout page = new FrameLayout(this);

        playerNone = Ui.col(this);
        playerNone.setGravity(Gravity.CENTER);
        playerNone.setPadding(dp(24), 0, dp(24), dp(40));
        DriveView mini = new DriveView(this);
        playerNone.addView(mini, Ui.lp(-1, -2));
        TextView nt = Ui.title(this, "No player connected", 20);
        nt.setPadding(0, dp(18), 0, dp(4));
        playerNone.addView(nt);
        TextView ns = Ui.text(this, "Plug in your Rockbox player to see and manage what's on it.", 14, Ui.DIM);
        ns.setGravity(Gravity.CENTER);
        playerNone.addView(ns);
        page.addView(playerNone, new FrameLayout.LayoutParams(-1, -1));

        playerConnected = Ui.col(this);
        LinearLayout head = Ui.col(this);
        head.setPadding(dp(20), dp(20), dp(20), 0);
        playerName = Ui.text(this, "", 13, Ui.DIM);
        head.addView(playerName);
        head.addView(Ui.title(this, "On your player", 26));
        playerConnected.addView(head);

        LinearLayout sp = Ui.col(this);
        sp.setBackground(Ui.round(Ui.CARD, Ui.LINE, 16, this));
        sp.setPadding(dp(14), dp(14), dp(14), dp(12));
        playerBar = new StorageBar(this);
        sp.addView(playerBar, Ui.lp(-1, dp(10)));
        playerSpace = Ui.text(this, "", 12, Ui.SOFT);
        playerSpace.setPadding(0, dp(8), 0, 0);
        sp.addView(playerSpace);
        LinearLayout.LayoutParams spl = Ui.lp(-1, -2);
        spl.setMargins(dp(16), dp(12), dp(16), 0);
        playerConnected.addView(sp, spl);

        LinearLayout segRow = Ui.row(this);
        segRow.setBackground(Ui.round(Ui.CARD, Ui.LINE, 14, this));
        segRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] names = {"Music", "Videos", "All files"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            segs[i] = Ui.text(this, names[i], 14, Ui.DIM);
            segs[i].setGravity(Gravity.CENTER);
            segs[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { seg = k; browseStack.clear(); loadFolder(); }
            });
            segRow.addView(segs[i], Ui.lp(0, dp(40), 1));
        }
        LinearLayout.LayoutParams sgl = Ui.lp(-1, -2);
        sgl.setMargins(dp(16), dp(12), dp(16), 0);
        playerConnected.addView(segRow, sgl);

        LinearLayout crumbRow = Ui.row(this);
        crumbRow.setPadding(dp(12), dp(6), dp(20), 0);
        upBtn = new ImageButton(this);
        upBtn.setImageDrawable(new Ui.Icon(this, Ui.IC_BACK, Ui.TEXT, 18));
        upBtn.setBackground(Ui.pressable(Ui.round(0, 0, 20, this), this));
        upBtn.setContentDescription("Up one folder");
        upBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!browseStack.isEmpty()) { browseStack.remove(browseStack.size() - 1); loadFolder(); }
            }
        });
        crumbRow.addView(upBtn, Ui.lp(dp(40), dp(40)));
        crumbs = Ui.text(this, "", 13, Ui.DIM);
        crumbs.setSingleLine(true);
        crumbs.setEllipsize(TextUtils.TruncateAt.START);
        crumbRow.addView(crumbs, Ui.lp(0, -2, 1));
        playerConnected.addView(crumbRow);

        FrameLayout lb = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setPadding(dp(8), 0, dp(8), dp(12));
        list.setClipToPadding(false);
        entries = new EntryAdapter();
        list.setAdapter(entries);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> a, View v, int pos, long id) {
                Device.Entry e = entries.items.get(pos);
                if (e.isDir()) { browseStack.add(e.docId); loadFolder(); }
                else fileMenu(e);
            }
        });
        lb.addView(list, new FrameLayout.LayoutParams(-1, -1));
        folderNote = Ui.text(this, "", 14, Ui.DIM);
        folderNote.setGravity(Gravity.CENTER);
        folderNote.setPadding(dp(40), dp(40), dp(40), 0);
        lb.addView(folderNote, new FrameLayout.LayoutParams(-1, -2));
        playerConnected.addView(lb, Ui.lp(-1, 0, 1));
        playerSave = Ui.button(this, "Save this folder to this device", false);
        playerSave.setOnClickListener(v -> {
            if (Exporter.STATE.running) { Exporter.stop = true; return; }
            if (shownFolder == null) { toast("There's no folder to save here"); return; }
            saveToDevice(shownFolder);
        });
        LinearLayout.LayoutParams psl = Ui.lp(-1, dp(48));
        psl.setMargins(dp(16), dp(4), dp(16), dp(10));
        playerConnected.addView(playerSave, psl);
        page.addView(playerConnected, new FrameLayout.LayoutParams(-1, -1));
        return page;
    }

    private void refreshPlayer() {
        if (playerConnected == null) return;
        Device.Player p = status.player;
        playerNone.setVisibility(p == null ? View.VISIBLE : View.GONE);
        playerConnected.setVisibility(p == null ? View.GONE : View.VISIBLE);
        if (p == null) return;
        updatePlayerHeader();
        loadFolder();
    }

    private void updatePlayerHeader() {
        Device.Player p = status.player;
        if (p == null || playerName == null) return;
        playerName.setText(p.rockbox ? p.name + " · Rockbox" : p.name);
        if (p.capacity > 0) {
            playerBar.set(1f - p.free / (float) p.capacity);
            playerSpace.setText(Ui.size(p.capacity - p.free) + " used · " + Ui.size(p.free) + " free");
        } else {
            playerBar.set(0);
            playerSpace.setText(p.free >= 0 ? Ui.size(p.free) + " free" : "");
        }
    }

    private String segRootRel() {
        return seg == 0 ? prefs.musicFolder() : seg == 1 ? prefs.videoFolder() : "";
    }

    private void loadFolder() {
        final Device.Player p = status.player;
        if (p == null) return;
        for (int i = 0; i < 3; i++) {
            boolean on = i == seg;
            int col = i == 0 ? Ui.ORANGE : i == 1 ? Ui.ACCENT : Ui.TEXT;
            int bg = i == 0 ? Ui.ORANGE_BG : i == 1 ? Ui.ACCENT_BG : Ui.LINE;
            segs[i].setTextColor(on ? col : Ui.DIM);
            segs[i].setTypeface(on ? Ui.medium() : android.graphics.Typeface.DEFAULT);
            segs[i].setBackground(on ? Ui.round(bg, 0, 10, this) : null);
        }
        final String rootRel = segRootRel();
        final String docId = browseStack.isEmpty() ? null : browseStack.get(browseStack.size() - 1);
        upBtn.setVisibility(browseStack.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        final int token = ++loadToken;
        shownFolder = null;
        folderNote.setText("Loading…");
        folderNote.setVisibility(View.VISIBLE);
        entries.items = new ArrayList<>();
        entries.notifyDataSetChanged();
        io.execute(new Runnable() {
            @Override public void run() {
                ContentResolver cr = getContentResolver();
                String id = docId;
                String note = null;
                if (id == null) {
                    if (rootRel.isEmpty()) id = p.rootId;
                    else {
                        // find the folder case-insensitively, one level at a time
                        String cur = p.rootId;
                        for (String part : rootRel.split("/")) {
                            Device.Entry e = Device.child(cr, p, cur, part);
                            if (e == null || !e.isDir()) { cur = null; break; }
                            cur = e.docId;
                        }
                        id = cur;
                        if (id == null) note = "No \"" + rootRel + "\" folder yet. Synced " + (seg == 0 ? "music" : "videos") + " will go there.";
                    }
                }
                final List<Device.Entry> got = new ArrayList<>();
                if (id != null) for (Device.Entry e : Device.list(cr, p, id)) if (e.name != null && !e.name.startsWith(".")) got.add(e);
                Collections.sort(got, new Comparator<Device.Entry>() {
                    @Override public int compare(Device.Entry a, Device.Entry b) {
                        if (a.isDir() != b.isDir()) return a.isDir() ? -1 : 1;
                        return a.name.compareToIgnoreCase(b.name);
                    }
                });
                final String path = id == null ? rootRel : p.pathOf(id);
                final String folderId = id;
                final String fnote = note != null ? note : got.isEmpty() ? "This folder is empty" : null;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (token != loadToken) return;
                        shownFolder = folderId;
                        crumbs.setText(path.isEmpty() ? "Top of the player" : path.replace("/", " › "));
                        entries.items = got;
                        entries.notifyDataSetChanged();
                        folderNote.setText(fnote == null ? "" : fnote);
                        folderNote.setVisibility(fnote == null ? View.GONE : View.VISIBLE);
                    }
                });
            }
        });
    }

    private class EntryAdapter extends BaseAdapter {
        List<Device.Entry> items = new ArrayList<>();
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override public View getView(int pos, View v, ViewGroup parent) {
            LinearLayout row;
            if (v == null) {
                row = Ui.row(MainActivity.this);
                row.setPadding(dp(12), dp(10), dp(8), dp(10));
                row.setMinimumHeight(dp(60));
                ImageView ic = new ImageView(MainActivity.this);
                row.addView(ic, Ui.lp(dp(24), dp(24)));
                LinearLayout words = Ui.col(MainActivity.this);
                words.setPadding(dp(14), 0, dp(8), 0);
                TextView t = Ui.text(MainActivity.this, "", 15, Ui.TEXT);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                words.addView(t);
                TextView s = Ui.text(MainActivity.this, "", 12, Ui.DIM);
                words.addView(s);
                row.addView(words, Ui.lp(0, -2, 1));
                ImageView chev = new ImageView(MainActivity.this);
                row.addView(chev, Ui.lp(dp(18), dp(18)));
                v = row;
            } else row = (LinearLayout) v;
            Device.Entry e = items.get(pos);
            ImageView ic = (ImageView) row.getChildAt(0);
            LinearLayout words = (LinearLayout) row.getChildAt(1);
            ImageView chev = (ImageView) row.getChildAt(2);
            String ext = Downloader.extOf(e.name);
            boolean vid = ext.equals("mpg") || ext.equals("mpeg") || ext.equals("mp4") || ext.equals("avi") || ext.equals("mkv") || ext.equals("m2v");
            int kind = e.isDir() ? Ui.IC_FOLDER : vid ? Ui.IC_VIDEO : Ui.IC_MUSIC;
            int col = e.isDir() ? (seg == 1 ? Ui.ACCENT : Ui.ORANGE) : Ui.SOFT;
            ic.setImageDrawable(new Ui.Icon(MainActivity.this, kind, col, 22));
            ((TextView) words.getChildAt(0)).setText(e.name);
            boolean marked = store.hasPlayerRemoval(e.docId);
            ((TextView) words.getChildAt(1)).setText(e.isDir() ? "Folder" : marked ? "Will be removed at next sync" : Ui.size(e.size));
            ((TextView) words.getChildAt(1)).setTextColor(marked ? Ui.BAD : Ui.DIM);
            chev.setImageDrawable(new Ui.Icon(MainActivity.this, e.isDir() ? Ui.IC_CHEVRON : Ui.IC_MORE, Ui.DIM, 18));
            row.setBackground(Ui.pressable(Ui.round(0, 0, 12, MainActivity.this), MainActivity.this));
            return v;
        }
    }

    private void fileMenu(final Device.Entry e) {
        final Device.Player p = status.player;
        if (p == null) return;
        final boolean marked = store.hasPlayerRemoval(e.docId);
        String[] opts = {marked ? "Keep it (cancel removal)" : "Remove at next sync", "Delete now", "Copy to phone"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(e.name)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        if (marked) {
                            for (Item i : store.snapshot()) if (i.isRemoval() && e.docId.equals(i.deviceDocId)) store.remove(i);
                        } else {
                            Item it = new Item();
                            it.kind = Item.REMOVE;
                            it.source = Item.FROM_PLAYER;
                            it.deviceDocId = e.docId;
                            it.devicePath = p.pathOf(e.docId);
                            it.title = e.name;
                            it.state = Item.READY;
                            store.add(it);
                            toast("Will be removed at the next sync");
                        }
                        entries.notifyDataSetChanged();
                    } else if (which == 1) {
                        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("Delete " + e.name + "?")
                                .setMessage("It's removed from the player straight away. This can't be undone.")
                                .setPositiveButton("Delete", (d2, w2) -> io.execute(() -> {
                                    boolean ok = Device.delete(getContentResolver(), p, e.docId);
                                    main.post(() -> { toast(ok ? "Deleted" : "Couldn't delete it"); loadFolder(); scanNow(); });
                                }))
                                .setNegativeButton("Cancel", null).show();
                    } else copyToPhone(p, e);
                }).show();
    }

    private void copyToPhone(final Device.Player p, final Device.Entry e) {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 10);
            toast("Allow storage, then try again");
            return;
        }
        toast("Copying to Downloads/RockSync…");
        io.execute(() -> {
            String msg;
            try {
                ContentResolver cr = getContentResolver();
                InputStream in = cr.openInputStream(p.docUri(e.docId));
                OutputStream out;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, e.name);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RockSync");
                    Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    out = cr.openOutputStream(u);
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RockSync");
                    dir.mkdirs();
                    out = new FileOutputStream(new File(dir, e.name));
                }
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                out.close();
                in.close();
                msg = "Saved to Downloads/RockSync";
            } catch (Exception ex) {
                msg = "Couldn't copy: " + ex.getMessage();
            }
            final String m = msg;
            main.post(() -> toast(m));
        });
    }

    // ================================================================ settings

    private void openSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout f = Ui.col(this);
        f.setPadding(dp(22), dp(12), dp(22), dp(8));
        sv.addView(f);

        f.addView(section("Music format"));
        final RadioGroup mg = new RadioGroup(this);
        for (int i = 0; i < Prefs.MUSIC_FORMATS.length; i++) {
            RadioButton r = radio(Prefs.MUSIC_FORMAT_NAMES[i]);
            r.setId(100 + i);
            mg.addView(r);
            if (Prefs.MUSIC_FORMATS[i].equals(prefs.musicFormat())) mg.check(r.getId());
        }
        f.addView(mg);

        f.addView(section("Video format"));
        final RadioGroup vg = new RadioGroup(this);
        RadioButton v1 = radio("Rockbox video (.mpg, plays in Rockbox's video player)");
        v1.setId(200);
        RadioButton v2 = radio("MP4 (keep YouTube's file)");
        v2.setId(201);
        vg.addView(v1);
        vg.addView(v2);
        vg.check(prefs.rockboxVideo() ? 200 : 201);
        f.addView(vg);

        f.addView(section("Player screen size (for video)"));
        final RadioGroup sg = new RadioGroup(this);
        for (int i = 0; i < Prefs.SCREENS.length; i++) {
            String label = Prefs.SCREEN_NAMES[i];
            if (i == 0) label += " · now " + prefs.lastPlayerScreen().replace("x", "×");
            RadioButton r = radio(label);
            r.setId(300 + i);
            sg.addView(r);
            if (Prefs.SCREENS[i].equals(prefs.screen())) sg.check(r.getId());
        }
        f.addView(sg);

        f.addView(section("Folders on the player"));
        final EditText mf = field(prefs.musicFolder(), "Music folder");
        f.addView(label("Music goes in"));
        f.addView(mf);
        final EditText vf = field(prefs.videoFolder(), "Video folder");
        f.addView(label("Videos go in"));
        f.addView(vf);
        final CheckBox artists = check("Put songs in a folder for each artist", prefs.artistFolders());
        f.addView(artists);
        final CheckBox keep = check("Keep a copy on the phone after syncing", prefs.keepCopies());
        f.addView(keep);

        f.addView(section("Play on this device"));
        final TextView where = Ui.text(this, prefs.exportTree() == null ? "Save music and videos into a folder here, so any music app can play them."
                : "Saved in " + Exporter.folderName(prefs.exportTree()), 14, Ui.SOFT);
        f.addView(where);
        final CheckBox auto = check("Save every new download there too", prefs.autoExport());
        auto.setVisibility(prefs.exportTree() == null ? View.GONE : View.VISIBLE);
        f.addView(auto);
        final Button choose = Ui.button(this, prefs.exportTree() == null ? "Choose folder" : "Change folder", false);
        LinearLayout.LayoutParams chl = Ui.lp(-1, dp(48));
        chl.topMargin = dp(8);
        f.addView(choose, chl);
        final AlertDialog[] dialog = new AlertDialog[1];
        choose.setOnClickListener(v -> {
            if (Exporter.STATE.running) { toast("Wait until saving is done first"); return; }
            saveAfterPick = false;
            // Keep the other choices made on this screen
            dialog[0].getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            pickExportFolder();
        });

        f.addView(section("YouTube downloader"));
        final TextView ver = Ui.text(this, "", 14, Ui.SOFT);
        f.addView(ver);
        io.execute(() -> {
            final String v = new Downloader(this).version();
            main.post(() -> ver.setText(v == null ? "yt-dlp: set up on the first download" : "yt-dlp " + v + ". It updates itself twice a day."));
        });
        final Button upd = Ui.button(this, "Update now", false);
        LinearLayout.LayoutParams ul = Ui.lp(-1, dp(48));
        ul.topMargin = dp(8);
        f.addView(upd, ul);
        upd.setOnClickListener(v -> {
            upd.setEnabled(false);
            upd.setText("Updating…");
            io.execute(() -> {
                String m;
                try { m = "Up to date: yt-dlp " + new Downloader(this).updateNow(); }
                catch (Exception e) { m = "Update failed: " + WorkService.shortError(e); }
                final String fm = m;
                main.post(() -> { upd.setEnabled(true); upd.setText("Update now"); ver.setText(fm); });
            });
        });
        f.addView(section("App updates"));
        f.addView(Ui.text(this, "RockSync " + versionName() + " checks GitHub for a newer build each time it opens (every few hours) and shows an Update button on the Sync screen.", 14, Ui.SOFT));
        final Button appUpd = Ui.button(this, "Check for updates now", false);
        LinearLayout.LayoutParams aul = Ui.lp(-1, dp(48));
        aul.topMargin = dp(8);
        f.addView(appUpd, aul);
        appUpd.setOnClickListener(v -> { toast("Checking…"); Updater.check(this, false); });

        TextView about = Ui.text(this, "RockSync " + versionName() + " · Downloads use yt-dlp and FFmpeg. Only download what you have the right to keep.", 12, Ui.DIM);
        about.setPadding(0, dp(16), 0, 0);
        f.addView(about);

        dialog[0] = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Settings")
                .setView(sv)
                .setPositiveButton("Save", (d, w) -> {
                    int m = mg.getCheckedRadioButtonId() - 100;
                    if (m >= 0 && m < Prefs.MUSIC_FORMATS.length) prefs.setMusicFormat(Prefs.MUSIC_FORMATS[m]);
                    prefs.setRockboxVideo(vg.getCheckedRadioButtonId() == 200);
                    int s = sg.getCheckedRadioButtonId() - 300;
                    if (s >= 0 && s < Prefs.SCREENS.length) prefs.setScreen(Prefs.SCREENS[s]);
                    prefs.setMusicFolder(mf.getText().toString());
                    prefs.setVideoFolder(vf.getText().toString());
                    prefs.setArtistFolders(artists.isChecked());
                    prefs.setKeepCopies(keep.isChecked());
                    if (prefs.exportTree() != null) prefs.setAutoExport(auto.isChecked());
                    updateChoiceLabels();
                    refreshSaveRow();
                    if (tab == TAB_PLAYER) { browseStack.clear(); loadFolder(); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    private TextView section(String s) {
        TextView t = Ui.title(this, s, 16);
        t.setTextColor(Ui.ACCENT);
        t.setPadding(0, dp(16), 0, dp(4));
        return t;
    }

    private TextView label(String s) {
        TextView t = Ui.text(this, s, 13, Ui.DIM);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    private RadioButton radio(String s) {
        RadioButton r = new RadioButton(this);
        r.setText(s);
        r.setTextColor(Ui.TEXT);
        r.setTextSize(14);
        r.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        r.setMinHeight(dp(44));
        return r;
    }

    private CheckBox check(String s, boolean on) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setChecked(on);
        c.setTextColor(Ui.TEXT);
        c.setTextSize(14);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        c.setMinHeight(dp(44));
        return c;
    }

    private EditText field(String val, String hint) {
        EditText e = new EditText(this);
        e.setText(val);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        e.setBackground(Ui.round(Ui.CARD, Ui.LINE, 12, this));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        return e;
    }

    // ================================================================ results

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_PICK) {
            int added = 0;
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) { addPicked(data.getClipData().getItemAt(i).getUri()); added++; }
            } else if (data.getData() != null) { addPicked(data.getData()); added++; }
            if (added > 0) {
                toast(added == 1 ? "Added to the queue" : added + " added to the queue");
                WorkService.kick(this);
            }
        } else if (req == REQ_EXPORT) {
            onExportFolder(data.getData());
        } else if (req == REQ_TREE) {
            Uri tree = data.getData();
            if (tree == null) return;
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception e) { toast("Android didn't give access. Try again."); return; }
            String id = DocumentsContract.getTreeDocumentId(tree);
            if (id.startsWith("primary:")) toast("That's the phone's own storage. Pick the USB drive instead.");
            else if (!id.endsWith(":")) toast("Tip: choosing the drive's top folder works best");
            scanNow();
        }
    }

    // ================================================================ small views and helpers

    /** Thin progress line for queue cards. */
    private static class LineBar extends View {
        float pct;
        int color = Ui.ACCENT;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        LineBar(Context c) { super(c); }

        void set(float pct, int color) { this.pct = pct; this.color = color; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth(), r = h / 2;
            p.setColor(Ui.BG);
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, p);
            p.setColor(color);
            if (pct < 0) {
                long t = System.currentTimeMillis() % 1400;
                float x = t / 1400f * (w * 1.3f) - w * 0.3f;
                c.drawRoundRect(new RectF(Math.max(0, x), 0, Math.min(w, x + w * 0.3f), h), r, r, p);
                postInvalidateOnAnimation();
            } else c.drawRoundRect(new RectF(0, 0, Math.max(h, w * Math.min(100, pct) / 100f), h), r, r, p);
        }
    }

    /** Storage bar (used part tinted). */
    private static class StorageBar extends View {
        float used;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        StorageBar(Context c) { super(c); }

        void set(float used) { this.used = Math.max(0, Math.min(1, used)); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth(), r = h / 2;
            p.setColor(Ui.LINE);
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, p);
            p.setColor(used > 0.92f ? Ui.ORANGE : Ui.DIM);
            if (used > 0) c.drawRoundRect(new RectF(0, 0, Math.max(h, w * used), h), r, r, p);
        }
    }

    private ImageButton roundIconButton(int icon, int color, String desc) {
        ImageButton b = new ImageButton(this);
        b.setImageDrawable(new Ui.Icon(this, icon, color, 20));
        b.setBackground(Ui.pressable(Ui.round(Ui.CARD, Ui.LINE, 22, this), this));
        b.setContentDescription(desc);
        return b;
    }

    void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (search != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(float v) { return Ui.dp(this, v); }
}
