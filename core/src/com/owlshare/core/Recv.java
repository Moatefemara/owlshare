package com.owlshare.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** The receiving side of a transfer. Everything lands in a hidden folder first and appears under its name once it is whole. */
public final class Recv extends Job {
    public static final String PART = ".owlshare-partial";

    volatile boolean listed;
    /** When the sender was asked to go on, until it does. */
    volatile long asked;
    Json.Arr tops = new Json.Arr();
    long roots;
    long bytes, files, dirs;
    String digest = "";
    private ByteArrayOutputStream list = new ByteArrayOutputStream();
    volatile File save, stage;
    private final BitSet have = new BitSet();
    private int nhave;
    private Json.Arr acks = new Json.Arr();
    private volatile boolean dirty, over;
    private long savedAt;
    private final HashSet<Integer> broken = new HashSet<Integer>();
    private final HashSet<Integer> out = new HashSet<Integer>();
    /** Where things ended up. */
    public final ArrayList<String> places = new ArrayList<String>();
    private int busy;
    long need;
    private boolean prepared;

    private static final class Open { FileChannel ch; File f; int users; }
    private final HashMap<Integer, Open> open = new HashMap<Integer, Open>();
    private final HashMap<Integer, Integer> left = new HashMap<Integer, Integer>();

    Recv(Engine e, String id) { super(e, id); state = SCAN; began = System.currentTimeMillis(); }

    @Override public boolean out() { return false; }

    /** The same things are already on their way here. */
    boolean alone;

    String key() { return Keys.hex(Keys.sha((peer + digest + (alone ? id : "")).getBytes(Keys.UTF8))).substring(0, 24); }
    private File jot(String x) { return new File(new File(e.env.data(), "resume"), key() + x); }

    void part(byte[] b) throws IOException {
        if (list == null) return;
        list.write(b, 0, b.length);
        if (list.size() > 512 << 20) throw new IOException("list too long");
    }

    /** The whole list is here: check it and get it ready to show. */
    void listed(Link l) {
        if (listed) return;
        try {
            byte[] packed = list.toByteArray();
            list = null;
            byte[] raw = Manifest.unsqueeze(packed, 1L << 30);
            if (!Keys.hex(Keys.sha(raw)).equals(digest)) throw new IOException("list differs");
            Manifest x = Manifest.unpack(raw);
            x.settle();
            x.plan();
            m = x;
            this.packed = packed;
            listed = true;
        } catch (IOException | RuntimeException x) {
            e.note("list " + x);
            l.send(Json.obj().set("t", "reject").set("id", id).set("why", "bad"));
            why = "bad";
            state(FAIL);
            return;
        }
        boolean known = jot(".json").exists();
        if (state == SCAN) state = ASK;
        if (state == LOST || state == HELD || known) { accept(null); return; }
        if (e.store.trusted(peer) && e.store.set.is("auto", true) && problem().isEmpty()) { accept(null); return; }
        e.env.changed();
    }

    private byte[] packed;

    /** What would stop this from being saved: "", "space" or "fat". */
    String problem() {
        if (m == null) return "";
        File d = e.env.save();
        d.mkdirs();
        long free = Store.room(d), lim = e.env.maxFile(d);
        need = Math.max(0, bytes - doneBytes + (8L << 20) - free);
        if (lim < Long.MAX_VALUE) for (int i = 0; i < m.n; i++) if (m.size[i] > lim) return "fat";
        return need > 0 ? "space" : "";
    }

