package com.owlshare.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The sending side of a transfer. */
public final class Send extends Job {
    final Source src;
    final Engine.Target to;
    byte[] packed;
    String digest;
    private final BitSet acked = new BitSet();
    private int nacked;
    private int next;
    private final ArrayDeque<Integer> again = new ArrayDeque<Integer>();
    private static final class Fly { Pipe p; int copies; Fly(Pipe p) { this.p = p; copies = 1; } }
    private final LinkedHashMap<Integer, Fly> fly = new LinkedHashMap<Integer, Fly>();
    private volatile boolean finSent;
    volatile boolean accepted;
    /** How to find the same things again after a restart. */
    volatile Json.Arr keys;
    final java.util.HashSet<Integer> badFile = new java.util.HashSet<Integer>();

    Send(Engine e, Engine.Target to, Source src, String text) {
        super(e, Keys.hex(Keys.random(16)));
        this.to = to;
        this.src = src;
        this.text = text;
        state = SCAN;
        began = System.currentTimeMillis();
        peer = to.id;
        peerName = to.name;
        peerType = to.type;
    }

    @Override public boolean out() { return true; }

    /** Lists what is to be sent, connects and asks. */
    void prepare() {
        try {
            if (src != null) {
                src.scan(new Source.Tick() { public boolean go(Manifest x) { m = x; return state == SCAN; } });
                m = src.m;
                title = m.n == 0 ? "" : m.name[0];
                packed = Manifest.squeeze(m.pack());
                digest = Keys.hex(Keys.sha(m.pack()));
                for (String s : src.skipped) synchronized (failed) { failed.add(Json.obj().set("p", s).set("w", "read")); }
                if (m.n == 0) { why = "empty"; state(FAIL); return; }
            } else { m = new Manifest(); title = ""; }
        } catch (IOException | RuntimeException x) {
            if (state != SCAN) return;
            why = "read";
            state(FAIL);
            return;
        } catch (OutOfMemoryError x) { why = "memory"; state(FAIL); return; }
        if (state != SCAN) return;
        Link l = e.connect(to);
        if (state != SCAN) return;
        if (l == null) { why = to.why.isEmpty() ? "reach" : to.why; state(FAIL); return; }
        peer = l.peer;
        peerName = l.info.str("n", peerName);
        peerType = l.info.str("t", peerType);
        sas = l.sas;
        verified = l.verified;
        state(ASK);
        offer(l);
        e.pump(this);
    }

    /** How many things were picked, a folder being one. */
    private int roots() { int n = 0; while (n < m.n && m.parent[n] == 0) n++; return n; }

    @Override public Json.Obj json() { Json.Obj o = super.json(); if (m != null && digest != null) o.set("roots", roots()); return o; }

    void offer(Link l) {
        Json.Obj o = Json.obj().set("t", "offer").set("id", id).set("title", title);
        if (text != null && src == null) { o.set("text", text); l.send(o); return; }
        Json.Arr top = new Json.Arr();
        for (int i = 0; i < m.n && m.parent[i] == 0 && top.size() < 50; i++) top.add(Json.obj().set("n", m.name[i]).set("s", m.size[i]));
        o.set("files", m.files).set("dirs", m.dirs).set("bytes", m.bytes).set("top", top).set("roots", roots()).set("digest", digest).set("len", packed.length);
        if (l.send(o) && l.list(Keys.unhex(id), packed)) l.send(Json.obj().set("t", "listed").set("id", id));
    }

    void onAccept(Json.Obj msg) {
        if (src == null) { doneBytes = 0; state(DONE); return; }
        if (state != ASK && state != LOST && state != RUN && state != PAUSE && state != HELD) return;
        BitSet have = new BitSet();
        try { if (msg.get("have") != null) have = BitSet.valueOf(Manifest.unsqueeze(Keys.unb64(msg.str("have")), 1 << 28)); }
        catch (IOException | RuntimeException ignored) { }
        synchronized (this) {
            // What the other side holds is the truth: after a crash it may hold less than it once said.
            acked.clear();
            nacked = 0;
            doneBytes = 0;
            for (int u = have.nextSetBit(0); u >= 0 && u < m.units; u = have.nextSetBit(u + 1)) mark(u);
            next = 0;
            again.clear();
            // Whatever isn't on its way any more goes back in line.
            for (Iterator<Map.Entry<Integer, Fly>> i = fly.entrySet().iterator(); i.hasNext(); ) if (i.next().getValue().p.dead) i.remove();
            finSent = false;
            notifyAll();
        }
        why = "";
        if (!accepted) { accepted = true; began = System.currentTimeMillis(); }
        meter.still();
        state(state == PAUSE ? PAUSE : RUN);
        e.pump(this);
        check();
    }

