package com.pbpmaker.core;

import java.io.IOException;
import java.util.List;

/** The files in one folder, found by name (letter case doesn't matter). */
public interface FileAccess {
    /** All file names in the folder. */
    List<String> names();

    long size(String name);

    Source open(String name) throws IOException;

    /** The folder's real name for this file, ignoring letter case, or null. */
    default String find(String name) {
        if (name == null) return null;
        String n = name.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        for (String s : names()) if (s.equalsIgnoreCase(n)) return s;
        return null;
    }
}
