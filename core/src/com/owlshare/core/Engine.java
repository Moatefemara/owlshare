package com.owlshare.core;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The heart of the app: finds devices, connects to them, and moves things over every road between them at once. */
public final class Engine {
    public static final int PORT = 47800;
    /** Connections on each road. Several keep a wireless road full where one would wait. */
    public static int PIPES = 4;

    public final Env env;
    public final Store store;
    final KeyPair id;
    public final String me;
    public volatile int port;
    private ServerSocketChannel server;
    public final Disco disco;
    public final Web web;
    volatile boolean on;

    private final Map<String, Link> links = new ConcurrentHashMap<String, Link>();
    private final Map<String, Link> byId = new ConcurrentHashMap<String, Link>();
    final Map<String, Target> last = new ConcurrentHashMap<String, Target>();
    public final Map<String, Job> jobs = Collections.synchronizedMap(new LinkedHashMap<String, Job>());
    private final HashMap<String, Long> tokens = new HashMap<String, Long>();
    private final HashSet<String> dialing = new HashSet<String>();
    /** Devices we could not reach ourselves and have asked to call us. */
    final Map<String, Long> calls = new ConcurrentHashMap<String, Long>();

    public static final class Target {
        public volatile String id = "", name = "", type = "";
        public final List<InetSocketAddress> at = Collections.synchronizedList(new ArrayList<InetSocketAddress>());
        public String want, token;
        public volatile String why = "";
        public Target copy() { Target t = new Target(); t.id = id; t.name = name; t.type = type; synchronized (at) { t.at.addAll(at); } t.want = want; t.token = token; return t; }
    }

    public Engine(Env env) throws IOException, GeneralSecurityException {
        this.env = env;
        store = new Store(env.data());
        File kf = new File(env.data(), "id.key");
        KeyPair k = null;
        try {
            Json.Obj o = Json.parseObj(Store.read(kf));
            k = new KeyPair(Keys.pub(Keys.unb64(o.str("p"))), Keys.priv(Keys.unb64(o.str("k"))));
        } catch (IOException | RuntimeException | GeneralSecurityException ignored) { }
        if (k == null) {
            k = Keys.pair();
            Store.write(kf, Json.obj().set("p", Keys.b64(Keys.raw(k.getPublic()))).set("k", Keys.b64(k.getPrivate().getEncoded())).toString().getBytes(Keys.UTF8));
        }
        id = k;
        me = Keys.print(Keys.raw(k.getPublic()));
        disco = new Disco(this);
        web = new Web(this);
    }

    private final StringBuilder notes = new StringBuilder();
    /** For testing only; nothing of this reaches a screen. */
    public static boolean LOUD;
    public void note(String s) { if (LOUD) System.err.println(env.name() + ": " + s); }

    public static Thread go(String n, Runnable r) {
        Thread t = new Thread(r, "owl-" + n);
        t.setDaemon(true);
        t.start();
        return t;
    }

    public synchronized void start() throws IOException {
        if (on) return;
        IOException fail = null;
        for (int p = PORT; p < PORT + 10 && server == null; p++) {
            ServerSocketChannel s = ServerSocketChannel.open();
            try {
                s.socket().setReuseAddress(true);
                s.socket().bind(new InetSocketAddress(p), 128);
                server = s;
                port = p;
            } catch (IOException x) { fail = x; s.close(); }
        }
        if (server == null) throw fail;
        on = true;
        final ServerSocketChannel s = server;
        go("accept", new Runnable() { public void run() { accept(s); } });
        go("tick", new Runnable() { public void run() { tick(); } });
        go("flush", new Runnable() { public void run() { flush(); } });
        disco.start();
        File[] left = new File(env.data(), "resume").listFiles();
        if (left != null) for (final File f : left) if (f.getName().endsWith(".json")) {
            try { Recv r = Recv.revive(this, f); jobs.put(r.id, r); } catch (IOException | RuntimeException x) { note("revive " + x); f.delete(); }
        }
    }

    public synchronized void stop() {
        on = false;
        disco.stop();
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        server = null;
        for (Job j : all()) { if (j instanceof Recv) ((Recv) j).jot(true); j.closePipes(); }
        for (Link l : links.values()) l.drop();
    }

    public List<Job> all() { synchronized (jobs) { return new ArrayList<Job>(jobs.values()); } }

    /** Whether anything is under way. */
    public boolean active() { for (Job j : all()) if (j.live()) return true; return false; }

    // ---- who we are

    Json.Obj hello() {
        return Json.obj().set("n", name()).set("t", env.type()).set("o", env.os()).set("v", 1L).set("lift", env.type().equals("phone") ? 1L : 0L).set("p", (long) port).set("w", disco.waiting).set("nets", nets());
    }