    /** Says yes and gets the places ready. */
    void accept(Link on) {
        synchronized (this) {
            if (m == null) return;
            if (!prepared) {
                try { prepare(); }
                catch (IOException | RuntimeException x) {
                    e.note("prepare " + x);
                    why = "write";
                    Link l = e.link(peer);
                    if (l != null) l.send(Json.obj().set("t", "reject").set("id", id).set("why", "write"));
                    state(FAIL);
                    return;
                }
                prepared = true;
                began = System.currentTimeMillis();
            }
        }
        why = "";
        meter.still();
        Link l = on != null ? on : e.link(peer);
        if (l == null) { state(LOST); e.pump(this); return; }
        // Until something comes: this word can be lost with the road it was on.
        asked = System.currentTimeMillis();
        Json.Obj o = Json.obj().set("t", "accept").set("id", id);
        synchronized (this) { if (nhave > 0) o.set("have", Keys.b64(Manifest.squeeze(have.toByteArray()))); acks = new Json.Arr(); }
        state(state == PAUSE ? PAUSE : RUN);
        l.send(o);
        e.pump(this);
    }

    private void prepare() throws IOException {
        save = e.env.save();
        if (!save.isDirectory() && !save.mkdirs() && !save.isDirectory()) throw new IOException("no folder " + save);
        jot("").getParentFile().mkdirs();
        try {
            Json.Obj j = Json.parseObj(Store.read(jot(".json")));
            File s = new File(j.str("stage"));
            if (s.isDirectory()) {
                stage = s;
                save = new File(j.str("save"));
                BitSet b = BitSet.valueOf(Manifest.unsqueeze(Keys.unb64(j.str("have")), 1 << 28));
                for (int u = b.nextSetBit(0); u >= 0 && u < m.units; u = b.nextSetBit(u + 1)) if (!have.get(u)) { have.set(u); nhave++; doneBytes += m.uLen[u]; }
                for (Object o : j.arr("out")) out.add(((Number) o).intValue());
                for (Object o : j.arr("places")) places.add(String.valueOf(o));
                for (Object o : j.arr("broken")) broken.add(((Number) o).intValue());
            }
        } catch (IOException | RuntimeException ignored) { }
        if (stage == null) {
            File p = new File(save, PART);
            p.mkdirs();
            stage = new File(p, id.substring(0, 12));
            if (!stage.mkdirs() && !stage.isDirectory()) {
                // Some places refuse hidden folders.
                stage = new File(save, "owlshare-partial-" + id.substring(0, 12));
                if (!stage.mkdirs() && !stage.isDirectory()) throw new IOException("no folder " + stage);
            }
            Store.write(jot(".man"), packed);
        }
        packed = null;
        for (int i = 0; i < m.n; i++) {
            if (m.dir(i)) { File d = file(i); if (!d.isDirectory() && !d.mkdir() && !d.isDirectory()) throw new IOException("no folder " + d); }
            else if (m.size[i] == 0 && !out.contains(i)) { File f = file(i); new RandomAccessFile(f, "rw").close(); f.setLastModified(m.time[i]); }
        }
        for (int u = 0; u < m.units; u++) {
            int f = m.uFile[u];
            if (m.big(f) && !have.get(u)) { Integer c = left.get(f); left.put(f, c == null ? 1 : c + 1); }
        }
        // A piece can have been counted while its file had not yet been put in place.
        for (int u = 0; u < m.units; u++) {
            int f = m.uFile[u];
            if (have.get(u) && (!m.big(f) || !left.containsKey(f))) for (int i = f; i < m.uEnd[u]; i++) if (m.size[i] > 0 && m.parent[i] == 0 && !out.contains(i)) publish(i);
        }
        dirty = true;
        jot(true);
    }

    private int lastPar = -1;
    private File lastDir;

    private File file(int i) {
        synchronized (left) {
            if (m.parent[i] == 0) return new File(stage, m.name[i]);
            if (m.parent[i] != lastPar) { lastPar = m.parent[i]; lastDir = new File(stage, m.path(lastPar - 1, File.separatorChar)); }
            return new File(lastDir, m.name[i]);
        }
    }

    // ---- data

    @Override void run(Pipe p) {
        asked = 0;
        synchronized (this) { busy++; }
        try {
            while (!p.dead) {
                ByteBuffer b = p.sec.recv();
                byte t = b.get();
                if (t != 'B') continue;
                int u = b.getInt();
                if (u < 0 || u >= m.units) throw new IOException("bad unit");
                unit(p, u);
            }
        } catch (IOException | RuntimeException x) {
            if (!p.dead && x instanceof Wall) held(((Wall) x).why);
            else if (!p.dead) e.note("recv pipe " + x);
        } finally {
            detach(p);
            synchronized (this) { busy--; notifyAll(); }
        }
    }

