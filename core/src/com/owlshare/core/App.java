package com.owlshare.core;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** What the screens talk to: one word for each thing a person can do, and one picture of how everything stands. */
public final class App {
    /** What only the device itself can do. */
    public interface Host {
        /** Handles words the shared part doesn't know. */
        Object call(String word, Json.Obj a) throws Exception;
        /** Adds what the device knows to the picture. */
        void state(Json.Obj s);
        /** Finds a thing again by its key, for kinds that aren't plain files. */
        Source.Node node(String key);
        /** Opens a direct link others can join: gives ssid, pass, ip, or null. Waits until it stands. */
        Json.Obj raise(boolean auto) throws Exception;
        /** Joins one. Waits until it stands; false if it can't. */
        boolean join(String ssid, String pass) throws Exception;
        /** Leaves or closes it. */
        void lower();
        /** Whether this device can carry a direct link and the shared network side by side. */
        boolean canLift();
        /** Where the things to send live. */
        Finder.Places places();
    }

    static final String ABC = "23456789ABCDEFGHJKMNPQRSTVWXYZ";

    public final Engine e;
    private final Host h;
    public final Finder finder;

    private static final class Thing { Source.Node node; long id, size; int files; boolean dir, counting; String kind; }
    private final List<Thing> basket = new ArrayList<Thing>();
    private long nextId = 1;
    volatile String direct = "off", directWhy = "";
    volatile Json.Obj spot;
    private volatile boolean auto;
    private volatile String busy = "";

    public App(Engine e, Host h) {
        this.e = e;
        this.h = h;
        finder = new Finder(h.places());
        Engine.go("lift", new Runnable() { public void run() { lifting(); } });
    }

    // ---- the picture

    public Json.Obj state() {
        Json.Obj s = Json.obj();
        File save = e.env.save();
        s.set("me", Json.obj().set("name", e.name()).set("id", e.me).set("type", e.env.type()).set("os", e.env.os()).set("save", save.getPath()).set("free", Store.room(save)).set("port", (long) e.port));
        Json.Arr nets = new Json.Arr();
        for (Env.Net n : e.env.nets()) nets.add(Json.obj().set("k", n.kind).set("a", n.addr.getHostAddress()));
        s.set("nets", nets);
        Json.Arr peers = new Json.Arr();
        ArrayList<Disco.Peer> pl = new ArrayList<Disco.Peer>(e.disco.peers.values());
        Collections.sort(pl, new java.util.Comparator<Disco.Peer>() { public int compare(Disco.Peer a, Disco.Peer b) { return a.id.compareTo(b.id); } });
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (Disco.Peer p : pl) { Link l = e.link(p.id); seen.add(p.id); peers.add(Json.obj().set("id", p.id).set("name", p.name).set("type", p.type).set("os", p.os).set("kind", p.kind()).set("trusted", e.store.trusted(p.id)).set("on", l != null).set("waits", e.waits.contains(p.id))); }
        // Someone we are talking to stays in sight even where calls to everyone don't get through.
        for (Map.Entry<String, Engine.Target> t : e.last.entrySet()) {
            Link l = e.link(t.getKey());
            if (l != null && seen.add(t.getKey())) peers.add(Json.obj().set("id", t.getKey()).set("name", t.getValue().name).set("type", t.getValue().type).set("os", l.info.str("o")).set("kind", "").set("trusted", e.store.trusted(t.getKey())).set("on", true).set("waits", e.waits.contains(t.getKey())));
        }
        s.set("peers", peers);
        Json.Arr b = new Json.Arr();
        long bytes = 0, files = 0;
        boolean counting = false;
        synchronized (basket) {
            for (Thing t : basket) {
                bytes += t.size; files += t.files; counting |= t.counting;
                if (b.size() < 300) b.add(Json.obj().set("i", t.id).set("name", t.node.name()).set("dir", t.dir).set("size", t.size).set("files", (long) t.files).set("kind", t.kind).set("key", t.node.key()));
            }
            s.set("basket", Json.obj().set("items", b).set("n", (long) basket.size()).set("bytes", bytes).set("files", files).set("counting", counting));
        }
        Json.Arr jobs = new Json.Arr();
        java.util.HashSet<String> live = new java.util.HashSet<String>();
        for (Job j : e.all()) { live.add(j.id); jobs.add(0, j.json()); }
        s.set("jobs", jobs);
        Json.Arr past = new Json.Arr();
        for (Object o : e.store.pastCopy()) if (!live.contains(((Json.Obj) o).str("id"))) past.add(o);
        s.set("past", past);
        Json.Obj d = Json.obj().set("state", direct).set("why", directWhy);
        Json.Obj sp = spot;
        if (sp != null && direct.equals("on")) d.set("ssid", sp.str("ssid")).set("pass", sp.str("pass")).set("ip", sp.str("ip")).set("code", sp.str("code")).set("n", sp.num("n"));
        s.set("direct", d);
        Web w = e.web;
        s.set("web", Json.obj().set("on", w.key != null).set("app", w.app).set("sent", w.sent.get()).set("got", w.got.get()).set("took", (long) w.took).set("apps", (long) w.apps)
                .set("live", w.seen > System.currentTimeMillis() - 5000).set("files", w.src == null ? 0L : (long) w.src.m.files).set("bytes", w.src == null ? 0L : w.src.m.bytes));
        Json.Obj set = Json.obj();
        set.putAll(e.store.set);
        s.set("set", set);
        Json.Arr kn = new Json.Arr();
        for (Map.Entry<String, Object> k : new ArrayList<Map.Entry<String, Object>>(e.store.known.entrySet())) { Json.Obj o = (Json.Obj) k.getValue(); if (o.is("ok")) kn.add(Json.obj().set("id", k.getKey()).set("name", o.str("n")).set("type", o.str("t"))); }
        s.set("known", kn);
        s.set("busy", busy).set("waiting", e.disco.waiting);
        h.state(s);
        return s;
    }

