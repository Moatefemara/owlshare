package com.owlshare.app;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.webkit.MimeTypeMap;
import com.owlshare.core.App;
import com.owlshare.core.Json;
import com.owlshare.core.Source;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** The words that only a phone can carry out. */
final class Phone implements App.Host {
    private final Owl c;
    Phone(Owl c) { this.c = c; }

    public Object call(String w, Json.Obj a) throws Exception {
        switch (w) {
            case "gallery": return gallery(a.str("k"), (int) a.num("from"), (int) Math.max(1, Math.min(500, a.num("n"))));
            case "perm": return perm(a.str("k"));
            case "system-pick": return pick(a.str("k"));
            case "copy": ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("OWLSHARE", a.str("text"))); return null;
            case "paste": return paste();
            case "link": show(new Intent(Intent.ACTION_VIEW, Uri.parse(a.str("url")))); return null;
            case "open": open(new File(a.str("path"))); return null;
            case "share-out": shareOut(a.arr("paths")); return null;
            case "install": Install.go(c, new File(a.str("path"))); return null;
            case "tether": tether(); return null;
            case "share-app": shareApp(); return null;
            case "save-to": saveTo(a.str("path")); return null;
            default: throw new App.Told("error");
        }
    }

    public void state(Json.Obj s) {
        s.obj("me").set("ver", c.version());
        boolean cam = c.getPackageManager().hasSystemFeature("android.hardware.camera.any");
        s.set("can", Json.obj().set("direct", c.radio.direct()).set("camera", cam ? "ask" : false).set("apps", true).set("tether", true).set("install", true).set("shareOut", true).set("copy", true).set("paste", true)
                .set("lift", Build.VERSION.SDK_INT >= 29).set("shareApp", true).set("bg", true));
        s.set("perm", Json.obj().set("files", c.files() ? "yes" : "no").set("near", c.near() ? "yes" : "no").set("save", Build.VERSION.SDK_INT >= 30 || c.files() ? "yes" : "no"));
        s.set("calm", android.provider.Settings.Global.getFloat(c.getContentResolver(), "animator_duration_scale", 1f) == 0f);
        s.set("roots", roots());
        s.set("wifi", Json.obj().set("band", c.radio.band()));
    }

    // ---- places

    private Json.Arr roots;
    private long rootsAt;
    private synchronized Json.Arr roots() {
        if (roots != null && System.currentTimeMillis() - rootsAt < 5000) return roots;
        Json.Arr r = new Json.Arr();
        for (File f : volumes()) {
            boolean main = r.isEmpty();
            long free = 0;
            try { free = new StatFs(f.getPath()).getAvailableBytes(); } catch (RuntimeException ignored) { }
            r.add(Json.obj().set("n", main ? "التخزين الداخلي" : label(f)).set("p", f.getPath()).set("k", main ? "phone" : "file").set("free", free));
        }
        roots = r;
        rootsAt = System.currentTimeMillis();
        return r;
    }

    private String label(File f) {
        try {
            StorageVolume v = ((StorageManager) c.getSystemService(Context.STORAGE_SERVICE)).getStorageVolume(f);
            if (v != null) return v.getDescription(c);
        } catch (RuntimeException ignored) { }
        return f.getName();
    }

    private List<File> volumes() {
        ArrayList<File> l = new ArrayList<File>();
        l.add(Environment.getExternalStorageDirectory());
        for (File f : c.getExternalFilesDirs(null)) {
            if (f == null) continue;
            int i = f.getPath().indexOf("/Android/data/");
            if (i < 0) continue;
            File r = new File(f.getPath().substring(0, i));
            if (!l.contains(r) && !r.getPath().startsWith("/storage/emulated")) l.add(r);
        }
        return l;
    }

    private void saveTo(String p) throws App.Told {
        if (!p.isEmpty()) {
            File d = new File(p), t = new File(d, ".owl-" + System.nanoTime());
            // A card's folders are often closed to apps even when they can be read.
            try { new FileOutputStream(t).close(); } catch (IOException x) { throw new App.Told("write"); } finally { t.delete(); }
        }
        c.engine.store.put("save", p);
        c.changed();
    }

    // ---- what is on the phone

    private Json.Arr gallery(String k, int from, int n) {
        if (k.equals("app")) return apps(from, n);
        Json.Arr r = new Json.Arr();
        int type = k.equals("pic") ? 1 : k.equals("vid") ? 3 : 2;
        String[] what = type == 1 ? new String[]{"_id", "_data", "_display_name", "_size"} : new String[]{"_id", "_data", "_display_name", "_size", "duration"};
        Uri u = MediaStore.Files.getContentUri("external");
        if (Build.VERSION.SDK_INT < 29 && type != 1) u = type == 3 ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String sel = Build.VERSION.SDK_INT < 29 && type != 1 ? "_size>0" : "media_type=" + type + " AND _size>0";
        // Android counts a drawing (dwg, dxf) as a picture that it cannot show.
        if (type == 1) sel += " AND (mime_type IS NULL OR mime_type NOT LIKE 'image/vnd.d%')";
        Cursor q = null;
        try {
            q = c.getContentResolver().query(u, what, sel, null, type == 2 ? "_display_name COLLATE NOCASE" : "date_modified DESC, _id DESC");
            if (q == null) return r;
            for (boolean ok = q.moveToPosition(from); ok && r.size() < n; ok = q.moveToNext()) {
                String p = q.getString(1);
                if (p == null) continue;
                String nm = q.getString(2);
                r.add(Json.obj().set("key", "f:" + p).set("name", nm == null ? new File(p).getName() : nm).set("size", q.getLong(3)).set("dur", type == 1 ? 0L : q.getLong(4)));
            }
        } catch (RuntimeException x) { c.engine.note("gallery " + x); }
        finally { if (q != null) q.close(); }
        return r;
    }

    private List<Json.Obj> apps;
    private long appsAt;

    private synchronized Json.Arr apps(int from, int n) {
        if (apps == null || from == 0 && System.currentTimeMillis() - appsAt > 20000) {
            ArrayList<Json.Obj> l = new ArrayList<Json.Obj>();
            PackageManager pm = c.getPackageManager();
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            for (ResolveInfo i : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                ApplicationInfo a = i.activityInfo.applicationInfo;
                if ((a.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (a.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 || !seen.add(a.packageName)) continue;
                long s = new File(a.sourceDir).length();
                if (a.splitSourceDirs != null) for (String x : a.splitSourceDirs) s += new File(x).length();
                l.add(Json.obj().set("key", "a:" + a.packageName).set("name", String.valueOf(a.loadLabel(pm))).set("size", s).set("dur", 0L));
            }
            final java.text.Collator k = java.text.Collator.getInstance();
            Collections.sort(l, new Comparator<Json.Obj>() { public int compare(Json.Obj a, Json.Obj b) { return k.compare(a.str("name"), b.str("name")); } });
            apps = l;
            appsAt = System.currentTimeMillis();
        }
        Json.Arr r = new Json.Arr();
        for (int i = from; i < Math.min(apps.size(), from + n); i++) r.add(apps.get(i));
        return r;
    }

    public Source.Node node(String key) {
        try {
            if (key.startsWith("a:")) return app(key.substring(2));
            if (key.startsWith("u:")) return Doc.of(c, Uri.parse(key.substring(2)));
        } catch (Exception x) { c.engine.note("node " + x); }
        return null;
    }

    private Source.Node app(final String pkg) throws PackageManager.NameNotFoundException {
        PackageManager pm = c.getPackageManager();
        final PackageInfo p = pm.getPackageInfo(pkg, 0);
        final ApplicationInfo a = p.applicationInfo;
        String nm = String.valueOf(a.loadLabel(pm)).replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", " ").trim();
        if (nm.isEmpty()) nm = pkg;
        if (a.splitSourceDirs == null || a.splitSourceDirs.length == 0) return new Named(new Source.FileNode(new File(a.sourceDir), nm + ".apk"), "a:" + pkg);
        // Many apps come in several parts. They travel together, and the other phone puts them back together.
        final String name = nm + ".apks";
        return new Source.Node() {
            public String name() { return name; }
            public boolean dir() { return true; }
            public long size() { return 0; }
            public long time() { return p.lastUpdateTime; }
            public List<Source.Node> kids() {
                ArrayList<Source.Node> l = new ArrayList<Source.Node>();
                l.add(new Source.FileNode(new File(a.sourceDir), "base.apk"));
                for (String s : a.splitSourceDirs) l.add(new Source.FileNode(new File(s), new File(s).getName()));
                return l;
            }
            public FileChannel open() throws IOException { throw new IOException("folder"); }
            public String key() { return "a:" + pkg; }
        };
    }

    /** A plain file that is found again by another key. */
    static final class Named implements Source.Node {
        private final Source.FileNode n; private final String key;
        Named(Source.FileNode n, String key) { this.n = n; this.key = key; }
        public String name() { return n.name(); }
        public boolean dir() { return false; }
        public long size() { return n.size(); }
        public long time() { return n.time(); }
        public List<Source.Node> kids() { return null; }
        public FileChannel open() throws IOException { return n.open(); }
        public String key() { return key; }
    }

    // ---- small pictures

    private final LruCache<String, byte[]> small = new LruCache<String, byte[]>(12 << 20) { @Override protected int sizeOf(String k, byte[] b) { return b.length; } };
    private final java.util.concurrent.Semaphore few = new java.util.concurrent.Semaphore(4);

    byte[] thumb(String key) {
        byte[] b = small.get(key);
        if (b != null) return b;
        few.acquireUninterruptibly();
        try {
            Bitmap m = picture(key);
            if (m == null) return null;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            boolean app = key.startsWith("a:");
            m.compress(app ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 82, o);
            b = o.toByteArray();
            small.put(key, b);
            return b;
        } catch (Exception | OutOfMemoryError x) { return null; }
        finally { few.release(); }
    }

    @SuppressWarnings("deprecation")
    private Bitmap picture(String key) throws Exception {
        if (key.startsWith("a:")) return drawn(c.getPackageManager().getApplicationIcon(key.substring(2)));
        if (key.startsWith("u:")) {
            Uri u = Uri.parse(key.substring(2));
            if (Build.VERSION.SDK_INT >= 29 && !DocumentsContract.isTreeUri(u)) return c.getContentResolver().loadThumbnail(u, new Size(320, 320), null);
            return DocumentsContract.isDocumentUri(c, u) ? DocumentsContract.getDocumentThumbnail(c.getContentResolver(), u, new android.graphics.Point(320, 320), null) : null;
        }
        File f = new File(key.startsWith("f:") ? key.substring(2) : key.substring(key.indexOf('\n') + 1));
        String t = mime(f.getName());
        if (f.getName().toLowerCase().endsWith(".apk")) {
            PackageInfo p = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
            if (p == null) return null;
            p.applicationInfo.sourceDir = p.applicationInfo.publicSourceDir = f.getPath();
            return drawn(p.applicationInfo.loadIcon(c.getPackageManager()));
        }
        boolean pic = t.startsWith("image/"), vid = t.startsWith("video/"), snd = t.startsWith("audio/");
        if (Build.VERSION.SDK_INT >= 29) {
            Size s = new Size(320, 320);
            return pic ? ThumbnailUtils.createImageThumbnail(f, s, null) : vid ? ThumbnailUtils.createVideoThumbnail(f, s, null) : snd ? ThumbnailUtils.createAudioThumbnail(f, s, null) : null;
        }
        if (vid) return ThumbnailUtils.createVideoThumbnail(f.getPath(), MediaStore.Images.Thumbnails.MINI_KIND);
        if (!pic) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, Math.min(o.outWidth, o.outHeight) / 300)));
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        int way = new android.media.ExifInterface(f.getPath()).getAttributeInt("Orientation", 1), turn = way == 6 ? 90 : way == 3 ? 180 : way == 8 ? 270 : 0;
        if (b == null || turn == 0) return b;
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(turn);
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    private static Bitmap drawn(Drawable d) {
        Bitmap b = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, 144, 144);
        d.draw(new Canvas(b));
        return b;
    }

    static String mime(String n) {
        int d = n.lastIndexOf('.');
        String x = d < 0 ? "" : n.substring(d + 1).toLowerCase(java.util.Locale.ROOT), t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(x);
        if (t != null) return t;
        if (x.equals("dwg")) return "image/vnd.dwg";
        if (x.equals("apk")) return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }

    // ---- asking the person

    private Object perm(String k) throws Exception {
        Main m = c.screen;
        if (m == null) return false;
        if (k.equals("files")) {
            if (c.files()) return true;
            if (Build.VERSION.SDK_INT < 30) return m.ask("android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.READ_EXTERNAL_STORAGE") && done();
            Intent i = new Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", Uri.parse("package:" + c.getPackageName()));
            if (i.resolveActivity(c.getPackageManager()) == null) i = new Intent("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION");
            m.result(i);
            // The switch may take a moment to count.
            for (int n = 0; n < 6 && !c.files(); n++) Thread.sleep(150);
            c.changed();
            return c.files();
        }
        if (k.equals("near")) return c.near() || (Build.VERSION.SDK_INT >= 33 ? m.ask("android.permission.NEARBY_WIFI_DEVICES") : m.ask("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")) && done();
        if (k.equals("cam")) return Owl.has(c, "android.permission.CAMERA") || m.ask("android.permission.CAMERA");
        return false;
    }

    private boolean done() { c.env.stale(); return true; }

    private Object pick(String k) throws Exception {
        Main m = c.screen;
        if (m == null) return 0L;
        Intent i = k.equals("tree") ? new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(k.equals("pic") ? "image/*" : k.equals("vid") ? "video/*" : k.equals("snd") ? "audio/*" : "*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        Intent r = m.result(i);
        if (r == null) return 0L;
        return (long) take(r, true);
    }

    /** Adds whatever an Intent carries to the things to send. */
    int take(Intent r, boolean keep) {
        ArrayList<Uri> l = new ArrayList<Uri>();
        if (r.getClipData() != null) for (int i = 0; i < r.getClipData().getItemCount(); i++) { Uri u = r.getClipData().getItemAt(i).getUri(); if (u != null) l.add(u); }
        if (l.isEmpty() && r.getData() != null) l.add(r.getData());
        if (l.isEmpty()) {
            if (Intent.ACTION_SEND_MULTIPLE.equals(r.getAction())) { ArrayList<Uri> x = r.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (x != null) l.addAll(x); }
            else { Uri x = r.getParcelableExtra(Intent.EXTRA_STREAM); if (x != null) l.add(x); }
        }
        int n = 0;
        for (Uri u : l) {
            if (u == null) continue;
            if (keep) try { c.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException ignored) { }
            try { Source.Node x = Doc.of(c, u); if (x != null) { c.app.add(x); n++; } } catch (Exception x) { c.engine.note("take " + x); }
        }
        return n;
    }

    private String paste() throws Exception {
        final String[] s = {""};
        final Main m = c.screen;
        if (m == null) return "";
        final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        m.runOnUiThread(new Runnable() { public void run() {
            try {
                ClipData d = ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).getPrimaryClip();
                if (d != null && d.getItemCount() > 0) { CharSequence t = d.getItemAt(0).coerceToText(m); if (t != null) s[0] = t.toString(); }
            } catch (RuntimeException ignored) { }
            l.countDown();
        } });
        l.await(3, java.util.concurrent.TimeUnit.SECONDS);
        return s[0];
    }

    // ---- handing things to other apps

    void show(Intent i) throws App.Told {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(i); } catch (ActivityNotFoundException | SecurityException x) { throw new App.Told("noapp"); }
    }

    /** The same page of the store, for a phone without the store's app. */
    void quietly(String pkg) { try { show(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + pkg))); } catch (App.Told ignored) { } }

    private void open(File f) throws App.Told {
        if (!f.exists()) throw new App.Told("gone");
        if (f.isDirectory()) {
            String root = Environment.getExternalStorageDirectory().getPath(), p = f.getPath(), id = null;
            if (p.equals(root) || p.startsWith(root + "/")) id = "primary:" + (p.length() > root.length() ? p.substring(root.length() + 1) : "");
            else if (p.startsWith("/storage/")) { String[] w = p.substring(9).split("/", 2); id = w[0] + ":" + (w.length > 1 ? w[1] : ""); }
            if (id == null) throw new App.Told("noapp");
            show(new Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id), "vnd.android.document/directory").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            return;
        }
        show(new Intent(Intent.ACTION_VIEW).setDataAndType(Files.uri(f, null), mime(f.getName())).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    private void shareOut(Json.Arr l) throws App.Told {
        ArrayList<Uri> u = new ArrayList<Uri>();
        String t = null;
        ArrayList<File> all = new ArrayList<File>();
        for (Object o : l) flat(new File(String.valueOf(o)), all);
        for (File f : all) { u.add(Files.uri(f, null)); String m = mime(f.getName()); t = t == null || t.equals(m) ? m : t.split("/")[0].equals(m.split("/")[0]) ? t.split("/")[0] + "/*" : "*/*"; }
        if (u.isEmpty()) throw new App.Told("gone");
        hand(u, t);
    }

    private static void flat(File f, List<File> l) {
        if (l.size() >= 200) return;
        File[] k = f.isDirectory() ? f.listFiles() : null;
        if (k != null) for (File x : k) flat(x, l); else if (f.isFile()) l.add(f);
    }

    private void hand(ArrayList<Uri> u, String t) throws App.Told {
        Intent i = u.size() == 1 ? new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, u.get(0)) : new Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, u);
        ClipData d = ClipData.newRawUri("", u.get(0));
        for (int k = 1; k < u.size(); k++) d.addItem(new ClipData.Item(u.get(k)));
        i.setClipData(d);
        i.setType(t).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        show(Intent.createChooser(i, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    private void shareApp() throws App.Told {
        hand(new ArrayList<Uri>(Collections.singletonList(Files.uri(new File(c.getApplicationInfo().sourceDir), "OWLSHARE.apk"))), "application/vnd.android.package-archive");
    }

    private void tether() throws App.Told {
        for (Intent i : new Intent[]{new Intent("android.settings.TETHER_SETTINGS"), new Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"), new Intent("android.settings.WIRELESS_SETTINGS")})
            try { show(i); return; } catch (App.Told ignored) { }
        throw new App.Told("noapp");
    }

    // ---- links without a router

    public Json.Obj raise(boolean auto) throws Exception { if (!auto && !c.near()) perm("near"); return c.radio.raise(auto); }
    public boolean join(String s, String p) throws Exception { if (!c.app.quiet() && !c.near()) perm("near"); return c.radio.join(s, p, c.app.quiet()); }
    public void lower() { c.radio.lower(); }
    public boolean canLift() { return c.radio.canLift(); }
}
