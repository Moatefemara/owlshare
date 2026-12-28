package com.owlshare.core;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Finds the other devices: a short call on every network, and a knock on each address where calls don't get through. */
public final class Disco {
    static final int PORT = 47800;
    static final String GROUP = "239.255.71.80";

    public final class Peer {
        public final String id;
        public volatile String name, type, os;
        /** It said that it is waiting for something to be sent to it. */
        public volatile boolean waits;
        volatile int port;
        volatile long seen;
        final Map<InetAddress, Long> addr = new ConcurrentHashMap<InetAddress, Long>();
        Peer(String id) { this.id = id; }
        List<InetSocketAddress> at() { ArrayList<InetSocketAddress> l = new ArrayList<InetSocketAddress>(); for (InetAddress a : addr.keySet()) l.add(new InetSocketAddress(a, port)); return l; }
        public Engine.Target target() {
            Engine.Target t = new Engine.Target();
            t.id = id;
            t.name = name;
            t.type = type;
            t.at.addAll(at());
            return t;
        }
        /** The best kind of road to it. */
        public String kind() {
            String k = "";
            int best = 0;
            for (InetAddress a : addr.keySet()) for (Env.Net n : e.env.nets()) if (n.holds(a) && Engine.rank(n.kind) > best) { best = Engine.rank(n.kind); k = n.kind; }
            return k;
        }
    }

    private final Engine e;
    public final Map<String, Peer> peers = new ConcurrentHashMap<String, Peer>();
    private volatile MulticastSocket s;
    private volatile boolean on;
    /** Someone is looking at the screen that lists devices. */
    public volatile boolean looking = true;
    /** This device waits to receive, and says so to those around it. */
    public volatile boolean waiting;
    private volatile boolean rush;
    private final Object bell = new Object();

    Disco(Engine e) { this.e = e; }

    Peer peer(String id) { return id == null ? null : peers.get(id); }

    Json.Obj card(boolean ask) {
        return Json.obj().set("owl", 1L).set("id", e.me).set("n", e.name()).set("t", e.env.type()).set("o", e.env.os()).set("p", (long) e.port).set("q", ask).set("w", waiting);
    }

    Json.Obj answer() { return hidden() ? Json.obj().set("owl", 1L).set("hidden", true) : card(false); }

    void start() {
        on = true;
        Engine.go("listen", new Runnable() { public void run() { listen(); } });
        Engine.go("shout", new Runnable() { public void run() { shout(); } });
        Engine.go("knock", new Runnable() { public void run() { knock(); } });
    }

    void stop() { on = false; if (s != null) s.close(); hurry(); }

    public void hurry() { rush = true; synchronized (bell) { bell.notifyAll(); } }

    private boolean hidden() { return e.store.set.is("hidden"); }

    private void listen() {
        byte[] b = new byte[2048];
        while (on) {
            try {
                if (s == null || s.isClosed()) {
                    MulticastSocket m = new MulticastSocket(null);
                    m.setReuseAddress(true);
                    m.setBroadcast(true);
                    m.setTimeToLive(1);
                    m.bind(new InetSocketAddress(PORT));
                    s = m;
                    joined = "";
                }
                DatagramPacket p = new DatagramPacket(b, b.length);
                s.receive(p);
                Json.Obj o = Json.parseObj(new String(b, 0, p.getLength(), Keys.UTF8));
                if (o.num("owl") != 1) continue;
                heard(o, p.getAddress());
                if (o.is("q") && !o.str("id").equals(e.me) && !hidden()) {
                    Json.Obj c = card(false);
                    if (e.calls.containsKey(o.str("id"))) c.set("call", true);
                    byte[] r = c.toString().getBytes(Keys.UTF8);
                    s.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                }
            } catch (IOException x) {
                if (!on) return;
                if (s == null || s.isClosed()) Engine.pause(1000); else Engine.pause(20);
            } catch (RuntimeException ignored) { }
        }
    }

    void heard(Json.Obj o, InetAddress a) {
        String id = o.str("id");
        if (id.length() != 32 || id.equals(e.me)) return;
        Peer p = peers.get(id);
        boolean fresh = p == null;
        if (fresh) { if (peers.size() > 500) return; p = new Peer(id); }
        fresh |= !o.str("n").equals(p.name) || p.waits != o.is("w");
        p.waits = o.is("w");
        p.name = o.str("n");
        p.type = o.str("t");
        p.os = o.str("o");
        p.port = (int) o.num("p", Engine.PORT);
        p.seen = System.currentTimeMillis();
        fresh |= p.addr.put(a, p.seen) == null;
        peers.put(id, p);
        if (o.is("call")) e.call(p.target());
        if (fresh) e.env.changed();
    }

    private String joined = "";