    public String name() { String n = store.set.str("name"); return n.isEmpty() ? env.name() : n; }

    Json.Arr nets() {
        Json.Arr a = new Json.Arr();
        for (Env.Net n : env.nets()) a.add(Json.obj().set("a", n.addr.getHostAddress()).set("l", (long) n.prefix).set("k", n.kind));
        return a;
    }

    /** A short-lived word for a code on screen: whoever scanned it stood in front of this device. */
    public String token() {
        String t = Keys.hex(Keys.random(5));
        synchronized (tokens) { tokens.put(t, System.currentTimeMillis()); }
        return t;
    }

    boolean tokenGood(String t) {
        synchronized (tokens) { Long at = tokens.get(t); return at != null && System.currentTimeMillis() - at < 30 * 60000L; }
    }

    // ---- links

    public Link link(String peer) { if (peer == null) return null; Link l = links.get(peer); return l != null && l.up ? l : null; }

    /** Those who said that they wait to receive. Two devices can have two connections, so this is kept by device. */
    final java.util.Set<String> waits = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /** Notes whether a device waits to receive. True if that is news. */
    boolean waits(String peer, boolean w) { return w ? waits.add(peer) : waits.remove(peer); }

    private void linked(final Link l) {
        waits(l.peer, l.info.is("w"));
        byId.put(Keys.hex(l.id), l);
        links.put(l.peer, l);
        store.meet(l.peer, l.info.str("n"), l.info.str("t"));
        Target t = new Target();
        t.id = l.peer;
        t.name = l.info.str("n");
        t.type = l.info.str("t");
        t.want = l.peer;
        int p = (int) l.info.num("p", PORT);
        t.at.add(new InetSocketAddress(l.remote, l.dialed ? l.remotePort : p));
        for (int i = 0; i < l.nets.size(); i++) try {
            InetSocketAddress a = new InetSocketAddress(InetAddress.getByName(l.nets.obj(i).str("a")), p);
            if (!t.at.contains(a)) t.at.add(a);
        } catch (IOException ignored) { }
        last.put(l.peer, t);
        calls.remove(l.peer);
        go("link", new Runnable() { public void run() { l.read(); } });
        env.changed();
    }

    void unlinked(Link l) {
        links.remove(l.peer, l);
        // Two calls may have met. The one that stays carries on.
        if (links.get(l.peer) == null) for (Link x : byId.values()) if (x.up && x.peer.equals(l.peer)) links.put(l.peer, x);
        env.changed();
    }

    private void accept(ServerSocketChannel s) {
        while (on) {
            final SocketChannel c;
            try { c = s.accept(); } catch (IOException x) { if (!s.isOpen()) return; pause(100); continue; }
            go("in", new Runnable() { public void run() { incoming(c); } });
        }
    }

