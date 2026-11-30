package com.pocketbar.launcher;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * A small passive-mode FTP server, enough for PocketBar's File Manager (and FileZilla etc.) to
 * browse, upload, download, rename and delete. The top folder lists the drives ("Internal storage",
 * "SD card"); everything under them maps to the real folders. User name "pocketbar", password = the code.
 */
class FtpServer {

    interface Listener { void clients(int n); }

    private final Map<String, File> roots;
    private final String code;
    private final int port;
    private final Listener listener;
    private ServerSocket server;
    private volatile boolean running;
    private final List<Socket> open = new ArrayList<>();

    FtpServer(Map<String, File> roots, int port, String code, Listener l) {
        this.roots = new LinkedHashMap<>(roots); this.port = port; this.code = code; this.listener = l;
    }

    void start() throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    synchronized (open) { open.add(s); }
                    changed();
                    new Thread(() -> { try { new Session(s).run(); } catch (Exception ignored) { } finally {
                        try { s.close(); } catch (IOException ignored) { }
                        synchronized (open) { open.remove(s); }
                        changed();
                    } }, "ftp-session").start();
                } catch (IOException e) { if (!running) break; }
            }
        }, "ftp-accept");
        t.setDaemon(true); t.start();
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        synchronized (open) { for (Socket s : open) try { s.close(); } catch (IOException ignored) { } open.clear(); }
    }

    int port() { return server != null ? server.getLocalPort() : port; }

    private void changed() { int n; synchronized (open) { n = open.size(); } if (listener != null) listener.clients(n); }

    private class Session {
        final Socket ctl; final BufferedReader in; final Writer out;
        boolean user, loggedIn;
        String cwd = "/";
        ServerSocket pasv;
        String renameFrom;

        Session(Socket s) throws IOException {
            ctl = s; s.setSoTimeout(10 * 60 * 1000);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            out = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8);
        }

        void reply(String r) throws IOException { out.write(r + "\r\n"); out.flush(); }

        void run() throws IOException {
            reply("220 PocketBar FTP ready");
            String line;
            try {
                while (running && (line = in.readLine()) != null) {
                    int sp = line.indexOf(' ');
                    String cmd = (sp < 0 ? line : line.substring(0, sp)).toUpperCase(Locale.ROOT);
                    String arg = sp < 0 ? "" : line.substring(sp + 1);
                    if (!handle(cmd, arg)) break;
                }
            } finally { closePasv(); }
        }

        boolean handle(String cmd, String arg) throws IOException {
            switch (cmd) {
                case "USER": user = true; loggedIn = false; reply("331 Password please"); return true;
                case "PASS":
                    if (user && arg.equals(code)) { loggedIn = true; reply("230 Logged in"); }
                    else { reply("530 Wrong code"); }
                    return true;
                case "QUIT": reply("221 Bye"); return false;
                case "NOOP": reply("200 OK"); return true;
                case "SYST": reply("215 UNIX Type: L8"); return true;
                case "FEAT": reply("211-Features"); reply(" UTF8"); reply(" SIZE"); reply(" MDTM"); reply(" PASV"); reply("211 End"); return true;
                case "OPTS": reply("200 OK"); return true;
            }
            if (!loggedIn) { reply("530 Log in first"); return true; }
            switch (cmd) {
                case "PWD": case "XPWD": reply("257 \"" + cwd.replace("\"", "\"\"") + "\""); break;
                case "TYPE": case "MODE": case "STRU": case "ALLO": reply("200 OK"); break;
                case "CWD": case "XCWD": {
                    String v = resolve(arg); File f = file(v);
                    if (v.equals("/") || (f != null && f.isDirectory())) { cwd = v; reply("250 OK"); } else reply("550 No such folder");
                    break;
                }
                case "CDUP": case "XCUP": cwd = parent(cwd); reply("250 OK"); break;
                case "PASV": {
                    closePasv();
                    pasv = new ServerSocket(0); pasv.setSoTimeout(20000);
                    byte[] a = ctl.getLocalAddress().getAddress();
                    int p = pasv.getLocalPort();
                    if (a.length != 4) { a = InetAddress.getByName("127.0.0.1").getAddress(); }
                    reply("227 Entering Passive Mode (" + (a[0] & 255) + "," + (a[1] & 255) + "," + (a[2] & 255) + "," + (a[3] & 255) + "," + (p >> 8) + "," + (p & 255) + ")");
                    break;
                }
                case "EPSV": {
                    closePasv();
                    pasv = new ServerSocket(0); pasv.setSoTimeout(20000);
                    reply("229 Entering Extended Passive Mode (|||" + pasv.getLocalPort() + "|)");
                    break;
                }
                case "PORT": case "EPRT": reply("502 Use passive mode"); break;
                case "LIST": case "NLST": case "MLSD": list(cmd, stripFlags(arg)); break;
                case "SIZE": { File f = file(resolve(arg)); if (f != null && f.isFile()) reply("213 " + f.length()); else reply("550 Not a file"); break; }
                case "MDTM": {
                    File f = file(resolve(arg));
                    if (f == null || !f.exists()) { reply("550 Not found"); break; }
                    SimpleDateFormat df = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US); df.setTimeZone(TimeZone.getTimeZone("UTC"));
                    reply("213 " + df.format(new Date(f.lastModified()))); break;
                }
                case "RETR": {
                    File f = file(resolve(arg));
                    if (f == null || !f.isFile()) { reply("550 Not a file"); break; }
                    Socket d = data(); if (d == null) break;
                    try (InputStream i = new BufferedInputStream(new FileInputStream(f)); OutputStream o = d.getOutputStream()) { pipe(i, o); reply("226 Done"); }
                    catch (IOException e) { reply("426 Transfer stopped"); }
                    finally { d.close(); }
                    break;
                }
                case "STOR": case "APPE": {
                    String v = resolve(arg); File f = file(v);
                    if (f == null || parent(v).equals("/")) { reply("553 Can't write here, open a drive first"); break; }
                    Socket d = data(); if (d == null) break;
                    try (InputStream i = d.getInputStream(); OutputStream o = new BufferedOutputStream(new FileOutputStream(f, cmd.equals("APPE")))) { pipe(i, o); o.flush(); reply("226 Done"); }
                    catch (IOException e) { reply("451 Couldn't write (" + e.getMessage() + ")"); }
                    finally { d.close(); }
                    break;
                }
                case "DELE": { File f = file(resolve(arg)); if (f != null && f.isFile() && f.delete()) reply("250 Deleted"); else reply("550 Couldn't delete"); break; }
                case "RMD": case "XRMD": { File f = file(resolve(arg)); if (f != null && !isRoot(resolve(arg)) && f.isDirectory() && f.delete()) reply("250 Removed"); else reply("550 Couldn't remove"); break; }
                case "MKD": case "XMKD": {
                    String v = resolve(arg); File f = file(v);
                    if (f != null && !parent(v).equals("/") && (f.mkdir() || f.isDirectory())) reply("257 \"" + v + "\" made"); else reply("550 Couldn't make folder");
                    break;
                }
                case "RNFR": { String v = resolve(arg); File f = file(v); if (f != null && f.exists() && !isRoot(v)) { renameFrom = v; reply("350 Ready"); } else reply("550 Not found"); break; }
                case "RNTO": {
                    String v = resolve(arg); File to = file(v), from = renameFrom == null ? null : file(renameFrom);
                    renameFrom = null;
                    if (from != null && to != null && !parent(v).equals("/") && !to.exists() && from.renameTo(to)) reply("250 Renamed"); else reply("553 Couldn't rename");
                    break;
                }
                case "ABOR": closePasv(); reply("226 Aborted"); break;
                default: reply("502 Not supported");
            }
            return true;
        }

        private String stripFlags(String a) {
            a = a.trim();
            while (a.startsWith("-")) { int sp = a.indexOf(' '); a = sp < 0 ? "" : a.substring(sp + 1).trim(); }
            return a;
        }

        private void list(String cmd, String arg) throws IOException {
            String v = arg.isEmpty() ? cwd : resolve(arg);
            List<String[]> rows = new ArrayList<>();   // name, isDir, size, time
            if (v.equals("/")) {
                for (Map.Entry<String, File> r : roots.entrySet()) rows.add(new String[]{r.getKey(), "d", "0", String.valueOf(r.getValue().lastModified())});
            } else {
                File f = file(v);
                if (f == null || !f.exists()) { reply("550 Not found"); return; }
                File[] kids = f.isDirectory() ? f.listFiles() : new File[]{f};
                if (kids != null) for (File k : kids) rows.add(new String[]{k.getName(), k.isDirectory() ? "d" : "-", String.valueOf(k.isDirectory() ? 0 : k.length()), String.valueOf(k.lastModified())});
            }
            Socket d = data(); if (d == null) return;
            try (Writer w = new OutputStreamWriter(d.getOutputStream(), StandardCharsets.UTF_8)) {
                SimpleDateFormat recent = new SimpleDateFormat("MMM dd HH:mm", Locale.US), old = new SimpleDateFormat("MMM dd  yyyy", Locale.US);
                SimpleDateFormat mlsd = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US); mlsd.setTimeZone(TimeZone.getTimeZone("UTC"));
                long now = System.currentTimeMillis();
                for (String[] r : rows) {
                    long t = Long.parseLong(r[3]);
                    if (cmd.equals("NLST")) w.write(r[0]);
                    else if (cmd.equals("MLSD")) w.write("type=" + (r[1].equals("d") ? "dir" : "file") + ";size=" + r[2] + ";modify=" + mlsd.format(new Date(t)) + "; " + r[0]);
                    else {
                        String date = (now - t < 180L * 86400000 && t <= now + 86400000) ? recent.format(new Date(t)) : old.format(new Date(t));
                        w.write((r[1].equals("d") ? "drwxr-xr-x" : "-rw-r--r--") + " 1 pocketbar pocketbar " + r[2] + " " + date + " " + r[0]);
                    }
                    w.write("\r\n");
                }
                w.flush();
                reply("226 Done");
            } catch (IOException e) { reply("426 Listing stopped"); }
            finally { d.close(); }
        }

        private Socket data() throws IOException {
            if (pasv == null) { reply("425 Use PASV first"); return null; }
            reply("150 Opening data connection");
            try { return pasv.accept(); }
            catch (IOException e) { reply("425 Data connection failed"); return null; }
            finally { closePasv(); }
        }

        private void closePasv() { if (pasv != null) { try { pasv.close(); } catch (IOException ignored) { } pasv = null; } }

        /** Turns a client path into a clean absolute virtual path (no "..", no "."). */
        private String resolve(String a) {
            a = a.trim();
            String base = a.startsWith("/") ? "" : cwd;
            List<String> parts = new ArrayList<>();
            for (String s : (base + "/" + a).split("/")) {
                if (s.isEmpty() || s.equals(".")) continue;
                if (s.equals("..")) { if (!parts.isEmpty()) parts.remove(parts.size() - 1); continue; }
                parts.add(s);
            }
            StringBuilder b = new StringBuilder();
            for (String s : parts) b.append('/').append(s);
            return b.length() == 0 ? "/" : b.toString();
        }

        private boolean isRoot(String v) { return v.equals("/") || parent(v).equals("/"); }

        /** The real file for a virtual path, or null for "/" and unknown drives. */
        private File file(String v) {
            if (v.equals("/")) return null;
            String rest = v.substring(1);
            int sl = rest.indexOf('/');
            String drive = sl < 0 ? rest : rest.substring(0, sl);
            File root = roots.get(drive);
            if (root == null) return null;
            return sl < 0 ? root : new File(root, rest.substring(sl + 1));
        }
    }

    private static String parent(String v) { int i = v.lastIndexOf('/'); return i <= 0 ? "/" : v.substring(0, i); }

    private static void pipe(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[1 << 16]; int n;
        while ((n = i.read(b)) > 0) o.write(b, 0, n);
    }
}
