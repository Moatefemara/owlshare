package com.owlshare.core;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;

/** What the engine needs from the device it runs on. */
public interface Env {
    /** One local address the device can be reached at. */
    final class Net {
        public static final String WIFI = "wifi", DIRECT = "direct", USB = "usb", WIRE = "wire";
        public final String name, kind;
        public final InetAddress addr;
        public final int prefix;
        public Object tag;
        public Net(String name, String kind, InetAddress addr, int prefix) {
            this.name = name; this.kind = kind; this.addr = addr; this.prefix = prefix;
        }
        public boolean holds(InetAddress a) {
            byte[] x = addr.getAddress(), y = a.getAddress();
            if (x.length != y.length) return false;
            for (int i = 0; i < prefix; i++) if (((x[i / 8] ^ y[i / 8]) >> (7 - i % 8) & 1) != 0) return false;
            return true;
        }
        @Override public String toString() { return kind + " " + addr.getHostAddress() + "/" + prefix; }
    }

    List<Net> nets();
    /** Ties a socket that is about to connect to one network. */
    void bind(Socket s, Net via) throws IOException;
    /** A private folder for settings and unfinished work. */
    File data();
    /** Where received things go. */
    File save();
    /** The largest single file the target disk can hold. */
    long maxFile(File dir);
    String name();
    String type();
    String os();
    /** New files arrived at these places. */
    void arrived(List<File> tops);
    /** A message this engine doesn't know, passed on for the app. */
    void extra(Link link, Json.Obj msg);
    /** Something visible changed. */
    void changed();
}
