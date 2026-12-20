package com.pocketbar.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Moves the download queue along: Android says a download finished, so the
 * next one starts. Also takes new items from private browsing, and gets the
 * queue going again after a restart.
 */
public class DownloadQueueReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        final String action = i.getAction();
        final String items = i.getStringExtra("items");
        new Thread(() -> {
            try {
                if (DownloadQueue.ACTION_ADD.equals(action) && items != null) {
                    DownloadQueue.add(app, DownloadQueue.parse(items));
                } else {
                    DownloadQueue.pump(app);
                }
            } finally {
                pr.finish();
            }
        }).start();
    }
}
