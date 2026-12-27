package com.owlshare.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Base64;
import java.io.File;
import java.io.FileNotFoundException;

/** Lets another app read one file that the person chose to open or share with it. */
public final class Files extends ContentProvider {
    static Uri uri(File f, String as) {
        return new Uri.Builder().scheme("content").authority("com.owlshare.app.files").appendPath(Base64.encodeToString(f.getPath().getBytes(java.nio.charset.StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING)).appendPath(as == null ? f.getName() : as).build();
    }
    private static File file(Uri u) { return new File(new String(Base64.decode(u.getPathSegments().get(0), Base64.URL_SAFE), java.nio.charset.StandardCharsets.UTF_8)); }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri u) { return Phone.mime(u.getLastPathSegment()); }
    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        if (p == null) p = new String[]{"_display_name", "_size"};
        MatrixCursor c = new MatrixCursor(p);
        Object[] r = new Object[p.length];
        for (int i = 0; i < p.length; i++) r[i] = "_display_name".equals(p[i]) ? u.getLastPathSegment() : "_size".equals(p[i]) ? (Object) file(u).length() : "mime_type".equals(p[i]) ? getType(u) : null;
        c.addRow(r);
        return c;
    }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