    /** The disk said no. */
    private static final class Wall extends IOException { final String why; Wall(String why, Throwable c) { super(why, c); this.why = why; } }

    private Wall wall(IOException x) {
        String s = String.valueOf(x.getMessage()).toLowerCase(java.util.Locale.ROOT);
        if (s.contains("efbig") || s.contains("too large")) return new Wall("fat", x);
        if (s.contains("enospc") || s.contains("no space") || s.contains("not enough space") || s.contains("quota") || Store.room(save) < (4L << 20)) return new Wall("space", x);
        return new Wall("write", x);
    }

    private void held(String w) {
        synchronized (this) { if (state != RUN && state != PAUSE && state != LOST) return; why = w; }
        jot(true);
        state(HELD);
        Link l = e.link(peer);
        if (l != null) l.send(Json.obj().set("t", "hold").set("id", id).set("why", w));
        closePipes();
    }

    private void count(Pipe p, int k) { p.meter.add(k); meter.add(k); }

    private void unit(Pipe p, int u) throws IOException {
        int f = m.uFile[u];
        boolean skip;
        synchronized (this) { skip = have.get(u); }
        if (skip) { while (true) { byte t = p.sec.recv().get(); if (t == 'E') break; } ack(u); return; }
        if (m.big(f)) {
            Open o = hold(f);
            try {
                long off = m.uOff[u], end = off + m.uLen[u];
                while (true) {
                    ByteBuffer b = p.sec.recv();
                    byte t = b.get();
                    if (t == 'E') break;
                    if (t == 'X') { bad(b.getInt()); continue; }
                    int k = b.remaining();
                    if (t != 'D' || off + k > end) throw new IOException("bad piece");
                    try { while (b.hasRemaining()) off += o.ch.write(b, off); }
                    catch (IOException x) { if (gone(u)) off = end; else throw wall(x); }
                    count(p, k);
                }
                if (off != end) throw new IOException("short piece");
                done(u);
            } finally { let(f, o); }
            return;
        }
        // Small files, one after another.
        int i = f - 1;
        long room = 0;
        FileChannel ch = null;
        File at = null;
        try {
            while (true) {
                ByteBuffer b = p.sec.recv();
                byte t = b.get();
                if (t == 'E') break;
                if (t == 'X') { bad(b.getInt()); continue; }
                if (t != 'D') throw new IOException("bad piece");
                count(p, b.remaining());
                while (b.hasRemaining()) {
                    if (room == 0) {
                        do i++; while (i < m.uEnd[u] && m.size[i] <= 0);
                        if (i >= m.uEnd[u]) throw new IOException("long bundle");
                        room = m.size[i];
                        at = file(i);
                        // Never cut to nothing first: a second copy of the same bundle may be a moment behind the first.
                        try { ch = new RandomAccessFile(at, "rw").getChannel(); if (ch.size() > room) ch.truncate(room); } catch (IOException x) { if (gone(u)) ch = null; else throw wall(x); }
                    }
                    int k = (int) Math.min(room, b.remaining()), lim = b.limit();
                    b.limit(b.position() + k);
                    if (ch != null) try { while (b.hasRemaining()) ch.write(b); } catch (IOException x) { if (!gone(u)) throw wall(x); }
                    b.position(b.limit());
                    b.limit(lim);
                    room -= k;
                    if (room == 0) { Send.shut(ch); if (ch != null) at.setLastModified(m.time[i]); ch = null; }
                }
            }
            do i++; while (i < m.uEnd[u] && m.size[i] <= 0);
            if (room != 0 || i < m.uEnd[u]) throw new IOException("short bundle");
        } finally { Send.shut(ch); }
        done(u);
    }

    private synchronized boolean gone(int u) { return have.get(u); }

