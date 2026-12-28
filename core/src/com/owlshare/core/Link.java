package com.owlshare.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;

/** The control connection between two devices: who they are, what is offered, what arrived. */
public final class Link {
    static final byte[] MAGIC = {'O', 'W', 'L', '1'};

    final Engine e;
    final Sec sec;
    public String peer;
    public Json.Obj info;
    public String sas;
    /** The other side proved itself by a scanned code, or is trusted from before. */
    public volatile boolean verified;
    byte[] secret, id;
    final boolean dialed;
    volatile boolean up = true;
    volatile long heard = System.nanoTime();
    volatile Json.Arr nets;
    /** The other side waits to receive. */
    volatile boolean waits;
    final InetAddress local, remote;
    final int remotePort;

    private Link(Engine e, SocketChannel ch, Sec sec, boolean dialed) {
        this.e = e;
        this.sec = sec;
        this.dialed = dialed;
        Socket s = ch.socket();
        local = s.getLocalAddress();
        remote = s.getInetAddress();
        remotePort = s.getPort();
    }

    public InetAddress remote() { return remote; }

    /** Runs the opening exchange. want is the expected key print (or null), token a scanned one (or null). */
    static Link open(Engine e, SocketChannel ch, boolean dialer, String want, String token) throws IOException, GeneralSecurityException {
        KeyPair eph = Keys.pair();
        byte[] mine = Keys.raw(eph.getPublic()), nonce = Keys.random(32), theirs, commit, th;
        if (dialer) {
            // The dialer commits to its key first. That way nobody in the middle can pick keys until the short numbers match.
            commit = Keys.sha(mine, nonce);
            Sec.writeFully(ch, Keys.join(MAGIC, new byte[]{'C'}, commit));
            byte[] r = Sec.readFully(ch, 97);
            Sec.writeFully(ch, Keys.join(mine, nonce));
            theirs = java.util.Arrays.copyOf(r, 65);
            th = Keys.sha("OWLSHARE1".getBytes(Keys.UTF8), commit, r, mine, nonce);
        } else {
            commit = Sec.readFully(ch, 32);
            byte[] m = Keys.join(mine, nonce);
            Sec.writeFully(ch, m);
            byte[] r = Sec.readFully(ch, 97);
            if (!Keys.same(commit, Keys.sha(r))) throw new IOException("bad opening");
            theirs = java.util.Arrays.copyOf(r, 65);
            th = Keys.sha("OWLSHARE1".getBytes(Keys.UTF8), commit, m, r);
        }
        byte[] prk = Keys.hmac(th, Keys.agree(eph.getPrivate(), Keys.pub(theirs)));
        byte[] c2s = Keys.expand(prk, "c2s", 32), s2c = Keys.expand(prk, "s2c", 32);
        Sec sec = new Sec(ch, dialer ? c2s : s2c, dialer ? s2c : c2s);
        Link l = new Link(e, ch, sec, dialer);
        l.secret = Keys.expand(prk, "session", 32);
        l.id = Keys.expand(prk, "link", 16);
        byte[] n = Keys.expand(prk, "sas", 8);
        long v = 0;
        for (byte b : n) v = v << 8 | b & 0xff;
        l.sas = String.format(java.util.Locale.ROOT, "%04d", Long.remainderUnsigned(v, 10000));

        Json.Obj me = e.hello();
        me.set("k", Keys.b64(Keys.raw(e.id.getPublic())));
        me.set("s", Keys.b64(Keys.sign(e.id.getPrivate(), th, new byte[]{(byte) (dialer ? 'C' : 'S')})));
        if (token != null) me.set("tok", token);
        l.write(me.toString().getBytes(Keys.UTF8));
        byte[] in = bytes(sec.recv());
        Json.Obj you;
        try { you = Json.parseObj(new String(in, Keys.UTF8)); }
        catch (RuntimeException x) { throw new IOException("bad hello"); }
        byte[] k;
        PublicKey pk;
        try { k = Keys.unb64(you.str("k")); pk = Keys.pub(k); }
        catch (RuntimeException x) { throw new IOException("bad hello"); }
        byte[] sig;
        try { sig = Keys.unb64(you.str("s")); } catch (RuntimeException x) { throw new IOException("bad hello"); }
        if (!Keys.check(pk, sig, th, new byte[]{(byte) (dialer ? 'S' : 'C')})) throw new IOException("bad proof");
        l.peer = Keys.print(k);
        if (l.peer.equals(e.me)) throw new IOException("that is me");
        if (want != null && !want.equals(l.peer)) throw new IOException("another device");
        l.info = you;
        l.nets = you.arr("nets");
        l.waits = you.is("w");
        // A name heard on the network proves nothing; a code read off the other screen does.
        l.verified = want != null && token != null || (you.get("tok") != null && e.tokenGood(you.str("tok"))) || e.store.trusted(l.peer);
        return l;
    }

