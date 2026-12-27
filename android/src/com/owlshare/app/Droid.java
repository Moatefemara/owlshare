package com.owlshare.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import com.owlshare.core.Env;
import com.owlshare.core.Json;
import com.owlshare.core.Link;
import com.owlshare.core.Store;
import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the engine asks of a phone. */
final class Droid implements Env {
    private final Owl c;
    private final ConnectivityManager cm;
    private volatile List<Net> nets = Collections.emptyList();
    private volatile long at;

    Droid(Owl c) {
        this.c = c;
        cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { stale(); }
                @Override public void onLost(Network n) { stale(); }
                @Override public void onLinkPropertiesChanged(Network n, LinkProperties p) { stale(); }
            });
        } catch (RuntimeException ignored) { }
    }

    void stale() {
        at = 0;
        if (c.engine != null) c.engine.disco.hurry();
        c.changed();
    }

    public List<Net> nets() {
        long t = android.os.SystemClock.elapsedRealtime();
        if (at != 0 && t - at < 900) return nets;
        ArrayList<Net> l = new ArrayList<Net>();
        Map<String, Network> by = new HashMap<String, Network>();
        Map<String, NetworkCapabilities> can = new HashMap<String, NetworkCapabilities>();
        try {
            for (Network n : cm.getAllNetworks()) {
                LinkProperties p = cm.getLinkProperties(n);
                NetworkCapabilities k = cm.getNetworkCapabilities(n);
                if (p == null || k == null || p.getInterfaceName() == null) continue;
                by.put(p.getInterfaceName(), n);
                can.put(p.getInterfaceName(), k);
            }
        } catch (RuntimeException ignored) { }
        try {
            java.util.Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            if (en != null) for (NetworkInterface i : Collections.list(en)) {
                if (!i.isUp() || i.isLoopback()) continue;
                String n = i.getName(), kind = kind(n, by.get(n), can.get(n));
                if (kind == null) continue;
                for (InterfaceAddress a : i.getInterfaceAddresses()) if (a != null && a.getAddress() instanceof Inet4Address) {
                    Net x = new Net(n, kind, a.getAddress(), a.getNetworkPrefixLength());
                    x.tag = by.get(n);
                    l.add(x);
                }
            }
        } catch (SocketException | RuntimeException ignored) { }
        nets = l;
        at = t;
        return l;
    }

    private String kind(String n, Network w, NetworkCapabilities k) {
        if (n.matches("(rmnet|r_rmnet|ccmni|cc2mni|v4-|clat|tun|tap|ppp|ipsec|dummy|ifb|sit|ip6|ip_|gre|erspan|bt-pan|pdp|seth|wwan|nan|aware).*")) return null;
        if (k != null && (k.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || k.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || k.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH))) return null;
        if (n.startsWith("p2p") || w != null && w.equals(c.radio.joined)) return Net.DIRECT;
        if (n.matches("(rndis|usb|ncm).*")) return Net.USB;
        if (k != null) return k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? Net.WIFI : k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? Net.WIRE : null;
        // A radio that has an address but isn't on anyone's network is this phone's own hotspot.
        if (n.matches("(wlan|swlan|ap|softap|wifi|wigig).*")) return Net.DIRECT;
        return n.startsWith("eth") ? Net.WIRE : null;
    }

    public void bind(Socket s, Net v) throws IOException {
        // Without this, a phone with mobile data on would look for a neighbour through the mobile network.
        if (v.tag instanceof Network) try { ((Network) v.tag).bindSocket(s); } catch (IOException | RuntimeException ignored) { }
        s.bind(new InetSocketAddress(v.addr, 0));
    }

    public File data() { File f = new File(c.getFilesDir(), "owl"); f.mkdirs(); return f; }

    static File usual() { return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "OWLSHARE"); }

    public File save() {
        String s = c.engine == null ? "" : c.engine.store.set.str("save");
        File f = s.isEmpty() ? usual() : new File(s);
        // A card that has been taken out, or a place whose permission has gone.
        if (!s.isEmpty() && !f.isDirectory() && !f.mkdirs()) f = usual();
        if (!f.isDirectory()) f.mkdirs();
        return f;
    }

    /** Old cards are often FAT32, which stops at 4 GB for one file. */
    public long maxFile(File d) {
        try {
            String p = d.getPath();
            if (!p.startsWith("/storage/") || p.startsWith("/storage/emulated")) return Long.MAX_VALUE;
            String vol = p.split("/")[2];
            for (String l : Store.read(new File("/proc/self/mounts")).split("\n")) {
                String[] w = l.split(" ");
                if (w.length > 2 && w[1].endsWith("/" + vol) && (w[2].equals("vfat") || w[2].equals("msdos"))) return (4L << 30) - 1;
            }
        } catch (IOException | RuntimeException ignored) { }
        return Long.MAX_VALUE;
    }

    public String name() {
        String n = null;
        try { n = Settings.Global.getString(c.getContentResolver(), "device_name"); } catch (RuntimeException ignored) { }
        if (n == null || n.trim().isEmpty()) n = Build.MODEL.toLowerCase().startsWith(Build.MANUFACTURER.toLowerCase()) ? Build.MODEL : Build.MANUFACTURER.substring(0, 1).toUpperCase() + Build.MANUFACTURER.substring(1) + " " + Build.MODEL;
        return n;
    }

    public String type() { return "phone"; }
    public String os() { return "Android " + Build.VERSION.RELEASE; }

    public void arrived(final List<File> tops) {
        ArrayList<String> l = new ArrayList<String>();
        // From Android 11 on, one call takes in a whole folder. File by file, it would hold up the storage for minutes.
        for (File f : tops) if (Build.VERSION.SDK_INT >= 30) l.add(f.getPath()); else walk(f, l);
        for (int i = 0; i < l.size(); i += 500) MediaScannerConnection.scanFile(c, l.subList(i, Math.min(l.size(), i + 500)).toArray(new String[0]), null, null);
    }

    private static void walk(File f, List<String> l) {
        if (l.size() > 20000) return;
        File[] k = f.isDirectory() ? f.listFiles() : null;
        if (k == null) l.add(f.getPath()); else for (File x : k) walk(x, l);
    }

    public void extra(Link l, Json.Obj m) { if (c.app != null) c.app.extra(l, m); }
    public void changed() { c.changed(); }
}
