package com.g9control.app;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.util.Arrays;

/** USB link to the controller, the same way Lenovo's app talks to it. */
public final class G9Usb {
    public interface Log { void line(String s); }

    private final UsbManager manager;
    private final Log log;
    private UsbDeviceConnection conn;
    private UsbInterface intf;
    private UsbEndpoint out, in;
    private UsbDevice device;

    public G9Usb(UsbManager manager, Log log) {
        this.manager = manager;
        this.log = log;
    }

    /** Finds the G9 among plugged-in USB devices. */
    public static UsbDevice find(UsbManager m) {
        UsbDevice fallback = null;
        for (UsbDevice d : m.getDeviceList().values()) {
            String name = d.getProductName();
            if (name == null) continue;
            if (name.toLowerCase().endsWith("_dfu")) continue; // firmware-update mode, not usable
            if (name.toLowerCase().contains("legion gaming controller g9")) return d;
            if (name.toLowerCase().contains("legion") && name.toLowerCase().contains("controller")) fallback = d;
        }
        if (fallback != null) return fallback;
        // The older G9 can show up as a plain "Xbox 360 Controller". Try that as a last resort.
        for (UsbDevice d : m.getDeviceList().values())
            if (d.getVendorId() == 0x045E && d.getInterfaceCount() > 1) return d;
        return null;
    }

    public boolean isOpen() { return conn != null; }
    public UsbDevice device() { return device; }

    /** Opens the last interface that has an in and an out endpoint (Lenovo's app does the same). */
    public synchronized boolean open(UsbDevice d) {
        close();
        device = d;
        boolean xbox = d.getVendorId() == 0x045E;
        log.line(String.format("Device %s (%04X:%04X), %d interfaces:", d.getProductName(), d.getVendorId(), d.getProductId(), d.getInterfaceCount()));
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            StringBuilder eps = new StringBuilder();
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint ep = f.getEndpoint(e);
                eps.append(String.format(" %s%02X/t%d/%d", ep.getDirection() == UsbConstants.USB_DIR_IN ? "in" : "out",
                        ep.getAddress(), ep.getType(), ep.getMaxPacketSize()));
            }
            log.line(String.format("  #%d class %02X/%02X/%02X%s", i, f.getInterfaceClass(), f.getInterfaceSubclass(), f.getInterfaceProtocol(), eps));
        }
        // In Xbox mode interface 0 is the gamepad itself: never take it, or the controller stops working.
        int lowest = xbox ? 1 : 0;
        for (int i = d.getInterfaceCount() - 1; i >= lowest; i--) {
            UsbInterface f = d.getInterface(i);
            UsbEndpoint o = null, n = null;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT) o = ep;
                else n = ep;
            }
            if (o != null && n != null) {
                intf = f; out = o; in = n;
                log.line("Using interface " + i + " (of " + d.getInterfaceCount() + "), out 0x"
                        + Integer.toHexString(o.getAddress()) + ", in 0x" + Integer.toHexString(n.getAddress()));
                break;
            }
        }
        if (intf == null) { log.line("No settings interface found on this device."); return false; }
        conn = manager.openDevice(d);
        if (conn == null) { log.line("Could not open the device (permission?)."); return false; }
        if (!conn.claimInterface(intf, true)) { log.line("Could not claim the interface."); close(); return false; }
        return true;
    }

    public synchronized void close() {
        if (conn != null) {
            try { if (intf != null) conn.releaseInterface(intf); } catch (Exception ignored) {}
            conn.close();
        }
        conn = null; intf = null; out = null; in = null;
    }

    /** Throws away anything already waiting so old replies don't get mixed up with new ones. */
    private void drain() {
        byte[] buf = new byte[Math.max(64, in.getMaxPacketSize())];
        for (int i = 0; i < 8; i++) if (conn.bulkTransfer(in, buf, buf.length, 15) <= 0) break;
    }

    /**
     * Sends a command and waits for a reply that starts with the same two bytes.
     * Returns the reply, or null if none came.
     */
    public synchronized byte[] send(byte[] cmd) {
        if (conn == null) { log.line("Not connected."); return null; }
        drain();
        int w = conn.bulkTransfer(out, cmd, cmd.length, 500);
        log.line("→ " + G9Protocol.hex(cmd, cmd.length) + (w < 0 ? "  (send failed)" : ""));
        if (w < 0) return null;
        byte[] buf = new byte[Math.max(64, in.getMaxPacketSize())];
        long end = System.currentTimeMillis() + 600;
        while (System.currentTimeMillis() < end) {
            int r = conn.bulkTransfer(in, buf, buf.length, 200);
            if (r <= 0) continue;
            byte[] got = Arrays.copyOf(buf, r);
            boolean match = r >= 2 && got[0] == cmd[0] && got[1] == cmd[1];
            log.line("← " + G9Protocol.hex(got, Math.min(r, 20)) + (r > 20 ? " …" : "") + (match ? "" : "  (other)"));
            if (match) return got;
        }
        log.line("   (no reply)");
        return null;
    }
}
