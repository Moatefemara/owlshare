package com.owlshare.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import com.owlshare.core.Source;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/** Something another app handed over by address: a file, or a whole folder. */
final class Doc implements Source.Node {
    private final Context c;
    private final Uri u;
    private final String name;
    private final boolean dir;
    private final long time;
    private long size;
    private File copy;

    private Doc(Context c, Uri u, String name, boolean dir, long size, long time) { this.c = c; this.u = u; this.name = name; this.dir = dir; this.size = size; this.time = time; }

    /** The plain file where there is one, since that is the fastest to read. */
    static Source.Node of(Context c, Uri u) throws IOException {
        ContentResolver r = c.getContentResolver();
        if ("file".equals(u.getScheme())) {
            File f = new File(u.getPath());
            // Another app could point this one at its own private files.
            return f.canRead() && !f.getCanonicalPath().startsWith(new File(c.getApplicationInfo().dataDir).getCanonicalPath()) ? new Source.FileNode(f) : null;
        }
        if ((c.getPackageName() + ".files").equals(u.getAuthority())) return null;
        boolean tree = DocumentsContract.isTreeUri(u);
        Uri d = tree && !DocumentsContract.isDocumentUri(c, u) ? DocumentsContract.buildDocumentUriUsingTree(u, DocumentsContract.getTreeDocumentId(u)) : u;
        File f = plain(c, d);
        if (f != null && f.canRead() && (!f.isDirectory() || f.list() != null)) return new Source.FileNode(f);
        String n = null;
        long s = -1, t = System.currentTimeMillis();
        boolean dir = tree;
        Cursor q = null;
        try {
            q = r.query(d, null, null, null, null);
            if (q != null && q.moveToFirst()) {
                int i = q.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) n = q.getString(i);
                i = q.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !q.isNull(i)) s = q.getLong(i);
                i = q.getColumnIndex("last_modified");
                if (i >= 0 && q.getLong(i) > 0) t = q.getLong(i);
                i = q.getColumnIndex("mime_type");
                if (i >= 0) dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(i));
            }
        } catch (RuntimeException ignored) { }
        finally { if (q != null) q.close(); }
        if (n == null || n.isEmpty()) n = u.getLastPathSegment() == null ? "file" : u.getLastPathSegment();
        n = n.replace('/', '_');
        if (n.indexOf('.') < 0 && !dir) { String x = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(r.getType(d)); if (x != null) n += "." + x; }
        Doc x = new Doc(c, d, n, dir, s, t);
        if (!dir) x.settle();
        return x;
    }

    /** Where a document really lies, if its address says so and it may be read there. */
    private static File plain(Context c, Uri u) {
        try {
            String a = u.getAuthority();
            if ("com.android.externalstorage.documents".equals(a)) {
                String[] w = DocumentsContract.getDocumentId(u).split(":", 2);
                if (w.length < 2) return null;
                return new File(w[0].equals("primary") ? Environment.getExternalStorageDirectory() : new File("/storage/" + w[0]), w[1]);
            }
            if ("com.android.providers.downloads.documents".equals(a)) { String id = DocumentsContract.getDocumentId(u); return id.startsWith("raw:") ? new File(id.substring(4)) : null; }
            if ("media".equals(a)) {
                Cursor q = c.getContentResolver().query(u, new String[]{"_data"}, null, null, null);
                if (q != null) try { if (q.moveToFirst() && q.getString(0) != null) return new File(q.getString(0)); } finally { q.close(); }
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** The true size, asked of the file itself: some apps report a wrong one, and some hand over a stream with none. */
    private void settle() throws IOException {
        ParcelFileDescriptor p = open(u);
        try {
            FileInputStream in = new FileInputStream(p.getFileDescriptor());
            long s = p.getStatSize();
            boolean seek = false;
            if (s >= 0) try { in.getChannel().position(0); seek = true; } catch (IOException ignored) { }
            if (seek) { size = s; return; }
            File d = new File(c.getCacheDir(), "in");
            d.mkdirs();
            copy = File.createTempFile("s", "", d);
            FileOutputStream o = new FileOutputStream(copy);
            try { byte[] b = new byte[1 << 18]; for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n); } finally { o.close(); }
            size = copy.length();
        } finally { p.close(); }
    }

    private ParcelFileDescriptor open(Uri u) throws IOException {
        try {
            ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(u, "r");
            if (p == null) throw new IOException("closed");
            return p;
        } catch (SecurityException | IllegalArgumentException x) { throw new IOException(x); }
    }

    public String name() { return name; }
    public boolean dir() { return dir; }
    public long size() { return size; }
    public long time() { return time; }
    public String key() { return "u:" + u; }

    public FileChannel open() throws IOException {
        if (copy != null) return new FileInputStream(copy).getChannel();
        return new ParcelFileDescriptor.AutoCloseInputStream(open(u)).getChannel();
    }

    public List<Source.Node> kids() {
        ArrayList<Source.Node> l = new ArrayList<Source.Node>();
        Cursor q = null;
        try {
            q = c.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(u, DocumentsContract.getDocumentId(u)), new String[]{"document_id", "_display_name", "mime_type", "_size", "last_modified"}, null, null, null);
            if (q == null) return null;
            while (q.moveToNext()) l.add(new Doc(c, DocumentsContract.buildDocumentUriUsingTree(u, q.getString(0)), String.valueOf(q.getString(1)).replace('/', '_'), DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(2)), q.isNull(3) ? -1 : q.getLong(3), q.getLong(4)));
        } catch (RuntimeException x) { return null; }
        finally { if (q != null) q.close(); }
        return l;
    }
}
