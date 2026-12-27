package com.owlshare.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import com.owlshare.core.Engine;
import com.owlshare.core.Json;

/** A button on a notification was pressed. */
public final class Press extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        final String w = String.valueOf(i.getAction()), id = i.getStringExtra("id");
        if (w.equals("installed")) {
            if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent a = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (a != null) try { c.startActivity(a.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
            }
            return;
        }
        if (!w.matches("yes|no|stop|off") || Owl.me.app == null) return;
        Engine.go("press", new Runnable() { public void run() {
            if (w.equals("off")) {
                Owl.me.app.call("direct", "{}");
                Owl.me.app.call("web-off", "{}");
                Owl.me.app.call("app", "{}");
                Owl.me.app.call("set", "{\"k\":\"bg\",\"v\":false}");
            } else Owl.me.app.call(w, Json.write(Json.obj().set("id", id == null ? "" : id)));
        } });
    }
}
