package com.forceuninstall.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import io.github.muntashirakon.adb.android.AdbMdns;

/**
 * Pairing without a second screen: while this runs it watches for the "Pair device with pairing code"
 * dialog in Wireless debugging (it announces itself on the local network), then puts a reply box in
 * the notification so the 6-digit code can be typed without leaving Settings.
 */
public class PairingService extends Service {

    static final String CHANNEL = "pairing";
    static final int NOTE_ID = 1;
    static final String ACTION_START = "start", ACTION_CODE = "code", ACTION_STOP = "stop";
    static final String KEY_CODE = "code";

    /** The main screen listens to this to update itself. */
    interface Listener {
        void onPairingStatus(String text, boolean done, boolean ok);
    }

    static volatile Listener listener;
    static volatile boolean running;

    private final Handler main = new Handler(Looper.getMainLooper());
    private AdbMdns mdns;
    private volatile int port = -1;
    private volatile boolean busy;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            finish(null, false);
            return START_NOT_STICKY;
        }
        if (ACTION_CODE.equals(action)) {
            Bundle r = RemoteInput.getResultsFromIntent(intent);
            CharSequence code = r == null ? null : r.getCharSequence(KEY_CODE);
            if (code != null) pair(code.toString());
            return START_NOT_STICKY;
        }
        // Start (or restart) looking for the pairing dialog
        running = true;
        channel();
        startForeground(NOTE_ID, waiting());
        status("Waiting: in Wireless debugging, tap \"Pair device with pairing code\".", false, false);
        if (mdns == null) {
            mdns = new AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING, (host, p) -> main.post(() -> {
                if (busy) return;
                if (p > 0) {
                    port = p;
                    notifyNow(askForCode(null));
                    status("Pairing code dialog found. Pull down your notifications and type the 6-digit code there.", false, false);
                } else {
                    port = -1;
                    notifyNow(waiting());
                }
            }));
        }
        mdns.start();
        return START_NOT_STICKY;
    }

    private void pair(String code) {
        final int p = port;
        if (p <= 0) {
            notifyNow(waiting());
            return;
        }
        busy = true;
        notifyNow(simple("Pairing…", "Hang on a second."));
        new Thread(() -> {
            String err = null;
            try {
                Adb adb = Adb.get(this);
                adb.pairWith(p, code);
                try {
                    adb.ensureConnected();
                } catch (Exception ignored) {
                    // Paired is what matters; the main screen connects when it opens.
                }
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String error = err;
            main.post(() -> {
                busy = false;
                if (error == null) {
                    finish("Paired! Go back to Force Uninstall.", true);
                } else {
                    notifyNow(askForCode("That didn't work (" + error + "). Check the code and try again."));
                    status("Pairing failed: " + error, false, false);
                }
            });
        }).start();
    }

    private void finish(String message, boolean ok) {
        if (mdns != null) mdns.stop();
        running = false;
        stopForeground(true);
        if (message != null) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.notify(NOTE_ID + 1, builder().setContentTitle(message)
                    .setContentText("Tap to open Force Uninstall.").setAutoCancel(true).build());
            status(message, true, ok);
        } else {
            status("Pairing stopped.", true, false);
        }
        stopSelf();
    }

    private void status(String text, boolean done, boolean ok) {
        Listener l = listener;
        if (l != null) main.post(() -> l.onPairingStatus(text, done, ok));
    }

    // ---- notifications ----

    private void channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    private void notifyNow(Notification n) {
        getSystemService(NotificationManager.class).notify(NOTE_ID, n);
    }

    private Notification.Builder builder() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this).setPriority(Notification.PRIORITY_MAX);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        b.setSmallIcon(R.drawable.ic_note)
                .setOnlyAlertOnce(false)
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE));
        return b;
    }

    private Notification simple(String title, String text) {
        return builder().setContentTitle(title).setContentText(text).build();
    }

    private Notification waiting() {
        Intent stop = new Intent(this, PairingService.class).setAction(ACTION_STOP);
        return builder()
                .setContentTitle("Looking for the pairing code…")
                .setContentText("Settings › Developer options › Wireless debugging › Pair device with pairing code")
                .setStyle(new Notification.BigTextStyle().bigText(
                        "Open Settings › Developer options › Wireless debugging and tap \"Pair device with pairing code\". "
                                + "A box to type the code will appear here."))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop",
                        PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
    }

    private Notification askForCode(String problem) {
        Intent reply = new Intent(this, PairingService.class).setAction(ACTION_CODE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent pi = PendingIntent.getService(this, 1, reply, flags);
        RemoteInput input = new RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build();
        Notification.Action action = new Notification.Action.Builder(null, "Enter pairing code", pi)
                .addRemoteInput(input).build();
        return builder()
                .setContentTitle(problem == null ? "Pairing code dialog found" : "Pairing failed")
                .setContentText(problem == null ? "Tap \"Enter pairing code\" and type the code shown in Settings." : problem)
                .setOngoing(true)
                .addAction(action)
                .build();
    }
}
