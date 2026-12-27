package com.owlshare.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import com.owlshare.core.Job;
import com.owlshare.core.Json;
import java.util.HashSet;
import java.util.Set;

/** Keeps the app awake while something is moving or somebody may still connect, and says so in the notifications. */
public final class Hold extends Service {
    private static final int GOING = 1;
    private static volatile Hold up;
    private static volatile boolean asked;
    private static long idle;
    private static String last = "";
    private static long lastAt;
    private static final Set<String> told = new HashSet<String>(), over = new HashSet<String>();
    private static boolean seeded;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private WifiManager.MulticastLock cast;

    @Override public IBinder onBind(Intent i) { return null; }

    @SuppressWarnings("deprecation")
    @Override public void onCreate() {
        super.onCreate();
        up = this;
        asked = false;
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "owlshare:move");
        WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (w != null) { wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "owlshare"); wifi.setReferenceCounted(false); cast = w.createMulticastLock("owlshare"); cast.acquire(); }
        stand(going(null, 0));
    }

    private void stand(Notification n) {
        try { if (Build.VERSION.SDK_INT >= 29) startForeground(GOING, n, 16 /* connectedDevice */); else startForeground(GOING, n); }
        catch (RuntimeException x) { android.util.Log.w("OWLSHARE", "hold " + x); }
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        up = null;
        if (wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (cast != null && cast.isHeld()) cast.release();
        super.onDestroy();
    }

    // ---- called whenever something changed, and every second or two

    static synchronized void look(Owl c) {
        channels(c);
        boolean moving = false, seen = c.screen != null && c.screen.seen;
        Job one = null;
        int n = 0;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        HashSet<String> asks = new HashSet<String>();
        for (Job j : c.engine.all()) {
            if (j.live() && !(j.state.equals(Job.ASK) && !j.out())) { moving = true; n++; if (one == null || one.state.equals(Job.ASK)) one = j; }
            if (!j.out() && j.state.equals(Job.ASK)) {
                asks.add(j.id);
                if (!seen && told.add(j.id)) tell(c, nm, j);
            } else if (!j.live() && over.add(j.id) && seeded && !seen && j.state.equals(Job.DONE) && !j.out()) arrived(c, nm, j);
        }
        seeded = true;
        for (String id : new HashSet<String>(told)) if (!asks.contains(id) || seen) { nm.cancel(id, 2); if (!asks.contains(id)) told.remove(id); }
        if (seen) for (String id : over) nm.cancel(id, 3);
        Json.Obj st = c.engine.store.set;
        boolean need = moving || st.is("bg") || c.engine.web.key != null || c.engine.web.app || c.app.linked();
        Hold h = up;
        if (need) {
            idle = 0;
            if (h == null) {
                if (!asked) try {
                    asked = true;
                    if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(new Intent(c, Hold.class));
                } catch (RuntimeException x) { asked = false; }
            } else {
                if (moving && !h.wake.isHeld()) { h.wake.acquire(6 * 3600000L); if (h.wifi != null) h.wifi.acquire(); }
                if (!moving && h.wake.isHeld()) { h.wake.release(); if (h.wifi != null && h.wifi.isHeld()) h.wifi.release(); }
                Json.Obj o = one == null ? null : one.json();
                String k = o == null ? "" : o.str("id") + o.str("state") + n + "/" + (o.num("bytes") > 0 ? o.num("done") * 100 / o.num("bytes") : 0) + "/" + o.num("speed") / 1000000;
                long t = System.currentTimeMillis();
                if (!k.equals(last) && t - lastAt > 900) { last = k; lastAt = t; nm.notify(GOING, h.going(o, n)); }
            }
        } else if (h != null) {
            if (idle == 0) idle = System.currentTimeMillis();
            else if (System.currentTimeMillis() - idle > 2500) { idle = 0; last = ""; h.stopForeground(true); h.stopSelf(); }
        }
    }

    private static boolean made;
    private static void channels(Context c) {
        if (made) return;
        made = true;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel a = new NotificationChannel("going", "النقل الشغال", NotificationManager.IMPORTANCE_LOW);
        a.setShowBadge(false);
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(new NotificationChannel("ask", "طلبات الاستلام", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel("done", "حاجات وصلت", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static PendingIntent open(Context c, String tab) {
        return PendingIntent.getActivity(c, tab.hashCode(), new Intent(c, Main.class).putExtra("tab", tab).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static Notification.Action act(Context c, String word, String id, String label) {
        return new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify), label, PendingIntent.getBroadcast(c, (word + id).hashCode(), new Intent(c, Press.class).setAction(word).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build();
    }

    private static Notification.Builder base(Context c, String ch) {
        return new Notification.Builder(c, ch).setSmallIcon(R.drawable.ic_notify).setColor(0xff8e949b);
    }

    static String size(long b) {
        String[] u = {"بايت", "كيلو", "ميجا", "جيجا", "تيرا"};
        int i = 0;
        double d = b;
        while (d >= 1000 && i < 4) { d /= 1000; i++; }
        return String.format(java.util.Locale.US, d >= 100 || i == 0 ? "%.0f" : d >= 10 ? "%.1f" : "%.2f", d) + " " + u[i];
    }

    static String files(long n) { return n == 1 ? "ملف واحد" : n == 2 ? "ملفين" : n <= 10 ? n + " ملفات" : n + " ملف"; }

    private Notification going(Json.Obj j, int n) {
        Notification.Builder b = base(this, "going").setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open(this, j == null ? "home" : "moves"));
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (j == null) return b.setContentTitle("OWLSHARE جاهز").setContentText("الأجهزة اللي جنبك تقدر تبعتلك وتاخد منك").addAction(act(this, "off", "", "اقفل")).build();
        String who = j.str("pn");
        long all = j.num("bytes"), done = j.num("done"), sp = j.num("speed");
        b.setContentTitle((j.is("out") ? "بيبعت لـ " : "بيستلم من ") + (who.isEmpty() ? "متصفح" : who) + (n > 1 ? " و" + (n - 1) + " كمان" : ""));
        String s = j.str("state");
        if (s.equals(Job.RUN) && all > 0) b.setContentText(size(done) + " من " + size(all) + "، " + size(sp) + "/ث").setProgress(1000, (int) (done * 1000 / all), false);
        else if (s.equals(Job.PAUSE)) b.setContentText("واقف مؤقتًا").setProgress(1000, all > 0 ? (int) (done * 1000 / all) : 0, false);
        else b.setContentText(s.equals(Job.LOST) ? "الاتصال اتقطع. بيحاول يرجع" : s.equals(Job.ASK) ? "مستني موافقة الطرف التاني" : "لحظات").setProgress(0, 0, true);
        return b.addAction(act(this, "stop", j.str("id"), "وقّف")).build();
    }

    private static void tell(Context c, NotificationManager nm, Job j) {
        Json.Obj o = j.json();
        String t = o.get("text") != null ? "باعتلك كلام" : "عايز يبعتلك " + files(o.num("files")) + "، " + size(o.num("bytes")), all = t;
        if (!o.is("ver")) all += "\nالرقم ده لازم يكون هو نفسه على جهازه: " + o.str("sas");
        Notification.Builder b = base(c, "ask").setContentTitle(o.str("pn")).setContentText(o.is("ver") ? t : t + ". الرقم " + o.str("sas")).setStyle(new Notification.BigTextStyle().bigText(all)).setCategory(Notification.CATEGORY_CALL).setAutoCancel(true).setContentIntent(open(c, "home"))
                .addAction(act(c, "yes", j.id, "استلم")).addAction(act(c, "no", j.id, "ارفض"));
        try { nm.notify(j.id, 2, b.build()); } catch (RuntimeException ignored) { }
    }

    private static void arrived(Context c, NotificationManager nm, Job j) {
        Json.Obj o = j.json();
        String t = o.get("text") != null ? o.str("text") : files(o.num("files")) + "، " + size(o.num("bytes"));
        try { nm.notify(j.id, 3, base(c, "done").setContentTitle("وصلك من " + (o.str("pn").isEmpty() ? "متصفح" : o.str("pn"))).setContentText(t).setAutoCancel(true).setContentIntent(open(c, "moves")).build()); } catch (RuntimeException ignored) { }
    }
}
