package com.pocketbar.launcher;

import android.annotation.TargetApi;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Runs while ClassicDesk is out on the monitor (Extend or External only). It notices the
 * monitor being unplugged (back to the tablet), and in External only turns the tablet's
 * screen back off after the tablet wakes and is unlocked.
 */
@TargetApi(26)
public class DockService extends Service {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private DisplayManager dm;

    private final DisplayManager.DisplayListener displays = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayChanged(int id) { }
        @Override public void onDisplayRemoved(int id) {
            // give Android a moment: a dock can briefly drop the monitor while it renegotiates
            ui.postDelayed(() -> {
                if (Dock.active(DockService.this) && Dock.monitor(DockService.this) == null) {
                    Dock.toTablet(DockService.this, false);
                }
            }, 1500);
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!Dock.ONLY.equals(Dock.mode(c))) return;
            String a = i.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                // Android turns the panel back on when it wakes, whatever we did
                Dock.prefs(c).edit().putBoolean("panelOff", false).apply();
                return;
            }
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            boolean unlocked = Intent.ACTION_USER_PRESENT.equals(a) || !km.isKeyguardLocked();
            // locked: leave the tablet screen on so it can be unlocked; dark again once it is
            if (unlocked) ui.postDelayed(() -> Dock.darkAgain(c), 1200);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        dm.registerDisplayListener(displays, ui);
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screen, f);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Intent back = new Intent(this, DockReceiver.class).setAction(Dock.ACTION).putExtra("mode", Dock.MIRROR);
        PendingIntent pi = PendingIntent.getBroadcast(this, 1, back, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Compat.notification(this, "dock", "Monitor")
                .setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("Monitor: " + Dock.name(Dock.mode(this)))
                .setContentText("ClassicDesk is on the monitor. Tap to go back to the tablet.")
                .setContentIntent(pi)
                .setOngoing(true);
        startForeground(41, b.build());
        if (Dock.monitor(this) == null) Dock.toTablet(this, false);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        dm.unregisterDisplayListener(displays);
        unregisterReceiver(screen);
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