    private void mark(int u) {
        if (acked.get(u)) return;
        acked.set(u);
        nacked++;
        doneBytes += m.uLen[u];
        fly.remove(u);
    }

    void onAck(Json.Obj msg) {
        synchronized (this) { for (Object o : msg.arr("u")) { int u = ((Number) o).intValue(); if (u >= 0 && u < m.units) mark(u); } notifyAll(); }
        check();
    }

    private void check() {
        synchronized (this) {
            if (nacked < m.units || finSent || state != RUN && state != PAUSE && state != LOST) return;
            Link l = e.link(peer);
            if (l == null) return;
            finSent = true;
            state(END);
        }
        closePipes();
        Json.Arr f = new Json.Arr();
        synchronized (failed) { for (Object o : failed) f.add(o); }
        Link l = e.link(peer);
        if (l == null || !l.send(Json.obj().set("t", "fin").set("id", id).set("failed", f))) { finSent = false; state(LOST); }
    }

    void onFinished(Json.Obj msg) {
        synchronized (failed) { for (Object o : msg.arr("failed")) failed.add(o); }
        doneBytes = m.bytes;
        state(DONE);
    }

    /** The next unit for this connection, or -1 when there is nothing left for it. */
    private synchronized int take(Pipe p) throws InterruptedException {
        while (!p.dead) {
            if (state == RUN) {
                Integer u = again.poll();
                if (u != null) { if (acked.get(u) || fly.containsKey(u)) continue; fly.put(u, new Fly(p)); return u; }
                while (next < m.units && (acked.get(next) || fly.containsKey(next))) next++;
                if (next < m.units) { fly.put(next, new Fly(p)); return next++; }
                // Nothing new: help with what a slower connection still has on its way.
                for (Map.Entry<Integer, Fly> f : fly.entrySet()) {
                    Fly x = f.getValue();
                    if (x.p != p && x.copies < 2 && (x.p.dead || p.meter.speed() > 3 * x.p.meter.speed())) { x.copies++; return f.getKey(); }
                }
                if (nacked == m.units) return -1;
            } else if (state != PAUSE && state != LOST) return -1;
            wait(200);
        }
        return -1;
    }

    private synchronized void giveBack(Pipe p) {
        for (Iterator<Map.Entry<Integer, Fly>> i = fly.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Integer, Fly> f = i.next();
            if (f.getValue().p == p) { again.add(f.getKey()); i.remove(); }
        }
        notifyAll();
    }

    // Large files are read in pieces by several connections at once, through one open file.
    private static final class Shared { FileChannel ch; int users; }
    private final HashMap<Integer, Shared> open = new HashMap<Integer, Shared>();

    private FileChannel hold(int f) throws IOException {
        synchronized (open) {
            Shared s = open.get(f);
            if (s == null) { s = new Shared(); s.ch = src.open(f); open.put(f, s); }
            s.users++;
            return s.ch;
        }
    }

    private void let(int f) {
        synchronized (open) {
            Shared s = open.get(f);
            if (s == null || --s.users > 0) return;
            // Kept open between pieces, but never more than a few.
            if (open.size() > 6) for (Iterator<Shared> i = open.values().iterator(); i.hasNext(); ) { Shared x = i.next(); if (x.users == 0) { shut(x.ch); i.remove(); } }
        }
    }

    void shutFiles() { synchronized (open) { for (Shared s : open.values()) shut(s.ch); open.clear(); } }

    static void shut(java.io.Closeable c) { try { if (c != null) c.close(); } catch (IOException ignored) { } }

