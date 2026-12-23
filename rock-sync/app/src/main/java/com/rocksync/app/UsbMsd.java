package com.rocksync.app;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Raw access to a USB disk (the iPod in disk mode) with SCSI commands over USB "bulk-only transport", using
 * Android's USB host API. No root needed. Claiming the disk takes it away from Android's own storage driver until
 * it's unplugged and plugged back in.
 */
public class UsbMsd {
    private static final int TIMEOUT = 15000;
    /** Older Android versions move at most 16 KB per bulk transfer. */
    private static final int CHUNK = 16384;

    private final UsbDeviceConnection conn;
    private final UsbInterface iface;
    private final UsbEndpoint in, out;
    private int tag = 1;
    public int blockSize = 512;
    public long blockCount;
    public String vendor = "", product = "";

    /** Finds the mass-storage interface of a USB device, or null. */
    public static UsbInterface storageInterface(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE && f.getInterfaceProtocol() == 0x50) return f;
        }
        return null;
    }

    public UsbMsd(UsbManager um, UsbDevice d) throws IOException {
        iface = storageInterface(d);
        if (iface == null) throw new IOException("This USB device isn't a disk");
        UsbEndpoint ei = null, eo = null;
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint e = iface.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) ei = e; else eo = e;
        }
        if (ei == null || eo == null) throw new IOException("Disk has no bulk endpoints");
        in = ei;
        out = eo;
        conn = um.openDevice(d);
        if (conn == null) throw new IOException("Couldn't open the USB device (permission?)");
        if (!conn.claimInterface(iface, true)) {
            conn.close();
            throw new IOException("Couldn't take over the USB disk");
        }
        // No reset here: a disk that is working doesn't need one, and an iPod can go quiet for seconds after a
        // mass storage reset. If Android's own driver left it mid-command, the first command fails and the
        // error path below resets it then.
    }

    /** Asks the disk who it is and how big it is. */
    public void start() throws IOException {
        byte[] inq = new byte[36];
        command(new byte[]{0x12, 0, 0, 0, 36, 0}, inq, 36, true);
        vendor = new String(inq, 8, 8, "US-ASCII").trim();
        product = new String(inq, 16, 16, "US-ASCII").trim();
        // The disk may need a moment after being claimed
        IOException last = null;
        for (int i = 0; i < 60; i++) {   // up to 15 s: an iPod's hard disk has to spin up
            try {
                command(new byte[]{0, 0, 0, 0, 0, 0}, null, 0, false);
                last = null;
                break;
            } catch (IOException e) {
                // Only "not ready yet" is worth waiting for; a disk that doesn't answer at all won't start to
                if (e.getMessage() == null || !e.getMessage().startsWith("Disk said no")) throw e;
                last = e;
                try { Thread.sleep(250); } catch (InterruptedException ignored) { }
            }
        }
        if (last != null) throw last;
        byte[] cap = new byte[8];
        command(new byte[]{0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0}, cap, 8, true);
        ByteBuffer b = ByteBuffer.wrap(cap).order(ByteOrder.BIG_ENDIAN);
        blockCount = (b.getInt(0) & 0xFFFFFFFFL) + 1;
        blockSize = b.getInt(4);
        if (blockSize != 512 && blockSize != 2048 && blockSize != 4096) throw new IOException("Odd sector size " + blockSize);
    }

    /** Reads whole blocks. */
    public void read(long lba, byte[] buf, int off, int blocks) throws IOException {
        while (blocks > 0) {
            int n = Math.min(blocks, Math.max(1, 65536 / blockSize));
            byte[] cb = rw(0x28, lba, n);
            byte[] tmp = off == 0 && n * blockSize == buf.length ? buf : new byte[n * blockSize];
            command(cb, tmp, n * blockSize, true);
            if (tmp != buf) System.arraycopy(tmp, 0, buf, off, n * blockSize);
            lba += n;
            off += n * blockSize;
            blocks -= n;
        }
    }

    /** Writes whole blocks. */
    public void write(long lba, byte[] buf, int off, int blocks) throws IOException {
        while (blocks > 0) {
            int n = Math.min(blocks, Math.max(1, 65536 / blockSize));
            byte[] cb = rw(0x2A, lba, n);
            byte[] tmp;
            if (off == 0 && n * blockSize == buf.length) tmp = buf;
            else { tmp = new byte[n * blockSize]; System.arraycopy(buf, off, tmp, 0, n * blockSize); }
            command(cb, tmp, n * blockSize, false);
            lba += n;
            off += n * blockSize;
            blocks -= n;
        }
    }

    /**
     * Tells the disk to write out its cache. Best effort: some disks don't know this command, and a failure here
     * must never be mistaken for a failed write (the writes before it already succeeded).
     */
    public boolean sync() {
        try {
            command(new byte[]{0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0}, null, 0, false);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public void close() {
        try { conn.releaseInterface(iface); } catch (Exception ignored) { }
        conn.close();
    }

    private static byte[] rw(int op, long lba, int n) {
        if (lba > 0xFFFFFFFFL) throw new IllegalArgumentException("disk too big");
        return new byte[]{(byte) op, 0, (byte) (lba >> 24), (byte) (lba >> 16), (byte) (lba >> 8), (byte) lba, 0,
                (byte) (n >> 8), (byte) n, 0};
    }

    /** One SCSI command: command block, optional data in or out, then the status. */
    private synchronized void command(byte[] cb, byte[] data, int len, boolean dataIn) throws IOException {
        String why = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            int t = tag++;
            ByteBuffer cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
            cbw.putInt(0x43425355).putInt(t).putInt(len).put((byte) (dataIn ? 0x80 : 0)).put((byte) 0).put((byte) cb.length);
            cbw.put(cb);
            int sent = bulk(out, cbw.array(), 0, 31);
            if (sent != 31) { why = "command not taken, usb " + sent; resetOrThrow(why); continue; }

            int done = 0;
            if (len > 0) {
                boolean stalled = false;
                while (done < len) {
                    int want = Math.min(CHUNK, len - done);
                    int n = bulk(dataIn ? in : out, data, done, want);
                    if (n <= 0) { stalled = true; break; }
                    done += n;
                    if (dataIn && n < want) break;   // short packet: the disk sent less than asked
                }
                if (stalled) clearHalt(dataIn ? in : out);
            }

            byte[] csw = new byte[13];
            int n = bulk(in, csw, 0, 13);
            if (n != 13) {
                clearHalt(in);
                n = bulk(in, csw, 0, 13);
            }
            if (n != 13) { why = "no status, usb " + n + ", data " + done + "/" + len; resetOrThrow(why); continue; }
            ByteBuffer s = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN);
            if (s.getInt(0) != 0x53425355 || s.getInt(4) != t) { why = "bad status block"; resetOrThrow(why); continue; }
            int status = csw[12];
            int residue = s.getInt(8);
            if (status == 0) {
                // Only a full data phase counts: a partial read or write must never pass as done
                if (done == len && residue == 0) return;
                // INQUIRY and REQUEST SENSE may legally send less than asked
                if ((cb[0] == 0x12 && done >= 5) || (cb[0] == 0x03 && done >= 14)) return;
                why = "short data " + done + "/" + len + ", left " + residue;
                resetOrThrow(why);
                continue;
            }
            if (status == 1) {
                if (cb[0] == 0x03) throw new IOException("Disk error");
                byte[] sense = new byte[18];
                try { command(new byte[]{0x03, 0, 0, 0, 18, 0}, sense, 18, true); } catch (IOException ignored) { }
                if (attempt < 2 && (sense[2] & 0x0F) == 0x06) continue;   // unit attention: just retry
                throw new IOException(String.format("Disk said no (sense %X/%02X/%02X)", sense[2] & 0x0F, sense[12], sense[13]));
            }
            why = "phase error, status " + status;
            resetOrThrow(why);
        }
        throw new IOException("The disk stopped answering. Unplug it and try again.\n\n(Details: command "
                + String.format("%02X", cb[0] & 0xff) + ", " + why + ")");
    }

    private int bulk(UsbEndpoint ep, byte[] buf, int off, int len) {
        if (off == 0) return conn.bulkTransfer(ep, buf, len, TIMEOUT);
        return conn.bulkTransfer(ep, buf, off, len, TIMEOUT);
    }

    /**
     * Clears a stalled endpoint. The raw CLEAR_FEATURE resets only the disk's data toggle; SET_INTERFACE afterwards
     * resets the host's too, so the two sides don't end up out of step (which would look like a dead disk).
     */
    private void clearHalt(UsbEndpoint ep) {
        conn.controlTransfer(0x02, 0x01, 0, ep.getAddress(), null, 0, TIMEOUT);
        try { conn.setInterface(iface); } catch (Exception ignored) { }
    }

    /**
     * Bulk-only mass storage reset, then clear both endpoints. SET_INTERFACE afterwards also resets the host's
     * data toggles, which a raw CLEAR_FEATURE doesn't. Returns false when the disk didn't take the reset.
     */
    private boolean reset() {
        int r = conn.controlTransfer(0x21, 0xFF, 0, iface.getId(), null, 0, TIMEOUT);
        int a = conn.controlTransfer(0x02, 0x01, 0, in.getAddress(), null, 0, TIMEOUT);
        int b = conn.controlTransfer(0x02, 0x01, 0, out.getAddress(), null, 0, TIMEOUT);
        try { conn.setInterface(iface); } catch (Exception ignored) { }
        // Give the disk time to recover from the reset before the next command
        try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
        return r >= 0 && a >= 0 && b >= 0;
    }

    /** Resets before a retry; if the reset didn't work, retrying (above all a write) would send garbage, so stop. */
    private void resetOrThrow(String why) throws IOException {
        if (!reset()) throw new IOException("The iPod stopped answering. Unplug it and try again.\n\n(Details: " + why + ", reset refused)");
    }
}
