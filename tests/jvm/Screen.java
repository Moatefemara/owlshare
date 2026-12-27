import com.owlshare.core.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/** Screen DIR NAME UI [APK] : the phone's shared parts and its real screens on a plain JVM, with a pretend gallery. Address on port 8088 of the loopback. */
public class Screen {
    static final Set<OutputStream> ears = ConcurrentHashMap.newKeySet();
    static volatile boolean dirty = true;
    static String files = "yes";
    public static void main(String[] a) throws Exception {
        Engine.LOUD = System.getenv("LOUD") != null;
        final String dir = a[0], ui = a[2];
        final App[] app = new App[1];
        JvmEnv env = new JvmEnv(dir, a[1], "phone") {
            public void changed() { dirty = true; }
            public void extra(Link l, Json.Obj m) { app[0].extra(l, m); }
        };
        Engine e = new Engine(env);
        final File pics = new File(dir, "phone");
        final String flag = dir + "/p2p";
        App.Host h = new App.Host() {
            public Object call(String w, Json.Obj q) throws Exception {
                if (w.equals("gallery")) {
                    Json.Arr r = new Json.Arr(); List<File> l = new ArrayList<File>(); walk(pics, l);
                    for (File f : l) { String k = App_kind(f.getName()); if (k.equals(q.str("k"))) r.add(Json.obj().set("key", "f:" + f.getPath()).set("name", f.getName()).set("size", f.length()).set("dur", k.equals("vid") ? 83000L : 0L)); }
                    int from = (int) q.num("from"), n = (int) q.num("n"); Json.Arr o = new Json.Arr(); for (int i = from; i < Math.min(r.size(), from + n); i++) o.add(r.get(i)); return o;
                }
                if (w.equals("perm")) { if (q.str("k").equals("files")) files = "yes"; dirty = true; return true; }
                if (w.equals("copy") || w.equals("open") || w.equals("share-out") || w.equals("tether") || w.equals("install") || w.equals("share-app")) { System.out.println("HOST " + w + " " + q); return null; }
                if (w.equals("paste")) return "https://owlemar.example/drawing";
                if (w.equals("test-files")) { files = q.str("v"); dirty = true; return null; }
                if (w.equals("save-to")) return null;
                throw new App.Told("error");
            }
            public void state(Json.Obj s) {
                s.obj("me").set("ver", "1.0");
                s.set("can", Json.obj().set("direct", true).set("camera", true).set("apps", true).set("tether", true).set("install", true).set("shareOut", true).set("copy", true).set("paste", true).set("lift", true).set("shareApp", true));
                s.set("perm", Json.obj().set("files", files).set("near", "yes"));
                s.set("roots", Json.arr().put(Json.obj().set("n", "التخزين الداخلي").set("p", pics.getPath()).set("k", "phone").set("free", 84000000000L)).put(Json.obj().set("n", "كارت الذاكرة").set("p", dir + "/sd").set("k", "file").set("free", 21000000000L)));
            }
            public Source.Node node(String k) { return null; }
            // A pretend direct link: a second road that the test brings up when these files appear.
            public Json.Obj raise(boolean auto) throws Exception { new File(flag).createNewFile(); String c = App.newCode(); for (int i = 0; i < 60 && !up(); i++) Thread.sleep(100); return up() ? Json.obj().set("ssid", App.ssid(c)).set("pass", App.pass(c)).set("ip", "10.9.2.2").set("code", c) : null; }
            public boolean join(String s, String p) throws Exception { new File(flag).createNewFile(); for (int i = 0; i < 60 && !up(); i++) Thread.sleep(100); return up(); }
            public void lower() { new File(flag).delete(); }
            boolean up() { for (Env.Net n : env.nets()) if (n.kind.equals("direct")) return true; return false; }
            public boolean canLift() { return System.getenv("LIFT") != null; }
        };
        app[0] = new App(e, h);
        e.web.shelf = new Web.Shelf() {
            public byte[] page(String n) throws IOException { return Files.readAllBytes(new File(ui, n).toPath()); }
            public File app() { return a.length > 3 ? new File(a[3]) : null; }
            public InputStream pc() { return new ByteArrayInputStream(new byte[1234]); }
            public long pcSize() { return 1234; }
        };
        e.start();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 8088), 50);
        s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/", x -> {
            String p = x.getRequestURI().getPath();
            if (p.startsWith("/api/")) {
                String r = app[0].call(p.substring(5), new String(x.getRequestBody().readAllBytes(), "UTF-8"));
                byte[] b = r.getBytes("UTF-8"); x.getResponseHeaders().set("Content-Type", "application/json"); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close();
            } else if (p.equals("/events")) { x.getResponseHeaders().set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0); ears.add(x.getResponseBody()); dirty = true; }
            else if (p.equals("/thumb")) { String q = URLDecoder.decode(x.getRequestURI().getRawQuery().replaceAll(".*k=", ""), "UTF-8"); File f = new File(q.substring(2)); boolean ok = f.exists() && f.getName().endsWith(".jpg"); x.sendResponseHeaders(ok ? 200 : 404, ok ? f.length() : -1); if (ok) Files.copy(f.toPath(), x.getResponseBody()); x.close(); }
            else { File f = new File(ui, p.equals("/") ? "index.html" : p.substring(1)); if (!f.isFile()) { x.sendResponseHeaders(404, -1); x.close(); return; }
                x.getResponseHeaders().set("Content-Type", p.endsWith(".css") ? "text/css" : p.endsWith(".js") ? "text/javascript" : p.endsWith(".svg") ? "image/svg+xml" : p.endsWith(".png") ? "image/png" : p.endsWith(".woff2") ? "font/woff2" : "text/html; charset=utf-8");
                x.sendResponseHeaders(200, f.length()); Files.copy(f.toPath(), x.getResponseBody()); x.close(); }
        });
        s.start();
        System.out.println("READY");
        while (true) {
            Thread.sleep(120);
            if (!dirty || ears.isEmpty()) continue;
            dirty = false;
            byte[] b = ("data: " + app[0].state() + "\n\n").getBytes("UTF-8");
            for (OutputStream o : ears) try { o.write(b); o.flush(); } catch (IOException x) { ears.remove(o); }
        }
    }
    static void walk(File d, List<File> l) { File[] k = d.listFiles(); if (k == null) return; Arrays.sort(k); for (File f : k) if (f.isDirectory()) walk(f, l); else l.add(f); }
    static String App_kind(String n) { return n.matches(".*\\.(jpg|png)") ? "pic" : n.endsWith(".mp4") ? "vid" : n.endsWith(".mp3") ? "snd" : n.endsWith(".apk") ? "app" : "doc"; }
}