    // ---- the words

    public String call(String word, String args) {
        try {
            Object o = go(word, args == null || args.isEmpty() ? new Json.Obj() : Json.parseObj(args));
            return Json.write(Json.obj().set("ok", true).set("v", o));
        } catch (Exception x) {
            e.note(word + " " + x);
            return Json.write(Json.obj().set("ok", false).set("why", x instanceof Told ? x.getMessage() : "error"));
        }
    }

    /** A refusal with a reason the screen can explain. */
    public static final class Told extends Exception { public Told(String w) { super(w); } }

    private Object go(String w, final Json.Obj a) throws Exception {
        String id = a.str("id");
        switch (w) {
            case "state": return state();
            case "add": { for (Object p : a.arr("paths")) add(new Source.FileNode(new File(String.valueOf(p)))); for (Object k : a.arr("keys")) { Source.Node n = node(String.valueOf(k)); if (n != null) add(n); } return null; }
            case "drop-key": synchronized (basket) { for (int i = 0; i < basket.size(); i++) if (a.str("key").equals(basket.get(i).node.key())) { basket.remove(i); break; } } e.env.changed(); return null;
            case "find": return finder.find(a, keys());
            case "add-all": { HashSet<String> have = keys(); for (Finder.Item x : finder.all(a)) { Source.Node n = node(x.key()); if (n != null) add(n, have); } return null; }
            case "drop-all": { HashSet<String> out = new HashSet<String>(); for (Finder.Item x : finder.all(a)) out.add(x.key()); synchronized (basket) { for (Iterator<Thing> i = basket.iterator(); i.hasNext(); ) if (out.contains(i.next().node.key())) i.remove(); } e.env.changed(); return null; }
            case "take-out": synchronized (basket) { for (int i = 0; i < basket.size(); i++) if (basket.get(i).id == a.num("i")) { basket.remove(i); break; } } e.env.changed(); return null;
            case "empty": synchronized (basket) { basket.clear(); } e.env.changed(); return null;
            case "send": return send(a);
            case "text": return sendText(a);
            case "yes": if (a.is("always")) { Job j = e.jobs.get(id); if (j != null) e.store.trust(j.peer, true); } e.yes(id); return null;
            case "no": e.no(id); return null;
            case "stop": e.cancel(id); return null;
            case "pause": e.pause(id, a.is("on")); return null;
            case "again": again(id); return null;
            case "forget-job": e.drop(id); return null;
            case "forget-past": for (Job j : e.all()) if (!j.live() && j.state != Job.HELD) e.drop(j.id); e.store.unlog(null); e.env.changed(); return null;
            case "ls": return ls(a.str("path"));
            case "card": return card();
            case "scan": return scan(a.str("text"));
            case "dial": return dial(a.str("at"));
            case "direct": if (a.is("on")) raise(false); else lower(); return null;
            case "join": return join(a.str("code"), a.str("ssid"), a.str("pass"));
            case "web": return web(a);
            case "web-off": e.web.shut(); return null;
            case "app": e.web.app = a.is("on"); e.web.apps = 0; e.env.changed(); return addresses();
            case "set": e.store.put(a.str("k"), a.get("v")); if (a.str("k").equals("hidden") || a.str("k").equals("name")) e.disco.hurry(); e.env.changed(); return null;
            case "trust": e.store.trust(id, a.is("on")); e.env.changed(); return null;
            case "wait": e.waiting(a.is("on")); return null;
            case "look": e.disco.looking = a.is("on", true); if (e.disco.looking) e.disco.hurry(); return null;
            default: return h.call(w, a);
        }
    }

