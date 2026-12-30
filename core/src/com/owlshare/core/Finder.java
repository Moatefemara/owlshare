package com.owlshare.core;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicInteger;

/** Knows every file and folder that can be sent, and finds them by name, kind, size and time. The laptop has the same one in Go. */
public final class Finder {
    /** What the device adds: which places to look through, and lists it already has. */
    public interface Places {
        /** The tops of the storage that may be read now. */
        List<File> drives();
        /** A list the device keeps by itself, there at once while the real look goes on; or null. */
        void quick(File drive, Finder.Out out);
        /** Things that aren't files, such as installed apps. */
        void more(Finder.Out out);
        /** How long a film or a song plays, in milliseconds, or 0. */
        long plays(String path);
    }
    public interface Out { void put(String path, long size, long time, boolean dir); void thing(String key, String name, long size, long time, String kind); }

    static final class Dir { final String path, low; final boolean dull; Dir(String p, String l, boolean d) { path = p; low = l; dull = d; } }
    public static final class Item {
        final Dir dir; public final String name, kind; final String low, key; public final long size, time;
        Item(Dir d, String n, String k, String key, long s, long t) { dir = d; name = n; kind = k; this.key = key; size = s; time = t; String l = fold(n); low = l.equals(n) ? n : l; }
        public String key() { return key != null ? key : "f:" + path(); }
        String path() { return dir.path + "/" + name; }
    }
    private static final class Shelf {
        final String top;
        volatile List<Item> list = Collections.emptyList();
        volatile boolean done, busy, again; volatile long at;
        Shelf(String t) { top = t; }
    }

    private static final String APPS = "";
    private final Places places;
    private final Map<String, Shelf> shelves = new LinkedHashMap<String, Shelf>();
    private final AtomicInteger version = new AtomicInteger();

    public Finder(Places p) { places = p; }

    // ---- names as people type them

