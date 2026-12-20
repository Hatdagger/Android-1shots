package com.rocksync.app;

import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * Java port of Rockbox's ipodpatcher (utils/ipodpatcher, GPL v2+): reads an iPod's partition table and firmware
 * directory, adds or removes the Rockbox bootloader in the Apple firmware image, and converts a Mac-formatted
 * iPod to FAT32 (keeping the firmware partition).
 *
 * Supported: the iPods ipodpatcher handles the classic way (1G-5.5G, Mini, Photo/Color, Nano 1G).
 * Not supported here: Nano 2G (different install method) and iPod Classic 6G/7G (needs DFU mode).
 */
public class IpodPatcher {
    /** The ASCII art at the very start of every iPod firmware partition (ipodpatcher compares these 256 bytes). */
    private static final byte[] APPLE_STOP_SIGN = ("{{~~  /-----\\   "
            + "{{~~ /       \\  "
            + "{{~~|         | "
            + "{{~~| S T O P | "
            + "{{~~|         | "
            + "{{~~ \\       /  "
            + "{{~~  \\-----/   "
            + "Copyright(C) 200"
            + "1 Apple Computer"
            + ", Inc.----------"
            + "----------------"
            + "----------------"
            + "----------------"
            + "----------------"
            + "----------------"
            + "---------------\0").getBytes(Charset.forName("ISO-8859-1"));

    public static final int PARTTYPE_HFS = 0xffff;
    private static final int MAX_IMAGES = 10;
    /** Largest firmware image plus bootloader we'll handle (same as ipodpatcher). */
    private static final int BUFFER_SIZE = 8 * 1024 * 1024;

    public static class Image {
        public String type;          // "osos", "rsrc", "aupd", "hibe", "osbk"
        public long devOffset, len, addr, entryOffset, chksum, vers, loadAddr;
    }

    private final UsbMsd disk;
    public final int sectorSize;

    public boolean macpod;
    public final long[] pStart = new long[4], pSize = new long[4];
    public final int[] pType = new int[4];
    /** APM block size multiplier (1 = 512-byte map blocks). */
    public int apmMul = 1;

    public long start;      // firmware partition start, bytes
    public long fwoffset;   // start of firmware images, bytes
    public long diroffset;  // firmware directory, relative to start
    public final Image[] images = new Image[MAX_IMAGES];
    public int nimages, osos = -1;

    public int modelnum;
    public String modelname, modelstr, target;

    public IpodPatcher(UsbMsd disk) {
        this.disk = disk;
        this.sectorSize = disk.blockSize;
    }

    // ------------------------------------------------------------------ raw byte access (sector aligned)

    private byte[] read(long byteOff, int len) throws IOException {
        if (byteOff % sectorSize != 0) throw new IOException("unaligned read");
        int blocks = (len + sectorSize - 1) / sectorSize;
        byte[] b = new byte[blocks * sectorSize];
        disk.read(byteOff / sectorSize, b, 0, blocks);
        return b;
    }

    private void write(long byteOff, byte[] buf, int len) throws IOException {
        if (byteOff % sectorSize != 0 || len % sectorSize != 0) throw new IOException("unaligned write");
        disk.write(byteOff / sectorSize, buf, 0, len / sectorSize);
    }

