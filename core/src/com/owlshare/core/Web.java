package com.owlshare.core;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A small web server for devices that don't have the app: they fetch the app itself, or files, in their browser. */
public final class Web {
    /** Pages and programs that can be handed out. */
    public interface Shelf {
        byte[] page(String name) throws IOException;
        File app();
        /** The laptop program, or null. */
        InputStream pc() throws IOException;
        long pcSize();
    }

    private final Engine e;
    public volatile Shelf shelf;
    /** Handing out the app is on. */
    public volatile boolean app;
    /** The word in the address of the current browser session, or null. */
    public volatile String key;
    public volatile Source src;
    public volatile String text = "";
    public final AtomicLong sent = new AtomicLong(), got = new AtomicLong();
    public volatile int took, apps;
    public volatile long seen;

    Web(Engine e) { this.e = e; }

    public synchronized String open(List<Source.Node> what, String txt) throws IOException {
        Source s = null;
        if (what != null && !what.isEmpty()) { s = new Source(what); s.scan(null); }
        src = s;
        text = txt == null ? "" : txt;
        if (key == null) { key = Keys.hex(Keys.random(5)); sent.set(0); got.set(0); took = 0; seen = 0; }
        e.env.changed();
        return key;
    }

    public synchronized void shut() { key = null; src = null; text = ""; e.env.changed(); }

    private static final class Req {
        String method, path;
        final Map<String, String> head = new HashMap<String, String>(), query = new HashMap<String, String>();
        long num(String k) { try { return Long.parseLong(head.get(k)); } catch (RuntimeException x) { return -1; } }
    }

