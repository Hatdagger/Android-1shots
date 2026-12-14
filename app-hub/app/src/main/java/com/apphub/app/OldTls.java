package com.apphub.app;

import android.content.Context;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Lets Android 4.1 – 4.4 reach GitHub (copied from PocketBar).
 * Those versions can speak TLS 1.2 but leave it switched off, and their list of trusted
 * certificate authorities is from 2012-2013, missing the ones GitHub uses today. This turns
 * TLS 1.2 on and trusts a few current root certificates (assets/extra_roots.pem) on top of the
 * device's own list. Android 5.0+ is left completely alone.
 */
final class OldTls {
    private OldTls() { }
    private static boolean done;

    static synchronized void install(Context c) {
        if (done || android.os.Build.VERSION.SDK_INT >= 21) return;
        done = true;
        try {
            X509TrustManager system = trustManager(null);
            KeyStore extra = KeyStore.getInstance(KeyStore.getDefaultType());
            extra.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            try (InputStream in = c.getAssets().open("extra_roots.pem")) {
                int i = 0;
                for (java.security.cert.Certificate cert : cf.generateCertificates(in)) extra.setCertificateEntry("root" + i++, cert);
            }
            X509TrustManager bundled = trustManager(extra);
            X509TrustManager both = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                    system.checkClientTrusted(chain, auth);
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                    try { system.checkServerTrusted(chain, auth); }
                    catch (CertificateException e) { bundled.checkServerTrusted(chain, auth); }
                }
                @Override public X509Certificate[] getAcceptedIssuers() {
                    List<X509Certificate> l = new ArrayList<>(Arrays.asList(system.getAcceptedIssuers()));
                    l.addAll(Arrays.asList(bundled.getAcceptedIssuers()));
                    return l.toArray(new X509Certificate[0]);
                }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{both}, null);
            HttpsURLConnection.setDefaultSSLSocketFactory(new Tls12Factory(ctx.getSocketFactory()));
        } catch (Exception ignored) {
            // leave the device's defaults; the update check will just report it couldn't connect
        }
    }

    private static X509TrustManager trustManager(KeyStore ks) throws Exception {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new IllegalStateException("no trust manager");
    }

    /** Wraps a socket factory so every socket it makes has TLS 1.1 and 1.2 switched on. */
    private static final class Tls12Factory extends SSLSocketFactory {
        private final SSLSocketFactory d;
        Tls12Factory(SSLSocketFactory d) { this.d = d; }

        private Socket on(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ss = (SSLSocket) s;
                List<String> want = new ArrayList<>();
                for (String p : ss.getSupportedProtocols())
                    if (p.equals("TLSv1.2") || p.equals("TLSv1.1") || p.equals("TLSv1")) want.add(p);
                if (!want.isEmpty()) ss.setEnabledProtocols(want.toArray(new String[0]));
            }
            return s;
        }

        @Override public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws java.io.IOException { return on(d.createSocket(s, host, port, autoClose)); }
        @Override public Socket createSocket(String host, int port) throws java.io.IOException { return on(d.createSocket(host, port)); }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws java.io.IOException { return on(d.createSocket(host, port, local, localPort)); }
        @Override public Socket createSocket(InetAddress host, int port) throws java.io.IOException { return on(d.createSocket(host, port)); }
        @Override public Socket createSocket(InetAddress a, int port, InetAddress local, int localPort) throws java.io.IOException { return on(d.createSocket(a, port, local, localPort)); }
    }
}
