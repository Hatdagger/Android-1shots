package com.pbpmaker.core;

import java.io.Closeable;
import java.io.IOException;

/** A read-only stream of bytes that can be read at any position. */
public interface Source extends Closeable {
    long size();

    /** Fills b[off..off+len) from position pos. Bytes past the end read as zeros. */
    void read(long pos, byte[] b, int off, int len) throws IOException;
}