    private void again(String id) throws Told {
        Job j = e.jobs.get(id);
        if (j == null) {
            // From an earlier run: send the same things again, and the other side goes on from where it was.
            for (Object o : e.store.pastCopy()) if (((Json.Obj) o).str("id").equals(id)) {
                Json.Obj p = (Json.Obj) o;
                ArrayList<Source.Node> l = new ArrayList<Source.Node>();
                for (Object k : p.arr("keys")) { Source.Node n = node(String.valueOf(k)); if (n != null) l.add(n); }
                Engine.Target t = target(p.str("peer"));
                if (l.isEmpty()) throw new Told("gone");
                if (t == null) throw new Told("away");
                e.store.unlog(id);
                keep(e.send(t, l, null), l);
                return;
            }
            throw new Told("gone");
        }
        e.again(id);
    }

    private void keep(Send s, List<Source.Node> l) {
        Json.Arr k = new Json.Arr();
        for (Source.Node n : l) if (n.key() != null && k.size() < 500) k.add(n.key());
        s.keys = k;
    }

    public Source.Node node(String key) {
        if (key.startsWith("f:")) { File f = new File(key.substring(2)); return f.exists() ? new Source.FileNode(f) : null; }
        if (key.startsWith("n:")) { int i = key.indexOf('\n'); File f = new File(key.substring(i + 1)); return f.exists() ? new Source.FileNode(f, key.substring(2, i)) : null; }
        return h.node(key);
    }

    /** Puts a thing among those to send. */
    public void add(Source.Node n) { add(n, null); }

    private HashSet<String> keys() {
        HashSet<String> l = new HashSet<String>();
        synchronized (basket) { for (Thing t : basket) if (t.node.key() != null) l.add(t.node.key()); }
        return l;
    }

    /** With many at once, have holds the keys that are already there. */
    private void add(final Source.Node n, HashSet<String> have) {
        final Thing t = new Thing();
        t.node = n;
        t.dir = n.dir();
        t.kind = t.dir ? "dir" : kind(n.name());
        t.size = t.dir ? 0 : Math.max(0, n.size());
        t.files = t.dir ? 0 : 1;
        synchronized (basket) {
            String k = n.key();
            if (have != null) { if (k != null && !have.add(k)) return; }
            else if (k != null) for (Thing x : basket) if (k.equals(x.node.key())) return;
            t.id = nextId++;
            basket.add(t);
        }
        if (t.dir) {
            t.counting = true;
            Engine.go("count", new Runnable() { public void run() {
                try {
                    Source s = new Source(Collections.singletonList(n));
                    s.scan(new Source.Tick() { long at; public boolean go(Manifest m) {
                        t.size = m.bytes; t.files = m.files;
                        if (System.currentTimeMillis() - at > 300) { at = System.currentTimeMillis(); e.env.changed(); }
                        synchronized (basket) { return basket.contains(t); }
                    } });
                    t.size = s.m.bytes;
                    t.files = s.m.files;
                } catch (IOException | RuntimeException ignored) { }
                t.counting = false;
                e.env.changed();
            } });
        }
        e.env.changed();
    }

