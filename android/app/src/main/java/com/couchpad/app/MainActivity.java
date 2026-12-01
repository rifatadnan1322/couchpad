package com.couchpad.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * CouchPad for Android: a thin, fullscreen shell around the controller page that
 * the PC server hosts. Layouts and button mapping live on the PC, so every phone
 * shares them. This app adds: finding the PC automatically, true fullscreen
 * landscape, keeping the screen on, and real vibration strength for game rumble.
 */
public class MainActivity extends Activity {
    private static final int DISCOVERY_PORT = 8766;
    private static final String HOME = "file:///android_asset/connect.html";

    private WebView web;
    private Vibrator vibrator;
    private SharedPreferences prefs;
    private WifiManager.WifiLock wifiLock;
    private long lastBackPress = 0;
    private volatile String serverOrigin = null;   // e.g. http://192.168.1.23:8765

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("couchpad", MODE_PRIVATE);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);      // the controller page keeps its settings/player id here
        s.setTextZoom(100);
        s.setSupportZoom(false);
        s.setAllowFileAccess(false);       // assets still load; nothing else on the phone does
        s.setAllowContentAccess(false);
        web.setHapticFeedbackEnabled(false);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setBackgroundColor(0xFF101217);
        web.addJavascriptInterface(new Bridge(), "CouchPadNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String u = req.getUrl().toString();
                boolean allowed = u.startsWith(HOME) || (serverOrigin != null && u.startsWith(serverOrigin + "/"));
                return !allowed;          // never wander off to other sites
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame() && !req.getUrl().toString().startsWith("file:")) {
                    showHome("Could not reach " + serverOrigin + ". Is CouchPad running on the PC?");
                }
            }
        });
        setContentView(web);

        // Stop Android's edge-swipe "back" gesture from stealing thumbs on the sticks.
        if (Build.VERSION.SDK_INT >= 29) {
            web.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int w = r - l, h = b - t;
                int band = (int) (200 * getResources().getDisplayMetrics().density); // Android allows 200dp per edge
                int top = Math.max(0, Math.min(h - band, (int) (h * 0.62f) - band / 2));
                List<Rect> rects = new ArrayList<>();
                rects.add(new Rect(0, top, w / 2, top + band));
                rects.add(new Rect(w / 2, top, w, top + band));
                v.setSystemGestureExclusionRects(rects);
            });
        }

        // Keep Wi-Fi out of power-save while playing; power-save is the #1 cause of input lag spikes.
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            @SuppressWarnings("deprecation")
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "couchpad-low-latency");
            wifiLock.setReferenceCounted(false);
        }
        showHome(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wifiLock != null) wifiLock.acquire();
    }

    private void showHome(String error) {
        serverOrigin = null;
        web.loadUrl(HOME + (error == null ? "" : "#err=" + Uri.encode(error)));
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (serverOrigin == null) { super.onBackPressed(); return; }
        long now = System.currentTimeMillis();
        if (now - lastBackPress < 2000) {
            showHome(null);                        // leave the controller, pick a PC again
        } else {
            lastBackPress = now;
            Toast.makeText(this, "Press back again to leave the controller", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (vibrator != null) vibrator.cancel();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    @Override
    protected void onDestroy() {
        if (vibrator != null) vibrator.cancel();
        web.destroy();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ vibration
    private void oneShot(long ms, int amplitude) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(ms, amplitude));
        else vibrator.vibrate(ms);
    }

    // ------------------------------------------------------------------ discovery
    private void runDiscovery() {
        JSONArray found = new JSONArray();
        Set<String> seen = new HashSet<>();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        try (DatagramSocket sock = new DatagramSocket()) {
            if (wm != null) {
                lock = wm.createMulticastLock("couchpad-discovery");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            sock.setBroadcast(true);
            sock.setSoTimeout(250);
            byte[] msg = "COUCHPAD_DISCOVER".getBytes(StandardCharsets.UTF_8);
            List<InetAddress> targets = new ArrayList<>();
            List<InetAddress> sweep = new ArrayList<>();   // every address on the Wi-Fi, for routers that drop broadcasts
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getBroadcast() == null) continue;          // IPv4 only
                    targets.add(ia.getBroadcast());
                    int prefix = ia.getNetworkPrefixLength();
                    if (prefix < 22 || prefix > 30) continue;          // at most 1022 hosts
                    byte[] a = ia.getAddress().getAddress();
                    int ip = ((a[0] & 0xff) << 24) | ((a[1] & 0xff) << 16) | ((a[2] & 0xff) << 8) | (a[3] & 0xff);
                    int mask = prefix == 0 ? 0 : -1 << (32 - prefix);
                    int net = ip & mask, hosts = ~mask;
                    for (int i = 1; i < hosts; i++) {
                        int h = net | i;
                        if (h == ip) continue;
                        sweep.add(InetAddress.getByAddress(new byte[]{(byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h}));
                    }
                }
            }
            byte[] buf = new byte[2048];
            long end = System.currentTimeMillis() + 1600;
            int tick = 0;
            while (System.currentTimeMillis() < end) {
                if (tick % 3 == 0) {
                    for (InetAddress t : targets) {
                        try { sock.send(new DatagramPacket(msg, msg.length, t, DISCOVERY_PORT)); }
                        catch (Exception ignored) { }
                    }
                }
                if (tick == 1) {                       // one direct sweep after the first broadcast
                    for (InetAddress t : sweep) {
                        try { sock.send(new DatagramPacket(msg, msg.length, t, DISCOVERY_PORT)); }
                        catch (Exception ignored) { }
                    }
                }
                tick++;
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    JSONObject o = new JSONObject(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                    if (!"couchpad".equals(o.optString("app"))) continue;
                    // trust the address the reply came from, not what the packet claims
                    String host = p.getAddress().getHostAddress();
                    int port = Uri.parse(o.optString("url", "http://x:8765")).getPort();
                    if (port <= 0) port = 8765;
                    String origin = "http://" + host + ":" + port;
                    if (!seen.add(origin)) continue;
                    JSONObject r = new JSONObject();
                    r.put("origin", origin);
                    r.put("name", o.optString("name", host));
                    r.put("players", o.optInt("players", 0));
                    r.put("max", o.optInt("max", 4));
                    found.put(r);
                } catch (SocketTimeoutException ignored) {
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) {
        } finally {
            if (lock != null && lock.isHeld()) lock.release();
        }
        final String js = "window.onServers && window.onServers(" + found + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    /** Called from JavaScript as window.CouchPadNative.* */
    private class Bridge {
        @JavascriptInterface
        public void vibrate(String json) {
            try {
                Object o = new JSONTokener(json).nextValue();
                if (o instanceof Number) {
                    long ms = ((Number) o).longValue();
                    if (ms <= 0) vibrator.cancel(); else oneShot(Math.min(ms, 5000), VibrationEffect.DEFAULT_AMPLITUDE);
                } else if (o instanceof JSONArray) {
                    JSONArray a = (JSONArray) o;
                    long[] t = new long[a.length() + 1];   // [delay, on, off, on, ...]
                    for (int i = 0; i < a.length(); i++) t[i + 1] = Math.max(0, Math.min(5000, a.getLong(i)));
                    if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(t, -1));
                    else vibrator.vibrate(t, -1);
                }
            } catch (Exception ignored) { }
        }

        /** Game rumble, 0..255. Phones with amplitude control get the real strength. */
        @JavascriptInterface
        public void rumble(int strength) {
            if (vibrator == null) return;
            if (strength <= 0) { vibrator.cancel(); return; }
            int amp = Math.max(1, Math.min(255, strength));
            if (Build.VERSION.SDK_INT >= 26 && vibrator.hasAmplitudeControl()) {
                vibrator.vibrate(VibrationEffect.createOneShot(6000, amp));
            } else {
                oneShot(6000, VibrationEffect.DEFAULT_AMPLITUDE);
            }
        }

        @JavascriptInterface
        public void discover() {
            new Thread(MainActivity.this::runDiscovery, "couchpad-discovery").start();
        }

        @JavascriptInterface
        public String lastServer() {
            return prefs.getString("last", "");
        }

        /** Accepts "192.168.0.5", "192.168.0.5:8765" or "http://192.168.0.5:8765". */
        @JavascriptInterface
        public boolean connect(String address) {
            String a = address == null ? "" : address.trim();
            if (a.isEmpty()) return false;
            if (!a.contains("://")) a = "http://" + a;
            Uri u = Uri.parse(a);
            if (!"http".equals(u.getScheme()) || u.getHost() == null || u.getHost().isEmpty()) return false;
            int port = u.getPort() > 0 ? u.getPort() : 8765;
            final String origin = "http://" + u.getHost() + ":" + port;
            prefs.edit().putString("last", origin).apply();
            runOnUiThread(() -> {
                serverOrigin = origin;
                web.loadUrl(origin + "/?app=android");
            });
            return true;
        }
    }
}
