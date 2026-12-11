package com.pocketbar.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Switches the monitor mode from outside PocketBar: ClassicDesk sends "mirror" when it
 * closes on the monitor (Log Off, Shut Down), and the notification's tap does the same.
 */
public class DockReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Dock.supported() || !Dock.ACTION.equals(i.getAction())) return;
        String mode = i.getStringExtra("mode");
        if (mode == null || Dock.MIRROR.equals(mode)) {
            if (Dock.active(c)) Dock.toTablet(c, i.getBooleanExtra("closeDesk", true));
        } else if (Dock.EXTEND.equals(mode) || Dock.ONLY.equals(mode)) {
            Dock.apply(c, mode);
        }
    }
}