    private static final HashMap<String, String> KINDS = new HashMap<String, String>();
    static {
        String[] l = {"pic", "jpg jpeg jfif png gif webp heic heif bmp tif tiff svg avif dng raw psd", "vid", "mp4 mkv avi mov 3gp webm m4v ts wmv flv mpg mpeg", "snd", "mp3 m4a aac wav ogg opus flac amr wma",
                "app", "apk apks xapk exe msi", "zip", "zip rar 7z tar gz iso",
                "cad", "dwg dxf dwt dws dwf dwfx dgn rvt rfa rte ifc skp nwd nwc nwf 3dm 3ds max step stp iges igs stl sldprt sldasm plt e2k edb sdb",
                "doc", "pdf doc docx docm dot dotx rtf odt txt md csv xls xlsx xlsm xlsb xlt xltx ods ppt pptx pps ppsx odp epub mpp xer vsd vsdx pub one htm html xps"};
        for (int i = 0; i < l.length; i += 2) for (String x : l[i + 1].split(" ")) KINDS.put(x, l[i]);
    }

    static String kind(String n) {
        String k = KINDS.get(n.substring(n.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT));
        return k == null || n.lastIndexOf('.') < 0 ? "file" : k;
    }

    private Engine.Target target(String id) {
        Disco.Peer p = e.disco.peer(id);
        Engine.Target t = e.last.get(id), r = p != null ? p.target() : null;
        if (t == null) return r;
        t = t.copy();
        if (p != null) for (InetSocketAddress x : p.at()) if (!t.at.contains(x)) t.at.add(x);
        return t;
    }

    private Object send(Json.Obj a) throws Told {
        ArrayList<Source.Node> l = new ArrayList<Source.Node>();
        synchronized (basket) { for (Thing t : basket) l.add(t.node); }
        if (l.isEmpty()) throw new Told("nothing");
        Json.Arr to = a.arr("to"), ids = new Json.Arr();
        for (Object o : to) {
            Engine.Target t = target(String.valueOf(o));
            if (t == null) throw new Told("away");
            Send s = e.send(t, l, null);
            keep(s, l);
            ids.add(s.id);
        }
        if (!a.is("keep")) synchronized (basket) { basket.clear(); }
        e.env.changed();
        return ids;
    }

    private Object sendText(Json.Obj a) throws Told {
        String t = a.str("text");
        if (t.trim().isEmpty()) throw new Told("nothing");
        Json.Arr ids = new Json.Arr();
        for (Object o : a.arr("to")) {
            Engine.Target g = target(String.valueOf(o));
            if (g == null) throw new Told("away");
            ids.add(e.send(g, null, t).id);
        }
        return ids;
    }

    private Json.Obj ls(String path) throws Told {
        File d = new File(path);
        File[] l = d.listFiles();
        if (l == null) throw new Told("closed");
        final java.text.Collator c = java.text.Collator.getInstance();
        final Map<File, Boolean> isdir = new java.util.HashMap<File, Boolean>();
        for (File f : l) isdir.put(f, f.isDirectory());
        java.util.Arrays.sort(l, new java.util.Comparator<File>() { public int compare(File x, File y) {
            boolean a = isdir.get(x), b = isdir.get(y);
            return a != b ? a ? -1 : 1 : c.compare(x.getName(), y.getName());
        } });
        Json.Arr r = new Json.Arr();
        HashSet<String> have = keys();
        for (File f : l) {
            if (f.getName().startsWith(".")) continue;
            boolean dir = isdir.get(f);
            Json.Obj o = Json.obj().set("n", f.getName()).set("p", f.getPath()).set("d", dir).set("s", dir ? 0L : f.length()).set("t", f.lastModified()).set("k", dir ? "dir" : kind(f.getName()));
            if (have.contains("f:" + f.getPath())) o.set("on", true);
            r.add(o);
            if (r.size() >= 50000) break;
        }
        return Json.obj().set("path", d.getPath()).set("items", r);
    }

