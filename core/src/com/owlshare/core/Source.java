package com.owlshare.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** The chosen things to send. Walks folders into a Manifest and opens files for reading. */
public final class Source {
    /** Something that can be sent: a file or folder, wherever it lives. */
    public interface Node {
        String name();
        boolean dir();
        /** Size in bytes, or -1 if it isn't known. */
        long size();
        long time();
        /** What is inside a folder, or null if it can't be read. */
        List<Node> kids();
        FileChannel open() throws IOException;
        /** How to find it again after a restart, or null. */
        String key();
    }

    public static final class FileNode implements Node {
        public final File f;
        public final String as;
        public FileNode(File f) { this(f, null); }
        public FileNode(File f, String as) { this.f = f; this.as = as; }
        public String name() { return as != null ? as : f.getName().isEmpty() ? "Disk" : f.getName(); }
        public boolean dir() { return f.isDirectory(); }
        public long size() { return f.length(); }
        public long time() { return f.lastModified(); }
        public FileChannel open() throws IOException { return new FileInputStream(f).getChannel(); }
        public String key() { return as == null ? "f:" + f.getPath() : "n:" + as + "\n" + f.getPath(); }
        public List<Node> kids() {
            File[] l = f.listFiles();
            if (l == null) return null;
            ArrayList<Node> r = new ArrayList<Node>(l.length);
            for (File x : l) r.add(new FileNode(x));
            return r;
        }
    }

    public interface Tick { boolean go(Manifest m); }

    public final List<Node> roots;
    public final Manifest m = new Manifest();
    private final ArrayList<Object> ref = new ArrayList<Object>();
    /** Things that couldn't be read, by path. */
    public final ArrayList<String> skipped = new ArrayList<String>();

    public Source(List<Node> roots) { this.roots = new ArrayList<Node>(roots); }

    private static boolean loop(Node x) {
        // A link to a folder could lead back to where it stands, so it is left out.
        if (!(x instanceof FileNode)) return false;
        return Files.isSymbolicLink(((FileNode) x).f.toPath());
    }

    /** Lists everything. A folder's own entries stand together, which the receiving side counts on. */
    public void scan(Tick tick) throws IOException {
        java.util.HashSet<String> used = new java.util.HashSet<String>();
        ArrayList<Integer> open = new ArrayList<Integer>();
        ArrayList<Node> on = new ArrayList<Node>();
        for (Node r : roots) add(0, r, used, open, on);
        for (int k = 0; k < open.size(); k++) {
            Node d = on.get(k);
            on.set(k, null);
            int at = open.get(k);
            List<Node> l = d.kids();
            if (l == null) { skipped.add(m.path(at, '/')); continue; }
            for (Node x : l) add(at + 1, x, null, open, on);
            if (tick != null && !tick.go(m)) throw new IOException("stopped");
        }
        m.plan();
    }

    private void add(int par, Node x, java.util.HashSet<String> used, ArrayList<Integer> open, ArrayList<Node> on) {
        boolean d = x.dir();
        String nm = x.name();
        if (used != null) {
            String b = nm;
            for (int k = 2; !used.add(nm.toLowerCase(java.util.Locale.ROOT)); k++) nm = Manifest.numbered(b, k, d);
        }
        if (d && par != 0 && loop(x)) { skipped.add(m.path(par - 1, '/') + "/" + nm); return; }
        long s = d ? Manifest.DIR : x.size();
        if (!d) {
            if (x instanceof FileNode && (!((FileNode) x).f.canRead() || !((FileNode) x).f.isFile())) s = -1;
            if (s < 0) { skipped.add((par == 0 ? "" : m.path(par - 1, '/') + "/") + nm); return; }
        }
        int i = m.add(par, nm, s, x.time());
        // Plain files are found again through their folder, so a huge tree costs no extra memory here.
        while (ref.size() < i) ref.add(null);
        ref.add(par == 0 || !(x instanceof FileNode) ? x : null);
        if (d) { open.add(i); on.add(x); }
    }

    public Node node(int i) {
        Object r = i < ref.size() ? ref.get(i) : null;
        if (r != null) return (Node) r;
        StringBuilder rel = new StringBuilder(m.name[i]);
        int p = m.parent[i];
        while (true) {
            Object q = ref.get(p - 1);
            if (q instanceof FileNode) return new FileNode(new File(((FileNode) q).f, rel.toString()));
            rel.insert(0, '/').insert(0, m.name[p - 1]);
            p = m.parent[p - 1];
        }
    }

    public FileChannel open(int i) throws IOException { return node(i).open(); }
}
