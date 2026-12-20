package com.ferry.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The "Queue download" form. Opened by the browser when a site starts a download, or from
 * Share > Queue download in any other app. Asks the file name, folder, what to do if the name
 * is taken and Wi-Fi only, all now, then adds it to the queue, so the queue can run unattended.
 * Several links shared at once are queued together with the same answers.
 */
public class QueueShareActivity extends Activity {

    private String ua, cookie, referer, knownName, knownMime;
    private long knownSize = -1;

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"']+");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        // from the browser: everything about the download is already known
        ua = in.getStringExtra("ua");
        cookie = in.getStringExtra("cookie");
        referer = in.getStringExtra("referer");
        knownName = in.getStringExtra("name");
        knownMime = in.getStringExtra("mime");
        knownSize = in.getLongExtra("size", -1);
        String text = in.hasExtra("url") ? in.getStringExtra("url") : in.getStringExtra(Intent.EXTRA_TEXT);
        final List<String> urls = new ArrayList<>();
        if (text != null) {
            Matcher m = URL.matcher(text);
            while (m.find()) {
                String u = m.group();
                while (u.endsWith(".") || u.endsWith(",") || u.endsWith(")")) u = u.substring(0, u.length() - 1);
                if (!urls.contains(u)) urls.add(u);
            }
        }
        if (urls.isEmpty()) {
            Toast.makeText(this, "No link to download in what was shared", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        MainActivity.askStorage(this);
        showForm(urls);
    }

    private void showForm(final List<String> urls) {
        final boolean single = urls.size() == 1;
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(8), pad, 0);

        // where it goes: this phone, or the PC running Ferry Dock
        box.addView(label("Save to"));
        final android.widget.RadioGroup where = new android.widget.RadioGroup(this);
        final android.widget.RadioButton phone = new android.widget.RadioButton(this);
        phone.setText("This phone");
        phone.setId(View.generateViewId());
        final android.widget.RadioButton pc = new android.widget.RadioButton(this);
        pc.setId(View.generateViewId());
        where.addView(phone);
        where.addView(pc);
        box.addView(where);

        box.addView(label(single ? "File name" : urls.size() + " links: each keeps the name the server gives it"));
        final EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        name.setText(single ? DownloadQueue.cleanName(knownName != null ? knownName
                : android.webkit.URLUtil.guessFileName(urls.get(0), null, null)) : "");
        name.setEnabled(single);
        if (single) box.addView(name);
        final TextView sizeLine = label("");
        if (single) box.addView(sizeLine);

        final TextView folderLabel = label("");
        box.addView(folderLabel);
        final EditText folder = new EditText(this);
        folder.setSingleLine(true);
        folder.setHint("e.g. Videos");
        folder.setText(DownloadQueue.lastFolder(this));
        box.addView(folder);

        final CheckBox skip = new CheckBox(this);
        skip.setText("Skip it if a file with this name is already there (otherwise keep both)");
        skip.setChecked(!DownloadQueue.lastKeepBoth(this));
        box.addView(skip);

        final CheckBox wifi = new CheckBox(this);
        wifi.setText("Wi-Fi only (waits for Wi-Fi)");
        wifi.setChecked(DownloadQueue.lastWifi(this));
        box.addView(wifi);

        final int ahead = DownloadQueue.pending(this);
        final TextView aheadLine = label("");
        box.addView(aheadLine);

        // what the form shows for each choice
        final Runnable update = () -> {
            boolean toPc = pc.isChecked();
            pc.setText(PcLink.paired(this) ? "My PC: " + PcLink.name(this) : "My PC (set up…)");
            folderLabel.setText(toPc ? "Folder inside the PC's download folder (leave empty for the folder itself)"
                    : "Save in Download/ (leave empty for Download itself)");
            wifi.setVisibility(toPc ? View.GONE : View.VISIBLE);
            aheadLine.setText(toPc ? "The PC downloads it, one file at a time. This phone can sleep."
                    : ahead == 0 ? "Starts right away." : ahead + (ahead == 1 ? " download" : " downloads") + " ahead in the queue.");
        };
        boolean lastPc = PcLink.paired(this) && getSharedPreferences("pc", MODE_PRIVATE).getBoolean("lastToPc", false);
        (lastPc ? pc : phone).setChecked(true);
        update.run();
        where.setOnCheckedChangeListener((g, id) -> {
            if (id == pc.getId() && !PcLink.paired(this)) {
                phone.setChecked(true);
                PcLink.setup(this, () -> { pc.setChecked(true); update.run(); });
            }
            update.run();
        });

        final android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);

        final String[] probed = {knownName, knownMime, String.valueOf(knownSize)};
        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Queue download")
                .setView(sv)
                .setPositiveButton("Add to queue", (x, w) -> {
                    List<DownloadQueue.Item> items = new ArrayList<>();
                    String f = folder.getText().toString().trim().replaceAll("^/+|/+$", "");
                    StringBuilder clean = new StringBuilder();
                    for (String part : f.split("/+")) if (!part.trim().isEmpty()) {
                        if (clean.length() > 0) clean.append('/');
                        clean.append(DownloadQueue.cleanName(part));
                    }
                    for (String u : urls) {
                        DownloadQueue.Item it = new DownloadQueue.Item();
                        it.url = u;
                        it.userAgent = ua; it.cookie = cookie; it.referer = referer;
                        it.folder = clean.toString();
                        it.keepBoth = !skip.isChecked();
                        it.wifiOnly = wifi.isChecked();
                        if (single) {
                            String n = name.getText().toString().trim();
                            it.name = DownloadQueue.cleanName(n.isEmpty() ? android.webkit.URLUtil.guessFileName(u, null, null) : n);
                            it.mime = probed[1];
                            try { it.size = Long.parseLong(probed[2]); } catch (Exception ignored) { }
                        } else {
                            it.name = DownloadQueue.cleanName(android.webkit.URLUtil.guessFileName(u, null, null));
                        }
                        items.add(it);
                    }
                    getSharedPreferences("pc", MODE_PRIVATE).edit().putBoolean("lastToPc", pc.isChecked()).apply();
                    if (pc.isChecked()) {
                        sendToPc(items, !single);
                    } else if (!single) {
                        // ask each server for its real file name before queueing
                        Toast.makeText(this, "Queueing " + items.size() + " downloads…", Toast.LENGTH_SHORT).show();
                        final android.content.Context app = getApplicationContext();
                        new Thread(() -> {
                            for (DownloadQueue.Item it : items) {
                                String[] p = DownloadQueue.probe(it.url, null, null, null);
                                it.name = p[0]; it.mime = p[1];
                                try { it.size = Long.parseLong(p[2]); } catch (Exception ignored) { }
                            }
                            DownloadQueue.add(app, items);
                        }).start();
                    } else {
                        DownloadQueue.add(this, items);
                        Toast.makeText(this, ahead == 0 ? "Downloading " + items.get(0).name
                                : "Queued " + items.get(0).name + " (" + ahead + " ahead)", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Show queue", (x, w) -> startActivity(new Intent(this, QueueActivity.class)))
                .create();
        d.setOnDismissListener(x -> { if (!sending) finish(); });
        d.show();

        if (single && knownName != null) {
            sizeLine.setText(knownSize > 0 ? "Size: " + DownloadQueue.size(knownSize) : "");
        } else if (single) {
            // fill in the real file name and size from the server while the form is open
            sizeLine.setText("Checking the file…");
            final String original = name.getText().toString();
            new Thread(() -> {
                String[] p = DownloadQueue.probe(urls.get(0), ua, cookie, referer);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    probed[0] = p[0]; probed[1] = p[1]; probed[2] = p[2];
                    if (name.getText().toString().equals(original)) name.setText(p[0]);
                    long sz = -1;
                    try { sz = Long.parseLong(p[2]); } catch (Exception ignored) { }
                    sizeLine.setText(sz > 0 ? "Size: " + DownloadQueue.size(sz) : "");
                });
            }).start();
        }
    }

    private boolean sending;

    /** Hands the downloads to Ferry Dock. If the PC can't be reached, offers this phone instead. */
    private void sendToPc(final List<DownloadQueue.Item> items, final boolean probeNames) {
        sending = true;
        final android.content.Context app = getApplicationContext();
        Toast.makeText(this, "Sending to " + PcLink.name(this) + "…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            if (probeNames) for (DownloadQueue.Item it : items) {
                String[] p = DownloadQueue.probe(it.url, it.userAgent, it.cookie, it.referer);
                it.name = p[0]; it.mime = p[1];
            }
            try {
                int ahead = PcLink.send(app, items);
                runOnUiThread(() -> {
                    Toast.makeText(app, "Sent to " + PcLink.name(app) + (ahead > 0 ? " (" + ahead + " ahead)" : ""), Toast.LENGTH_LONG).show();
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    AlertDialog fail = new AlertDialog.Builder(this)
                            .setTitle("Couldn't reach " + PcLink.name(this))
                            .setMessage((e.getMessage() != null ? e.getMessage() + ". " : "")
                                    + "Is Ferry Dock running, and is this phone on the same Wi-Fi?")
                            .setPositiveButton("Save on this phone", (x, w) -> {
                                for (DownloadQueue.Item it : items) it.wifiOnly = DownloadQueue.lastWifi(this);
                                DownloadQueue.add(app, items);
                                Toast.makeText(app, "Queued on this phone", Toast.LENGTH_SHORT).show();
                            })
                            .setNeutralButton("Try again", (x, w) -> { sendToPc(items, false); })
                            .setNegativeButton("Cancel", null)
                            .create();
                    fail.setOnDismissListener(x -> { if (!sending) finish(); });
                    sending = false;
                    fail.show();
                });
            }
        }).start();
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setPadding(0, dp(8), 0, 0);
        return v;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