    // ---- meeting by code

    private Json.Arr addresses() {
        Json.Arr l = new Json.Arr();
        ArrayList<Env.Net> n = new ArrayList<Env.Net>(e.env.nets());
        Collections.sort(n, new java.util.Comparator<Env.Net>() { public int compare(Env.Net a, Env.Net b) { return Engine.rank(b.kind) - Engine.rank(a.kind); } });
        // The direct link first while it stands: whoever scans the code is on it.
        for (Env.Net x : n) if (x.kind.equals(Env.Net.DIRECT)) l.add(x.addr.getHostAddress() + ":" + e.port);
        for (Env.Net x : n) if (!x.kind.equals(Env.Net.DIRECT)) l.add(x.addr.getHostAddress() + ":" + e.port);
        return l;
    }

    private Json.Obj card() {
        Json.Arr at = addresses();
        // Kept short, so that the code stays coarse enough for any camera: who, a passing word, where, and the direct link if one stands.
        StringBuilder b = new StringBuilder("1.").append(b64(Keys.unhex(e.me))).append('.').append(e.token()).append('.');
        for (int i = 1; i < at.size() && i < 4; i++) b.append(i > 1 ? "," : "").append(at.get(i));
        Json.Obj sp = spot;
        if (sp != null && direct.equals("on")) b.append("~").append(b64(sp.str("ssid").getBytes(Keys.UTF8))).append('~').append(b64(sp.str("pass").getBytes(Keys.UTF8)));
        return Json.obj().set("qr", "http://" + (at.isEmpty() ? "owlshare.local" : at.get(0)) + "/#" + b).set("at", at);
    }

    private Object scan(String t) throws Exception {
        t = t.trim();
        if (t.startsWith("WIFI:")) {
            String s = field(t, "S"), p = field(t, "P");
            if (s.isEmpty()) throw new Told("code");
            return join("", s, p);
        }
        int h2 = t.indexOf("/#");
        if (h2 < 0) throw new Told("code");
        Engine.Target g = new Engine.Target();
        String ssid = "", pass = "";
        try {
            String[] net = t.substring(h2 + 2).split("~"), w = net[0].split("\\.", 4);
            if (!w[0].equals("1")) throw new Told("code");
            g.id = g.want = Keys.hex(java.util.Base64.getUrlDecoder().decode(w[1]));
            g.token = w[2];
            at(g, t.substring(t.indexOf("//") + 2, h2));
            for (String x : w[3].split(",")) if (!x.isEmpty()) at(g, x);
            if (net.length > 2) { ssid = unb64(net[1]); pass = unb64(net[2]); }
        } catch (RuntimeException x) { throw new Told("code"); }
        if (g.id.length() != 32) throw new Told("code");
        Link l = null;
        boolean near = false;
        for (InetSocketAddress x : g.at) for (Env.Net n : e.env.nets()) near |= n.holds(x.getAddress());
        try {
            say("meet");
            if (e.link(g.id) != null || near) l = e.connect(g);
            if (l == null && !ssid.isEmpty()) {
                say("join");
                if (!h.join(ssid, pass)) throw new Told("join");
                direct = "joined";
                l = patient(g);
            }
            if (l == null && !near && ssid.isEmpty()) l = e.connect(g);
        } finally { say(""); }
        if (l == null) throw new Told(near && ssid.isEmpty() ? "walls" : "reach");
        return l.peer;
    }