    private void bad(int f) {
        if (f < 0 || f >= m.n) return;
        synchronized (this) { broken.add(f); dirty = true; }
    }

    private Open hold(int f) throws IOException {
        synchronized (open) {
            Open o = open.get(f);
            if (o == null) {
                o = new Open();
                o.f = file(f);
                try { o.ch = new RandomAccessFile(o.f, "rw").getChannel(); } catch (IOException x) { throw wall(x); }
                open.put(f, o);
            }
            o.users++;
            return o;
        }
    }

    private void let(int f, Open o) {
        boolean whole;
        synchronized (open) {
            if (--o.users > 0) return;
            synchronized (this) { whole = left.get(f) == null; }
            if (!whole && open.size() < 8) return;
            open.remove(f);
            Send.shut(o.ch);
        }
        if (whole) { o.f.setLastModified(m.time[f]); if (m.parent[f] == 0) publish(f); }
    }

    private void done(int u) {
        synchronized (this) {
            if (!have.get(u)) {
                have.set(u);
                nhave++;
                doneBytes += m.uLen[u];
                dirty = true;
                int f = m.uFile[u];
                if (m.big(f)) { int c = left.get(f) - 1; if (c == 0) left.remove(f); else left.put(f, c); }
            }
            acks.add((long) u);
        }
        int f = m.uFile[u];
        if (!m.big(f) && m.parent[f] == 0) for (int i = f; i < m.uEnd[u]; i++) if (m.size[i] > 0 && m.parent[i] == 0) publish(i);
    }

    private void ack(int u) { synchronized (this) { acks.add((long) u); } }

    /** Called many times a second. */
    void flush() {
        Json.Arr a;
        synchronized (this) { if (acks.isEmpty()) return; a = acks; acks = new Json.Arr(); }
        Link l = e.link(peer);
        if (l != null) l.send(Json.obj().set("t", "ack").set("id", id).set("u", a));
    }

    // ---- putting things in place

    private File free(String nm, boolean dir) {
        File t = new File(save, nm);
        for (int k = 2; t.exists(); k++) t = new File(save, Manifest.numbered(nm, k, dir));
        return t;
    }

    static boolean move(File a, File b) {
        for (int k = 0; k < 20; k++) {
            if (a.renameTo(b)) return true;
            if (!a.exists()) return false;
            // On Windows a virus scanner may hold a new file for a moment.
            try { Thread.sleep(50 + 25 * k); } catch (InterruptedException x) { return false; }
        }
        return false;
    }

    private static final Object NAMES = new Object();

    private boolean publish(int i) {
        synchronized (this) { if (broken.contains(i) || !out.add(i)) return false; }
        File a = new File(stage, m.name[i]);
        File b;
        synchronized (NAMES) {
            b = free(m.name[i], m.dir(i));
            if (!move(a, b)) { synchronized (this) { out.remove(i); } return false; }
        }
        synchronized (this) { places.add(b.getPath()); dirty = true; }
        return true;
    }

    /** All that was coming has come (or, when cut, all that will). */
    void finish(Json.Arr theirs, boolean cut) {
        synchronized (this) {
            long end = System.currentTimeMillis() + 3000;
            while (busy > 0 && System.currentTimeMillis() < end) try { wait(100); } catch (InterruptedException x) { break; }
        }
        closeFiles();
        if (stage != null && m != null) {
            HashSet<Integer> drop = new HashSet<Integer>(broken);
            if (cut) for (int u = 0; u < m.units; u++) if (!have.get(u)) for (int i = m.uFile[u]; i < m.uEnd[u]; i++) if (m.size[i] > 0) drop.add(i);
            for (int i : drop) file(i).delete();
            HashSet<Integer> some = new HashSet<Integer>();
            if (cut) for (int i = 0; i < m.n; i++) if (!m.dir(i) && m.size[i] > 0 && !drop.contains(i)) some.add(m.top(i));
            for (int i = 0; i < m.n && m.parent[i] == 0; i++) {
                if (out.contains(i) || drop.contains(i)) continue;
                if (cut && (m.dir(i) ? !some.contains(i) : m.size[i] == 0)) continue;
                if (!publish(i)) synchronized (failed) { failed.add(Json.obj().set("p", m.name[i]).set("w", "write")); }
            }
            boolean clean = true;
            synchronized (failed) { for (Object o : failed) if ("write".equals(((Json.Obj) o).str("w"))) clean = false; }
            if (clean) wipe(stage);
            new File(save, PART).delete();
        }
        if (theirs != null) synchronized (failed) { failed.addAll(theirs); }
        synchronized (jotting) {
            over = true;
            jot(".json").delete();
            jot(".man").delete();
        }
        ArrayList<File> l = new ArrayList<File>();
        for (String s : places) l.add(new File(s));
        e.env.arrived(l);
    }

