package com.owlshare.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Settings, known devices and the record of past transfers. */
public final class Store {
    private final File dir;
    public Json.Obj set, known;
    public Json.Arr past;

    public Store(File dir) {
        this.dir = dir;
        dir.mkdirs();
        set = obj("settings.json");
        known = obj("known.json");
        Object p = null;
        try { p = Json.parse(read(new File(dir, "past.json"))); } catch (Exception ignored) { }
        past = p instanceof Json.Arr ? (Json.Arr) p : new Json.Arr();
    }

    /** The space left where this folder is or would be. */
    public static long room(File d) {
        for (File f = d; f != null; f = f.getParentFile()) { long n = f.getUsableSpace(); if (n > 0 || f.canWrite()) return n; }
        return 0;
    }

    public static String read(File f) throws IOException { return new String(bytes(f), Keys.UTF8); }

    public static byte[] bytes(File f) throws IOException {
        FileInputStream i = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream((int) Math.min(1 << 28, f.length()) + 16);
            byte[] t = new byte[65536];
            for (int k; (k = i.read(t)) > 0; ) o.write(t, 0, k);
            return o.toByteArray();
        } finally { i.close(); }
    }

    /** Writes beside the file and then swaps, so a crash never leaves half a file. */
    public static void write(File f, byte[] b) {
        File t = new File(f.getPath() + ".new");
        try {
            FileOutputStream o = new FileOutputStream(t);
            try { o.write(b); } finally { o.close(); }
            if (!t.renameTo(f)) { f.delete(); t.renameTo(f); }
        } catch (IOException ignored) { t.delete(); }
    }

    private Json.Obj obj(String n) {
        try { return Json.parseObj(read(new File(dir, n))); } catch (Exception e) { return new Json.Obj(); }
    }

    public synchronized void put(String k, Object v) {
        set.put(k, v);
        write(new File(dir, "settings.json"), set.toString().getBytes(Keys.UTF8));
    }

    public synchronized void meet(String id, String name, String type) {
        Json.Obj o = known.obj(id);
        o.set("n", name).set("t", type).set("ts", System.currentTimeMillis());
        known.put(id, o);
        saveKnown();
    }

    public synchronized boolean trusted(String id) { return known.obj(id).is("ok"); }

    public synchronized void trust(String id, boolean on) {
        Json.Obj o = known.obj(id);
        o.put("ok", on);
        known.put(id, o);
        saveKnown();
    }

    public synchronized void forget(String id) { known.remove(id); saveKnown(); }

    private void saveKnown() { write(new File(dir, "known.json"), known.toString().getBytes(Keys.UTF8)); }

    public synchronized void log(Json.Obj o) {
        String id = o.str("id");
        for (int i = 0; i < past.size(); i++) if (past.obj(i).str("id").equals(id)) { past.remove(i); break; }
        past.add(0, o);
        while (past.size() > 200) past.remove(past.size() - 1);
        savePast();
    }

    public synchronized void unlog(String id) {
        if (id == null) past.clear();
        else for (int i = 0; i < past.size(); i++) if (past.obj(i).str("id").equals(id)) { past.remove(i); break; }
        savePast();
    }

    public synchronized Json.Arr pastCopy() { Json.Arr a = new Json.Arr(); a.addAll(past); return a; }

    private void savePast() { write(new File(dir, "past.json"), past.toString().getBytes(Keys.UTF8)); }
}
