package com.owlshare.app;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.owlshare.core.App;
import com.owlshare.core.Engine;
import com.owlshare.core.Env;
import com.owlshare.core.Json;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Direct links between devices, with no router between them. */
@SuppressLint("MissingPermission")
final class Radio {
    private final Owl c;
    private final WifiManager wm;
    private final ConnectivityManager cm;
    private final WifiP2pManager pm;
    private WifiP2pManager.Channel ch;
    private final Handler h = new Handler(Looper.getMainLooper());
    /** The network of another device that this phone has joined. */
    volatile Network joined;
    private volatile ConnectivityManager.NetworkCallback cb;
    private volatile WifiManager.LocalOnlyHotspotReservation spot;
    private volatile boolean group, client;
    private volatile int legacy = -1;

    Radio(Owl c) {
        this.c = c;
        wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        pm = c.getPackageManager().hasSystemFeature("android.hardware.wifi.direct") ? (WifiP2pManager) c.getSystemService(Context.WIFI_P2P_SERVICE) : null;
    }

    private WifiP2pManager.Channel channel() {
        if (ch == null) {
            ch = pm.initialize(c, Looper.getMainLooper(), new WifiP2pManager.ChannelListener() { public void onChannelDisconnected() { ch = null; } });
            BroadcastReceiver r = new BroadcastReceiver() { @Override public void onReceive(Context x, Intent i) {
                NetworkInfo n = i.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO);
                c.env.stale();
                if (n != null && !n.isConnected() && !n.isConnectedOrConnecting() && (group || client) && up) { group = client = up = false; if (c.app != null) c.app.fell(); }
            } };
            IntentFilter f = new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, f, Context.RECEIVER_EXPORTED); else c.registerReceiver(r, f);
        }
        return ch;
    }

    private volatile boolean up;

    boolean direct() { return pm != null || wm != null; }

    boolean place() {
        if (Build.VERSION.SDK_INT >= 33) return true;
        LocationManager l = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (l == null) return true;
        if (Build.VERSION.SDK_INT >= 28) return l.isLocationEnabled();
        return l.isProviderEnabled(LocationManager.GPS_PROVIDER) || l.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    String band() {
        try {
            WifiInfo i = wm.getConnectionInfo();
            int f = i == null ? 0 : i.getFrequency();
            return f <= 0 ? "" : f < 3000 ? "2.4" : f < 5925 ? "5" : "6";
        } catch (RuntimeException x) { return ""; }
    }

    private void ready(boolean quiet) throws App.Told {
        if (wm == null) throw new App.Told("no");
        if (!c.near()) throw new App.Told("perm");
        if (!place()) { if (!quiet) c.phone.show(new Intent("android.settings.LOCATION_SOURCE_SETTINGS")); throw new App.Told("place"); }
        if (!wm.isWifiEnabled()) {
            if (Build.VERSION.SDK_INT < 29) { wm.setWifiEnabled(true); for (int i = 0; i < 40 && !wm.isWifiEnabled(); i++) Engine.pause(200); }
            else if (!quiet) c.phone.show(new Intent("android.settings.panel.action.WIFI"));
            if (!wm.isWifiEnabled()) throw new App.Told("wifi");
        }
    }

    boolean canLift() { return Build.VERSION.SDK_INT >= 29 && pm != null && c.near() && place() && wm != null && wm.isWifiEnabled(); }

    /** Runs one step of the Wi-Fi Direct service and waits for its answer: 0 is good, -1 means none came. */
    private abstract class Step implements WifiP2pManager.ActionListener {
        final CountDownLatch l = new CountDownLatch(1);
        volatile int r = -1;
        public void onSuccess() { r = 0; l.countDown(); }
        public void onFailure(int why) { r = 100 + why; l.countDown(); }
        abstract void go(WifiP2pManager.Channel ch);
        int run(int secs) {
            h.post(new Runnable() { public void run() { try { go(channel()); } catch (RuntimeException x) { c.engine.note("direct " + x); onFailure(50); } } });
            try { l.await(secs, TimeUnit.SECONDS); } catch (InterruptedException x) { Thread.currentThread().interrupt(); }
            return r;
        }
    }

    private WifiP2pGroup group() {
        final CountDownLatch l = new CountDownLatch(1);
        final WifiP2pGroup[] g = new WifiP2pGroup[1];
        h.post(new Runnable() { public void run() {
            try { pm.requestGroupInfo(channel(), new WifiP2pManager.GroupInfoListener() { public void onGroupInfoAvailable(WifiP2pGroup x) { g[0] = x; l.countDown(); } }); }
            catch (RuntimeException x) { l.countDown(); }
        } });
        try { l.await(3, TimeUnit.SECONDS); } catch (InterruptedException x) { Thread.currentThread().interrupt(); }
        return g[0];
    }

    private int remove() { return new Step() { void go(WifiP2pManager.Channel k) { pm.removeGroup(k, this); } }.run(4); }

    /** The address of the direct link, once it has one. */
    private String address(int secs) {
        for (int i = 0; i < secs * 4; i++) {
            c.env.stale();
            for (Env.Net n : c.env.nets()) if (n.kind.equals(Env.Net.DIRECT)) return n.addr.getHostAddress();
            Engine.pause(250);
        }
        return null;
    }

    synchronized Json.Obj raise(boolean quiet) throws App.Told {
        ready(quiet);
        if (pm != null) {
            Json.Obj r = p2p(quiet);
            if (r != null) return r;
        }
        return quiet ? null : hotspot();
    }

    private Json.Obj p2p(boolean quiet) {
        WifiP2pGroup old = group();
        if (old != null) { if (quiet) return null; remove(); Engine.pause(600); }
        final String code = App.newCode();
        boolean five = false;
        try { five = wm.is5GHzBandSupported(); } catch (RuntimeException ignored) { }
        for (int k = five ? 0 : 1; k < 3; k++) {
            final int round = k;
            int r = new Step() { void go(WifiP2pManager.Channel x) {
                if (Build.VERSION.SDK_INT < 29) { pm.createGroup(x, this); return; }
                WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(App.ssid(code)).setPassphrase(App.pass(code));
                b.setGroupOperatingBand(round == 0 ? WifiP2pConfig.GROUP_OWNER_BAND_5GHZ : WifiP2pConfig.GROUP_OWNER_BAND_AUTO);
                pm.createGroup(x, b.build(), this);
            } }.run(8);
            if (r != 0) { c.engine.note("group " + r); Engine.pause(700); continue; }
            for (int i = 0; i < 24; i++) {
                WifiP2pGroup g = group();
                if (g != null && g.isGroupOwner() && g.getNetworkName() != null && g.getPassphrase() != null) {
                    String ip = address(6);
                    if (ip == null) break;
                    group = up = true;
                    Json.Obj o = Json.obj().set("ssid", g.getNetworkName()).set("pass", g.getPassphrase()).set("ip", ip);
                    if (g.getNetworkName().equals(App.ssid(code)) && g.getPassphrase().equals(App.pass(code))) o.set("code", code);
                    return o;
                }
                Engine.pause(300);
            }
            remove();
            Engine.pause(600);
        }
        return null;
    }

    private Json.Obj hotspot() throws App.Told {
        final CountDownLatch l = new CountDownLatch(1);
        h.post(new Runnable() { public void run() {
            try {
                wm.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                    @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) { spot = r; l.countDown(); }
                    @Override public void onStopped() { spot = null; if (c.app != null) c.app.fell(); }
                    @Override public void onFailed(int why) { c.engine.note("hotspot " + why); l.countDown(); }
                }, h);
            } catch (RuntimeException x) { c.engine.note("hotspot " + x); l.countDown(); }
        } });
        try { l.await(15, TimeUnit.SECONDS); } catch (InterruptedException x) { Thread.currentThread().interrupt(); }
        WifiManager.LocalOnlyHotspotReservation r = spot;
        if (r == null) throw new App.Told("no");
        String s, p;
        if (Build.VERSION.SDK_INT >= 30) { SoftApConfiguration k = r.getSoftApConfiguration(); s = k.getSsid(); p = k.getPassphrase(); }
        else { WifiConfiguration k = r.getWifiConfiguration(); s = k.SSID; p = k.preSharedKey; }
        String ip = address(8);
        if (ip == null || s == null) { lower(); throw new App.Told("no"); }
        return Json.obj().set("ssid", bare(s)).set("pass", p == null ? "" : bare(p)).set("ip", ip);
    }

    private static String bare(String s) { return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s; }

    synchronized boolean join(final String ssid, final String pass, boolean quiet) throws App.Told {
        ready(quiet);
        if (Build.VERSION.SDK_INT >= 29 && pm != null && ssid.matches("DIRECT-[A-Za-z0-9]{2}.*")) {
            // The phone keeps its own Wi-Fi while it does this, and Android shows no question.
            if (group() != null) { remove(); Engine.pause(600); }
            int r = new Step() { void go(WifiP2pManager.Channel k) { pm.connect(k, new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build(), this); } }.run(12);
            if (r == 0) for (int i = 0; i < 90; i++) {
                WifiP2pGroup g = group();
                if (g != null && !g.isGroupOwner() && ssid.equals(g.getNetworkName()) && address(8) != null) { client = up = true; return true; }
                Engine.pause(250);
            }
            c.engine.note("join " + r);
            new Step() { void go(WifiP2pManager.Channel k) { pm.cancelConnect(k, this); } }.run(3);
        }
        if (quiet) return false;
        return Build.VERSION.SDK_INT >= 29 ? request(ssid, pass) : old(ssid, pass);
    }

    private void drop() {
        ConnectivityManager.NetworkCallback k = cb;
        cb = null;
        joined = null;
        if (k != null) try { cm.unregisterNetworkCallback(k); } catch (RuntimeException ignored) { }
    }

    private boolean wait(NetworkRequest q, int secs) {
        drop();
        final CountDownLatch l = new CountDownLatch(1);
        ConnectivityManager.NetworkCallback k = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { joined = n; c.env.stale(); }
            @Override public void onLinkPropertiesChanged(Network n, LinkProperties p) { joined = n; c.env.stale(); l.countDown(); }
            @Override public void onUnavailable() { l.countDown(); }
            @Override public void onLost(Network n) { if (cb == this) { joined = null; c.env.stale(); if (c.app != null) c.app.fell(); } }
        };
        cb = k;
        try { cm.requestNetwork(q, k, h); l.await(secs, TimeUnit.SECONDS); }
        catch (RuntimeException x) { c.engine.note("network " + x); }
        catch (InterruptedException x) { Thread.currentThread().interrupt(); }
        if (joined != null && address(8) != null) return true;
        drop();
        return false;
    }

    private boolean request(String ssid, String pass) {
        WifiNetworkSpecifier.Builder b = new WifiNetworkSpecifier.Builder().setSsid(ssid);
        if (!pass.isEmpty()) b.setWpa2Passphrase(pass);
        return wait(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(b.build()).build(), 60);
    }

    @SuppressWarnings("deprecation")
    private boolean old(String ssid, String pass) {
        WifiConfiguration k = new WifiConfiguration();
        k.SSID = "\"" + ssid + "\"";
        if (pass.isEmpty()) k.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE); else k.preSharedKey = "\"" + pass + "\"";
        int id = wm.addNetwork(k);
        if (id < 0) return false;
        legacy = id;
        wm.disconnect();
        wm.enableNetwork(id, true);
        wm.reconnect();
        for (int i = 0; i < 80; i++) {
            WifiInfo n = wm.getConnectionInfo();
            if (n != null && k.SSID.equals(n.getSSID()) && n.getIpAddress() != 0) return wait(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), 10);
            Engine.pause(250);
        }
        lower();
        return false;
    }

    synchronized void lower() {
        boolean was = group || client;
        group = client = up = false;
        if (was && pm != null) remove();
        WifiManager.LocalOnlyHotspotReservation r = spot;
        spot = null;
        if (r != null) try { r.close(); } catch (RuntimeException ignored) { }
        drop();
        if (legacy >= 0) { int id = legacy; legacy = -1; wm.removeNetwork(id); wm.reconnect(); }
        c.env.stale();
    }
}
