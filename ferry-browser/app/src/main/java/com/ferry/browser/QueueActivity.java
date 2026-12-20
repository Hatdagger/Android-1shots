package com.ferry.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** The download queue: what's downloading now, what's next, and what finished or failed. */
public class QueueActivity extends Activity {

    private static final int BG = 0xFF202124, BAR = 0xFF2B2C30, ROW = 0xFF2F3034, FG = 0xFFE8EAED, DIM = 0xFF9AA0A6, ACCENT = 0xFFFB8C3C;

    private LinearLayout list;
    private TextView pauseBtn, summary;
    private final Handler h = new Handler();
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); fetchPc(); h.postDelayed(this, 1000); }
    };
    private volatile org.json.JSONObject pcState;
    private volatile boolean pcFetching, pcDown;

    /** Asks Ferry Dock for its queue in the background; the next refresh shows it. */
    private void fetchPc() {
        if (pcFetching || !PcLink.paired(this)) return;
        pcFetching = true;
        new Thread(() -> {
            org.json.JSONObject o = PcLink.list(getApplicationContext());
            pcDown = o == null;
            if (o != null) pcState = o;
            pcFetching = false;
        }).start();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(BG);

        LinearLayout top = new LinearLayout(this);
        top.setBackgroundColor(BAR);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(10), dp(8), dp(10));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Download queue");
        title.setTextColor(FG);
        title.setTextSize(20);
        summary = new TextView(this);
        summary.setTextColor(DIM);
        summary.setTextSize(13);
        titles.addView(title);
        titles.addView(summary);
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        pauseBtn = pill("", v -> { DownloadQueue.setPaused(this, !DownloadQueue.isPaused(this)); refresh(); });
        top.addView(pauseBtn);
        TextView clear = pill("Clear finished", v -> { DownloadQueue.clearFinished(this); refresh(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(6);
        top.addView(clear, lp);
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(10), dp(10), dp(10), dp(10));
        sv.addView(list);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(col);
    }

    @Override protected void onResume() {
        super.onResume();
        new Thread(() -> { DownloadQueue.pump(getApplicationContext()); runOnUiThread(this::refresh); }).start();
        h.post(tick);
    }

    @Override protected void onPause() {
        h.removeCallbacks(tick);
        super.onPause();
    }

    private TextView pill(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(FG);
        t.setTextSize(13);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(0xFF3C3D42);
        g.setCornerRadius(dp(16));
        t.setBackground(g);
        t.setOnClickListener(l);
        return t;
    }

    private void refresh() {
        List<DownloadQueue.Item> items = DownloadQueue.load(this);
        boolean paused = DownloadQueue.isPaused(this);
        int left = 0;
        for (DownloadQueue.Item it : items) if (DownloadQueue.WAITING.equals(it.status) || DownloadQueue.RUNNING.equals(it.status)) left++;
        summary.setText(items.isEmpty() ? "Nothing queued. Downloads you start in Ferry, or share to Queue download, show up here."
                : (left == 0 ? "All done" : left + " left") + (paused ? "  ·  paused" : ""));
        pauseBtn.setText(paused ? "Resume" : "Pause after this one");

        list.removeAllViews();
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        int pos = 0;
        for (final DownloadQueue.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(ROW);
            g.setCornerRadius(dp(10));
            row.setBackground(g);

            TextView name = new TextView(this);
            name.setText(it.shownName());
            name.setTextColor(FG);
            name.setTextSize(15);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(name);

            String st;
            int color = DIM;
            ProgressBar pb = null;
            if (DownloadQueue.RUNNING.equals(it.status)) {
                long[] q = DownloadQueue.queryLong(dm, it.dmId);
                pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
                if (q != null && q[0] == DownloadManager.STATUS_PAUSED) { st = it.wifiOnly ? "Waiting for Wi-Fi" : "Waiting for the network"; pb.setIndeterminate(true); }
                else if (q != null && q[3] > 0) { st = (q[2] * 100 / q[3]) + "%  ·  " + DownloadQueue.size(q[2]) + " of " + DownloadQueue.size(q[3]); pb.setMax(1000); pb.setProgress((int) (q[2] * 1000 / q[3])); }
                else if (q != null && q[2] > 0) { st = "Downloading  ·  " + DownloadQueue.size(q[2]); pb.setIndeterminate(true); }
                else { st = "Starting"; pb.setIndeterminate(true); }
                color = ACCENT;
            } else if (DownloadQueue.WAITING.equals(it.status)) {
                pos++;
                st = "#" + pos + " in line" + (it.size > 0 ? "  ·  " + DownloadQueue.size(it.size) : "")
                        + (it.wifiOnly ? "  ·  Wi-Fi only" : "") + (it.tries > 0 && it.error != null ? "  ·  retrying: " + it.error : "");
            } else if (DownloadQueue.DONE.equals(it.status)) {
                st = "Done  ·  Download/" + it.relPath();
                color = 0xFF81C995;
            } else if (DownloadQueue.SKIPPED.equals(it.status)) {
                st = "Skipped: " + it.error;
            } else {
                st = "Failed: " + it.error;
                color = 0xFFF28B82;
            }
            TextView s = new TextView(this);
            s.setText(st);
            s.setTextColor(color);
            s.setTextSize(12);
            row.addView(s);
            if (pb != null) row.addView(pb, new LinearLayout.LayoutParams(-1, dp(8)));
            row.setOnClickListener(v -> itemMenu(it));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(8);
            list.addView(row, lp);
        }
        if (PcLink.paired(this)) addPcRows();
    }

    private void addPcRows() {
        TextView head = new TextView(this);
        head.setTextColor(FG);
        head.setTextSize(16);
        head.setPadding(dp(4), dp(14), dp(4), dp(8));
        org.json.JSONObject st = pcState;
        String extra = pcDown ? "  ·  not reachable (is Ferry Dock running?)"
                : st != null && st.optBoolean("paused") ? "  ·  paused" : "";
        head.setText("On " + PcLink.name(this) + extra);
        list.addView(head);
        if (st == null) return;
        org.json.JSONArray arr = st.optJSONArray("items");
        if (arr == null || arr.length() == 0) {
            TextView e = new TextView(this);
            e.setText("Nothing queued on the PC. Pick \"My PC\" when you download.");
            e.setTextColor(DIM);
            e.setPadding(dp(4), 0, dp(4), 0);
            list.addView(e);
            return;
        }
        int pos = 0;
        for (int k = 0; k < arr.length(); k++) {
            final org.json.JSONObject it = arr.optJSONObject(k);
            if (it == null) continue;
            String status = it.optString("status");
            long done = it.optLong("done"), total = it.optLong("total");
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(ROW);
            g.setCornerRadius(dp(10));
            row.setBackground(g);
            TextView name = new TextView(this);
            name.setText("🖥  " + it.optString("name"));
            name.setTextColor(FG);
            name.setTextSize(15);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(name);
            String line;
            int color = DIM;
            ProgressBar pb = null;
            switch (status) {
                case "downloading":
                    color = ACCENT;
                    pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                    pb.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
                    if (total > 0) { line = (done * 100 / total) + "%  ·  " + DownloadQueue.size(done) + " of " + DownloadQueue.size(total); pb.setMax(1000); pb.setProgress((int) (done * 1000 / total)); }
                    else { line = "Downloading  ·  " + DownloadQueue.size(done); pb.setIndeterminate(true); }
                    break;
                case "waiting": pos++; line = "#" + pos + " in line" + (it.optInt("tries") > 0 ? "  ·  retrying: " + it.optString("error") : ""); break;
                case "done": line = "Done  ·  " + it.optString("path"); color = 0xFF81C995; break;
                case "skipped": line = "Skipped: " + it.optString("error"); break;
                default: line = "Failed: " + it.optString("error"); color = 0xFFF28B82; break;
            }
            TextView s2 = new TextView(this);
            s2.setText(line);
            s2.setTextColor(color);
            s2.setTextSize(12);
            row.addView(s2);
            if (pb != null) row.addView(pb, new LinearLayout.LayoutParams(-1, dp(8)));
            row.setOnClickListener(v -> pcItemMenu(it));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(8);
            list.addView(row, lp);
        }
    }

    private void pcItemMenu(final org.json.JSONObject it) {
        final long id = it.optLong("id");
        String status = it.optString("status");
        final List<String> n = new ArrayList<>(), acts = new ArrayList<>();
        if (status.equals("failed") || status.equals("skipped")) { n.add("Try again"); acts.add("retry"); }
        if (status.equals("waiting")) { n.add("Move to the front"); acts.add("front"); n.add("Move up"); acts.add("up"); n.add("Move down"); acts.add("down"); }
        n.add(status.equals("downloading") ? "Cancel download" : status.equals("waiting") ? "Take out of queue" : "Remove from list"); acts.add("remove");
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(it.optString("name"))
                .setItems(n.toArray(new String[0]), (d, i) -> new Thread(() -> {
                    try { PcLink.action(getApplicationContext(), id, acts.get(i)); }
                    catch (Exception e) { runOnUiThread(() -> Toast.makeText(this, "Couldn't reach the PC", Toast.LENGTH_SHORT).show()); }
                    pcFetching = false;
                    fetchPc();
                }).start())
                .show();
    }

    private void itemMenu(final DownloadQueue.Item it) {
        List<String> n = new ArrayList<>();
        final List<Runnable> a = new ArrayList<>();
        boolean waiting = DownloadQueue.WAITING.equals(it.status), running = DownloadQueue.RUNNING.equals(it.status);
        if (DownloadQueue.DONE.equals(it.status)) {
            n.add("Open"); a.add(() -> open(it));
        }
        if (DownloadQueue.FAILED.equals(it.status) || DownloadQueue.SKIPPED.equals(it.status)) {
            n.add("Try again"); a.add(() -> DownloadQueue.retry(this, it.id));
        }
        if (waiting) {
            n.add("Move to the front"); a.add(() -> DownloadQueue.move(this, it.id, -1000));
            n.add("Move up"); a.add(() -> DownloadQueue.move(this, it.id, -1));
            n.add("Move down"); a.add(() -> DownloadQueue.move(this, it.id, 1));
        }
        n.add("Copy link address"); a.add(() -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link", it.url));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        n.add(running ? "Cancel download" : waiting ? "Take out of queue" : "Remove from list");
        a.add(() -> DownloadQueue.remove(this, it.id));
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(it.shownName())
                .setItems(n.toArray(new String[0]), (d, i) -> { a.get(i).run(); refresh(); })
                .show();
    }

    private void open(DownloadQueue.Item it) {
        Uri uri = ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).getUriForDownloadedFile(it.dmId);
        if (uri == null) { Toast.makeText(this, "The file isn't there any more", Toast.LENGTH_SHORT).show(); return; }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, it.mime != null ? it.mime : "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            Toast.makeText(this, "No app opens this kind of file", Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
