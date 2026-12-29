package com.owlshare.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import com.owlshare.core.Engine;
import com.owlshare.core.Json;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The one window: the screens themselves are the pages in assets/ui. */
public final class Main extends Activity {
    private WebView web;
    private FrameLayout box;
    private Owl c;
    volatile boolean seen, fresh = true, ready;
    private String waiting;
    private boolean stay;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        c = (Owl) getApplication();
        box = new FrameLayout(this);
        box.setBackgroundColor(0xff0e0f10);
        setContentView(box);
        edges();
        // Only the phone's owner can set this, over a cable, to look at the pages while they run.
        if (Settings.Global.getInt(getContentResolver(), "owlshare_look", 0) == 1) WebView.setWebContentsDebuggingEnabled(true);
        build();
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, new OnBackInvokedCallback() { public void onBackInvoked() { back(); } });
        c.screen = this;
        if (b == null) take(getIntent());
    }

    private void edges() {
        getWindow().setStatusBarColor(0);
        getWindow().setNavigationBarColor(0);
        if (Build.VERSION.SDK_INT < 30) { getWindow().setStatusBarColor(0xff121315); getWindow().setNavigationBarColor(0xff121315); return; }
        getWindow().setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        box.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() { public WindowInsets onApplyWindowInsets(View v, WindowInsets w) {
            Insets i = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        } });
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void build() {
        ready = false;
        web = new WebView(this);
        web.setBackgroundColor(0xff0e0f10);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setLongClickable(true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setTextZoom(Math.min(130, Math.max(85, (int) (getResources().getConfiguration().fontScale * 100))));
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return serve(r.getUrl()); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return !"owl.local".equals(r.getUrl().getHost()); }
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { box.removeAllViews(); v.destroy(); fresh = true; build(); return true; }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(final PermissionRequest r) {
                boolean cam = false;
                for (String x : r.getResources()) cam |= x.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
                if (cam && Owl.has(c, "android.permission.CAMERA")) r.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE}); else r.deny();
            }
        });
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public void post(final int id, final String word, final String args) {
                Engine.go("word", new Runnable() { public void run() {
                    for (int i = 0; i < 100 && c.app == null; i++) Engine.pause(50);
                    final String r = c.app == null ? "{\"ok\":false,\"why\":\"error\"}" : c.app.call(word, args);
                    js("owl.back(" + id + "," + quote(r) + ")");
                } });
            }
            /** While this phone waits with its code on the screen, the screen stays on. */
            @JavascriptInterface public void stay(final boolean on) {
                runOnUiThread(new Runnable() { public void run() { stay = on; hold(); box.postDelayed(new Runnable() { public void run() { hold(); } }, 700); } });
            }
            /** A light touch: 0 a tick, 1 a landing, 2 all is well, 3 not so well. The phone's own setting for touch feedback decides whether it is felt. */
            @JavascriptInterface public void feel(final int k) {
                final int n = Build.VERSION.SDK_INT >= 30 && k >= 2 ? (k == 2 ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.REJECT) : k == 0 ? HapticFeedbackConstants.CLOCK_TICK : k == 1 ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.VIRTUAL_KEY;
                runOnUiThread(new Runnable() { public void run() { if (web != null) web.performHapticFeedback(n); } });
            }
            @JavascriptInterface public void ready() { ready = true; fresh = true; c.changed(); String t = waiting; waiting = null; if (t != null) js(t); }
        }, "Owl");
        box.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.loadUrl("https://owl.local/index.html");
        old();
    }

    private static boolean told;
    /** The screens are drawn by Android's own WebView. One that was never updated draws them wrong. */
    private void old() {
        if (told) return;
        String pkg = "com.google.android.webview";
        int v = 999;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(web.getSettings().getUserAgentString());
            if (m.find()) v = Integer.parseInt(m.group(1));
            if (WebView.getCurrentWebViewPackage() != null) pkg = WebView.getCurrentWebViewPackage().packageName;
        } catch (RuntimeException ignored) { }
        if (v >= 61) return;
        told = true;
        final String p = pkg;
        new android.app.AlertDialog.Builder(this).setMessage("شكل الشاشات محتاج تحديث «Android System WebView» على الموبايل ده.")
                .setPositiveButton("حدّث", new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface d, int w) { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + p))); } catch (RuntimeException x) { c.phone.quietly(p); } } })
                .setNegativeButton("كمّل كده", null).show();
    }

    /** Safe to stand inside a script. */
    static String quote(String s) { return Json.write(s).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029"); }

    private void js(final String s) { runOnUiThread(new Runnable() { public void run() { if (web != null) web.evaluateJavascript(s, null); } }); }

    void show(String s) { if (ready && seen) js("owl.state(" + quote(s) + ")"); else fresh = true; }

    private WebResourceResponse serve(Uri u) {
        Map<String, String> h = new HashMap<String, String>();
        if (!"owl.local".equals(u.getHost())) return new WebResourceResponse("text/plain", "utf-8", 404, "No", h, new ByteArrayInputStream(new byte[0]));
        String p = u.getPath() == null ? "/" : u.getPath().substring(1);
        try {
            if (p.equals("thumb")) {
                byte[] b = c.phone.thumb(String.valueOf(u.getQueryParameter("k")));
                if (b == null) return new WebResourceResponse("text/plain", "utf-8", 404, "No", h, new ByteArrayInputStream(new byte[0]));
                h.put("Cache-Control", "max-age=600");
                return new WebResourceResponse(b.length > 1 && b[0] == (byte) 0x89 ? "image/png" : "image/jpeg", null, 200, "OK", h, new ByteArrayInputStream(b));
            }
            String t = p.endsWith(".html") ? "text/html" : p.endsWith(".css") ? "text/css" : p.endsWith(".js") ? "text/javascript" : p.endsWith(".svg") ? "image/svg+xml" : p.endsWith(".png") ? "image/png" : p.endsWith(".woff2") ? "font/woff2" : "application/octet-stream";
            return new WebResourceResponse(t, t.startsWith("text/") ? "utf-8" : null, 200, "OK", h, new ByteArrayInputStream(c.asset("ui/" + p)));
        } catch (IOException x) { return new WebResourceResponse("text/plain", "utf-8", 404, "No", h, new ByteArrayInputStream(new byte[0])); }
    }

    // ---- coming and going

    /** Puts the screen's staying on the way it should be. A question from Android on top of this window can swallow a change, so it is said again when the window is back. */
    private void hold() {
        int f = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (stay) getWindow().addFlags(f); else getWindow().clearFlags(f);
    }

    @Override public void onWindowFocusChanged(boolean on) {
        super.onWindowFocusChanged(on);
        if (!on) return;
        hold();
        // A quick trip to the settings and back can end without a stop and a start: look again at what is allowed.
        if (c.engine != null) c.env.stale();
        c.changed();
    }

    @Override protected void onStart() {
        super.onStart();
        seen = true;
        fresh = true;
        c.screen = this;
        if (c.engine != null) { c.engine.disco.looking = true; c.env.stale(); }
        c.changed();
        notes();
    }

    @Override protected void onStop() {
        super.onStop();
        seen = false;
        // With nobody watching, calling around only drains the battery; others still find this phone while it holds on.
        if (c.engine != null && !c.engine.store.set.is("bg")) c.engine.disco.looking = false;
        c.changed();
    }

    @Override protected void onDestroy() {
        if (c.screen == this) c.screen = null;
        if (web != null) { box.removeAllViews(); web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }

    private void take(final Intent i) {
        if (i == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        final String a = i.getAction(), tab = i.getStringExtra("tab");
        if (tab != null && tab.matches("[a-z]+")) say("owl.goto('" + tab + "')");
        if (!Intent.ACTION_SEND.equals(a) && !Intent.ACTION_SEND_MULTIPLE.equals(a)) return;
        final CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (i.getParcelableExtra(Intent.EXTRA_STREAM) == null && !Intent.ACTION_SEND_MULTIPLE.equals(a)) { if (t != null) say("owl.text(" + quote(t.toString()) + ")"); return; }
        Engine.go("take", new Runnable() { public void run() {
            for (int n = 0; n < 100 && c.app == null; n++) Engine.pause(50);
            if (c.app != null) say(c.phone.take(i, false) > 0 ? "owl.goto('home')" : "owl.told('read')");
        } });
    }

    private void say(String s) { if (ready) js(s); else waiting = s; }

    private void back() {
        if (web == null || !ready) { moveTaskToBack(true); return; }
        web.evaluateJavascript("owl.up()", new android.webkit.ValueCallback<String>() { public void onReceiveValue(String v) { if (!"true".equals(v)) moveTaskToBack(true); } });
    }

    @Override public void onBackPressed() { back(); }

    private static boolean noted;
    private void notes() {
        if (noted || Build.VERSION.SDK_INT < 33 || Owl.has(this, "android.permission.POST_NOTIFICATIONS")) return;
        noted = true;
        final android.content.SharedPreferences p = getSharedPreferences("asked", 0);
        if (p.getBoolean("notes", false)) return;
        Engine.go("notes", new Runnable() { public void run() {
            // Asked once, when the first thing is about to move, so that the reason is plain.
            while (c.screen == Main.this) {
                Engine.pause(700);
                if (!seen || c.engine == null || !c.engine.active()) continue;
                p.edit().putBoolean("notes", true).apply();
                try { ask("android.permission.POST_NOTIFICATIONS"); } catch (InterruptedException ignored) { }
                return;
            }
            noted = false;
        } });
    }

    // ---- questions that Android asks, answered to whoever waits

    private final Map<Integer, ArrayBlockingQueue<Object[]>> asks = Collections.synchronizedMap(new HashMap<Integer, ArrayBlockingQueue<Object[]>>());
    private int next = 100;

    private Object[] wait(final int id, Runnable r, int secs) throws InterruptedException {
        ArrayBlockingQueue<Object[]> q = new ArrayBlockingQueue<Object[]>(1);
        asks.put(id, q);
        runOnUiThread(r);
        try { return q.poll(secs, TimeUnit.SECONDS); } finally { asks.remove(id); }
    }

    private void answer(int id, Object[] a) { ArrayBlockingQueue<Object[]> q = asks.get(id); if (q != null) q.offer(a); }

    private synchronized int id() { return next = next > 30000 ? 100 : next + 1; }

    /** Opens another screen and waits for what it gives back. */
    Intent result(final Intent i) throws InterruptedException {
        final int id = id();
        Object[] r = wait(id, new Runnable() { public void run() { try { startActivityForResult(i, id); } catch (ActivityNotFoundException | SecurityException x) { answer(id, new Object[]{null}); } } }, 1800);
        return r == null ? null : (Intent) r[0];
    }

    boolean ask(final String... p) throws InterruptedException {
        final int id = id();
        final boolean before = shouldShowRequestPermissionRationale(p[0]);
        Object[] r = wait(id, new Runnable() { public void run() { requestPermissions(p, id); } }, 600);
        boolean ok = r != null && (Boolean) r[0];
        // After two refusals Android stops asking, and only its settings page can change it.
        if (!ok && r != null && !before && !shouldShowRequestPermissionRationale(p[0]) && !p[0].endsWith("NOTIFICATIONS")) {
            result(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            ok = Owl.has(this, p[0]);
        }
        return ok;
    }

    @Override protected void onActivityResult(int id, int code, Intent d) { super.onActivityResult(id, code, d); answer(id, new Object[]{code == RESULT_OK ? d : null}); }

    @Override public void onRequestPermissionsResult(int id, String[] p, int[] g) {
        super.onRequestPermissionsResult(id, p, g);
        boolean ok = false;
        for (int i = 0; i < g.length; i++) ok |= g[i] == PackageManager.PERMISSION_GRANTED && p[i].equals(p[0]);
        answer(id, new Object[]{ok});
    }
}