    /** The same letters whatever their dress: small letters, no marks, one alef, one yeh, one heh, Western digits. */
    public static String fold(String s) {
        boolean plain = true;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) >= 128) { plain = false; break; }
        if (plain) return s.toLowerCase(Locale.ROOT);
        s = Normalizer.normalize(s, Normalizer.Form.NFKD);
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.getType(c) == Character.NON_SPACING_MARK || c == 0x640 || c >= 0x200b && c <= 0x200f || c >= 0x202a && c <= 0x202e || c >= 0x2060 && c <= 0x2069 || c == 0xfeff) continue;
            if (c == 0x629 || c == 0x6c1 || c == 0x6be) c = 0x647;
            else if (c == 0x649 || c == 0x6cc) c = 0x64a;
            else if (c == 0x6a9) c = 0x643;
            else if (c == 0x671) c = 0x627;
            else if (c >= 0x660 && c <= 0x669) c = (char) ('0' + c - 0x660);
            else if (c >= 0x6f0 && c <= 0x6f9) c = (char) ('0' + c - 0x6f0);
            b.append(Character.toLowerCase(c));
        }
        return b.toString();
    }

    static String[] words(String q) {
        ArrayList<String> l = new ArrayList<String>();
        for (String x : fold(q).split("[\\s_\\-]+")) if (!x.isEmpty()) l.add(x);
        return l.toArray(new String[0]);
    }

    /** Names in the order a person expects: part 2 before part 10. */
    static int natural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (digit(x) && digit(y)) {
                while (i < a.length() && a.charAt(i) == '0') i++;
                while (j < b.length() && b.charAt(j) == '0') j++;
                int m = i, n = j;
                while (m < a.length() && digit(a.charAt(m))) m++;
                while (n < b.length() && digit(b.charAt(n))) n++;
                if (m - i != n - j) return m - i < n - j ? -1 : 1;
                for (; i < m; i++, j++) if (a.charAt(i) != b.charAt(j)) return a.charAt(i) < b.charAt(j) ? -1 : 1;
                continue;
            }
            if (x != y) return x < y ? -1 : 1;
            i++;
            j++;
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    // ---- looking through the storage

    /** Looks again, unless a look is under way or has only just ended. What was known stays until the new look is complete. */
    public void look() {
        List<File> l = places.drives();
        synchronized (shelves) {
            HashSet<String> now = new HashSet<String>();
            now.add(APPS);
            for (File f : l) now.add(f.getPath());
            if (shelves.keySet().retainAll(now)) version.incrementAndGet();
            for (String t : now) if (!shelves.containsKey(t)) shelves.put(t, new Shelf(t));
            for (final Shelf s : shelves.values()) {
                // What a look has passed already may have changed since.
                if (s.busy) { s.again = true; continue; }
                if (s.done && System.currentTimeMillis() - s.at < 2500) continue;
                s.busy = true;
                Engine.go("find", new Runnable() { public void run() {
                    do {
                        s.again = false;
                        try { if (s.top.equals(APPS)) more(s); else walk(s); }
                        catch (RuntimeException x) { /* what was found so far stays */ }
                        s.done = true;
                        s.at = System.currentTimeMillis();
                        version.incrementAndGet();
                    } while (s.again);
                    s.busy = false;
                } });
            }
        }
    }

    private void more(Shelf s) {
        final ArrayList<Item> l = new ArrayList<Item>();
        places.more(new Out() {
            public void put(String p, long size, long time, boolean dir) { }
            public void thing(String key, String name, long size, long time, String kind) { l.add(new Item(null, name, kind, key, size, time)); }
        });
        s.list = l;
    }

    private static Dir dir(String top, String path) {
        String in = path.length() > top.length() ? path.substring(top.length() + 1) : "", low = fold(in);
        return new Dir(path, low, (low + "/").startsWith("android/"));
    }

    private static boolean skip(String top, String at, String n) {
        return n.startsWith(".") || n.equals("node_modules") || (n.equals("data") || n.equals("obb")) && at.equals(top + "/Android");
    }

    private void walk(final Shelf s) {
        final boolean first = !s.done;
        // The screen comes first.
        Thread.currentThread().setPriority(Thread.NORM_PRIORITY - 2);
        final List<Item> all = Collections.synchronizedList(new ArrayList<Item>(4096));
        if (first) {
            final HashMap<String, Dir> dirs = new HashMap<String, Dir>();
            final ArrayList<Item> q = new ArrayList<Item>();
            places.quick(new File(s.top), new Out() {
                Dir of(String p) {
                    Dir d = dirs.get(p);
                    if (d != null || dirs.containsKey(p)) return d;
                    if (p.length() > s.top.length()) {
                        int i = p.lastIndexOf('/');
                        String up = p.substring(0, i), n = p.substring(i + 1);
                        d = of(up) == null || skip(s.top, up, n) ? null : dir(s.top, p);
                    } else d = p.equals(s.top) ? dir(s.top, p) : null;
                    dirs.put(p, d);
                    return d;
                }
                public void put(String p, long size, long time, boolean dir) {
                    int i = p.lastIndexOf('/');
                    if (i <= 0 || p.length() <= s.top.length()) return;
                    Dir d = of(p.substring(0, i));
                    String n = p.substring(i + 1);
                    if (d != null && !skip(s.top, d.path, n)) q.add(new Item(d, n, dir ? "dir" : App.kind(n), null, dir ? 0 : size, time));
                }
                public void thing(String key, String name, long size, long time, String kind) { }
            });
            s.list = q.isEmpty() ? all : q;
            version.incrementAndGet();
        }
        final LinkedBlockingDeque<String> todo = new LinkedBlockingDeque<String>();
        final AtomicInteger left = new AtomicInteger(1);
        todo.add(s.top);
        Runnable r = new Runnable() { public void run() {
            try {
                while (left.get() > 0) {
                    String p = todo.pollFirst(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (p == null) continue;
                    try { read(s.top, p, all, todo, left); } finally { left.decrementAndGet(); }
                }
            } catch (InterruptedException ignored) { }
        } };
        Thread t = Engine.go("find", r);
        r.run();
        try { t.join(); } catch (InterruptedException ignored) { }
        s.list = all;
    }

    private static void read(String top, String p, List<Item> all, LinkedBlockingDeque<String> todo, AtomicInteger left) {
        Dir d = dir(top, p);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(new File(p).toPath())) {
            for (Path x : ds) {
                String n = x.getFileName().toString();
                if (skip(top, p, n)) continue;
                try {
                    BasicFileAttributes a = Files.readAttributes(x, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!a.isDirectory() && !a.isRegularFile()) continue;
                    all.add(new Item(d, n, a.isDirectory() ? "dir" : App.kind(n), null, a.isDirectory() ? 0 : a.size(), a.lastModifiedTime().toMillis()));
                    if (a.isDirectory()) { left.incrementAndGet(); todo.addFirst(p + "/" + n); }
                } catch (IOException | RuntimeException ignored) { }
            }
        } catch (IOException | RuntimeException ignored) { }
    }

    // ---- finding

    private Item[] sorted;
    private String sortedBy = "";

    /** Everything known, in the asked order. Kept until something changes. */
    private synchronized Item[] order(final String by) {
        ArrayList<List<Item>> l = new ArrayList<List<Item>>();
        int v = version.get(), n = 0;
        synchronized (shelves) { for (Shelf s : shelves.values()) l.add(s.list); }
        for (List<Item> x : l) n += x.size();
        String k = by + v + " " + n;
        if (k.equals(sortedBy)) return sorted;
        ArrayList<Item> a = new ArrayList<Item>(n);
        for (List<Item> x : l) synchronized (x) { a.addAll(x); }
        Item[] r = a.toArray(new Item[0]);
        Arrays.sort(r, new Comparator<Item>() { public int compare(Item x, Item y) {
            int c = by.equals("name") ? natural(x.low, y.low) : by.equals("size") ? Long.compare(y.size, x.size) : 0;
            if (c == 0) c = Long.compare(y.time, x.time);
            return c != 0 ? c : natural(x.low, y.low);
        } });
        sortedBy = k;
        return sorted = r;
    }

    /** What programs leave behind: kept out of the latest files, and found by its name like any other. */
    private static final String LEAVINGS = " log tmp temp dat ini lock dwl dwl2 bak sv$ ac$ db etl pf part partial crdownload lnk ";
    private static boolean leaving(String n) { return LEAVINGS.contains(" " + n.substring(n.lastIndexOf('.') + 1) + " ") && n.indexOf('.') >= 0; }

    /** All that fits what was asked, best first. */
    List<Item> all(Json.Obj a) {
        String k = a.str("k"), in = a.str("in"), by = a.str("sort");
        String[] w = words(a.str("q"));
        long min = a.num("min"), max = a.num("max"), since = a.num("since"), till = a.num("till");
        boolean sized = min > 0 || max > 0;
        String whole = fold(a.str("q")).trim();
        ArrayList<Item> top = new ArrayList<Item>(), r = new ArrayList<Item>();
        for (Item x : order(by)) {
            boolean dir = x.kind.equals("dir"), app = x.dir == null;
            if (k.isEmpty()) { if (w.length == 0 && in.isEmpty() && (dir || app || x.kind.equals("file") && (x.dir.dull || leaving(x.low)))) continue; }
            else if (!x.kind.equals(k)) continue;
            if (sized && (dir || x.size < min || max > 0 && x.size >= max)) continue;
            if (x.time < since || till > 0 && x.time >= till) continue;
            if (!in.isEmpty() && (app || !x.dir.path.equals(in) && !x.dir.path.startsWith(in + "/"))) continue;
            if (w.length > 0) {
                int hit = 0;
                boolean ok = true;
                for (String s : w) if (x.low.contains(s)) hit++; else if (app || !x.dir.low.contains(s)) { ok = false; break; }
                if (!ok || hit == 0) continue;
                if (exact(x.low, whole)) { top.add(x); continue; }
            }
            r.add(x);
        }
        if (top.isEmpty()) return r;
        top.addAll(r);
        return top;
    }
    /** The very name that was typed, with or without its ending. */
    private static boolean exact(String n, String q) { return n.startsWith(q) && (n.length() == q.length() || n.charAt(q.length()) == '.' && n.lastIndexOf('.') == q.length()); }

    /** Answers the search screen. have holds the keys that are chosen already. */
    public Json.Obj find(Json.Obj a, Set<String> have) {
        if (a.is("fresh")) look();
        // Asked before the search: an answer that says the look is over holds all that it found.
        boolean busy = false, known = true;
        long seen = 0;
        synchronized (shelves) { for (Shelf s : shelves.values()) { busy |= s.busy; known &= s.done; seen += s.list.size(); } }
        long v = version.get();
        List<Item> l = all(a);
        Json.Arr r = new Json.Arr();
        int from = (int) a.num("from"), n = (int) a.num("n", 90);
        for (int i = from; i < Math.min(l.size(), (long) from + n); i++) {
            Item x = l.get(i);
            Json.Obj o = Json.obj().set("key", x.key()).set("name", x.name).set("size", x.size).set("time", x.time).set("kind", x.kind);
            if (x.dir != null) o.set("at", x.dir.path);
            long d = x.dir != null && (x.kind.equals("vid") || x.kind.equals("snd")) ? places.plays(x.path()) : 0;
            if (d > 0) o.set("dur", d);
            if (have.contains(x.key())) o.set("on", true);
            r.add(o);
        }
        return Json.obj().set("items", r).set("total", (long) l.size()).set("v", v).set("busy", busy).set("known", known).set("seen", seen);
    }
}