    public static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }

    /** Ends a connection that takes too long over its opening words. */
    private final Map<SocketChannel, Long> young = new ConcurrentHashMap<SocketChannel, Long>();

    private void incoming(SocketChannel c) {
        boolean keep = false;
        young.put(c, System.nanoTime());
        try {
            c.socket().setTcpNoDelay(true);
            byte[] h = Sec.readFully(c, 5);
            if (h[0] != 'O' || h[1] != 'W' || h[2] != 'L' || h[3] != '1') {
                young.remove(c);
                web.serve(c.socket(), h);
                return;
            }
            if (h[4] == 'C') {
                Link l = Link.open(this, c, false, null, null);
                keep = true;
                linked(l);
            } else if (h[4] == 'P') {
                Json.Obj a = disco.answer();
                String asker = new String(Sec.readFully(c, 32), Keys.UTF8);
                if (calls.containsKey(asker)) a.set("call", true);
                byte[] b = a.toString().getBytes(Keys.UTF8);
                Sec.writeFully(c, Keys.join(new byte[]{(byte) (b.length >> 8), (byte) b.length}, b));
            } else if (h[4] == 'D') keep = pipeIn(c);
        } catch (IOException | GeneralSecurityException | RuntimeException x) { note("in " + x); }
        finally { young.remove(c); if (!keep) Send.shut(c); }
    }

    private boolean pipeIn(SocketChannel c) throws IOException, GeneralSecurityException {
        byte[] r = Sec.readFully(c, 16 + 32 + 32);
        byte[] lid = java.util.Arrays.copyOf(r, 16), n = java.util.Arrays.copyOfRange(r, 16, 48), mac = java.util.Arrays.copyOfRange(r, 48, 80);
        Link l = byId.get(Keys.hex(lid));
        if (l == null || !Keys.same(mac, Keys.hmac(l.secret, "data".getBytes(Keys.UTF8), n))) return false;
        byte[] mine = Keys.random(32);
        Sec.writeFully(c, Keys.join(mine, Keys.hmac(l.secret, "back".getBytes(Keys.UTF8), Keys.unhex(me), n, mine)));
        byte[] prk = Keys.hmac(Keys.join(n, mine), l.secret);
        final Sec s = new Sec(c, Keys.expand(prk, "d s2c", 32), Keys.expand(prk, "d c2s", 32));
        Json.Obj o = Json.parseObj(new String(Link.bytes(s.recv()), Keys.UTF8));
        final Job j = jobs.get(o.str("id"));
        if (j == null || !l.peer.equals(j.peer) || j.out() == o.is("out")) return false;
        return begin(j, s, o.str("k"));
    }

    private boolean begin(final Job j, Sec s, String kind) {
        final Job.Pipe p = j.new Pipe(s, kind);
        if (!j.attach(p)) return false;
        go("pipe", new Runnable() { public void run() { j.run(p); } });
        return true;
    }

    private boolean pipeOut(Job j, Link l, Env.Net via, InetAddress to, int port, String kind) {
        SocketChannel c = null;
        boolean ok = false;
        try {
            c = Link.dial(env, via, to, port, 2500);
            young.put(c, System.nanoTime());
            byte[] n = Keys.random(32);
            Sec.writeFully(c, Keys.join(Link.MAGIC, new byte[]{'D'}, l.id, n, Keys.hmac(l.secret, "data".getBytes(Keys.UTF8), n)));
            byte[] r = Sec.readFully(c, 64), m = java.util.Arrays.copyOf(r, 32);
            // It says who answers: behind some routers an address leads back to this very device.
            if (!Keys.same(java.util.Arrays.copyOfRange(r, 32, 64), Keys.hmac(l.secret, "back".getBytes(Keys.UTF8), Keys.unhex(l.peer), n, m))) return false;
            byte[] prk = Keys.hmac(Keys.join(n, m), l.secret);
            Sec s = new Sec(c, Keys.expand(prk, "d c2s", 32), Keys.expand(prk, "d s2c", 32));
            s.send(ByteBuffer.wrap(Json.obj().set("id", j.id).set("out", j.out()).set("k", kind).toString().getBytes(Keys.UTF8)));
            ok = begin(j, s, kind);
            return ok;
        } catch (IOException | GeneralSecurityException | RuntimeException x) { note("pipe " + to + " " + x); return false; }
        finally { if (c != null) { young.remove(c); if (!ok) Send.shut(c); } }
    }

    private Env.Net via(InetAddress a) {
        Env.Net best = null;
        for (Env.Net n : env.nets()) if (n.holds(a) && !n.addr.equals(a) && (best == null || rank(n.kind) > rank(best.kind))) best = n;
        return best;
    }

    /** Connects to a device by every address it has at once; the first to answer wins. */
    public Link connect(final Target t) {
        if (!t.id.isEmpty()) { Link l = link(t.id); if (l != null) return l; }
        t.why = "";
        ArrayList<InetSocketAddress> at;
        synchronized (t.at) { at = new ArrayList<InetSocketAddress>(t.at); }
        Disco.Peer p = disco.peer(t.id);
        if (p != null) for (InetSocketAddress a : p.at()) if (!at.contains(a)) at.add(a);
        final Link[] got = new Link[1];
        final int[] left = {at.size()};
        final Object lock = new Object();
        for (final InetSocketAddress a : at) go("dial", new Runnable() { public void run() {
            SocketChannel c = null;
            Link l = null;
            try {
                c = Link.dial(env, via(a.getAddress()), a.getAddress(), a.getPort(), 3500);
                synchronized (lock) { if (got[0] != null) return; }
                young.put(c, System.nanoTime());
                l = Link.open(Engine.this, c, true, t.want != null ? t.want : t.id.isEmpty() ? null : t.id, t.token);
            } catch (IOException | GeneralSecurityException | RuntimeException x) {
                note("dial " + a + " " + x);
                if ("another device".equals(x.getMessage())) t.why = "other";
            } finally {
                if (c != null) young.remove(c);
                if (l == null) Send.shut(c);
                synchronized (lock) {
                    left[0]--;
                    if (l != null) { if (got[0] == null) got[0] = l; else l.sec.close(); }
                    lock.notifyAll();
                }
            }
        } });
        synchronized (lock) { while (got[0] == null && left[0] > 0) try { lock.wait(); } catch (InterruptedException x) { break; } }
        if (got[0] != null) { linked(got[0]); return got[0]; }
        if (t.id.isEmpty()) return null;
        // Its firewall may keep us out while letting it call us: ask it to.
        calls.put(t.id, System.currentTimeMillis());
        disco.hurry();
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) { Link l = link(t.id); if (l != null) return l; pause(100); }
        calls.remove(t.id);
        return null;
    }

    /** Calls a device in the background, once at a time. */
    void call(final Target t) {
        synchronized (dialing) { if (!dialing.add(t.id)) return; }
        go("call", new Runnable() { public void run() {
            try { if (link(t.id) == null) connect(t); } finally { synchronized (dialing) { dialing.remove(t.id); } }
        } });
    }

    // ---- roads

    static int rank(String k) { return Env.Net.WIRE.equals(k) ? 4 : Env.Net.USB.equals(k) ? 3 : Env.Net.DIRECT.equals(k) ? 2 : 1; }

    static String kind(String a, String b) {
        if (Env.Net.DIRECT.equals(a) || Env.Net.DIRECT.equals(b)) return Env.Net.DIRECT;
        if (Env.Net.USB.equals(a) || Env.Net.USB.equals(b)) return Env.Net.USB;
        return a.equals(b) ? a : Env.Net.WIFI;
    }

    private static final class Way { Env.Net via; InetAddress to; int port; String kind; int rank; String key; }

    /** Every separate road to the other device, best first: a cable, a direct link and the shared network can all carry at once. */
    private List<Way> ways(Link l) {
        ArrayList<Way> w = new ArrayList<Way>();
        int p = (int) l.info.num("p", PORT);
        for (Env.Net n : env.nets()) for (int i = 0; i < l.nets.size(); i++) try {
            Json.Obj o = l.nets.obj(i);
            InetAddress a = InetAddress.getByName(o.str("a"));
            if (!n.holds(a) || n.addr.equals(a)) continue;
            Way y = new Way();
            y.via = n;
            y.to = a;
            y.port = p;
            y.kind = kind(n.kind, o.str("k"));
            y.rank = rank(n.kind) + rank(o.str("k")) + (a.equals(l.remote) ? 0 : -0);
            w.add(y);
        } catch (IOException ignored) { }
        Collections.sort(w, new java.util.Comparator<Way>() { public int compare(Way a, Way b) { return b.rank - a.rank; } });
        ArrayList<Way> r = new ArrayList<Way>();
        HashSet<String> used = new HashSet<String>();
        boolean direct = false;
        for (Way y : w) {
            String a = "l" + y.via.addr.getHostAddress(), b = "r" + y.to.getHostAddress();
            if (used.contains(a) || used.contains(b)) continue;
            // The direct link and the shared Wi-Fi use the same radio: together they only slow each other down.
            if (Env.Net.WIFI.equals(y.kind) && direct) continue;
            if (Env.Net.DIRECT.equals(y.kind)) direct = true;
            used.add(a);
            used.add(b);
            y.key = y.via.addr.getHostAddress() + ">" + y.to.getHostAddress();
            r.add(y);
        }
        if (r.isEmpty()) {
            // No shared network that either knows of, yet they are talking.
            r.add(talking(l));
        }
        return r;
    }

    /** The road that the two already talk over. */
    private static Way talking(Link l) {
        Way y = new Way();
        y.to = l.remote;
        y.port = l.dialed ? l.remotePort : (int) l.info.num("p", PORT);
        y.kind = Env.Net.WIFI;
        y.key = "link>" + l.remote.getHostAddress();
        return y;
    }

    private final HashSet<String> pumping = new HashSet<String>();

    /** Keeps a transfer's roads open for as long as it lives. */
    void pump(final Job j) {
        synchronized (pumping) { if (!pumping.add(j.id)) return; }
        go("pump", new Runnable() { public void run() {
            try { pumping(j); }
            finally { synchronized (pumping) { pumping.remove(j.id); } if (j instanceof Send) ((Send) j).shutFiles(); }
        } });
    }

    private void pumping(final Job j) {
        final Map<String, Long> later = new ConcurrentHashMap<String, Long>();
        final Map<String, Integer> coming = new ConcurrentHashMap<String, Integer>();
        Link was = link(j.peer);
        long down = 0;
        while (on && (j.moving() || j.state == Job.PAUSE || j.state == Job.END || j.state == Job.ASK && j.out())) {
            Link l = link(j.peer);
            if (l == null) {
                if (down == 0) down = System.currentTimeMillis();
                stalled(j, 1500);
                if (j.pipes().isEmpty() && j.state == Job.RUN && System.currentTimeMillis() - down > 700) { j.lostAt = down; j.state(Job.LOST); }
                Target t = last.get(j.peer);
                if (t != null && (System.currentTimeMillis() - down) / 250 % 5 == 0) call(t);
                if (System.currentTimeMillis() - down > 10 * 60000L && j.state != Job.PAUSE) {
                    j.why = "lost";
                    if (j instanceof Recv) { ((Recv) j).jot(true); }
                    j.state(j instanceof Recv ? Job.HELD : Job.FAIL);
                    return;
                }
                pause(250);
                continue;
            }
            down = 0;
            if (l != was) {
                was = l;
                if (j instanceof Send) {
                    if (j.state == Job.END) l.send(Json.obj().set("t", "fin").set("id", j.id).set("failed", new Json.Arr()));
                    else l.send(Json.obj().set("t", "resume").set("id", j.id));
                }
            }
            if (j.state == Job.RUN) stalled(j, 9000);
            // The word to go on can be lost with the road it was on.
            if (j instanceof Recv && (j.state == Job.LOST || j.state == Job.RUN && j.pipes().isEmpty())) { Recv r = (Recv) j; if (r.asked > 0 && System.currentTimeMillis() - r.asked > (j.state == Job.LOST ? 4000 : 8000)) { r.asked = System.currentTimeMillis(); l.send(Json.obj().set("t", "again").set("id", r.id)); } }
            if (j instanceof Send && j.state == Job.RUN) {
                HashMap<String, Integer> have = new HashMap<String, Integer>();
                boolean direct = false;
                for (Job.Pipe p : j.pipes()) {
                    String k = p.local + ">" + p.remote;
                    have.put(k, (have.containsKey(k) ? have.get(k) : 0) + 1);
                    if (Env.Net.DIRECT.equals(p.kind)) direct = true;
                }
                if (direct) for (Job.Pipe p : j.pipes()) if (Env.Net.WIFI.equals(p.kind)) p.close();
                final Link on = l;
                List<Way> ws = ways(l);
                // Two networks can look alike and not be the same one. When every road by address has failed, take the one they talk over.
                boolean lost = ws.get(0).via != null;
                for (Way w : ws) lost &= !have.containsKey(w.key) && later.containsKey(w.key);
                if (lost) ws.add(talking(l));
                for (final Way w : ws) {
                    if (direct && Env.Net.WIFI.equals(w.kind)) continue;
                    int n = 0;
                    if (w.via != null) { Integer h = have.get(w.key); n = h == null ? 0 : h; }
                    else for (int h : have.values()) n += h;
                    Integer c = coming.get(w.key);
                    if (c != null) n += c;
                    Long t = later.get(w.key);
                    if (n >= PIPES || t != null && System.currentTimeMillis() < t) continue;
                    final int miss = PIPES - n;
                    coming.put(w.key, (c == null ? 0 : c) + miss);
                    for (int i = 0; i < miss; i++) go("open", new Runnable() { public void run() {
                        boolean ok = false;
                        try { ok = pipeOut(j, on, w.via, w.to, w.port, w.kind); }
                        finally {
                            synchronized (coming) { coming.put(w.key, coming.get(w.key) - 1); }
                            if (!ok && j.state == Job.RUN) {
                                Long x = later.put(w.key, System.currentTimeMillis() + 4000);
                                // It may be let through the other way round.
                                if (x == null || System.currentTimeMillis() > x) on.send(Json.obj().set("t", "dial").set("id", j.id).set("n", (long) miss).set("k", w.kind)
                                        .set("a", w.via != null ? w.via.addr.getHostAddress() : "").set("p", (long) port));
                            }
                        }
                    } });
                }
            }
            pause(250);
        }
    }

    /** Lets go of connections over which nothing has moved for a while, or whose network is gone. */
    private void stalled(Job j, long ms) {
        long now = System.currentTimeMillis();
        List<Env.Net> nets = null;
        for (Job.Pipe p : j.pipes()) {
            long t = p.meter.total();
            if (t != p.lastSum || p.lastAt == 0) { p.lastSum = t; p.lastAt = now; continue; }
            if (now - p.lastAt > ms) { p.close(); continue; }
            if (now - p.lastAt < 700) continue;
            if (nets == null) nets = env.nets();
            boolean here = p.local.startsWith("127.");
            for (Env.Net n : nets) if (n.addr.getHostAddress().equals(p.local)) here = true;
            if (!here) p.close();
        }
    }

    private void dialBack(final Job j, final Link l, Json.Obj o) {
        final InetAddress to;
        try { to = o.str("a").isEmpty() ? l.remote : InetAddress.getByName(o.str("a")); } catch (IOException x) { return; }
        final int p = o.str("a").isEmpty() && l.dialed ? l.remotePort : (int) o.num("p", PORT);
        final String k = o.str("k");
        for (int i = 0; i < Math.min(8, o.num("n", 1)); i++) go("back", new Runnable() { public void run() { pipeOut(j, l, via(to), to, p, k); } });
    }

    // ---- words between devices

    void part(Link l, String job, byte[] b) throws IOException {
        Job j = jobs.get(job);
        if (j instanceof Recv && l.peer.equals(j.peer)) ((Recv) j).part(b);
    }

    /** Says to everyone around, and to those already connected, whether this device waits to receive. */
    public void waiting(boolean on) {
        disco.waiting = on;
        if (on) disco.looking = true;
        disco.hurry();
        // One at a time, each with how things stand by then: a word that is overtaken would be believed.
        go("waits", new Runnable() { public void run() { synchronized (waits) { for (Link l : links.values()) l.send(Json.obj().set("t", "waits").set("w", disco.waiting)); } } });
        env.changed();
    }

    void message(final Link l, final Json.Obj o) {
        String t = o.str("t"), jid = o.str("id");
        if (t.equals("ping")) return;
        if (t.equals("nets")) { l.nets = o.arr("l"); return; }
        if (t.equals("waits")) { if (waits(l.peer, o.is("w"))) env.changed(); return; }
        if (t.equals("offer")) { offered(l, o); return; }
        final Job j = jobs.get(jid);
        if (j != null && !l.peer.equals(j.peer)) return;
        if (t.equals("resume")) {
            if (j instanceof Recv && ((Recv) j).listed) {
                Recv r = (Recv) j;
                if (r.state == Job.RUN || r.state == Job.LOST || r.state == Job.PAUSE) r.accept(l);
                else if (r.state == Job.HELD) { if ("lost".equals(r.why) || "restart".equals(r.why) || "away".equals(r.why)) r.accept(l); else l.send(Json.obj().set("t", "hold").set("id", jid).set("why", r.why)); }
                else if (r.state == Job.STOP) l.send(Json.obj().set("t", "cancel").set("id", jid));
            } else l.send(Json.obj().set("t", "resume-no").set("id", jid));
            return;
        }
        if (j == null) { if (jid.isEmpty() || !t.matches("cancel|ack|fin|fin-ok|accept|reject|listed|hold|pause|dial|resume-no|again")) env.extra(l, o); return; }
        if (j instanceof Send) {
            final Send s = (Send) j;
            if (t.equals("accept")) s.onAccept(o);
            else if (t.equals("ack")) s.onAck(o);
            else if (t.equals("reject")) { s.why = o.str("why", "user"); s.state("user".equals(s.why) ? Job.NO : Job.FAIL); }
            else if (t.equals("fin-ok")) { if (s.state == Job.END || s.state == Job.LOST) s.onFinished(o); }
            else if (t.equals("resume-no")) { if (s.live()) go("offer", new Runnable() { public void run() { s.offer(l); } }); }
            else if (t.equals("hold")) { if (s.live()) { s.why = o.str("why"); s.state(Job.HELD); s.closePipes(); } }
            else if (t.equals("again")) { if (s.state == Job.HELD || s.live()) { s.why = ""; s.state(Job.LOST); l.send(Json.obj().set("t", "resume").set("id", jid)); } }
            else if (t.equals("cancel")) { if (s.live() || s.state == Job.HELD) { s.why = "peer"; s.state(Job.STOP); } }
            else if (t.equals("pause")) hold(s, o.is("on"), false);
            else if (t.equals("dial")) dialBack(s, l, o);
        } else {
            final Recv r = (Recv) j;
            if (t.equals("listed")) go("listed", new Runnable() { public void run() { r.listed(l); } });
            else if (t.equals("fin")) go("fin", new Runnable() { public void run() { fin(r, l, o); } });
            else if (t.equals("cancel")) { if (r.live() || r.state == Job.HELD) go("cut", new Runnable() { public void run() { cut(r, "peer"); } }); }
            else if (t.equals("pause")) hold(r, o.is("on"), false);
            else if (t.equals("dial")) dialBack(r, l, o);
        }
    }

    private void offered(Link l, Json.Obj o) {
        String jid = o.str("id");
        if (jid.length() != 32) return;
        Job old = jobs.get(jid);
        if (old != null && !l.peer.equals(old.peer)) return;
        if (old instanceof Recv && (old.state == Job.DONE || old.state == Job.STOP)) return;
        // Whoever keeps asking gets one place in the line, not a hundred.
        int asking = 0;
        for (Job j : all()) if (j instanceof Recv && l.peer.equals(j.peer) && (j.state == Job.ASK || j.state == Job.SCAN)) asking++;
        if (asking >= 20) { l.send(Json.obj().set("t", "reject").set("id", jid).set("why", "busy")); return; }
        Recv r = new Recv(this, jid);
        r.peer = l.peer;
        r.peerName = l.info.str("n");
        r.peerType = l.info.str("t");
        r.sas = l.sas;
        r.verified = l.verified;
        r.title = o.str("title");
        r.digest = o.str("digest");
        r.bytes = o.num("bytes");
        r.files = o.num("files");
        r.dirs = o.num("dirs");
        r.tops = o.arr("top");
        r.roots = o.num("roots");
        if (o.get("text") != null) {
            r.text = o.str("text");
            r.state = Job.ASK;
            jobs.put(jid, r);
            if (store.trusted(l.peer)) yes(jid);
            env.changed();
            return;
        }
        if (old instanceof Recv && old.live()) r.state = Job.LOST;
        // The same things from the same device, left unfinished: carry on with those.
        for (Job j : all()) if (j instanceof Recv && j != old && (j.state == Job.HELD || j.live() && j.state != Job.ASK) && l.peer.equals(j.peer) && r.digest.equals(((Recv) j).digest)) {
            // Sent twice at once, on purpose: each goes its own way.
            if (j.state == Job.END || !j.pipes().isEmpty() && System.currentTimeMillis() - j.began > 0 && j.meter.speed() > 0) { r.alone = true; continue; }
            j.state = Job.HELD;
            j.closePipes();
            ((Recv) j).jot(true);
            ((Recv) j).closeFiles();
            jobs.remove(j.id);
        }
        if (old instanceof Recv) { ((Recv) old).jot(true); old.closePipes(); ((Recv) old).closeFiles(); }
        jobs.put(jid, r);
        env.changed();
    }

    private void fin(Recv r, Link l, Json.Obj o) {
        synchronized (r) {
            if (r.state == Job.DONE) { l.send(Json.obj().set("t", "fin-ok").set("id", r.id).set("failed", new Json.Arr())); return; }
            if (r.state != Job.RUN && r.state != Job.PAUSE && r.state != Job.LOST) return;
            if (r.doneBytes < r.bytes) { r.accept(l); return; }
            r.state(Job.END);
        }
        Json.Arr theirs = o.arr("failed");
        r.finish(theirs, false);
        Json.Arr mine = new Json.Arr();
        synchronized (r.failed) { for (Object x : r.failed) if ("write".equals(((Json.Obj) x).str("w"))) mine.add(x); }
        r.state(Job.DONE);
        Link n = l.up ? l : link(r.peer);
        if (n != null) n.send(Json.obj().set("t", "fin-ok").set("id", r.id).set("failed", mine));
    }

    private void cut(Recv r, String why) {
        synchronized (r) {
            if (r.state == Job.STOP || r.state == Job.DONE || r.state == Job.NO || r.state == Job.END) return;
            boolean before = r.state == Job.ASK || r.state == Job.SCAN;
            r.why = why;
            r.state = Job.END;
            r.closePipes();
            if (before) { r.state(Job.STOP); return; }
        }
        r.finish(null, true);
        r.state(Job.STOP);
    }

    private void hold(Job j, boolean on, boolean tell) {
        if (on && j.state == Job.RUN) j.state(Job.PAUSE);
        else if (!on && j.state == Job.PAUSE) { j.meter.still(); j.state(Job.RUN); synchronized (j) { j.notifyAll(); } }
        else return;
        Link l = link(j.peer);
        if (tell && l != null) l.send(Json.obj().set("t", "pause").set("id", j.id).set("on", on));
    }

    // ---- what the person asks for

    public Send send(Target to, List<Source.Node> what, String text) {
        final Send s = new Send(this, to, what == null ? null : new Source(what), text);
        jobs.put(s.id, s);
        go("prepare", new Runnable() { public void run() { s.prepare(); } });
        env.changed();
        return s;
    }

    public void yes(String jid) {
        final Job j = jobs.get(jid);
        if (!(j instanceof Recv) || j.state != Job.ASK) return;
        final Recv r = (Recv) j;
        if (r.text != null) {
            Link l = link(r.peer);
            r.state(Job.DONE);
            if (l != null) l.send(Json.obj().set("t", "accept").set("id", jid));
            return;
        }
        go("yes", new Runnable() { public void run() { r.accept(null); } });
    }

    public void no(String jid) {
        Job j = jobs.get(jid);
        if (!(j instanceof Recv) || j.state != Job.ASK && j.state != Job.SCAN) return;
        Link l = link(j.peer);
        if (l != null) l.send(Json.obj().set("t", "reject").set("id", jid).set("why", "user"));
        j.state(Job.NO);
    }

    public void cancel(String jid) {
        final Job j = jobs.get(jid);
        if (j == null || !j.live() && j.state != Job.HELD) return;
        Link l = link(j.peer);
        if (l != null) l.send(Json.obj().set("t", "cancel").set("id", jid));
        if (j instanceof Recv) go("cut", new Runnable() { public void run() { cut((Recv) j, "me"); } });
        else { j.why = "me"; j.state(Job.STOP); }
    }

    public void pause(String jid, boolean on) { Job j = jobs.get(jid); if (j != null) hold(j, on, true); }

    /** Goes on with a transfer that stopped. */
    public void again(String jid) {
        final Job j = jobs.get(jid);
        if (j instanceof Send && !j.live() && j.state != Job.DONE) {
            final Send s = (Send) j;
            Target t = last.get(j.peer);
            if (t == null) t = s.to;
            jobs.remove(jid);
            store.unlog(jid);
            send(t.copy(), s.src == null ? null : s.src.roots, s.text);
        } else if (j instanceof Recv && j.state == Job.HELD) go("again", new Runnable() { public void run() {
            Recv r = (Recv) j;
            Link l = link(r.peer);
            Target t = last.get(r.peer);
            if (l == null && t != null) l = connect(t);
            if (l == null) { Disco.Peer p = disco.peer(r.peer); if (p != null) l = connect(p.target()); }
            if (l == null) { r.why = "away"; env.changed(); return; }
            if (!r.problem().isEmpty()) { env.changed(); return; }
            // Ready first, asking after: the answer can be here before the next line runs, and must not find this one still held.
            r.why = "";
            r.asked = System.currentTimeMillis();
            r.state = Job.LOST;
            l.send(Json.obj().set("t", "again").set("id", r.id));
            pump(r);
            env.changed();
        } });
    }

    public void drop(String jid) {
        Job j = jobs.get(jid);
        if (j != null && j.live()) return;
        if (j != null && j.state == Job.HELD) { cancel(jid); return; }
        jobs.remove(jid);
        store.unlog(jid);
        env.changed();
    }

    void finished(Job j) {
        if (j.state == Job.NO && !j.out()) { jobs.remove(j.id); return; }
        Json.Obj o = j.json();
        o.remove("ways");
        o.remove("speed");
        if (j instanceof Send && j.state != Job.DONE && ((Send) j).keys != null) o.set("keys", ((Send) j).keys);
        store.log(o);
        // Lists of long-gone transfers would only fill memory.
        if (j.state == Job.DONE) { j.last = o; j.m = null; }
    }

    // ---- the clock

    private void flush() {
        while (on) {
            boolean any = false;
            for (Job j : all()) if (j instanceof Recv && (j.moving() || j.state == Job.PAUSE)) { any = true; ((Recv) j).flush(); }
            pause(any ? 30 : 200);
        }
    }

    private void tick() {
        long n = 0;
        String nets = "";
        while (on) {
            pause(250);
            n++;
            boolean live = false;
            for (Job j : all()) {
                if (!j.live()) continue;
                live = true;
                j.meter.tick();
                for (Job.Pipe p : j.pipes()) p.meter.tick();
                if (j instanceof Recv) ((Recv) j).jot(false);
            }
            long now = System.nanoTime();
            for (Map.Entry<SocketChannel, Long> y : young.entrySet()) if (now - y.getValue() > 8e9) { young.remove(y.getKey()); Send.shut(y.getKey()); }
            if (n % 8 == 0) {
                for (Link l : byId.values()) if (l.up) {
                    if (now - l.heard > 6e9) { note("silent link"); l.drop(); }
                }
                final ArrayList<Link> ll = new ArrayList<Link>();
                for (Link l : byId.values()) if (l.up) ll.add(l);
                if (!ll.isEmpty()) {
                    final Json.Arr a = nets();
                    final boolean diff = !a.toString().equals(nets);
                    nets = a.toString();
                    go("ping", new Runnable() { public void run() { for (Link l : ll) l.send(diff ? Json.obj().set("t", "nets").set("l", a) : Json.obj().set("t", "ping")); } });
                } else nets = "";
                for (java.util.Iterator<Map.Entry<String, Link>> i = byId.entrySet().iterator(); i.hasNext(); ) if (!i.next().getValue().up) i.remove();
            }
            if (live) env.changed();
        }
    }
}
