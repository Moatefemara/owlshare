package com.owlshare.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** What is being sent: every folder and file, in order, held in flat arrays so that a million files still fit. */
public final class Manifest {
    /** Work is cut into units of this size. Small files travel together, large ones in pieces. */
    public static final int UNIT = 4 * 1024 * 1024;
    public static final int SMALL = 1024 * 1024;
    public static final int BUNDLE = 512;

    public int n;
    public String[] name = new String[64];
    public int[] parent = new int[64];
    public long[] size = new long[64];
    public long[] time = new long[64];
    public int files, dirs;
    public long bytes;

    public static final int DIR = -1;

    /** Adds an entry. parent is 0 for the top, or the parent's index + 1. size is DIR for a folder. */
    public int add(int par, String nm, long sz, long mt) {
        if (n == name.length) {
            int c = n * 2;
            name = Arrays.copyOf(name, c);
            parent = Arrays.copyOf(parent, c);
            size = Arrays.copyOf(size, c);
            time = Arrays.copyOf(time, c);
        }
        name[n] = nm;
        parent[n] = par;
        size[n] = sz;
        time[n] = mt < 0 ? 0 : mt;
        if (sz == DIR) dirs++;
        else { files++; bytes += sz; }
        return n++;
    }

    public boolean dir(int i) { return size[i] == DIR; }

    public String path(int i, char sep) {
        if (parent[i] == 0) return name[i];
        StringBuilder b = new StringBuilder(name[i]);
        for (int p = parent[i]; p != 0; p = parent[p - 1]) b.insert(0, sep).insert(0, name[p - 1]);
        return b.toString();
    }

    public int top(int i) {
        while (parent[i] != 0) i = parent[i] - 1;
        return i;
    }

    // ---- on the wire

