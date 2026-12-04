package com.pbpmaker.core;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/** A Source backed by a file channel, optionally limited to a window of the file. */
public class ChannelSource implements Source {
    private final FileChannel ch;
    private final Closeable owner;
    private final long start;
    private final long length;

    public ChannelSource(FileChannel ch, Closeable owner) throws IOException {
        this(ch, owner, 0, ch.size());
    }

    public ChannelSource(FileChannel ch, Closeable owner, long start, long length) {
        this.ch = ch;
        this.owner = owner;
        this.start = start;
        this.length = length;
    }

    @Override public long size() { return length; }

    @Override
    public void read(long pos, byte[] b, int off, int len) throws IOException {
        int want = (int) Math.max(0, Math.min(len, length - pos));
        if (want < len) Arrays.fill(b, off + Math.max(want, 0), off + len, (byte) 0);
        ByteBuffer bb = ByteBuffer.wrap(b, off, want);
        long p = start + pos;
        while (bb.hasRemaining()) {
            int n = ch.read(bb, p);
            if (n < 0) {
                Arrays.fill(b, bb.position(), off + want, (byte) 0);
                break;
            }
            p += n;
        }
    }

    @Override
    public void close() throws IOException {
        if (owner != null) owner.close(); else ch.close();
    }
}