    static void wipe(File f) {
        if (!java.nio.file.Files.isSymbolicLink(f.toPath())) { File[] l = f.listFiles(); if (l != null) for (File x : l) wipe(x); }
        f.delete();
    }

    void closeFiles() { synchronized (open) { for (Open o : open.values()) Send.shut(o.ch); open.clear(); } }

    /** Remembers how far this got. */
    void jot(boolean now) { synchronized (jotting) { jotDown(now); } }

    private final Object jotting = new Object();

    private void jotDown(boolean now) {
        if (over || !dirty || m == null || stage == null || !live() && state != HELD) return;
        long t = System.currentTimeMillis();
        if (!now && t - savedAt < 1500) return;
        savedAt = t;
        Json.Obj j;
        synchronized (this) {
            dirty = false;
            Json.Arr o = new Json.Arr(), pl = new Json.Arr(), br = new Json.Arr();
            for (int i : out) o.add((long) i);
            pl.addAll(places);
            for (int i : broken) br.add((long) i);
            j = Json.obj().set("id", id).set("peer", peer).set("pn", peerName).set("pt", peerType).set("digest", digest).set("title", title).set("roots", roots).set("stage", stage.getPath())
                    .set("save", save.getPath()).set("bytes", bytes).set("files", files).set("done", doneBytes).set("ts", t)
                    .set("have", Keys.b64(Manifest.squeeze(have.toByteArray()))).set("out", o).set("places", pl).set("broken", br);
        }
        Store.write(jot(".json"), j.toString().getBytes(Keys.UTF8));
    }

    /** Brings back an unfinished transfer from an earlier run, only to tidy it up. */
    static Recv revive(Engine e, File f) throws IOException {
        Json.Obj j = Json.parseObj(Store.read(f));
        Recv r = new Recv(e, j.str("id"));
        r.peer = j.str("peer");
        r.peerName = j.str("pn");
        r.peerType = j.str("pt");
        r.digest = j.str("digest");
        r.title = j.str("title");
        r.roots = j.num("roots");
        r.bytes = j.num("bytes");
        r.files = j.num("files");
        Manifest x = Manifest.unpack(Manifest.unsqueeze(Store.bytes(new File(f.getPath().replace(".json", ".man"))), 1L << 30));
        x.settle();
        x.plan();
        r.m = x;
        r.prepare();
        r.prepared = true;
        r.listed = true;
        r.list = null;
        r.state = HELD;
        r.why = "restart";
        return r;
    }

    @Override public Json.Obj json() {
        Json.Obj o = super.json().set("bytes", bytes).set("files", files).set("dirs", dirs).set("roots", roots);
        synchronized (this) { Json.Arr p = new Json.Arr(); p.addAll(places.subList(0, Math.min(500, places.size()))); if (!p.isEmpty()) o.set("places", p); }
        if (state == ASK || state == SCAN) {
            o.set("top", tops).set("listed", listed || text != null);
            if (m != null) { String pr = problem(); if (!pr.isEmpty()) o.set("problem", pr).set("need", need); }
        }
        if (state == HELD && "space".equals(why)) { problem(); o.set("need", need); }
        return o;
    }
}