    private void shout() {
        while (on) {
            List<Env.Net> l = e.env.nets();
            MulticastSocket m = s;
            if (m != null && !m.isClosed()) {
                byte[] b = card(true).toString().getBytes(Keys.UTF8);
                boolean hush = hidden();
                StringBuilder now = new StringBuilder();
                try {
                    InetAddress g = InetAddress.getByName(GROUP);
                    for (Env.Net n : l) now.append(n).append(';');
                    boolean join = !now.toString().equals(joined);
                    for (Env.Net n : l) {
                        NetworkInterface i = NetworkInterface.getByInetAddress(n.addr);
                        if (i == null) continue;
                        if (join) try { m.joinGroup(new InetSocketAddress(g, 0), i); } catch (IOException ignored) { }
                        // A hidden device still asks who is there, but gives no name.
                        byte[] c = hush ? Json.obj().set("owl", 1L).set("q", true).toString().getBytes(Keys.UTF8) : b;
                        try { m.setNetworkInterface(i); m.send(new DatagramPacket(c, c.length, g, PORT)); } catch (IOException ignored) { }
                        try { m.send(new DatagramPacket(c, c.length, broadcast(n), PORT)); } catch (IOException ignored) { }
                    }
                    joined = now.toString();
                } catch (IOException ignored) { }
            }
            long old = System.currentTimeMillis() - 9000;
            boolean gone = false;
            for (Peer p : peers.values()) {
                for (Map.Entry<InetAddress, Long> a : p.addr.entrySet()) if (a.getValue() < old) p.addr.remove(a.getKey());
                if (p.addr.isEmpty()) { peers.remove(p.id); gone = true; }
            }
            if (gone) e.env.changed();
            synchronized (bell) { if (!rush) try { bell.wait(looking || !e.calls.isEmpty() ? 1500 : 5000); } catch (InterruptedException ignored) { } rush = false; }
        }
    }

    static InetAddress broadcast(Env.Net n) throws IOException {
        byte[] a = n.addr.getAddress().clone();
        for (int i = n.prefix; i < a.length * 8; i++) a[i / 8] |= 1 << (7 - i % 8);
        return InetAddress.getByAddress(a);
    }

    /** Some routers swallow calls to everyone. Then each address of a small network is tried in turn. */
    private void knock() {
        long lastRun = 0;
        String was = "";
        int tries = 0;
        while (on) {
            Engine.pause(1000);
            if (!looking) continue;
            StringBuilder k = new StringBuilder();
            List<Env.Net> l = e.env.nets();
            keep(l);
            for (Env.Net n : l) k.append(n);
            boolean fresh = !k.toString().equals(was);
            long now = System.currentTimeMillis();
            if (!fresh && now - lastRun < (!peers.isEmpty() ? 30000 : tries < 4 ? 4000 : 12000)) continue;
            // At first often, for the one who has just opened it on both sides.
            tries = fresh ? 1 : tries + 1;
            Engine.pause(fresh ? 2500 : 0);
            was = k.toString();
            lastRun = now;
            for (final Env.Net n : l) {
                if (n.prefix < 22) { gate(n); continue; }
                final int size = 1 << (32 - n.prefix);
                byte[] a = n.addr.getAddress();
                final int base = ((a[0] & 255) << 24 | (a[1] & 255) << 16 | (a[2] & 255) << 8 | a[3] & 255) & -size;
                final AtomicInteger next = new AtomicInteger(1);
                Thread[] t = new Thread[48];
                for (int i = 0; i < t.length; i++) t[i] = Engine.go("knock", new Runnable() { public void run() {
                    for (int h; on && (h = next.getAndIncrement()) < size - 1; ) {
                        int v = base + h;
                        try { ask(n, InetAddress.getByAddress(new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}), 350); } catch (IOException ignored) { }
                    }
                } });
                for (Thread x : t) try { x.join(20000); } catch (InterruptedException ignored) { }
            }
        }
    }

    /** Asks those in sight that have gone silent whether they are still there. On a network that swallows calls to everyone, nothing else would keep them in sight. */
    private void keep(List<Env.Net> l) {
        long old = System.currentTimeMillis() - 4000;
        int k = 0;
        for (Peer p : peers.values()) for (Map.Entry<InetAddress, Long> a : p.addr.entrySet()) {
            if (a.getValue() > old || ++k > 32) continue;
            Env.Net on = null;
            for (Env.Net n : l) if (n.holds(a.getKey())) on = n;
            final Env.Net via = on;
            final InetAddress to = a.getKey();
            Engine.go("keep", new Runnable() { public void run() { ask(via, to, 900); } });
        }
    }

    private void gate(Env.Net n) {
        byte[] a = n.addr.getAddress().clone();
        a[3] = 1;
        try { ask(n, InetAddress.getByAddress(a), 500); } catch (IOException ignored) { }
    }

    /** Asks one address whether this app is there. */
    boolean ask(Env.Net n, InetAddress a, int ms) {
        if (n != null && a.equals(n.addr)) return false;
        SocketChannel c = null;
        try {
            c = Link.dial(e.env, n, a, Engine.PORT, ms);
            c.socket().setSoTimeout(1500);
            c.socket().getOutputStream().write(("OWL1P" + e.me).getBytes(Keys.UTF8));
            java.io.DataInputStream d = new java.io.DataInputStream(c.socket().getInputStream());
            byte[] b = new byte[Math.min(4096, d.readUnsignedShort())];
            d.readFully(b);
            Json.Obj o = Json.parseObj(new String(b, Keys.UTF8));
            if (o.num("owl") != 1 || o.is("hidden")) return false;
            heard(o, a);
            return true;
        } catch (IOException | RuntimeException x) { return false; }
        finally { Send.shut(c); }
    }
}
