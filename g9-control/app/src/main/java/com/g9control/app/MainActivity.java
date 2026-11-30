package com.g9control.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.InputDevice;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String ACTION_PERMISSION = "com.g9control.app.USB_PERMISSION";
    private static final int BG = 0xFF14161C, CARD = 0xFF1E2129, ACCENT = 0xFF00C8FF, TEXT = 0xFFE8EAF0, DIM = 0xFF8A90A0;

    private UsbManager usb;
    private G9Usb link;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private TextView status, logView;
    private final StringBuilder logText = new StringBuilder();
    private final Spinner[] backSpinners = new Spinner[4];
    private RadioGroup ringGroup;
    private Spinner effectSpinner;
    private SeekBar hueBar, satBar, valBar, speedBar;
    private View swatch;
    private TextView layerStatus, musicKeyLabel, volumeKeyLabel, testerLine;
    private Switch layerSwitch;
    private String learnTarget; // which pref key we're learning, or null

    // ------------------------------------------------------------------ lifecycle
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        prefs = getSharedPreferences("g9", MODE_PRIVATE);
        link = new G9Usb(usb, s -> ui.post(() -> addLog(s)));
        setContentView(buildUi());
        getWindow().setStatusBarColor(BG);

        IntentFilter f = new IntentFilter(ACTION_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, f);
        connect();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateLayerUi();
    }

    @Override
    protected void onPause() {
        if (learnTarget != null) stopLearn(0);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(receiver);
        io.execute(link::close);
        io.shutdown();
        super.onDestroy();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (ACTION_PERMISSION.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d != null && usb.hasPermission(d)) openDevice(d);
                else setStatus("USB permission was not given. Tap Connect to try again.", false);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d != null && link.device() != null && d.getDeviceName().equals(link.device().getDeviceName())) {
                    io.execute(link::close);
                    setStatus("Controller unplugged.", false);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                if (!link.isOpen()) connect();
            }
        }
    };

    // ------------------------------------------------------------------ connecting
    private void connect() {
        UsbDevice d = G9Usb.find(usb);
        if (d == null) {
            StringBuilder sb = new StringBuilder("G9 not found. USB devices seen:");
            for (UsbDevice x : usb.getDeviceList().values())
                sb.append("\n  ").append(x.getProductName()).append(String.format(" (%04X:%04X)", x.getVendorId(), x.getProductId()));
            if (usb.getDeviceList().isEmpty()) sb.append(" none");
            addLog(sb.toString());
            boolean xboxMode = false, ds5Mode = false;
            for (UsbDevice x : usb.getDeviceList().values()) {
                if (x.getVendorId() == 0x045E) xboxMode = true;
                if (x.getVendorId() == 0x054C) ds5Mode = true;
            }
            if (xboxMode || ds5Mode)
                setStatus("The G9 is in " + (xboxMode ? "Xbox mode (green light)" : "DS5 mode (white light)")
                        + ". Settings only work in Android mode: hold M + Home for 2 seconds until the light turns dark blue, then tap Connect.", false);
            else
                setStatus("Controller not found. Attach the tablet to the G9, make sure it's in Android mode (dark blue light) and tap Connect.", false);
            return;
        }
        if (usb.hasPermission(d)) { openDevice(d); return; }
        int flags = Build.VERSION.SDK_INT >= 31 ? 0x02000000 /* FLAG_MUTABLE */ : 0;
        Intent i = new Intent(ACTION_PERMISSION).setPackage(getPackageName());
        usb.requestPermission(d, PendingIntent.getBroadcast(this, 0, i, flags));
        setStatus("Asking for USB permission…", false);
    }

    private void openDevice(UsbDevice d) {
        io.execute(() -> {
            boolean ok = link.open(d);
            ui.post(() -> {
                setStatus(ok ? "Connected: " + d.getProductName() + (d.getVendorId() == 0x045E ? " (Xbox mode, trying anyway)" : "")
                        : "Could not open the controller (see log).", ok);
                if (ok) readAll();
            });
        });
    }

    // ------------------------------------------------------------------ actions
    private void readAll() {
        io.execute(() -> {
            for (int k = 0; k < 4; k++) {
                byte[] r = link.send(G9Protocol.queryMapping(G9Protocol.BACK_KEYS[k]));
                if (r != null && r.length >= 5) {
                    final int idx = G9Protocol.targetIndex(r[3] & 0xFF), slot = k;
                    final boolean macro = r[4] == (byte) 0xFF;
                    ui.post(() -> {
                        if (idx >= 0) backSpinners[slot].setSelection(idx + 1);
                        else backSpinners[slot].setSelection(0);
                        if (macro) addLog(G9Protocol.BACK_NAMES[slot] + " is set to a macro.");
                    });
                }
            }
            byte[] r = link.send(G9Protocol.queryRing(G9Protocol.RING_LEFT));
            if (r != null && r.length >= 11) {
                final float hue = (r[5] & 0xFF) * 360f / 255f;
                final int sat = r[6] & 0xFF, val = r[7] & 0xFF, eff = r[8] & 0xFF, spd = r[9] & 0xFF;
                ui.post(() -> {
                    hueBar.setProgress(Math.round(hue));
                    satBar.setProgress(Math.min(100, sat));
                    valBar.setProgress(Math.min(100, val));
                    speedBar.setProgress(Math.round(spd * 100f / 255f));
                    for (int i = 0; i < G9Protocol.EFFECT_CODES.length; i++)
                        if (G9Protocol.EFFECT_CODES[i] == eff) effectSpinner.setSelection(i);
                    updateSwatch();
                });
            }
        });
    }

    private void setBack(int slot) {
        int pos = backSpinners[slot].getSelectedItemPosition();
        if (pos <= 0) { addLog("Pick a button for " + G9Protocol.BACK_NAMES[slot] + " first."); return; }
        int code = G9Protocol.TARGET_CODES[pos - 1];
        int key = G9Protocol.BACK_KEYS[slot];
        io.execute(() -> {
            byte[] r = link.send(G9Protocol.setMapping(key, code));
            toastResult(r, G9Protocol.BACK_NAMES[slot] + " → " + G9Protocol.TARGET_NAMES[pos - 1]);
        });
    }

    private void resetBack(int slot) {
        int key = G9Protocol.BACK_KEYS[slot];
        io.execute(() -> {
            byte[] r = link.send(G9Protocol.resetMapping(key));
            toastResult(r, G9Protocol.BACK_NAMES[slot] + " reset to default");
            byte[] q = link.send(G9Protocol.queryMapping(key));
            if (q != null && q.length >= 5) {
                int idx = G9Protocol.targetIndex(q[3] & 0xFF);
                ui.post(() -> backSpinners[slot].setSelection(idx >= 0 ? idx + 1 : 0));
            }
        });
    }

    private int selectedRing() {
        int id = ringGroup.getCheckedRadioButtonId();
        if (id == 2) return G9Protocol.RING_LEFT;
        if (id == 3) return G9Protocol.RING_RIGHT;
        return G9Protocol.RING_BOTH;
    }

    private void applyLights() {
        int ring = selectedRing();
        int effect = G9Protocol.EFFECT_CODES[effectSpinner.getSelectedItemPosition()];
        float hue = hueBar.getProgress();
        int sat = satBar.getProgress(), val = valBar.getProgress();
        int speed = Math.round(speedBar.getProgress() * 255f / 100f);
        int bright = Math.round(val * 255f / 100f);
        saveLights();
        io.execute(() -> {
            byte[] r = link.send(G9Protocol.setRing(ring, hue, sat, val, effect, speed, bright));
            toastResult(r, "Lights updated");
        });
    }

    private void applyHome() {
        float hue = hueBar.getProgress();
        int sat = satBar.getProgress(), val = valBar.getProgress();
        io.execute(() -> {
            byte[] r = link.send(G9Protocol.setHomeLight(hue, sat, val));
            toastResult(r, "Home button light updated");
        });
    }

    private void toastResult(byte[] reply, String what) {
        ui.post(() -> {
            if (reply != null) addLog("✓ " + what);
            else addLog("? " + what + " — sent, but the controller didn't answer. Check whether it changed.");
        });
    }

    // ------------------------------------------------------------------ media layer
    private void startLearn(String which) {
        learnTarget = which;
        prefs.edit().putBoolean(MediaLayerService.K_LEARNING, true).apply();
        (which.equals(MediaLayerService.K_MUSIC) ? musicKeyLabel : volumeKeyLabel)
                .setText("Press the back button now…");
    }

    private void stopLearn(int code) {
        SharedPreferences.Editor ed = prefs.edit().putBoolean(MediaLayerService.K_LEARNING, false);
        if (code != 0 && learnTarget != null) ed.putInt(learnTarget, code);
        ed.apply();
        learnTarget = null;
        updateLayerUi();
    }

    private String keyName(int code) {
        return code == 0 ? "not set" : KeyEvent.keyCodeToString(code).replace("KEYCODE_", "");
    }

    private void updateLayerUi() {
        if (layerStatus == null) return;
        boolean on = MediaLayerService.isRunning();
        layerStatus.setText(on ? "Service is running." : "Service is off. Tap Accessibility settings, find \"G9 Media Controls\" and turn it on.");
        layerStatus.setTextColor(on ? ACCENT : 0xFFFFB04A);
        if (learnTarget == null) {
            musicKeyLabel.setText("Music button: " + keyName(prefs.getInt(MediaLayerService.K_MUSIC, 0)));
            volumeKeyLabel.setText("Volume button: " + keyName(prefs.getInt(MediaLayerService.K_VOLUME, 0)));
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && testerLine != null) {
            InputDevice d = e.getDevice();
            testerLine.setText("Button tester: " + keyName(code) + " (" + code + ")" + (d != null ? "  from " + d.getName() : ""));
        }
        if (learnTarget != null && code != KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                String other = learnTarget.equals(MediaLayerService.K_MUSIC) ? MediaLayerService.K_VOLUME : MediaLayerService.K_MUSIC;
                if (prefs.getInt(other, 0) == code) {
                    addLog("That button is already the other layer button. Pick a different one.");
                } else {
                    stopLearn(code);
                    addLog("Learned " + keyName(code) + ".");
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (testerLine != null && (e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            if (hx != 0 || hy != 0) testerLine.setText("Button tester: D-pad as hat (" + (int) hx + ", " + (int) hy + ")");
        }
        return super.dispatchGenericMotionEvent(e);
    }

    // ------------------------------------------------------------------ UI
    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = col();
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(root);

        TextView title = text("G9 Control", 24, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        TextView sub = text("Back buttons and lighting for the Legion G9. No account, works offline.", 13, DIM);
        root.addView(sub);

        LinearLayout statusRow = row();
        status = text("Not connected", 14, DIM);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusRow.addView(button("Connect", v -> connect()));
        statusRow.addView(button("Read", v -> { if (link.isOpen()) readAll(); else connect(); }));
        LinearLayout sc = card(root);
        sc.addView(statusRow);

        // Back buttons
        LinearLayout bc = card(root);
        bc.addView(heading("Back buttons"));
        bc.addView(text("Pick what each back button does, then tap Set. Default puts it back how it came.", 12, DIM));
        String[] choices = new String[G9Protocol.TARGET_NAMES.length + 1];
        choices[0] = "—";
        System.arraycopy(G9Protocol.TARGET_NAMES, 0, choices, 1, G9Protocol.TARGET_NAMES.length);
        for (int i = 0; i < 4; i++) {
            final int slot = i;
            LinearLayout r = row();
            TextView name = text(G9Protocol.BACK_NAMES[i], 18, ACCENT);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            r.addView(name, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
            Spinner sp = spinner(choices);
            backSpinners[i] = sp;
            r.addView(sp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(button("Set", v -> setBack(slot)));
            r.addView(button("Default", v -> resetBack(slot)));
            bc.addView(r);
        }

        // Lighting
        LinearLayout lc = card(root);
        lc.addView(heading("Stick lights"));
        ringGroup = new RadioGroup(this);
        ringGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] rings = {"Both", "Left", "Right"};
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i + 1);
            rb.setText(rings[i]);
            rb.setTextColor(TEXT);
            ringGroup.addView(rb);
        }
        ringGroup.check(1);
        lc.addView(ringGroup);

        LinearLayout er = row();
        er.addView(text("Effect", 14, TEXT), new LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT));
        effectSpinner = spinner(G9Protocol.EFFECT_NAMES);
        er.addView(effectSpinner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        lc.addView(er);

        hueBar = slider(lc, "Colour", 360);
        satBar = slider(lc, "Saturation", 100);
        valBar = slider(lc, "Brightness", 100);
        speedBar = slider(lc, "Speed", 100);
        GradientDrawable rainbow = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{
                Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED});
        rainbow.setCornerRadius(dp(4));
        hueBar.setBackground(rainbow);

        swatch = new View(this);
        lc.addView(swatch, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
        LinearLayout ar = row();
        ar.addView(button("Apply to lights", v -> applyLights()));
        ar.addView(button("Apply colour to Home button", v -> applyHome()));
        lc.addView(ar);
        loadLights();

        // Media controls
        LinearLayout mc = card(root);
        mc.addView(heading("Media controls"));
        mc.addView(text("Hold a back button to turn other buttons into music and volume controls, in any app.\n"
                + "Hold the music button: L1 = previous song, R1 = next song.\n"
                + "Hold the volume button: D-pad up/down = volume, A = play/pause, Start = mute.", 13, TEXT));
        layerStatus = text("", 13, DIM);
        mc.addView(layerStatus);
        LinearLayout sr = row();
        layerSwitch = new Switch(this);
        layerSwitch.setText("Media controls on");
        layerSwitch.setTextColor(TEXT);
        layerSwitch.setChecked(prefs.getBoolean(MediaLayerService.K_ENABLED, true));
        layerSwitch.setOnCheckedChangeListener((b2, on) -> prefs.edit().putBoolean(MediaLayerService.K_ENABLED, on).apply());
        sr.addView(layerSwitch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sr.addView(button("Accessibility settings", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        mc.addView(sr);

        LinearLayout m1 = row();
        musicKeyLabel = text("", 14, TEXT);
        m1.addView(musicKeyLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        m1.addView(button("Learn", v -> startLearn(MediaLayerService.K_MUSIC)));
        mc.addView(m1);
        LinearLayout m2 = row();
        volumeKeyLabel = text("", 14, TEXT);
        m2.addView(volumeKeyLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        m2.addView(button("Learn", v -> startLearn(MediaLayerService.K_VOLUME)));
        mc.addView(m2);
        mc.addView(text("Tap Learn, then press the back button you want (L4 for music, L5 for volume). "
                + "Keep those back buttons on their default setting above so they don't also press another button.", 12, DIM));
        testerLine = text("Button tester: press any controller button…", 13, ACCENT);
        testerLine.setTypeface(Typeface.MONOSPACE);
        mc.addView(testerLine);
        updateLayerUi();

        // Log
        LinearLayout gc = card(root);
        LinearLayout lr = row();
        lr.addView(heading("Log"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        lr.addView(button("Clear", v -> { logText.setLength(0); logView.setText(""); }));
        gc.addView(lr);
        logView = text("", 11, DIM);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        gc.addView(logView);
        return scroll;
    }

    private SeekBar slider(LinearLayout parent, String label, int max) {
        LinearLayout r = row();
        r.addView(text(label, 14, TEXT), new LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) { updateSwatch(); }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        r.addView(s, new LinearLayout.LayoutParams(0, dp(32), 1));
        parent.addView(r);
        return s;
    }

    private void updateSwatch() {
        if (swatch == null || hueBar == null || satBar == null || valBar == null) return;
        int c = Color.HSVToColor(new float[]{hueBar.getProgress(), satBar.getProgress() / 100f, valBar.getProgress() / 100f});
        GradientDrawable g = new GradientDrawable();
        g.setColor(c);
        g.setCornerRadius(dp(6));
        swatch.setBackground(g);
    }

    private void saveLights() {
        prefs.edit().putInt("h", hueBar.getProgress()).putInt("s", satBar.getProgress())
                .putInt("v", valBar.getProgress()).putInt("sp", speedBar.getProgress())
                .putInt("e", effectSpinner.getSelectedItemPosition()).apply();
    }

    private void loadLights() {
        hueBar.setProgress(prefs.getInt("h", 190));
        satBar.setProgress(prefs.getInt("s", 100));
        valBar.setProgress(prefs.getInt("v", 100));
        speedBar.setProgress(prefs.getInt("sp", 50));
        effectSpinner.setSelection(prefs.getInt("e", 0));
        updateSwatch();
    }

    private void setStatus(String s, boolean ok) {
        ui.post(() -> { status.setText(s); status.setTextColor(ok ? ACCENT : DIM); });
    }

    private void addLog(String s) {
        logText.append(s).append('\n');
        if (logText.length() > 20000) logText.delete(0, logText.length() - 15000);
        if (logView != null) logView.setText(logText);
    }

    // small view helpers
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(0, dp(4), 0, dp(4));
        return l;
    }

    private LinearLayout card(LinearLayout root) {
        LinearLayout c = col();
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(12));
        c.setBackground(g);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        root.addView(c, lp);
        return c;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView heading(String s) {
        TextView t = text(s, 17, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(4));
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private Spinner spinner(String[] items) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
        return sp;
    }
}
