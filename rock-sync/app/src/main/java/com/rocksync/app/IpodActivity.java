package com.rocksync.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Guided "Install Rockbox on an iPod" screen.
 *
 * Step 1 talks to the iPod directly over USB (like Rockbox Utility's ipodpatcher): optionally converts a
 * Mac-formatted iPod to FAT32, backs up Apple's firmware, and adds the Rockbox bootloader.
 * Step 2 (after a replug, so Android mounts the iPod as a drive again) copies the Rockbox files onto it.
 */
public class IpodActivity extends Activity {
    private static final String ACTION_PERM = "com.rocksync.app.USB_PERMISSION";
    private static final int APPLE = 0x05ac;
    private static final int REQ_TREE = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private TextView stepView, titleView, bodyView, statusView;
    private Ui.GlowBar bar;
    private LinearLayout buttons;

    private UsbManager usb;
    private UsbDevice dev;
    private UsbMsd disk;
    private IpodPatcher ip;
    /** True while something is writing to the iPod: back is blocked and the screen stays on. */
    private volatile boolean busy;
    /** Step 1 done (or skipped); now waiting for the iPod to come back as a drive. */
    private boolean waitingForDrive;
    /** Rockbox target of the iPod we read in step 1 (null until then). */
    private String target;
    private volatile boolean destroyed;
    /** The iPod was unplugged while a job was running. */
    private volatile boolean detachedWhileBusy;
    /** Removable drives that were mounted before the replug in step 2 (the iPod is the new one). */
    private java.util.Set<String> drivesBefore;
    /** The folder picker just answered and its result is on screen; don't re-scan over it when the screen resumes. */
    private boolean skipResumeCheck;
    private android.os.PowerManager.WakeLock wake;

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        usb = (UsbManager) getSystemService(USB_SERVICE);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        getWindow().getDecorView().setBackgroundColor(Ui.BG);

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);

        LinearLayout top = Ui.row(this);
        top.setPadding(dp(8), dp(8), dp(16), dp(4));
        ImageButton back = new ImageButton(this);
        back.setImageDrawable(new Ui.Icon(this, Ui.IC_CLOSE, Ui.SOFT, 22));
        back.setBackground(null);
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back, Ui.lp(dp(48), dp(48)));
        TextView h = Ui.title(this, "Install Rockbox on an iPod", 20);
        top.addView(h, Ui.lp(0, -2, 1));
        root.addView(top);

        ScrollView sv = new ScrollView(this);
        LinearLayout f = Ui.col(this);
        f.setPadding(dp(20), dp(8), dp(20), dp(24));
        sv.addView(f);
        root.addView(sv, Ui.lp(-1, 0, 1));

        stepView = Ui.text(this, "", 13, Ui.ACCENT);
        stepView.setTypeface(Ui.display());
        f.addView(stepView);
        titleView = Ui.title(this, "", 24);
        titleView.setPadding(0, dp(4), 0, dp(8));
        f.addView(titleView);
        bodyView = Ui.text(this, "", 15, Ui.SOFT);
        bodyView.setLineSpacing(0, 1.15f);
        f.addView(bodyView);

        bar = new Ui.GlowBar(this);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams bl = Ui.lp(-1, dp(22));
        bl.topMargin = dp(18);
        f.addView(bar, bl);
        statusView = Ui.text(this, "", 13, Ui.DIM);
        statusView.setPadding(0, dp(6), 0, 0);
        f.addView(statusView);

        buttons = Ui.col(this);
        buttons.setPadding(0, dp(18), 0, 0);
        f.addView(buttons);

        TextView foot = Ui.text(this, "Uses Rockbox's own bootloader and release files from download.rockbox.org. "
                + "Works on iPod 1G–5.5G (Video), Mini, Photo/Color and Nano 1G. Not the iPod Classic or Nano 2G and later.", 12, Ui.DIM);
        foot.setPadding(dp(20), dp(6), dp(20), dp(14));
        root.addView(foot);
        setContentView(root);

        IntentFilter fl = new IntentFilter(ACTION_PERM);
        fl.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        fl.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbEvents, fl, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbEvents, fl);

        showFind();
    }

    @Override protected void onResume() {
        super.onResume();
        if (skipResumeCheck) { skipResumeCheck = false; return; }
        if (waitingForDrive && !busy) checkDrive();
        else if (!busy && ip == null && disk == null) showFind();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        try { unregisterReceiver(usbEvents); } catch (Exception ignored) { }
        main.removeCallbacksAndMessages(null);
        bg(this::closeDisk);
        io.shutdown();
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (busy) { toast("Please wait. Stopping now could damage the iPod's firmware."); return; }
        super.onBackPressed();
    }

    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (ACTION_PERM.equals(a)) {
                if (!busy && ip == null) showFind();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (dev != null && d != null && d.getDeviceName().equals(dev.getDeviceName())) {
                    if (busy) {
                        // the worker will fail on its own and say so; remember to start over afterwards
                        detachedWhileBusy = true;
                        return;
                    }
                    bg(IpodActivity.this::closeDisk);
                    ip = null;
                    dev = null;
                    if (waitingForDrive) main.postDelayed(IpodActivity.this::checkDrive, 1500);
                    else showFind();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                if (busy) return;
                if (waitingForDrive) main.postDelayed(IpodActivity.this::checkDrive, 2500);
                else if (ip == null) showFind();
            }
        }
    };

    // ------------------------------------------------------------------ screens

    private void screen(String step, String title, String body) {
        stepView.setText(step);
        titleView.setText(title);
        bodyView.setText(body);
        buttons.removeAllViews();
        bar.setVisibility(View.GONE);
        statusView.setText("");
    }

    private Button addButton(String label, boolean primary, View.OnClickListener l) {
        Button b = Ui.button(this, label, primary);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = Ui.lp(-1, -2);
        p.topMargin = dp(10);
        buttons.addView(b, p);
        return b;
    }

    private void addNote(String s, int color) {
        TextView t = Ui.text(this, s, 13, color);
        t.setPadding(0, dp(14), 0, 0);
        buttons.addView(t);
    }

    /** Step 1a: find the iPod on USB and get permission. */
    private void showFind() {
        if (destroyed || busy) return;
        waitingForDrive = false;
        dev = findIpod();
        if (dev == null) {
            screen("STEP 1 OF 2", "Plug in your iPod",
                    "Connect the iPod to this phone with its 30-pin cable and a USB OTG adapter. "
                            + "The iPod should show \"Do not disconnect\" (or a big check mark).\n\n"
                            + "If the iPod doesn't turn on or isn't seen, the phone may not give it enough power. "
                            + "A powered USB hub helps.");
            addButton("Look again", false, v -> showFind());
            Device.Status s = Device.scan(this);
            if (s.player != null || s.needsAccess != null) {
                addNote("Already installed the bootloader? You can copy the Rockbox files to the iPod now.", Ui.DIM);
                addButton("Copy Rockbox files only", false, v -> { waitingForDrive = true; checkDrive(); });
            }
            return;
        }
        if (!usb.hasPermission(dev)) {
            screen("STEP 1 OF 2", "iPod found",
                    "Android needs your OK before RockSync can talk to the iPod directly. Tap below and allow access.");
            addButton("Allow USB access", true, v -> askPermission());
            return;
        }
        screen("STEP 1 OF 2", "Ready to read the iPod",
                "RockSync will read the iPod's firmware to see which model it is and how it's set up. Nothing is changed yet.\n\n"
                        + "While RockSync reads it, the iPod disappears from Android's Files. That's normal.");
        addButton("Read the iPod", true, v -> readIpod());
    }

    private UsbDevice findIpod() {
        for (UsbDevice d : usb.getDeviceList().values())
            if (d.getVendorId() == APPLE && UsbMsd.storageInterface(d) != null) return d;
        return null;
    }

    private void askPermission() {
        Intent i = new Intent(ACTION_PERM).setPackage(getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, i, flags | PendingIntent.FLAG_UPDATE_CURRENT);
        usb.requestPermission(dev, pi);
    }

    private void readIpod() {
        final UsbDevice d = dev;
        if (d == null) { showFind(); return; }
        if (WorkService.SYNC.running) { toast("Wait for the sync to finish first"); return; }
        working("Reading the iPod…");
        bg(() -> {
            try {
                closeDisk();
                UsbMsd m = new UsbMsd(usb, d);
                disk = m;
                m.start();
                IpodPatcher p = new IpodPatcher(m);
                p.readPartInfo();
                p.readDirectory();
                ip = p;
                main.post(this::showInfo);
            } catch (Exception e) {
                closeDisk();
                fail("Couldn't read the iPod", e, true);
            }
        });
    }

    /** Step 1b: what we found, and the install button. */
    private void showInfo() {
        if (destroyed || ip == null) return;
        busy = false;
        setKeepOn(false);
        long gb = disk.blockCount * disk.blockSize / 1000_000_000L;
        StringBuilder sb = new StringBuilder();
        sb.append(ip.modelstr);
        if (gb > 0) sb.append(" · ").append(gb).append(" GB");
        sb.append("\nFormat: ").append(ip.macpod ? "Mac (HFS+). RockSync must convert it to Windows format (FAT32) first." : "Windows (FAT32)");
        sb.append("\nRockbox bootloader: ").append(ip.hasBootloader() ? "installed" : "not installed");
        if (!ip.supported()) {
            screen("STEP 1 OF 2", "This iPod can't be set up here", sb + "\n\nRockSync's installer only handles iPods that "
                    + "Rockbox installs the classic way. Use Rockbox Utility on a computer instead.");
            addButton("Done", false, v -> finish());
            return;
        }
        target = ip.target;
        final File bk0 = backupFile(false);
        if (pendingMarker().exists()) {
            screen("STEP 1 OF 2", "The last install was interrupted", sb + "\n\nRockSync was changing this iPod's firmware when it "
                    + "stopped. Put Apple's firmware back from the backup first, then install again.");
            if (bk0 != null) {
                addButton("Restore Apple firmware backup", true, v -> confirmRestore(bk0));
            } else {
                addNote("No firmware backup for this iPod was found on this phone. Restore the iPod with iTunes on a computer, "
                        + "then run this installer again.", Ui.ORANGE);
                addButton("Done", false, v -> finish());
            }
            return;
        }
        screen("STEP 1 OF 2", ip.hasBootloader() ? "Rockbox is set up on this iPod" : "Ready to install Rockbox", sb.toString());
        if (ip.macpod) {
            addNote("Converting erases every song, video and file on the iPod. Apple's firmware is kept.", Ui.ORANGE);
            addButton("Erase, convert and install Rockbox", true, v -> confirmErase());
        } else {
            addButton(ip.hasBootloader() ? "Update the bootloader and Rockbox" : "Install Rockbox", true, v -> install(false));
            if (ip.hasBootloader()) {
                addButton("Copy Rockbox files only", false, v -> finishStep1());
                addButton("Remove Rockbox bootloader", false, v -> confirmRemove());
            }
        }
        final File bk = bk0;
        if (bk != null) addButton("Restore Apple firmware backup", false, v -> confirmRestore(bk));
        addNote("Your music stays where it is (unless the iPod needs converting). A copy of Apple's firmware is saved on this phone first.", Ui.DIM);
    }

    private void confirmErase() {
        final EditText e = new EditText(this);
        e.setHint("ERASE");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(dp(22), dp(4), dp(22), 0);
        TextView t = Ui.text(this, "Everything on the iPod will be erased: music, videos, photos and files. This can't be undone. "
                + "Type ERASE to go ahead.", 14, Ui.SOFT);
        wrap.addView(t);
        wrap.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Erase the iPod?")
                .setView(wrap)
                .setPositiveButton("Erase", (d, w) -> {
                    if ("ERASE".equals(e.getText().toString().trim().toUpperCase(java.util.Locale.ROOT))) install(true);
                    else toast("Not erased. Type ERASE to confirm.");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmRemove() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Remove the Rockbox bootloader?")
                .setMessage("The iPod will start Apple's firmware again. The Rockbox files stay on it until you delete the .rockbox folder.")
                .setPositiveButton("Remove", (d, w) -> runRaw("Removing the bootloader", () -> {
                    ip.readPartInfo();
                    ip.readDirectory();
                    ip.removeBootloader();
                    ip.readDirectory();
                }, "Bootloader removed. Unplug the iPod and it will start Apple's firmware."))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmRestore(final File bk) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Restore Apple's firmware?")
                .setMessage("Puts back the firmware partition exactly as it was when RockSync first backed it up (" + bk.getName() + ").")
                .setPositiveButton("Restore", (d, w) -> runRaw("Restoring the firmware", () -> {
                    try (InputStream in = new FileInputStream(bk)) { ip.restore(in, bk.length(), this::progress); }
                    ip.readPartInfo();
                    ip.readDirectory();
                    pendingMarker().delete();
                }, "Firmware restored. Unplug the iPod and it will start Apple's firmware."))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface RawJob { void run() throws Exception; }

    private void runRaw(String what, RawJob job, String doneMsg) {
        if (ip == null || disk == null) { showFind(); return; }
        working(what + "…");
        bg(() -> {
            try {
                job.run();
                main.post(() -> {
                    busy = false;
                    setKeepOn(false);
                    toast(doneMsg);
                    showInfo();
                });
            } catch (Exception e) {
                fail(what + " failed", e, true);
            }
        });
    }

    // ------------------------------------------------------------------ step 1: bootloader

    private void install(final boolean convert) {
        if (ip == null || disk == null) { showFind(); return; }
        working("Getting the Rockbox download list…");
        final String tgt = ip.target;
        final File marker = pendingMarker();
        bg(() -> {
            try {
                RockboxInstaller.Release r = RockboxInstaller.find(tgt);
                File cache = new File(getCacheDir(), "rockbox");
                cache.mkdirs();
                byte[] boot = RockboxInstaller.get(r.bootloaderUrl, 4 << 20, this::progress);
                byte[] code = ip.checkBootloader(boot);
                // Fetch Rockbox itself now too, so step 2 doesn't need anything else from the internet
                RockboxInstaller.download(r.buildUrl, new File(cache, "rockbox-" + tgt + ".zip"), "Downloading Rockbox " + r.version, this::progress);
                try {
                    RockboxInstaller.download(r.fontsUrl, new File(cache, "rockbox-fonts.zip"), "Downloading fonts", this::progress);
                } catch (IOException fontsFailed) {
                    new File(cache, "rockbox-fonts.zip").delete();
                }

                // Re-read right before writing, so we act on what's on the disk now
                ip.readPartInfo();
                ip.readDirectory();
                if (convert) {
                    ip.convertToFat32(this::progress);
                    ip.readPartInfo();
                    ip.readDirectory();
                }
                File bk = backupFile(false);
                if (bk == null) {
                    bk = backupFile(true);
                    File part = new File(bk.getPath() + ".part");
                    try (OutputStream out = new FileOutputStream(part)) { ip.backup(out, this::progress); }
                    if (!part.renameTo(bk)) throw new IOException("Couldn't save the firmware backup");
                }
                if (!marker.getParentFile().exists()) marker.getParentFile().mkdirs();
                if (!marker.createNewFile() && !marker.exists()) throw new IOException("Couldn't save the install state");
                ip.readPartInfo();
                ip.readDirectory();
                ip.addBootloader(code, this::progress);
                ip.readDirectory();
                if (!ip.hasBootloader()) throw new IOException("The bootloader didn't stick");
                marker.delete();
                main.post(this::finishStep1);
            } catch (Exception e) {
                fail("Install stopped", e, true);
            }
        });
    }

    /** Lets go of the iPod and asks for a replug so Android mounts it as a drive. */
    private void finishStep1() {
        if (destroyed) return;
        busy = false;
        setKeepOn(false);
        bg(this::closeDisk);
        ip = null;
        waitingForDrive = true;
        // The iPod is held raw right now, so it isn't among these; after the replug it's the new drive
        drivesBefore = Device.mountedUuids(this);
        screen("STEP 2 OF 2", "Unplug the iPod, then plug it back in",
                "The bootloader is in. Now RockSync needs the iPod as a normal drive to copy Rockbox onto it.\n\n"
                        + "1. Unplug the iPod.\n"
                        + "2. If it shows a Rockbox message saying it can't load rockbox.ipod, that's expected: Rockbox isn't copied yet.\n"
                        + "3. Plug it back in. It goes into disk mode on its own.");
        addButton("I've plugged it back in", true, v -> checkDrive());
    }

    // ------------------------------------------------------------------ step 2: files

    /**
     * Finds the iPod among the drives Android has mounted. Drives RockSync already knows that aren't an iPod (the
     * tablet's SD card, say) are passed over, never offered as the iPod.
     */
    private void checkDrive() {
        if (destroyed || busy) return;
        waitingForDrive = true;
        main.removeCallbacks(recheck);
        Device.Player ipod = null, maybe = null;
        android.os.storage.StorageVolume ask = null;
        int askScore = -1;
        StringBuilder seen = new StringBuilder();
        for (android.os.storage.StorageVolume v : Device.removableVolumes(this)) {
            String uuid = v.getUuid(), state = v.getState(), desc = String.valueOf(v.getDescription(this));
            seen.append("\n• ").append(desc).append(" (").append(state).append(")");
            if (uuid == null || !android.os.Environment.MEDIA_MOUNTED.equals(state)) continue;
            boolean isNew = drivesBefore != null && !drivesBefore.contains(uuid.toUpperCase(java.util.Locale.ROOT));
            Uri tree = Device.grantedTree(getContentResolver(), uuid);
            if (tree != null) {
                Device.Player p = Device.open(this, tree);
                if (p == null) continue;
                if (looksLikeIpod(p)) { ipod = p; break; }
                if (isNew) maybe = p;
                continue;
            }
            String d = desc.toLowerCase(java.util.Locale.ROOT);
            int score = (isNew ? 4 : 0) + (d.contains("ipod") || d.contains("apple") ? 2 : 0) + (d.contains("usb") ? 1 : 0)
                    - (d.contains("sd card") ? 1 : 0);
            if (score > askScore) { askScore = score; ask = v; }
        }
        if (ipod != null) { showCopy(ipod); return; }
        if (maybe != null) { confirmDrive(maybe); return; }
        if (ask != null) {
            screen("STEP 2 OF 2", "Let RockSync use the iPod drive",
                    "Android shows a drive called \"" + ask.getDescription(this) + "\". If that's the iPod, tap below, then tap "
                            + "\"Use this folder\" and \"Allow\" on its top folder.\n\nDrives Android sees right now:" + seen);
            final android.os.storage.StorageVolume v = ask;
            addButton("Allow access to " + ask.getDescription(this), true, x -> {
                try { startActivityForResult(Device.accessIntent(v), REQ_TREE); }
                catch (Exception e) { toast("This phone has no folder picker"); }
            });
            addButton("Choose the iPod drive myself", false, x -> pickDrive());
            addButton("Look again", false, x -> checkDrive());
            return;
        }
        screen("STEP 2 OF 2", "Waiting for the iPod drive",
                "Plug the iPod in. It can take up to a minute for Android to show it as a drive.\n\n"
                        + "If the iPod shows text instead of \"Do not disconnect\", unplug it, hold MENU and SELECT until it "
                        + "restarts, then hold SELECT and PLAY to enter disk mode, and plug it in.\n\n"
                        + (seen.length() > 0 ? "Drives Android sees right now:" + seen : "Android doesn't see any removable drive right now."));
        addButton("Look again", false, v -> checkDrive());
        addButton("Choose the iPod drive myself", false, v -> pickDrive());
        main.postDelayed(recheck, 3000);
    }

    /** Opens Android's folder picker so the person can point at the iPod's top folder themselves. */
    private void pickDrive() {
        main.removeCallbacks(recheck);
        try { startActivityForResult(Device.accessIntent(null), REQ_TREE); }
        catch (Exception e) { toast("This phone has no folder picker"); }
    }

    /** A drive that has no iPod_Control folder: only use it when the person says it's the iPod. */
    private void confirmDrive(final Device.Player p) {
        main.removeCallbacks(recheck);
        screen("STEP 2 OF 2", "Is " + p.name + " the iPod?",
                "This drive has no iPod_Control folder, so RockSync can't tell on its own. Rockbox will be copied into a "
                        + ".rockbox folder on it. Only say yes if this is the iPod.");
        addButton("No, look again", true, v -> checkDrive());
        addButton("Choose the iPod drive myself", false, v -> pickDrive());
        addButton("Yes, it's the iPod", false, v -> showCopy(p));
    }

    private boolean looksLikeIpod(Device.Player p) {
        if (p.target != null) return p.target.toLowerCase(java.util.Locale.ROOT).startsWith("ipod");
        Device.Entry c = Device.child(getContentResolver(), p, p.rootId, "iPod_Control");
        return c != null && c.isDir();
    }

    private final Runnable recheck = () -> { if (waitingForDrive && !busy && !destroyed) checkDrive(); };

    private void showCopy(final Device.Player p) {
        main.removeCallbacks(recheck);
        final String onDrive = p.target != null ? p.target.toLowerCase(java.util.Locale.ROOT) : null;
        if (target != null && onDrive != null && !onDrive.equals(target)) {
            screen("STEP 2 OF 2", "That's a different player",
                    p.name + " has Rockbox for " + onDrive + ", but the iPod you set up needs " + target
                            + ". Unplug the other player and plug in the iPod.");
            addButton("Look again", true, v -> checkDrive());
            return;
        }
        final String tgt = target != null ? target : onDrive;
        if (tgt == null) {
            screen("STEP 2 OF 2", "Which iPod is this?",
                    "RockSync doesn't know this iPod's model yet. Unplug it, plug it back in, and run step 1 (Read the iPod) first.");
            addButton("Start over", true, v -> { waitingForDrive = false; showFind(); });
            return;
        }
        File zip = new File(new File(getCacheDir(), "rockbox"), "rockbox-" + tgt + ".zip");
        screen("STEP 2 OF 2", "Copy Rockbox onto the iPod",
                "Found " + p.name + ". RockSync will copy Rockbox" + (zip.exists() ? "" : " (downloading it first)")
                        + " into a hidden .rockbox folder. Your music isn't touched.");
        addButton("Copy Rockbox", true, v -> copyFiles(p, tgt));
    }

    private void copyFiles(final Device.Player p, final String tgt) {
        working("Getting Rockbox ready…");
        bg(() -> {
            try {
                File cache = new File(getCacheDir(), "rockbox");
                cache.mkdirs();
                File zip = new File(cache, "rockbox-" + tgt + ".zip");
                File fonts = new File(cache, "rockbox-fonts.zip");
                if (!zip.exists()) {
                    RockboxInstaller.Release r = RockboxInstaller.find(tgt);
                    RockboxInstaller.download(r.buildUrl, zip, "Downloading Rockbox " + r.version, this::progress);
                    try { RockboxInstaller.download(r.fontsUrl, fonts, "Downloading fonts", this::progress); }
                    catch (IOException ignored) { fonts.delete(); }
                }
                RockboxInstaller.Unpacker u = new RockboxInstaller.Unpacker(getContentResolver(), p);
                int n = u.unpack(zip, "Copying Rockbox", this::progress);
                boolean gotFonts = false;
                if (fonts.exists()) { u.unpack(fonts, "Copying fonts", this::progress); gotFonts = true; }
                if (n == 0) throw new IOException("The Rockbox download was empty");
                final boolean f = gotFonts;
                main.post(() -> showDone(tgt, f));
            } catch (Exception e) {
                fail("Copying stopped", e, false);
            }
        });
    }

    private void showDone(String tgt, boolean fonts) {
        busy = false;
        setKeepOn(false);
        waitingForDrive = false;
        new File(new File(getCacheDir(), "rockbox"), "rockbox-" + tgt + ".zip").delete();
        new File(new File(getCacheDir(), "rockbox"), "rockbox-fonts.zip").delete();
        screen("DONE", "Rockbox is on your iPod",
                "Eject the iPod before unplugging it (pull down the notifications and tap Eject on the USB drive), then unplug it. "
                        + "It restarts into Rockbox.\n\n"
                        + "To start Apple's firmware instead, slide Hold on while the iPod starts.\n\n"
                        + "RockSync syncs to it like any Rockbox player from now on."
                        + (fonts ? "" : "\n\nThe font pack didn't download, so Rockbox has only its built-in font."));
        addButton("Done", true, v -> finish());
    }

    // ------------------------------------------------------------------ helpers

    private void working(String what) {
        busy = true;
        detachedWhileBusy = false;
        setKeepOn(true);
        buttons.removeAllViews();
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(-1);
        statusView.setText(what);
    }

    /** Called from the worker thread. percent < 0 = unknown. */
    private void progress(final String what, final int pct) {
        main.post(() -> {
            if (!busy) return;
            bar.setProgress(pct);
            statusView.setText(pct >= 0 ? what + " · " + pct + "%" : what + "…");
        });
    }

    /**
     * Shows a problem. rawFailure = something went wrong while talking to the iPod directly: then we let go of it,
     * because the in-memory layout may no longer match the disk, and the person reads it again from scratch.
     */
    private void fail(final String title, final Exception e, final boolean rawFailure) {
        final String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        if (rawFailure) { closeDisk(); ip = null; }   // runs on the worker thread, like every other closeDisk
        main.post(() -> {
            busy = false;
            setKeepOn(false);
            if (destroyed) return;
            String help = rawFailure
                    ? "\n\nUnplug the iPod, plug it back in and tap Start over. If RockSync was in the middle of changing the "
                    + "firmware, it will offer to restore Apple's firmware from the backup on this phone before trying again."
                    : "\n\nThe bootloader is already in place. Check the connection and try copying again.";
            screen("PROBLEM", title, msg + (detachedWhileBusy ? "\n\nThe iPod was unplugged." : "") + help);
            addButton("Start over", true, v -> {
                bg(this::closeDisk);
                ip = null;
                waitingForDrive = false;
                showFind();
            });
            if (!rawFailure && waitingForDrive) addButton("Try copying again", false, v -> checkDrive());
            addButton("Close", false, v -> finish());
        });
    }

    /** Identifies this iPod: model, serial number (when Android gives it) and disk size. */
    private String ipodKey() {
        String serial = null;
        try { if (dev != null) serial = dev.getSerialNumber(); } catch (Exception ignored) { }
        String key = ip.target + "-" + (serial != null && !serial.trim().isEmpty() ? serial.trim() + "-" : "") + disk.blockCount;
        return key.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** The firmware backup for this iPod, or where a new one goes. */
    private File backupFile(boolean forNew) {
        if (ip == null || disk == null) return null;
        File dir = new File(getExternalFilesDir(null), "ipod-backups");
        File f = new File(dir, ipodKey() + ".fw");
        if (forNew) { dir.mkdirs(); return f; }
        return f.exists() ? f : null;
    }

    /** Exists while a bootloader install is changing this iPod's firmware (so an interrupted one is noticed). */
    private File pendingMarker() {
        return new File(new File(getFilesDir(), "ipod-pending"), ipodKey());
    }

    private synchronized void closeDisk() {
        if (disk != null) {
            try { disk.close(); } catch (Exception ignored) { }
            disk = null;
        }
    }

    /** Keeps the screen and the CPU awake while the iPod is being written. */
    private void setKeepOn(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (wake == null) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "RockSync:ipod");
            wake.setReferenceCounted(false);
        }
        if (on) wake.acquire(60 * 60 * 1000L);
        else if (wake.isHeld()) wake.release();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) { toast("Android didn't give access. Try again."); return; }
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        if (rootId.startsWith("primary:") || rootId.startsWith("home:")) {
            toast("That's the phone's own storage. Pick the iPod instead.");
            return;
        }
        if (!rootId.endsWith(":")) {
            toast("Pick the iPod's top folder, not a folder inside it.");
            return;
        }
        Device.Player p = Device.open(this, tree);
        if (p == null) { toast("That drive isn't answering. Try again."); return; }
        waitingForDrive = true;
        skipResumeCheck = true;
        if (looksLikeIpod(p)) showCopy(p); else confirmDrive(p);
    }

    /** Runs on the worker thread, unless the screen is already gone. */
    private void bg(Runnable r) {
        if (io.isShutdown()) return;
        try { io.execute(r); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private int dp(float v) { return Ui.dp(this, v); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
