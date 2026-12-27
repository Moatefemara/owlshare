package com.owlshare.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import com.owlshare.core.App;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Hands an app that arrived to Android's own installer, which asks the person. */
final class Install {
    static void go(Context c, File f) throws App.Told, IOException {
        if (!f.exists()) throw new App.Told("gone");
        if (f.isFile() && f.getName().toLowerCase().endsWith(".apk")) {
            Owl.me.phone.show(new Intent(Intent.ACTION_VIEW).setDataAndType(Files.uri(f, null), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            return;
        }
        File[] l = f.listFiles();
        if (l == null) throw new App.Told("error");
        PackageInstaller p = c.getPackageManager().getPackageInstaller();
        int id = p.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
        PackageInstaller.Session s = p.openSession(id);
        try {
            int n = 0;
            for (File x : l) if (x.getName().endsWith(".apk")) {
                OutputStream o = s.openWrite("part" + n++, 0, x.length());
                FileInputStream in = new FileInputStream(x);
                try { byte[] b = new byte[1 << 17]; for (int k; (k = in.read(b)) > 0; ) o.write(b, 0, k); s.fsync(o); } finally { in.close(); o.close(); }
            }
            if (n == 0) { s.abandon(); throw new App.Told("error"); }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Press.class).setAction("installed"), PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        } finally { s.close(); }
    }
}