    private static String b64(byte[] b) { return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    private static String unb64(String s) { return new String(java.util.Base64.getUrlDecoder().decode(s), Keys.UTF8); }

    private void say(String b) { busy = b; e.env.changed(); }

    /** A network that has just come up may need a moment. */
    private Link patient(Engine.Target g) {
        for (int i = 0; i < 6; i++) { Link l = e.connect(g); if (l != null) return l; Engine.pause(700); }
        return null;
    }

    private static String field(String t, String k) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[:;]" + k + ":((?:\\\\.|[^;\\\\])*);").matcher(t);
        return m.find() ? m.group(1).replaceAll("\\\\(.)", "$1") : "";
    }

    private static void at(Engine.Target g, String s) {
        try { if (!s.matches("[0-9.:]+")) return; int c = s.lastIndexOf(':'); g.at.add(new InetSocketAddress(InetAddress.getByName(c < 0 ? s : s.substring(0, c)), c < 0 ? Engine.PORT : Integer.parseInt(s.substring(c + 1)))); }
        catch (IOException | RuntimeException ignored) { }
    }

    private Object dial(String s) throws Told {
        s = s.trim().replace("http://", "").replaceAll("/.*", "");
        if (!s.matches("\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?")) throw new Told("address");
        Engine.Target g = new Engine.Target();
        at(g, s);
        say("meet");
        try {
            Link l = g.at.isEmpty() ? null : e.connect(g);
            if (l == null) throw new Told("reach");
            return l.peer;
        } finally { say(""); }
    }