    private static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7fL) != 0) { o.write((int) (v & 0x7f) | 0x80); v >>>= 7; }
        o.write((int) v);
    }

    public byte[] pack() {
        ByteArrayOutputStream o = new ByteArrayOutputStream(n * 24 + 16);
        varint(o, n);
        for (int i = 0; i < n; i++) {
            boolean d = dir(i);
            o.write(d ? 1 : 0);
            varint(o, parent[i]);
            byte[] b = name[i].getBytes(Keys.UTF8);
            varint(o, b.length);
            o.write(b, 0, b.length);
            if (!d) varint(o, size[i]);
            varint(o, time[i]);
        }
        return o.toByteArray();
    }

    public static Manifest unpack(byte[] b) throws IOException {
        int[] at = {0};
        long cnt = varint(b, at);
        Manifest m = new Manifest();
        for (long k = 0; k < cnt; k++) {
            if (at[0] >= b.length) throw new EOFException();
            int t = b[at[0]++];
            if (t != 0 && t != 1) throw new IOException("bad list");
            long par = varint(b, at);
            if (par > m.n || par < 0 || (par > 0 && !m.dir((int) par - 1))) throw new IOException("bad list");
            long len = varint(b, at);
            if (len < 0 || len > 4096 || at[0] + len > b.length) throw new IOException("bad list");
            String nm = new String(b, at[0], (int) len, Keys.UTF8);
            at[0] += (int) len;
            long sz = t == 1 ? DIR : varint(b, at);
            if (t == 0 && sz < 0) throw new IOException("bad list");
            m.add((int) par, nm, sz, varint(b, at));
        }
        if (at[0] != b.length || m.bytes < 0) throw new IOException("bad list");
        return m;
    }

    private static long varint(byte[] b, int[] at) throws IOException {
        long v = 0;
        for (int s = 0; s < 64; s += 7) {
            if (at[0] >= b.length) throw new EOFException();
            byte x = b[at[0]++];
            v |= (long) (x & 0x7f) << s;
            if (x >= 0) return v;
        }
        throw new IOException("bad number");
    }

    public static byte[] squeeze(byte[] b) {
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        d.setInput(b);
        d.finish();
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length / 3 + 64);
        byte[] t = new byte[65536];
        while (!d.finished()) o.write(t, 0, d.deflate(t));
        d.end();
        return o.toByteArray();
    }

    public static byte[] unsqueeze(byte[] b, long max) throws IOException {
        Inflater f = new Inflater();
        f.setInput(b);
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length * 3 + 64);
        byte[] t = new byte[65536];
        try {
            while (!f.finished()) {
                int k = f.inflate(t);
                if (k == 0 && (f.needsInput() || f.needsDictionary())) throw new EOFException();
                o.write(t, 0, k);
                if (o.size() > max) throw new IOException("list too long");
            }
        } catch (DataFormatException e) { throw new IOException("bad list", e); }
        finally { f.end(); }
        return o.toByteArray();
    }

    // ---- units: both sides work these out alike from the same list

    public int units;
    public int[] uFile = new int[64], uEnd = new int[64];
    public long[] uOff = new long[64];
    public int[] uLen = new int[64];

    private void unit(int f, int end, long off, int len) {
        if (units == uFile.length) {
            int c = units * 2;
            uFile = Arrays.copyOf(uFile, c);
            uEnd = Arrays.copyOf(uEnd, c);
            uOff = Arrays.copyOf(uOff, c);
            uLen = Arrays.copyOf(uLen, c);
        }
        uFile[units] = f;
        uEnd[units] = end;
        uOff[units] = off;
        uLen[units++] = len;
    }

    /** A unit is a bundle of whole small files (entries uFile..uEnd-1), or one piece of a large file (uEnd = uFile + 1). */
    public void plan() {
        units = 0;
        int from = -1, cnt = 0, sum = 0;
        for (int i = 0; i < n; i++) {
            long s = size[i];
            if (s <= 0) continue;
            if (s >= SMALL) {
                if (from >= 0) { unit(from, i, 0, sum); from = -1; cnt = 0; sum = 0; }
                for (long o = 0; o < s; o += UNIT) unit(i, i + 1, o, (int) Math.min(UNIT, s - o));
                continue;
            }
            if (from >= 0 && (cnt == BUNDLE || sum + s > UNIT)) { unit(from, i, 0, sum); from = -1; cnt = 0; sum = 0; }
            if (from < 0) from = i;
            cnt++;
            sum += (int) s;
        }
        if (from >= 0) unit(from, n, 0, sum);
    }

    public boolean big(int i) { return size[i] >= SMALL; }

    // ---- names that are safe to write here

    private static final String[] DEVICES = {"con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"};

    public static String safe(String s, int maxBytes) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 32 || c == 127 || "<>:\"/\\|?*".indexOf(c) >= 0) b.append('_');
            else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) b.append(c).append(s.charAt(++i));
                else b.append('_');
            } else b.append(c);
        }
        int e = b.length();
        while (e > 0 && (b.charAt(e - 1) == '.' || b.charAt(e - 1) == ' ')) b.setCharAt(--e, '_');
        String r = b.toString();
        if (r.isEmpty()) return "_";
        int dot = r.indexOf('.');
        String stem = (dot < 0 ? r : r.substring(0, dot)).trim().toLowerCase(java.util.Locale.ROOT);
        for (String d : DEVICES) if (d.equals(stem)) { r = "_" + r; break; }
        // The folder where unfinished work waits is nobody else's.
        if (r.toLowerCase(java.util.Locale.ROOT).startsWith(Recv.PART)) r = "_" + r;
        return cut(r, maxBytes);
    }

    static String cut(String r, int maxBytes) {
        if (r.getBytes(Keys.UTF8).length <= maxBytes) return r;
        int dot = r.lastIndexOf('.');
        String ext = dot > 0 && r.length() - dot <= 12 ? r.substring(dot) : "";
        String stem = r.substring(0, r.length() - ext.length());
        int room = maxBytes - ext.getBytes(Keys.UTF8).length;
        int k = stem.length();
        while (k > 0 && stem.substring(0, k).getBytes(Keys.UTF8).length > room) k--;
        if (k > 0 && Character.isHighSurrogate(stem.charAt(k - 1))) k--;
        return stem.substring(0, k) + ext;
    }

    /** "name (2).ext" */
    public static String numbered(String nm, int k, boolean dir) {
        int dot = dir ? -1 : nm.lastIndexOf('.');
        String ext = dot > 0 ? nm.substring(dot) : "", stem = dot > 0 ? nm.substring(0, dot) : nm;
        return cut(stem, 244 - ext.getBytes(Keys.UTF8).length) + " (" + k + ")" + ext;
    }

    /** Makes every name safe and, inside one folder, different from the others even where capitals don't count. */
    public void settle() throws IOException {
        HashSet<String> seen = new HashSet<String>();
        HashSet<Integer> closed = new HashSet<Integer>();
        int cur = -1;
        for (int i = 0; i < n; i++) {
            if (parent[i] != cur) {
                if (!closed.add(parent[i])) throw new IOException("bad list");
                cur = parent[i];
                seen.clear();
            }
            String nm = safe(name[i], 240), t = nm;
            for (int k = 2; !seen.add(t.toLowerCase(java.util.Locale.ROOT)); k++) t = numbered(nm, k, dir(i));
            name[i] = t;
        }
    }
}
