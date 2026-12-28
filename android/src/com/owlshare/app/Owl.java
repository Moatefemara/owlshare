package com.owlshare.app;

import android.app.Application;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import com.owlshare.core.App;
import com.owlshare.core.Engine;
import com.owlshare.core.Json;
import com.owlshare.core.Web;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Holds the one engine of this process, and tells the screen and the notifications when something changed. */
public final class Owl extends Application {
    static Owl me;
    volatile App app;
    volatile Engine engine;
    Droid env;
    Phone phone;
    Radio radio;
    volatile Main screen;
    private volatile boolean dirty = true;
    private final Object bell = new Object();

    @Override public void onCreate() {
        super.onCreate();
        me = this;
        env = new Droid(this);
        radio = new Radio(this);
        phone = new Phone(this);
        // The phone can be told to move less while this app is on the screen, for example from the quick settings.
        getContentResolver().registerContentObserver(Settings.Global.getUriFor("animator_duration_scale"), false, new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean self) { changed(); }
        });
        new Thread("owl-start") { @Override public void run() { begin(); } }.start();
    }

    private void begin() {
        try {
            Engine e = new Engine(env);
            App a = new App(e, phone);
            e.web.shelf = new Web.Shelf() {
                public byte[] page(String n) throws IOException { return asset("ui/" + n); }
                public File app() { return new File(getApplicationInfo().sourceDir); }
                public InputStream pc() throws IOException { return getAssets().open("laptop.bin"); }
                public long pcSize() { return pcLength(); }
            };
            engine = e;
            app = a;
            e.start();
        } catch (Exception x) { android.util.Log.e("OWLSHARE", "start", x); }
        String shown = "";
        while (true) {
            synchronized (bell) { if (!dirty) try { bell.wait(1500); } catch (InterruptedException x) { return; } }
            if (app == null) { Engine.pause(200); continue; }
            boolean was = dirty;
            dirty = false;
            try {
                Main m = screen;
                if (was && m != null) {
                    String s = Json.write(app.state());
                    if (!s.equals(shown) || m.fresh) { shown = s; m.fresh = false; m.show(s); }
                }
                Hold.look(this);
            } catch (RuntimeException x) { android.util.Log.e("OWLSHARE", "show", x); }
            Engine.pause(120);
        }
    }

    void changed() { dirty = true; synchronized (bell) { bell.notifyAll(); } }

    private long pcSize = -1;
    private long pcLength() {
        if (pcSize < 0) try { pcSize = Long.parseLong(new String(asset("laptop.size"), "US-ASCII").trim()); } catch (Exception x) { pcSize = 0; }
        return pcSize;
    }

    byte[] asset(String n) throws IOException {
        if (n.contains("..")) throw new IOException("no");
        InputStream in = getAssets().open(n);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(Math.max(64, in.available()));
            byte[] k = new byte[16384];
            for (int r; (r = in.read(k)) > 0; ) b.write(k, 0, r);
            return b.toByteArray();
        } finally { in.close(); }
    }

    String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException x) { return ""; } }

    static boolean has(Context c, String p) { return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    /** Whether everything on the storage can be read. */
    boolean files() {
        if (Build.VERSION.SDK_INT >= 30) return android.os.Environment.isExternalStorageManager();
        return has(this, "android.permission.WRITE_EXTERNAL_STORAGE");
    }

    boolean near() { return has(this, Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES" : "android.permission.ACCESS_FINE_LOCATION"); }
}
