package com.owlshare.core;

import java.util.ArrayList;
import java.util.List;

/** One transfer, in either direction. */
public abstract class Job {
    public static final String SCAN = "scan", ASK = "ask", RUN = "run", PAUSE = "pause", LOST = "lost", HELD = "held", END = "end",
            DONE = "done", FAIL = "fail", STOP = "stop", NO = "no";

    public final Engine e;
    public final String id;
    public volatile String peer, peerName = "", peerType = "";
    public volatile String state;
    /** Why it is held, failed or refused. */
    public volatile String why = "";
    public volatile Manifest m;
    public volatile String title = "";
    public volatile String text;
    public volatile String sas = "";
    public volatile boolean verified;
    /** What there is to tell once the list itself is let go. */
    volatile Json.Obj last;
    public final Meter meter = new Meter();
    public volatile long began, ended;
    public volatile long doneBytes;
    public final List<Pipe> pipes = new ArrayList<Pipe>();
    public final Json.Arr failed = new Json.Arr();
    volatile long lostAt;

    Job(Engine e, String id) { this.e = e; this.id = id; }

    /** One data connection of this job. */
    final class Pipe {
        final Sec sec;
        final String kind, local, remote;
        final Meter meter = new Meter();
        volatile boolean dead;
        long lastSum, lastAt;
        Pipe(Sec sec, String kind) {
            this.sec = sec;
            this.kind = kind;
            local = sec.ch.socket().getLocalAddress().getHostAddress();
            remote = sec.ch.socket().getInetAddress().getHostAddress();
        }
        void close() { dead = true; sec.close(); }
    }

    public abstract boolean out();
    abstract void run(Pipe p);

    public boolean live() { return state == RUN || state == PAUSE || state == LOST || state == ASK || state == SCAN || state == END; }
    boolean moving() { return state == RUN || state == LOST; }

    void state(String s) {
        state = s;
        if (s == DONE || s == FAIL || s == STOP || s == NO) {
            if (ended == 0) ended = System.currentTimeMillis();
            closePipes();
            e.finished(this);
        }
        e.env.changed();
    }

    boolean attach(Pipe p) {
        synchronized (pipes) {
            if (!moving() && state != PAUSE) return false;
            pipes.add(p);
        }
        return true;
    }

    void detach(Pipe p) { p.close(); synchronized (pipes) { pipes.remove(p); } }

    List<Pipe> pipes() { synchronized (pipes) { return new ArrayList<Pipe>(pipes); } }

    void closePipes() { for (Pipe p : pipes()) p.close(); }

    public Json.Obj json() {
        Json.Obj o = Json.obj().set("id", id).set("out", out()).set("peer", peer).set("pn", peerName).set("pt", peerType).set("state", state)
                .set("why", why).set("title", title).set("done", doneBytes).set("sas", sas).set("ver", verified).set("began", began).set("ended", ended)
                .set("speed", state == RUN ? meter.speed() : 0L).set("peak", meter.peak);
        Manifest x = m;
        if (x != null) o.set("files", x.files).set("dirs", x.dirs).set("bytes", x.bytes).set("n", x.n);
        else if (last != null) for (String k : new String[]{"files", "dirs", "bytes", "n", "roots"}) if (last.get(k) != null) o.set(k, last.get(k));
        if (text != null) o.set("text", text);
        synchronized (failed) { if (!failed.isEmpty()) { Json.Arr a = new Json.Arr(); a.addAll(failed.subList(0, Math.min(200, failed.size()))); o.set("failed", a).set("nfail", failed.size()); } }
        Json.Obj ways = new Json.Obj();
        for (Pipe p : pipes()) ways.put(p.kind, ways.num(p.kind) + p.meter.speed());
        if (!ways.isEmpty()) o.set("ways", ways);
        return o;
    }
}
