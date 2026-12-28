import com.owlshare.core.*;
import java.io.File;
import java.util.*;

/** recv DIR NAME [-auto] | send DIR NAME PEERNAME PATH... : one engine as a process, driven by the tests. */
public class Cli {
    public static void main(String[] a) throws Exception {
        Engine.LOUD = System.getenv("LOUD") != null;
        if (System.getenv("PIPES") != null) Engine.PIPES = Integer.parseInt(System.getenv("PIPES"));
        JvmEnv env = new JvmEnv(a[1], a[2], "phone");
        if (System.getenv("LIMIT") != null) env.limit = Long.parseLong(System.getenv("LIMIT"));
        Engine e = new Engine(env);
        e.start();
        final Engine en = e;
        Thread cmd = new Thread(new Runnable() { public void run() { try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            for (String l; (l = r.readLine()) != null; ) if (l.endsWith("wait")) en.waiting(l.equals("wait")); else for (Job j : en.all()) {
                if (l.equals("pause")) en.pause(j.id, true); else if (l.equals("go")) en.pause(j.id, false); else if (l.equals("cancel")) en.cancel(j.id); else if (l.equals("again")) en.again(j.id); else if (l.startsWith("trust")) en.store.trust(j.peer, true);
            }
        } catch (Exception x) { } } });
        cmd.setDaemon(true);
        cmd.start();
        if (a[0].equals("recv")) {
            String mode = a.length > 3 ? a[3] : "yes";
            Set<String> told = new HashSet<String>();
            while (true) {
                Thread.sleep(50);
                for (Job j : e.all()) {
                    if (!j.out() && j.state == Job.ASK && ((Json.Obj) st(j)).is("listed")) {
                        String pr = ((Json.Obj) st(j)).str("problem");
                        if (!pr.isEmpty() && told.add(j.id + pr)) System.out.println("PROBLEM " + pr);
                        if (mode.equals("yes")) e.yes(j.id); else if (mode.equals("no")) e.no(j.id);
                    }
                    String s = j.state + " " + j.why;
                    if (told.add(j.id + s)) System.out.println(j.id.substring(0, 6) + " " + s + " " + j.doneBytes + (j.state == Job.DONE ? " " + st(j) : ""));
                }
            }
        }
        if (a[0].equals("watch")) {
            // Says each time the other one comes into sight or drops out of it.
            boolean was = false;
            long end = 60000;
            for (long t0 = System.currentTimeMillis(); System.currentTimeMillis() - t0 < end; Thread.sleep(100)) {
                boolean now = false;
                for (Disco.Peer p : e.disco.peers.values()) now |= p.name.equals(a[3]);
                if (now != was) System.out.println((now ? "SEEN " : "GONE ") + (System.currentTimeMillis() - t0));
                if (now != was) end = now ? 60000 : System.currentTimeMillis() - t0 + 3000;
                was = now;
            }
            System.out.println("END");
            System.exit(0);
        }
        List<Source.Node> what = new ArrayList<Source.Node>();
        for (int i = 4; i < a.length; i++) what.add(new Source.FileNode(new File(a[i])));
        Engine.Target t = null;
        if (a[3].contains(".")) { t = new Engine.Target(); t.at.add(new java.net.InetSocketAddress(a[3].split(":")[0], a[3].contains(":") ? Integer.parseInt(a[3].split(":")[1]) : 47800)); }
        long end = System.currentTimeMillis() + 20000;
        while (t == null && System.currentTimeMillis() < end) {
            for (Disco.Peer p : e.disco.peers.values()) if (p.name.equals(a[3])) t = p.target();
            Thread.sleep(50);
        }
        if (t == null) { System.out.println("NOPEER"); System.exit(3); }
        Send s = e.send(t, what, null);
        String was = "";
        long t0 = 0;
        while (true) {
            Thread.sleep(20);
            String n = s.state + " " + s.why;
            if (!n.equals(was)) { System.out.println(System.currentTimeMillis() % 1000000 + " " + n + " " + s.doneBytes + " sas=" + s.sas); was = n; }
            if (s.state == Job.RUN && t0 == 0) t0 = System.nanoTime();
            if (s.state == Job.DONE) {
                double d = (System.nanoTime() - t0) / 1e9;
                Json.Obj o = (Json.Obj) st(s);
                System.out.printf("OK %d bytes %d files in %.2fs = %.1f MB/s failed=%s%n", s.doneBytes, o.num("files"), d, s.doneBytes / d / 1e6, o.arr("failed"));
                System.exit(0);
            }
            if (s.state == Job.FAIL || s.state == Job.NO || s.state == Job.STOP) System.exit(2);
        }
    }
    static Object st(Job j) throws Exception { java.lang.reflect.Method m = Job.class.getDeclaredMethod("json"); m.setAccessible(true); java.lang.reflect.Method x = null; try { x = j.getClass().getDeclaredMethod("json"); x.setAccessible(true); } catch (NoSuchMethodException e) { } return (x == null ? m : x).invoke(j); }
}