    private static Req read(InputStream in, byte[] first) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (first != null) b.write(first, 0, first.length);
        int z = 0;
        while (z < 4) {
            int c = in.read();
            if (c < 0) return null;
            b.write(c);
            z = c == "\r\n\r\n".charAt(z) ? z + 1 : c == '\r' ? 1 : 0;
            if (b.size() > 32768) return null;
        }
        String[] l = new String(b.toByteArray(), Keys.UTF8).split("\r\n");
        String[] w = l[0].split(" ");
        if (w.length < 3 || !w[2].startsWith("HTTP/1.")) return null;
        Req r = new Req();
        r.method = w[0];
        String p = w[1];
        int q = p.indexOf('?');
        if (q >= 0) {
            for (String x : p.substring(q + 1).split("&")) { int i = x.indexOf('='); if (i > 0) r.query.put(x.substring(0, i), URLDecoder.decode(x.substring(i + 1), "UTF-8")); }
            p = p.substring(0, q);
        }
        r.path = p;
        for (int i = 1; i < l.length; i++) { int c = l[i].indexOf(':'); if (c > 0) r.head.put(l[i].substring(0, c).trim().toLowerCase(java.util.Locale.ROOT), l[i].substring(c + 1).trim()); }
        return r;
    }

    void serve(Socket s, byte[] first) throws IOException {
        s.setSoTimeout(60000);
        InputStream in = new java.io.BufferedInputStream(s.getInputStream(), 65536);
        OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);
        while (e.on) {
            Req r = read(in, first);
            first = null;
            if (r == null) return;
            boolean more = one(r, in, out);
            out.flush();
            if (!more || "close".equalsIgnoreCase(r.head.get("connection"))) return;
        }
    }

    private static void head(OutputStream o, String code, String type, long len, String... more) throws IOException {
        StringBuilder b = new StringBuilder("HTTP/1.1 ").append(code).append("\r\nContent-Type: ").append(type)
                .append("\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nCache-Control: no-store\r\n");
        if (len >= 0) b.append("Content-Length: ").append(len).append("\r\n");
        for (String m : more) b.append(m).append("\r\n");
        o.write(b.append("\r\n").toString().getBytes(Keys.UTF8));
    }

    private static boolean say(OutputStream o, String code, String type, byte[] b) throws IOException {
        head(o, code, type, b.length);
        o.write(b);
        return true;
    }

    private static String quoted(String n) throws IOException { return URLEncoder.encode(n, "UTF-8").replace("+", "%20"); }

    private boolean one(Req r, InputStream in, OutputStream out) throws IOException {
        String p = r.path;
        boolean get = r.method.equals("GET") || r.method.equals("HEAD");
        String k = key;
        if (k != null && p.startsWith("/s/" + k + "/")) { seen = System.currentTimeMillis(); return session(r, p.substring(4 + k.length()), get, in, out); }
        if (!get) { say(out, "405 No", "text/plain", new byte[0]); return false; }
        if (p.equals("/")) return say(out, "200 OK", "text/html; charset=utf-8", shelf.page("get.html"));
        if (p.equals("/info")) return say(out, "200 OK", "application/json", Json.obj().set("name", e.name()).set("app", app).set("pc", app && shelf.pcSize() > 0 ? shelf.pcSize() : 0L)
                .set("size", app && shelf.app() != null ? shelf.app().length() : 0L).toString().getBytes(Keys.UTF8));
        if (p.startsWith("/page/")) return page(p.substring(6), out);
        if (app && p.equals("/OWLSHARE.apk") && shelf.app() != null) {
            FileInputStream f = new FileInputStream(shelf.app());
            try {
                boolean ok = file(r, f.getChannel(), shelf.app().length(), "OWLSHARE.apk", "application/vnd.android.package-archive", out, null);
                if (r.method.equals("GET") && !r.head.containsKey("range")) { apps++; e.env.changed(); }
                return ok;
            } finally { f.close(); }
        }
        if (app && p.equals("/OWLSHARE.exe") && shelf.pcSize() > 0) {
            InputStream f = shelf.pc();
            try {
                head(out, "200 OK", "application/octet-stream", shelf.pcSize(), "Content-Disposition: attachment; filename=\"OWLSHARE.exe\"");
                if (r.method.equals("HEAD")) return true;
                byte[] b = new byte[65536];
                for (int n; (n = f.read(b)) > 0; ) out.write(b, 0, n);
                apps++;
                e.env.changed();
                return true;
            } finally { f.close(); }
        }
        return say(out, "404 Not Found", "text/html; charset=utf-8", shelf.page("get.html"));
    }

    private boolean page(String n, OutputStream out) throws IOException {
        if (!n.matches("[a-z0-9.-]+") || n.contains("..")) return say(out, "404 Not Found", "text/plain", new byte[0]);
        try {
            byte[] b = shelf.page(n);
            return say(out, "200 OK", n.endsWith(".png") ? "image/png" : n.endsWith(".svg") ? "image/svg+xml" : n.endsWith(".woff2") ? "font/woff2" : n.endsWith(".js") ? "text/javascript; charset=utf-8" : n.endsWith(".css") ? "text/css; charset=utf-8" : "application/octet-stream", b);
        } catch (IOException x) { return say(out, "404 Not Found", "text/plain", new byte[0]); }
    }

    private boolean session(Req r, String p, boolean get, InputStream in, OutputStream out) throws IOException {
        Source s = src;
        if (get && p.isEmpty()) return say(out, "200 OK", "text/html; charset=utf-8", shelf.page("web.html"));
        if (get && p.equals("list")) {
            Json.Arr a = new Json.Arr();
            if (s != null) for (int i = 0; i < s.m.n; i++) if (!s.m.dir(i)) a.add(Json.obj().set("i", (long) i).set("p", s.m.path(i, '/')).set("s", s.m.size[i]));
            return say(out, "200 OK", "application/json", Json.obj().set("name", e.name()).set("text", text).set("files", a).toString().getBytes(Keys.UTF8));
        }
        if (get && p.startsWith("f/") && s != null) {
            int i;
            try { i = Integer.parseInt(p.substring(2).split("/")[0]); } catch (NumberFormatException x) { i = -1; }
            if (i < 0 || i >= s.m.n || s.m.dir(i)) return say(out, "404 Not Found", "text/plain", new byte[0]);
            FileChannel c = s.open(i);
            try {
                boolean ok = file(r, c, s.m.size[i], s.m.name[i], "application/octet-stream", out, sent);
                took++;
                e.env.changed();
                return ok;
            } finally { c.close(); }
        }
        if (get && p.equals("all.zip") && s != null) {
            head(out, "200 OK", "application/zip", -1, "Connection: close", "Content-Disposition: attachment; filename=\"OWLSHARE.zip\"");
            if (r.method.equals("HEAD")) return false;
            ZipOutputStream z = new ZipOutputStream(out, Keys.UTF8);
            z.setLevel(Deflater.NO_COMPRESSION);
            byte[] b = new byte[262144];
            for (int i = 0; i < s.m.n; i++) {
                ZipEntry n = new ZipEntry(s.m.path(i, '/') + (s.m.dir(i) ? "/" : ""));
                n.setTime(s.m.time[i]);
                z.putNextEntry(n);
                if (!s.m.dir(i)) {
                    FileChannel c = s.open(i);
                    try { ByteBuffer v = ByteBuffer.wrap(b); for (int k; (k = c.read(v)) > 0; v.clear()) { z.write(b, 0, k); sent.addAndGet(k); } } finally { c.close(); }
                }
                z.closeEntry();
            }
            z.finish();
            took++;
            e.env.changed();
            return false;
        }
        if (r.method.equals("POST") && p.equals("text")) {
            long n = r.num("content-length");
            if (n < 0 || n > 4 << 20) return say(out, "413 No", "text/plain", new byte[0]);
            byte[] b = new byte[(int) n];
            new java.io.DataInputStream(in).readFully(b);
            Recv j = new Recv(e, Keys.hex(Keys.random(16)));
            j.peer = "web";
            j.peerType = "web";
            j.text = new String(b, Keys.UTF8);
            e.jobs.put(j.id, j);
            j.state(Job.DONE);
            return say(out, "200 OK", "application/json", "{}".getBytes(Keys.UTF8));
        }
        if (r.method.equals("POST") && p.equals("up")) return up(r, in, out);
        return say(out, "404 Not Found", "text/plain", new byte[0]);
    }

    private boolean file(Req r, FileChannel c, long size, String name, String type, OutputStream out, AtomicLong count) throws IOException {
        long from = 0, to = size - 1;
        String rg = r.head.get("range");
        boolean part = false;
        if (rg != null && rg.matches("bytes=\\d*-\\d*") && rg.length() > 7) {
            String[] w = (rg.substring(6) + " ").split("-");
            String a = w[0].trim(), b = w[1].trim();
            try {
                if (a.isEmpty()) from = Math.max(0, size - Long.parseLong(b)); else { from = Long.parseLong(a); if (!b.isEmpty()) to = Math.min(to, Long.parseLong(b)); }
            } catch (NumberFormatException x) { from = size; }
            if (from > to) { head(out, "416 No", "text/plain", 0, "Content-Range: bytes */" + size); return true; }
            part = true;
        }
        long left = to - from + 1;
        String disp = "Content-Disposition: attachment; filename*=UTF-8''" + quoted(name);
        if (part) head(out, "206 Partial Content", type, left, "Accept-Ranges: bytes", disp, "Content-Range: bytes " + from + "-" + to + "/" + size);
        else head(out, "200 OK", type, left, "Accept-Ranges: bytes", disp);
        if (r.method.equals("HEAD")) return true;
        byte[] b = new byte[262144];
        ByteBuffer v = ByteBuffer.wrap(b);
        c.position(from);
        while (left > 0) {
            v.clear();
            v.limit((int) Math.min(b.length, left));
            int k = c.read(v);
            if (k <= 0) return false;
            out.write(b, 0, k);
            left -= k;
            if (count != null) { count.addAndGet(k); seen = System.currentTimeMillis(); }
        }
        return true;
    }

    private final HashMap<String, File> batch = new HashMap<String, File>();

    private boolean up(Req r, InputStream in, OutputStream out) throws IOException {
        long n = r.num("content-length");
        String rel = r.query.get("p");
        if (n < 0 || rel == null) { say(out, "411 No", "text/plain", new byte[0]); return false; }
        File save = e.env.save();
        save.mkdirs();
        if (Store.room(save) < n + (8L << 20)) { say(out, "507 Full", "application/json", "{\"why\":\"space\"}".getBytes(Keys.UTF8)); return false; }
        if (n > e.env.maxFile(save)) { say(out, "507 Full", "application/json", "{\"why\":\"fat\"}".getBytes(Keys.UTF8)); return false; }
        String[] w = rel.split("/");
        StringBuilder in2 = new StringBuilder();
        for (int i = 1; i < w.length; i++) if (!w[i].isEmpty()) in2.append(in2.length() > 0 ? "/" : "").append(Manifest.safe(w[i], 240));
        String topName = Manifest.safe(w.length == 0 ? "file" : w[0], 240);
        boolean inside = in2.length() > 0;
        File top = null;
        String bk = r.query.get("b") + "/" + topName;
        synchronized (batch) {
            if (inside) top = batch.get(bk);
            if (top == null) {
                top = new File(save, topName);
                for (int i = 2; top.exists() || new File(top.getPath() + ".part").exists(); i++) top = new File(save, Manifest.numbered(topName, i, inside));
                if (inside) { if (!top.mkdirs()) throw new IOException("no folder"); batch.put(bk, top); }
                else new FileOutputStream(top.getPath() + ".part").close();
            }
        }
        File at = inside ? new File(top, in2.toString()) : top;
        at.getParentFile().mkdirs();
        File part = new File(at.getPath() + ".part");
        boolean ok = false;
        try {
            FileOutputStream f = new FileOutputStream(part);
            try {
                byte[] b = new byte[262144];
                for (long left = n; left > 0; ) {
                    int k = in.read(b, 0, (int) Math.min(b.length, left));
                    if (k < 0) throw new IOException("cut");
                    f.write(b, 0, k);
                    left -= k;
                    got.addAndGet(k);
                    seen = System.currentTimeMillis();
                }
            } finally { f.close(); }
            String t = r.query.get("t");
            if (t != null) try { part.setLastModified(Long.parseLong(t)); } catch (NumberFormatException ignored) { }
            ok = Recv.move(part, at);
        } finally { if (!ok) part.delete(); }
        java.util.ArrayList<File> l = new java.util.ArrayList<File>();
        l.add(at);
        e.env.arrived(l);
        if (!inside || r.query.containsKey("first")) {
            Json.Arr pl = new Json.Arr();
            pl.add(top.getPath());
            e.store.log(Json.obj().set("id", Keys.hex(Keys.random(16))).set("out", false).set("peer", "web").set("pt", "web").set("state", "done").set("title", top.getName())
                    .set("bytes", inside ? 0L : n).set("done", n).set("files", 1L).set("began", System.currentTimeMillis()).set("ended", System.currentTimeMillis()).set("places", pl));
        }
        e.env.changed();
        return say(out, "200 OK", "application/json", "{}".getBytes(Keys.UTF8));
    }
}