    static byte[] bytes(ByteBuffer b) { byte[] o = new byte[b.remaining()]; b.get(o); return o; }

    private final ByteBuffer wb = ByteBuffer.allocateDirect(Sec.REC);

    private synchronized void write(byte[]... parts) throws IOException {
        wb.clear();
        for (byte[] p : parts) wb.put(p);
        wb.flip();
        sec.send(wb);
    }

    public boolean send(Json.Obj o) {
        if (!up) return false;
        byte[] b = o.toString().getBytes(Keys.UTF8);
        try {
            if (b.length < Sec.REC) write(b);
            else {
                // Long messages go in pieces.
                for (int at = 0; at < b.length; at += 200000) {
                    int k = Math.min(200000, b.length - at);
                    byte[] c = new byte[k + 1];
                    c[0] = (byte) (at + k == b.length ? 'J' : 'j');
                    System.arraycopy(b, at, c, 1, k);
                    write(c);
                }
            }
            return true;
        } catch (IOException | RuntimeException x) { drop(); return false; }
    }

    boolean list(byte[] job, byte[] packed) {
        try {
            for (int at = 0; at < packed.length; at += 200000) {
                int k = Math.min(200000, packed.length - at);
                byte[] c = new byte[k];
                System.arraycopy(packed, at, c, 0, k);
                write(new byte[]{'M'}, job, c);
            }
            return true;
        } catch (IOException | RuntimeException x) { drop(); return false; }
    }

    void read() {
        java.io.ByteArrayOutputStream part = null;
        try {
            while (up) {
                ByteBuffer b = sec.recv();
                heard = System.nanoTime();
                if (!b.hasRemaining()) continue;
                byte t = b.get(0);
                if (t == 'M') {
                    b.get();
                    byte[] job = new byte[16];
                    b.get(job);
                    e.part(this, Keys.hex(job), bytes(b));
                    continue;
                }
                byte[] all;
                if (t == 'j' || t == 'J') {
                    b.get();
                    if (part == null) part = new java.io.ByteArrayOutputStream();
                    byte[] c = bytes(b);
                    part.write(c, 0, c.length);
                    if (part.size() > 256 << 20) throw new IOException("too long");
                    if (t == 'j') continue;
                    all = part.toByteArray();
                    part = null;
                } else all = bytes(b);
                e.message(this, Json.parseObj(new String(all, Keys.UTF8)));
            }
        } catch (IOException | RuntimeException x) {
            e.note("link " + x);
        } finally { drop(); }
    }

    void drop() {
        if (!up) return;
        up = false;
        sec.close();
        e.unlinked(this);
    }

    static SocketChannel dial(Env env, Env.Net via, InetAddress to, int port, int ms) throws IOException {
        SocketChannel ch = SocketChannel.open();
        boolean ok = false;
        try {
            Socket s = ch.socket();
            if (via != null) env.bind(s, via);
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(to, port), ms);
            s.setKeepAlive(true);
            ok = true;
            return ch;
        } finally { if (!ok) ch.close(); }
    }
}