    @Override void run(Pipe p) {
        ByteBuffer b = ByteBuffer.allocateDirect(Sec.REC);
        try {
            int u;
            while ((u = take(p)) >= 0) {
                b.clear();
                b.put((byte) 'B').putInt(u).flip();
                p.sec.send(b);
                boolean big = m.big(m.uFile[u]);
                if (big) piece(p, b, u); else bundle(p, b, u);
            }
        } catch (InterruptedException | IOException | RuntimeException x) {
            if (!p.dead) e.note("send pipe " + x);
        } finally {
            detach(p);
            giveBack(p);
        }
    }

    private void bad(Pipe p, ByteBuffer b, int f) throws IOException {
        boolean first;
        synchronized (failed) { first = badFile.add(f); }
        b.clear();
        b.put((byte) 'X').putInt(f).flip();
        p.sec.send(b);
        if (first) synchronized (failed) { failed.add(Json.obj().set("p", m.path(f, '/')).set("w", "read")); }
    }

    private void idle(Pipe p) throws IOException, InterruptedException {
        while (state == PAUSE && !p.dead) Thread.sleep(50);
        if (p.dead) throw new IOException("closed");
    }

    private void piece(Pipe p, ByteBuffer b, int u) throws IOException, InterruptedException {
        int f = m.uFile[u], left = m.uLen[u];
        long off = m.uOff[u];
        FileChannel ch = null;
        boolean broken = false;
        try {
            try { ch = hold(f); if (off == 0 && ch.size() < m.size[f]) broken = true; } catch (IOException | RuntimeException x) { broken = true; }
            while (left > 0) {
                if (state == PAUSE) idle(p);
                b.clear();
                b.put((byte) 'D');
                int k = Math.min(left, Sec.REC - 1);
                b.limit(1 + k);
                if (ch != null) try { while (b.hasRemaining()) { int r = ch.read(b, off + b.position() - 1); if (r <= 0) { broken = true; break; } } } catch (IOException | RuntimeException x) { broken = true; if (ch.isOpen()) ch = null; }
                while (b.hasRemaining()) b.put((byte) 0);
                b.flip();
                p.sec.send(b);
                p.meter.add(k);
                meter.add(k);
                off += k;
                left -= k;
            }
            if (broken || ch == null) bad(p, b, f);
        } finally { let(f); }
        b.clear();
        b.put((byte) 'E').flip();
        p.sec.send(b);
    }

    private void bundle(Pipe p, ByteBuffer b, int u) throws IOException, InterruptedException {
        b.clear();
        b.put((byte) 'D');
        java.util.ArrayList<Integer> broken = null;
        for (int f = m.uFile[u]; f < m.uEnd[u]; f++) {
            long left = m.size[f];
            if (left <= 0) continue;
            if (state == PAUSE) idle(p);
            FileChannel ch = null;
            boolean ok = false;
            try {
                try { ch = src.open(f); ok = ch.size() >= left; } catch (IOException | RuntimeException x) { ok = false; }
                while (left > 0) {
                    if (!b.hasRemaining()) flush(p, b);
                    int k = (int) Math.min(left, b.remaining());
                    b.limit(b.position() + k);
                    if (ch != null) try { while (b.hasRemaining()) if (ch.read(b) <= 0) { ok = false; break; } } catch (IOException | RuntimeException x) { ok = false; ch = null; }
                    while (b.hasRemaining()) b.put((byte) 0);
                    b.limit(b.capacity());
                    left -= k;
                }
            } finally { shut(ch); }
            if (!ok) { if (broken == null) broken = new java.util.ArrayList<Integer>(); broken.add(f); }
        }
        if (b.position() > 1) flush(p, b);
        if (broken != null) for (int f : broken) bad(p, b, f);
        b.clear();
        b.put((byte) 'E').flip();
        p.sec.send(b);
    }

    private void flush(Pipe p, ByteBuffer b) throws IOException {
        int k = b.position() - 1;
        b.flip();
        p.sec.send(b);
        p.meter.add(k);
        meter.add(k);
        b.clear();
        b.put((byte) 'D');
    }
}
