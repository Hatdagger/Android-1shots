package com.pbpmaker.app;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import com.pbpmaker.core.ChannelSource;
import com.pbpmaker.core.FileAccess;
import com.pbpmaker.core.Source;

import java.io.Closeable;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Folder access through Android's document picker (works for SD cards and USB drives too). */
final class Saf {
    private Saf() {}

    static final class Entry {
        final String name, docId, mime;
        final long size;
        Entry(String name, String docId, String mime, long size) {
            this.name = name; this.docId = docId; this.mime = mime; this.size = size;
        }
        boolean isDir() { return Document.MIME_TYPE_DIR.equals(mime); }
    }

    static String rootDocId(Uri tree) { return DocumentsContract.getTreeDocumentId(tree); }

    static Uri doc(Uri tree, String docId) { return DocumentsContract.buildDocumentUriUsingTree(tree, docId); }

    static List<Entry> list(ContentResolver cr, Uri tree, String docId) {
        List<Entry> out = new ArrayList<>();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE};
        try (Cursor c = cr.query(kids, cols, null, null, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                out.add(new Entry(c.getString(0), c.getString(1), c.getString(2), c.isNull(3) ? 0 : c.getLong(3)));
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    static Entry child(ContentResolver cr, Uri tree, String parentId, String name) {
        for (Entry e : list(cr, tree, parentId)) if (e.name.equalsIgnoreCase(name)) return e;
        return null;
    }

    /** Finds or makes a sub-folder; returns its document id. */
    static String folder(ContentResolver cr, Uri tree, String parentId, String name) throws IOException {
        Entry e = child(cr, tree, parentId, name);
        if (e != null && e.isDir()) return e.docId;
        Uri made = DocumentsContract.createDocument(cr, doc(tree, parentId), Document.MIME_TYPE_DIR, name);
        if (made == null) throw new IOException("Couldn't make folder " + name);
        return DocumentsContract.getDocumentId(made);
    }

    /** Finds or makes a file; returns its uri. */
    static Uri file(ContentResolver cr, Uri tree, String parentId, String name) throws IOException {
        Entry e = child(cr, tree, parentId, name);
        if (e != null && !e.isDir()) return doc(tree, e.docId);
        Uri made = DocumentsContract.createDocument(cr, doc(tree, parentId), "application/octet-stream", name);
        if (made == null) throw new IOException("Couldn't make file " + name);
        return made;
    }

    static Source openSource(ContentResolver cr, Uri uri) throws IOException {
        final ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
        if (pfd == null) throw new FileNotFoundException(uri.toString());
        final FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        Closeable owner = () -> { in.close(); pfd.close(); };
        return new ChannelSource(in.getChannel(), owner);
    }

    /** The files of one folder, for the converter. */
    static FileAccess access(final ContentResolver cr, final Uri tree, List<Entry> entries) {
        final Map<String, Entry> files = new LinkedHashMap<>();
        for (Entry e : entries) if (!e.isDir()) files.put(e.name, e);
        return new FileAccess() {
            @Override public List<String> names() { return new ArrayList<>(files.keySet()); }
            @Override public long size(String name) {
                Entry e = files.get(name);
                return e == null ? 0 : e.size;
            }
            @Override public Source open(String name) throws IOException {
                Entry e = files.get(name);
                if (e == null) throw new FileNotFoundException(name);
                return openSource(cr, doc(tree, e.docId));
            }
        };
    }

    /** A readable name for a picked folder. */
    static String label(Uri tree) {
        String id = rootDocId(tree);
        int colon = id.indexOf(':');
        String vol = colon >= 0 ? id.substring(0, colon) : "";
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        String where = "primary".equals(vol) ? "Phone" : (vol.isEmpty() ? "" : "Card " + vol);
        return path.isEmpty() ? (where.isEmpty() ? id : where) : (where.isEmpty() ? path : where + " / " + path);
    }
}
