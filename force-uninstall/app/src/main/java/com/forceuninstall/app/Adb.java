package com.forceuninstall.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.concurrent.TimeUnit;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;

/**
 * Talks to the tablet's own ADB daemon over Wireless debugging, the same way a computer would.
 * That gives "shell" rights, which is enough for pm uninstall --user 0 / disable-user / install-existing.
 */
public final class Adb extends AbsAdbConnectionManager {

    private static Adb instance;

    public static synchronized Adb get(Context c) throws Exception {
        if (instance == null) instance = new Adb(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final PrivateKey key;
    private final Certificate cert;

    private Adb(Context c) throws Exception {
        ctx = c;
        setApi(Build.VERSION.SDK_INT);
        setTimeout(15, TimeUnit.SECONDS);
        File keyFile = new File(c.getFilesDir(), "adbkey");
        File certFile = new File(c.getFilesDir(), "adbkey.crt");
        PrivateKey k = null;
        Certificate ce = null;
        if (keyFile.exists() && certFile.exists()) {
            try {
                k = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readAll(keyFile)));
                ce = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(readAll(certFile)));
            } catch (Exception e) {
                k = null;
                ce = null;
            }
        }
        if (k == null) {
            // One key for the life of the app: the tablet remembers it after pairing.
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair kp = g.generateKeyPair();
            X500Name name = new X500Name("CN=ForceUninstall");
            Date from = new Date(System.currentTimeMillis() - 86400000L);
            Date to = new Date(System.currentTimeMillis() + 30L * 365 * 86400000L);
            X509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(name,
                    BigInteger.valueOf(System.currentTimeMillis()), from, to, name, kp.getPublic());
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
            ce = new JcaX509CertificateConverter().getCertificate(b.build(signer));
            k = kp.getPrivate();
            write(keyFile, k.getEncoded());
            write(certFile, ce.getEncoded());
        }
        key = k;
        cert = ce;
    }

    @Override
    protected PrivateKey getPrivateKey() {
        return key;
    }

    @Override
    protected Certificate getCertificate() {
        return cert;
    }

    @Override
    protected String getDeviceName() {
        return "ForceUninstall";
    }

    /** Can this app switch Wireless debugging on by itself? (granted to us the first time we connect) */
    public static boolean canToggleDebugging(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Connects if needed. Finds the Wireless debugging port by itself (it changes every time it's switched on).
     * If we were granted WRITE_SECURE_SETTINGS before, switches Wireless debugging on first.
     */
    public synchronized void ensureConnected() throws Exception {
        if (isConnected()) return;
        boolean turnedOn = false;
        if (canToggleDebugging(ctx)) {
            try {
                if (Settings.Global.getInt(ctx.getContentResolver(), "adb_wifi_enabled", 0) != 1) {
                    Settings.Global.putInt(ctx.getContentResolver(), "adb_wifi_enabled", 1);
                    turnedOn = true;
                }
            } catch (Exception ignored) {
            }
        }
        if (turnedOn) Thread.sleep(1500);
        try {
            connectTls(ctx, turnedOn ? 12000 : 8000);
        } catch (InterruptedException e) {
            throw new IOException("Couldn't find Wireless debugging. Make sure Wi-Fi is on and "
                    + "Wireless debugging is switched on in Developer options.");
        }
        if (!isConnected()) throw new IOException("Couldn't connect to Wireless debugging.");
        afterConnect();
    }

    /** Connect to a port typed in by hand (shown on the Wireless debugging screen as IP address & Port). */
    public synchronized void connectPort(int port) throws Exception {
        if (isConnected()) return;
        connect("127.0.0.1", port);
        if (!isConnected()) throw new IOException("Couldn't connect on port " + port + ".");
        afterConnect();
    }

    private void afterConnect() {
        ctx.getSharedPreferences("fu", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply();
        if (!canToggleDebugging(ctx)) {
            // Lets the app turn Wireless debugging back on next time without a trip to Settings.
            try {
                run("pm grant " + ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS");
            } catch (Exception ignored) {
            }
        }
    }

    public synchronized void pairWith(int port, String code) throws Exception {
        pair("127.0.0.1", port, code.trim());
        ctx.getSharedPreferences("fu", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply();
    }

    /** Connects if needed and runs the command; if the link went stale, reconnects once and tries again. */
    public String exec(String command) throws Exception {
        ensureConnected();
        try {
            return run(command);
        } catch (Exception first) {
            try {
                disconnect();
            } catch (Exception ignored) {
            }
            ensureConnected();
            return run(command);
        }
    }

    /** Runs a shell command as the ADB shell user and returns what it printed. */
    public String run(String command) throws Exception {
        AdbStream s = openStream("shell:" + command + " 2>&1");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            InputStream in = s.openInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        } catch (IOException e) {
            // Stream closed by the daemon once the command finished
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        return out.toString("UTF-8").trim();
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) != -1) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static void write(File f, byte[] data) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
    }
}