    /** A new code for a direct link: two letters name the network, the rest opens it. */
    public static String newCode() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(ABC.charAt(Keys.randomInt(ABC.length())));
        return b.toString();
    }

    /** A code that begins with L belongs to a laptop, whose network is an ordinary one and not a phone's direct link. */
    public static String ssid(String code) { return code.startsWith("L") ? "OWLSHARE-" + code.substring(0, 2) : "DIRECT-" + code.substring(0, 2) + "-OWLSHARE"; }
    public static String pass(String code) { return "OWL" + code.substring(2); }

    private void raise(final boolean quiet) {
        if (direct.equals("on") || direct.equals("start")) return;
        direct = "start";
        directWhy = "";
        auto = quiet;
        e.env.changed();
        Engine.go("raise", new Runnable() { public void run() {
            Json.Obj s = null;
            String why = "no";
            try { s = h.raise(quiet); } catch (Told x) { why = x.getMessage(); } catch (Exception x) { e.note("raise " + x); }
            if (!direct.equals("start")) { if (s != null) h.lower(); return; }
            spot = s;
            directWhy = s == null ? why : "";
            direct = s == null ? "fail" : "on";
            e.disco.hurry();
            e.env.changed();
        } });
    }

    private void lower() { direct = "off"; spot = null; auto = false; h.lower(); e.env.changed(); }

    /** The direct link of the moment was opened for speed, without the person asking. */
    public boolean quiet() { return auto; }
    /** A direct link stands, or is on its way. */
    public boolean linked() { return !direct.equals("off") && !direct.equals("fail"); }

    /** The device tells us that a link we stood on has gone. */
    public void fell() { if (direct.equals("on") || direct.equals("joined")) { direct = "off"; spot = null; e.env.changed(); } }

    private Object join(String code, String ssid, String pass) throws Exception {
        code = code.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "").replace('1', 'L').replace('I', 'L');
        if (ssid.isEmpty()) {
            if (code.length() != 10) throw new Told("code");
            ssid = ssid(code);
            pass = pass(code);
        }
        say("join");
        try {
            if (!h.join(ssid, pass)) throw new Told("join");
            direct = "joined";
            Engine.Target g = new Engine.Target();
            at(g, "192.168.49.1");
            for (Env.Net n : e.env.nets()) { byte[] b = n.addr.getAddress().clone(); b[3] = 1; InetSocketAddress x = new InetSocketAddress(InetAddress.getByAddress(b), Engine.PORT); if (!x.getAddress().equals(n.addr) && !g.at.contains(x)) g.at.add(x); }
            say("meet");
            Link l = patient(g);
            if (l == null) throw new Told("reach");
            return l.peer;
        } finally { say(""); }
    }

    // ---- browsers

    private Object web(Json.Obj a) throws Exception {
        ArrayList<Source.Node> l = new ArrayList<Source.Node>();
        synchronized (basket) { for (Thing t : basket) l.add(t.node); }
        String k = e.web.open(l, a.str("text"));
        Json.Arr at = addresses(), u = new Json.Arr();
        for (Object o : at) u.add("http://" + o + "/s/" + k + "/");
        return u;
    }

    // ---- a faster road under a transfer that has begun

    private final Map<String, Long> tried = new ConcurrentHashMap<String, Long>();

    private void lifting() {
        long since = 0, before = 0, at = 0, idle = 0;
        boolean judged = false;
        while (true) {
            Engine.pause(1000);
            if (!e.on) continue;
            Job big = null;
            boolean any = false;
            for (Job j : e.all()) {
                if (j.live() || j.state == Job.HELD) any = true;
                if (!j.out() && j.state == Job.RUN && j.m != null && (big == null || j.m.bytes > big.m.bytes)) big = j;
            }
            // Nobody needs the link that was opened for speed any more.
            if (auto && (direct.equals("on") || direct.equals("joined")) && !any) { if (++idle > 20) lower(); } else idle = 0;
            if (big == null) { since = 0; continue; }
            boolean wifi = false, dir = false;
            for (Job.Pipe p : big.pipes()) { wifi |= p.kind.equals(Env.Net.WIFI); dir |= p.kind.equals(Env.Net.DIRECT); }
            if (dir && auto && direct.equals("on")) {
                // Was it worth it? If the direct link turns out slower, go back.
                if (at == 0) at = System.currentTimeMillis();
                if (!judged && System.currentTimeMillis() - at > 7000) {
                    judged = true;
                    if (before > 0 && big.meter.speed() < before * 7 / 10) { Link l = e.link(big.peer); if (l != null) l.send(Json.obj().set("t", "sink")); lower(); }
                }
                continue;
            }
            at = 0;
            if (!wifi || !e.store.set.is("lift", true) || !direct.equals("off") || !"phone".equals(big.peerType) || !h.canLift()) { since = 0; continue; }
            if (since == 0) since = System.currentTimeMillis();
            if (System.currentTimeMillis() - since < 4000) continue;
            long sp = big.meter.speed(), rest = big.m.bytes - big.doneBytes;
            Long last = tried.get(big.peer);
            if (rest < 150L << 20 || sp <= 0 || rest / sp < 12 || last != null && System.currentTimeMillis() - last < 10 * 60000L) continue;
            tried.put(big.peer, System.currentTimeMillis());
            Link l = e.link(big.peer);
            if (l == null || l.info.num("lift") != 1) continue;
            before = sp;
            judged = false;
            auto = true;
            direct = "start";
            Json.Obj s = null;
            try { s = h.raise(true); } catch (Exception x) { e.note("lift " + x); }
            if (s == null) { direct = "off"; auto = false; continue; }
            spot = s;
            direct = "on";
            l.send(Json.obj().set("t", "lift").set("s", s.str("ssid")).set("w", s.str("pass")));
            e.env.changed();
        }
    }

    /** Words from the other device that concern the app and not the engine. */
    public void extra(Link l, final Json.Obj m) {
        if (m.str("t").equals("lift")) {
            boolean ours = false;
            for (Job j : e.all()) ours |= j.out() && j.live() && l.peer.equals(j.peer);
            if (!ours || !direct.equals("off") || !e.store.set.is("lift", true)) return;
            auto = true;
            direct = "start";
            Engine.go("follow", new Runnable() { public void run() {
                boolean ok = false;
                try { ok = h.join(m.str("s"), m.str("w")); } catch (Exception x) { e.note("follow " + x); }
                direct = ok ? "joined" : "off";
                e.env.changed();
            } });
        } else if (m.str("t").equals("sink")) lower();
    }
}