    private static int le16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }
    private static long le32(byte[] b, int o) {
        return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24;
    }
    private static long be32(byte[] b, int o) {
        return (b[o] & 0xffL) << 24 | (b[o + 1] & 0xffL) << 16 | (b[o + 2] & 0xffL) << 8 | (b[o + 3] & 0xffL);
    }
    private static void putLe32(long v, byte[] b, int o) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }
    private static boolean eq(byte[] b, int o, String s) {
        for (int i = 0; i < s.length(); i++) if (b[o + i] != (byte) s.charAt(i)) return false;
        return true;
    }

    // ------------------------------------------------------------------ reading

    /** Reads the partition table. Throws if it doesn't look like an iPod. */
    public void readPartInfo() throws IOException {
        byte[] s = read(0, sectorSize);
        Arrays.fill(pStart, 0);
        Arrays.fill(pSize, 0);
        Arrays.fill(pType, 0);
        if ((s[510] & 0xff) == 0x55 && (s[511] & 0xff) == 0xaa) {
            macpod = false;
            for (int i = 0; i < 4; i++) {
                int p = 0x1be + 16 * i;
                pType[i] = s[p + 4] & 0xff;
                pStart[i] = le32(s, p + 8);
                pSize[i] = le32(s, p + 12);
            }
        } else if (s[0] == 'E' && s[1] == 'R') {
            // Apple Partition Map (from ipodloader2's check_mac_partitions, via ipodpatcher)
            macpod = true;
            int blkNo = 1;
            long partBlkCount = 1;
            apmMul = (s[2] & 0xff) / 2;
            if (apmMul < 1) apmMul = 1;
            int i = 0;
            while (blkNo <= partBlkCount && i < 4) {
                byte[] e = read((long) blkNo * apmMul * 512 / sectorSize * sectorSize, sectorSize);
                int off = (int) (((long) blkNo * apmMul * 512) % sectorSize);
                if (e[off] != 'P' || e[off + 1] != 'M') break;
                long mapCnt = be32(e, off + 4), pyStart = be32(e, off + 8), cnt = be32(e, off + 12);
                partBlkCount = mapCnt;
                if (eq(e, off + 48, "Apple_MDFW") && e[off + 58] == 0) {
                    pStart[i] = pyStart; pSize[i] = cnt; pType[i] = 0; i++;
                } else if (eq(e, off + 48, "Apple_HFS") && e[off + 57] == 0) {
                    pStart[i] = pyStart; pSize[i] = cnt; pType[i] = PARTTYPE_HFS; i++;
                }
                blkNo++;
                if (blkNo > 64) break;
            }
        } else {
            throw new IOException("This disk doesn't have an iPod partition layout");
        }
        if (pType[0] != 0 || pSize[0] == 0 || (pType[1] != 0xb && pType[1] != 0xc && pType[1] != PARTTYPE_HFS))
            throw new IOException("Partition layout is not an iPod's");
        if (pStart[0] == 0) throw new IOException("Partition layout is not an iPod's");
        long diskBytes = disk.blockCount * sectorSize;
        for (int i = 0; i < 4; i++)
            if (pSize[i] > 0 && (pStart[i] + pSize[i]) * sectorSize > diskBytes)
                throw new IOException("Partition table runs past the end of the disk");
        start = pStart[0] * sectorSize;
    }

    /** Reads the firmware partition's image directory and works out the model. */
    public void readDirectory() throws IOException {
        nimages = 0;
        osos = -1;
        byte[] s = read(start, sectorSize);
        for (int i = 0; i < APPLE_STOP_SIGN.length; i++)
            if (s[i] != APPLE_STOP_SIGN[i]) throw new IOException("Firmware partition doesn't contain Apple's header");
        if (!eq(s, 0x100, "]ih[")) throw new IOException("Bad firmware directory");
        int version = le16(s, 0x10a);
        diroffset = le32(s, 0x104) + 0x200;

        int x = (int) (diroffset % sectorSize);
        byte[] d = read(start + diroffset - x, sectorSize * 2);
        int p = x;
        if (d[p] == 0) {  // 2nd gen Nano layout
            diroffset += sectorSize - x;
            p = sectorSize;
        }
        while (nimages < MAX_IMAGES && p + 40 <= d.length && p < x + 400 + (p >= sectorSize ? sectorSize : 0)
                && (eq(d, p, "!ATA") || eq(d, p, "DNAN"))) {
            Image im = new Image();
            String t = new String(d, p + 4, 4, "ISO-8859-1");
            im.type = new StringBuilder(t).reverse().toString();   // stored backwards ("soso" -> "osos")
            im.devOffset = le32(d, p + 12);
            im.len = le32(d, p + 16);
            im.addr = le32(d, p + 20);
            im.entryOffset = le32(d, p + 24);
            im.chksum = le32(d, p + 28);
            im.vers = le32(d, p + 32);
            im.loadAddr = le32(d, p + 36);
            if (im.type.equals("osos")) osos = nimages;
            images[nimages++] = im;
            p += 40;
        }
        if (osos < 0) throw new IOException("No OSOS firmware image found");
        if (nimages > 1 && version == 2) {
            if (images[osos].vers == 0) images[osos].vers = 3;   // 3G firmware has no version
            fwoffset = start;
        } else {
            fwoffset = start + sectorSize;
        }
        getModel((int) (images[osos].vers >> 8));
    }

    private void getModel(int v) {
        modelnum = 0; modelname = null; target = null; modelstr = "Unknown iPod";
        switch (v) {
            case 0x01: set(19, "1g2g", "ipod1g2g", "iPod 1st/2nd generation"); break;
            case 0x02: set(7, "ip3g", "ipod3g", "iPod 3rd generation"); break;
            case 0x40: set(9, "mini", "ipodmini1g", "iPod Mini 1st generation"); break;
            case 0x50: set(8, "ip4g", "ipod4g", "iPod 4th generation"); break;
            case 0x60: set(3, "ipco", "ipodcolor", "iPod Photo / Color"); break;
            case 0x70: set(11, "mn2g", "ipodmini2g", "iPod Mini 2nd generation"); break;
            case 0xc0: set(4, "nano", "ipodnano1g", "iPod Nano 1st generation"); break;
            case 0xb0: set(5, "ipvd", "ipodvideo", "iPod Video (5th / 5.5th generation)"); break;
            case 0x100: set(62, "nn2x", "ipodnano2g", "iPod Nano 2nd generation"); break;
            default: modelstr = "Unknown iPod (firmware id " + Integer.toHexString(v) + ")";
        }
    }

    private void set(int num, String name, String tgt, String str) { modelnum = num; modelname = name; target = tgt; modelstr = str; }

    /** True when this phone-side installer can patch this model. */
    public boolean supported() { return modelnum != 0 && modelnum != 62; }

    public boolean hasBootloader() { return images[osos].entryOffset != 0; }

    // ------------------------------------------------------------------ backup / restore

    /** Copies the whole firmware partition (plus the first 64 sectors of the disk) so it can be put back later. */
    public void backup(OutputStream out, Progress p) throws IOException {
        long total = pSize[0] * sectorSize;
        byte[] head = read(0, 64 * 512);
        out.write(head);
        int chunk = 1024 * 1024;
        for (long done = 0; done < total; ) {
            int n = (int) Math.min(chunk, total - done);
            byte[] b = read(start + done, n);
            out.write(b, 0, n);
            done += n;
            p.update("Backing up the iPod's firmware", (int) (done * 100 / total));
        }
        out.flush();
    }

    /** Writes a backup made by {@link #backup} back into the firmware partition (not the partition table). */
    public void restore(InputStream in, long length, Progress p) throws IOException {
        long total = pSize[0] * sectorSize;
        if (length != 64 * 512 + total) throw new IOException("That backup is from a different iPod or is damaged");
        readFully(in, new byte[64 * 512]);
        int chunk = 1024 * 1024;
        byte[] b = new byte[chunk];
        for (long done = 0; done < total; ) {
            int n = (int) Math.min(chunk, total - done);
            readFully(in, b, n);
            write(start + done, n == chunk ? b : Arrays.copyOf(b, n), n);
            done += n;
            p.update("Restoring the firmware backup", (int) (done * 100 / total));
        }
        disk.sync();
    }

    private static void readFully(InputStream in, byte[] b) throws IOException { readFully(in, b, b.length); }

    private static void readFully(InputStream in, byte[] b, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, got, len - got);
            if (n < 0) throw new IOException("Backup file ended early");
            got += n;
        }
    }

    // ------------------------------------------------------------------ bootloader

    public interface Progress { void update(String what, int percent); }

    /**
     * Checks a Rockbox ".ipod" bootloader file: 4-byte big-endian checksum, 4-byte model name, then the code.
     * Returns the code without the header.
     */
    public byte[] checkBootloader(byte[] file) throws IOException {
        if (file.length < 9) throw new IOException("Bootloader file is too small");
        String name = new String(file, 4, 4, "ISO-8859-1");
        if (!name.equals(modelname)) throw new IOException("Bootloader is for \"" + name + "\" but this iPod is \"" + modelname + "\"");
        long want = be32(file, 0);
        long sum = modelnum;
        for (int i = 8; i < file.length; i++) sum = (sum + (file[i] & 0xff)) & 0xffffffffL;
        if (sum != want) throw new IOException("Bootloader download is damaged (checksum)");
        return Arrays.copyOfRange(file, 8, file.length);
    }

    /**
     * Port of add_bootloader(): appends the Rockbox bootloader to the OSOS image and points the entry at it.
     * Always call readPartInfo() and readDirectory() right before this, so the in-memory layout is the on-disk one.
     *
     * Order matters for safety: when images have to move, the directory is updated with their new places right
     * after the move, before OSOS is touched. Then an interruption after the move leaves a consistent directory,
     * and running this again doesn't move the images a second time.
     */
    public void addBootloader(byte[] boot, Progress p) throws IOException {
        if (!supported()) throw new IOException("This iPod model isn't supported by the phone installer");
        Image o = images[0];
        if (osos != 0) throw new IOException("Unexpected firmware layout (OSOS is not the first image)");
        long entryOffset = o.entryOffset > 0 ? o.entryOffset
                : (o.len + sectorSize - 1) & ~((long) sectorSize - 1);
        int length = boot.length;
        long padded = (length + sectorSize - 1) & ~((long) sectorSize - 1);
        if (entryOffset + padded > BUFFER_SIZE) throw new IOException("Bootloader too big");
        long partBytes = pSize[0] * sectorSize;

        // Check everything before the first write
        if ((fwoffset + o.devOffset) % sectorSize != 0 || entryOffset % sectorSize != 0)
            throw new IOException("Unexpected firmware layout (not sector aligned)");
        long delta = 0, srcStart = 0, srcEnd = 0;
        if (nimages > 1 && o.devOffset + entryOffset + padded > images[1].devOffset) {
            delta = o.devOffset + entryOffset + padded - images[1].devOffset + sectorSize;
            srcStart = images[1].devOffset;
            Image last = images[nimages - 1];
            srcEnd = (last.devOffset + sectorSize + last.len + (sectorSize - 1)) & ~((long) sectorSize - 1);
            if (srcStart % sectorSize != 0 || delta % sectorSize != 0)
                throw new IOException("Unexpected firmware layout (not sector aligned)");
            if (srcEnd + delta > partBytes)
                throw new IOException("Not enough room in the iPod's firmware partition for the bootloader");
        }
        if (fwoffset - start + o.devOffset + entryOffset + padded > partBytes)
            throw new IOException("Not enough room in the iPod's firmware partition for the bootloader");

        int x = (int) (diroffset % sectorSize);
        if (x + nimages * 40 > sectorSize && delta > 0)
            throw new IOException("Unexpected firmware layout (directory crosses a sector)");

        if (delta > 0) {
            p.update("Making room in the firmware", -1);
            diskmove(srcStart, srcEnd, delta);
            byte[] d = read(start + diroffset - x, sectorSize);
            for (int i = 1; i < nimages; i++) {
                putLe32(images[i].devOffset + delta, d, x + i * 40 + 12);
                images[i].devOffset += delta;
            }
            write(start + diroffset - x, d, sectorSize);
            disk.sync();
        }

        p.update("Writing the Rockbox bootloader", -1);
        byte[] buf = new byte[(int) (entryOffset + padded)];
        byte[] orig = read(fwoffset + o.devOffset, (int) entryOffset);
        System.arraycopy(orig, 0, buf, 0, (int) entryOffset);
        System.arraycopy(boot, 0, buf, (int) entryOffset, length);
        long chksum = 0;
        for (int i = 0; i < entryOffset + length; i++) chksum = (chksum + (buf[i] & 0xff)) & 0xffffffffL;
        write(fwoffset + o.devOffset, buf, buf.length);

        byte[] d = read(start + diroffset - x, sectorSize);
        putLe32(entryOffset + length, d, x + 16);
        putLe32(entryOffset, d, x + 24);
        putLe32(chksum, d, x + 28);
        putLe32(0xffffffffL, d, x + 36);
        write(start + diroffset - x, d, sectorSize);
        disk.sync();
        o.len = entryOffset + length;
        o.entryOffset = entryOffset;
        o.chksum = chksum;
    }

    /** Port of diskmove(): shifts the bytes [srcStart, srcEnd) of the image area forward by delta, copying from the end backwards. */
    private void diskmove(long srcStart, long srcEnd, long delta) throws IOException {
        long left = srcEnd - srcStart;
        while (left > 0) {
            int chunk = (int) Math.min(BUFFER_SIZE, left);
            byte[] b = read(start + srcEnd - chunk, chunk);
            write(start + srcEnd - chunk + delta, b, chunk);
            srcEnd -= chunk;
            left -= chunk;
        }
    }

    /** Port of delete_bootloader(): points the OSOS entry back at Apple's firmware alone. */
    public void removeBootloader() throws IOException {
        if (!supported()) throw new IOException("This iPod model isn't supported by the phone installer");
        if (!hasBootloader()) throw new IOException("No Rockbox bootloader installed");
        Image o = images[0];
        int length = (int) o.entryOffset;
        byte[] fw = read(fwoffset + o.devOffset, length);
        long chksum = 0;
        for (int i = 0; i < length; i++) chksum = (chksum + (fw[i] & 0xff)) & 0xffffffffL;
        int x = (int) (diroffset % sectorSize);
        byte[] d = read(start + diroffset - x, sectorSize);
        putLe32(length, d, x + 16);
        putLe32(0, d, x + 24);
        putLe32(chksum, d, x + 28);
        write(start + diroffset - x, d, sectorSize);
        disk.sync();
    }

    // ------------------------------------------------------------------ Mac -> Windows (FAT32) conversion

    /** Port of ipodpatcher --convert: DOS partition table + FAT32 format of the data partition. Erases all music. */
    public void convertToFat32(Progress p) throws IOException {
        if (!macpod) throw new IOException("This iPod is already Windows-formatted");
        if (sectorSize != 512 || apmMul != 1) throw new IOException("This iPod uses large sectors; convert it with iTunes on Windows instead");
        if (pType[1] != PARTTYPE_HFS || pSize[1] == 0) throw new IOException("Unexpected partition layout");
        p.update("Writing a Windows partition table", -1);
        byte[] mbr = new byte[512];
        for (int i = 0; i < 4; i++) {
            int o = 0x1be + i * 16;
            int type = i == 0 ? 0 : i == 1 ? 0xb : pType[i];
            if (i >= 2) { type = 0; pStart[i] = 0; pSize[i] = 0; }
            putLe32(type, mbr, o + 4);
            putLe32(pStart[i], mbr, o + 8);
            putLe32(pSize[i], mbr, o + 12);
        }
        mbr[0x1fe] = 0x55;
        mbr[0x1ff] = (byte) 0xaa;
        // format first, then the partition table, so an interrupted run leaves the iPod still readable as a Mac iPod
        Fat32.format(disk, pStart[1], pSize[1], p);
        write(0, mbr, 512);
        disk.sync();
        pType[1] = 0xb;
        macpod = false;
    }

    /** Port of fat32format.c (Tom Thornhill's fat32format, as modified for ipodpatcher). */
    static class Fat32 {
        static void format(UsbMsd disk, long partStart, long totalSectors, Progress p) throws IOException {
            final int bps = 512, reserved = 32, numFats = 2, backupBoot = 6;
            if (totalSectors < 65536) throw new IOException("Partition too small for FAT32");
            if (totalSectors >= 0xffffffffL) throw new IOException("Partition too big for FAT32");
            long mb = totalSectors * bps / (1024 * 1024);
            int spc = 1;
            if (mb > 512) spc = 4 * 1024 / bps;
            if (mb > 8192) spc = 8 * 1024 / bps;
            if (mb > 16384) spc = 16 * 1024 / bps;
            if (mb > 32768) spc = 32 * 1024 / bps;
            long fatSize = (4L * (totalSectors - reserved)) / ((long) spc * bps + 4L * numFats) + 1;
            long userArea = totalSectors - reserved - numFats * fatSize;
            long clusters = userArea / spc;
            if (clusters > 0x0FFFFFFFL) throw new IOException("Too many clusters for FAT32");
            if ((clusters * 4 + bps - 1) / bps > fatSize) throw new IOException("Drive too big to format");
            long systemArea = reserved + numFats * fatSize + spc;

            // Zero reserved sectors, both FATs and the root directory cluster
            byte[] zero = new byte[128 * bps];
            for (long done = 0; done < systemArea; ) {
                int n = (int) Math.min(128, systemArea - done);
                disk.write(partStart + done, zero, 0, n);
                done += n;
                p.update("Formatting the iPod (FAT32)", (int) (done * 100 / systemArea));
            }

            byte[] bs = new byte[1024];
            bs[0] = (byte) 0xEB; bs[1] = 0x5A; bs[2] = (byte) 0x90;
            System.arraycopy("MSWIN4.1".getBytes("US-ASCII"), 0, bs, 3, 8);
            put16(bps, bs, 11);
            bs[13] = (byte) spc;
            put16(reserved, bs, 14);
            bs[16] = (byte) numFats;
            bs[21] = (byte) 0xF8;
            put16(63, bs, 24);    // sectors per track (geometry is meaningless over USB)
            put16(255, bs, 26);   // heads
            putLe32(partStart, bs, 28);
            putLe32(totalSectors, bs, 32);
            putLe32(fatSize, bs, 36);
            putLe32(2, bs, 44);   // root cluster
            put16(1, bs, 48);     // FSInfo sector
            put16(backupBoot, bs, 50);
            bs[64] = (byte) 0x80;
            bs[66] = 0x29;
            putLe32((int) (System.currentTimeMillis() / 1000), bs, 67);
            System.arraycopy("IPOD       ".getBytes("US-ASCII"), 0, bs, 71, 11);
            System.arraycopy("FAT32   ".getBytes("US-ASCII"), 0, bs, 82, 8);
            bs[510] = 0x55; bs[511] = (byte) 0xaa;
            // FSInfo
            putLe32(0x41615252L, bs, 512);
            putLe32(0x61417272L, bs, 512 + 484);
            putLe32(clusters - 1, bs, 512 + 488);   // free clusters (cluster 2 is the root dir)
            putLe32(3, bs, 512 + 492);               // next free
            putLe32(0xaa550000L, bs, 512 + 508);
            disk.write(partStart, bs, 0, 2);
            disk.write(partStart + backupBoot, bs, 0, 2);

            byte[] fat = new byte[512];
            putLe32(0x0ffffff8L, fat, 0);
            putLe32(0x0fffffffL, fat, 4);
            putLe32(0x0fffffffL, fat, 8);
            for (int i = 0; i < numFats; i++) disk.write(partStart + reserved + i * fatSize, fat, 0, 1);
            disk.sync();
        }

        private static void put16(int v, byte[] b, int o) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    }
}
