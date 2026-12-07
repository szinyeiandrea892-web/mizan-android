package com.mizan.stock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Main phone: keeps the app alive in the background and serves the other phones.
 * HTTP on port 8787 (each request is answered by the page in MainActivity, which holds the data)
 * and UDP 8788 so that the other phones can find this one on the Wi-Fi.
 */
public class MizanService extends Service {
    static final int PORT = 8787, UDP = 8788, NOTIF = 1;
    static final String CHANNEL = "mizan_server";
    static final ConcurrentHashMap<String, Pending> waits = new ConcurrentHashMap<>();

    static class Pending {
        final CountDownLatch done = new CountDownLatch(1);
        int status = 500;
        String type = "application/json";
        byte[] body = new byte[0];
    }

    volatile boolean running;
    ServerSocket server;
    DatagramSocket udp;
    final ExecutorService pool = Executors.newCachedThreadPool();
    PowerManager.WakeLock wake;
    WifiManager.WifiLock wifi;
    WifiManager.MulticastLock multi;

    static void start(Context c) {
        Intent i = new Intent(c, MizanService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void stop(Context c) { c.stopService(new Intent(c, MizanService.class)); }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIF, n);
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MizanStock:server");
            wake.acquire();
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MizanStock:wifi");
                wifi.acquire();
                multi = wm.createMulticastLock("MizanStock:discovery");
                multi.setReferenceCounted(false);
                multi.acquire();
            }
        } catch (Exception e) { /* keep going without locks */ }
        running = true;
        new Thread(this::serveHttp, "mizan-http").start();
        new Thread(this::serveUdp, "mizan-udp").start();
    }

    Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Téléphone principal", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL);
        } else b = new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return b.setContentTitle("Mizan Stock — téléphone principal")
                .setContentText("Les autres téléphones peuvent se connecter (gardez l'application ouverte).")
                .setSmallIcon(R.drawable.ic_fg)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException e) { /* */ }
        try { if (udp != null) udp.close(); } catch (Exception e) { /* */ }
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception e) { /* */ }
        try { if (wifi != null && wifi.isHeld()) wifi.release(); } catch (Exception e) { /* */ }
        try { if (multi != null && multi.isHeld()) multi.release(); } catch (Exception e) { /* */ }
        pool.shutdownNow();
        super.onDestroy();
    }

    /* ---------------- HTTP ---------------- */
    void serveHttp() {
        while (running) {
            try {
                server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(PORT));
                while (running) {
                    final Socket s = server.accept();
                    pool.execute(() -> handle(s));
                }
            } catch (IOException e) {
                if (!running) return;
                try { Thread.sleep(2000); } catch (InterruptedException x) { return; }
            } finally {
                try { if (server != null) server.close(); } catch (IOException e) { /* */ }
            }
        }
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    void handle(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String first = readLine(in);
            if (first == null) { s.close(); return; }
            String[] parts = first.split(" ");
            if (parts.length < 2) { s.close(); return; }
            String method = parts[0].toUpperCase(Locale.ROOT), target = parts[1];
            Map<String, String> h = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int k = line.indexOf(':');
                if (k > 0) h.put(line.substring(0, k).trim().toLowerCase(Locale.ROOT), line.substring(k + 1).trim());
            }
            int len = 0;
            try { len = Integer.parseInt(h.containsKey("content-length") ? h.get("content-length") : "0"); } catch (NumberFormatException e) { len = 0; }
            if (len < 0 || len > 512 * 1024 * 1024) { send(s, 413, "application/json", "{\"error\":\"err.server\"}".getBytes(StandardCharsets.UTF_8)); return; }
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) { int n = in.read(body, off, len - off); if (n < 0) break; off += n; }
            JSONObject hdr = new JSONObject();
            hdr.put("authorization", h.containsKey("authorization") ? h.get("authorization") : "");
            hdr.put("x-mz-key", h.containsKey("x-mz-key") ? h.get("x-mz-key") : "");
            hdr.put("x-mz-name", h.containsKey("x-mz-name") ? h.get("x-mz-name") : "");
            hdr.put("x-mz-ip", s.getInetAddress().getHostAddress());
            Pending p = forward(method, target, hdr.toString(), body);
            if (p == null) send(s, 503, "application/json", "{\"error\":\"err.offline\"}".getBytes(StandardCharsets.UTF_8));
            else send(s, p.status, p.type, p.body);
        } catch (Exception e) {
            try { s.close(); } catch (IOException x) { /* */ }
        }
    }

    static void send(Socket s, int status, String type, byte[] body) throws IOException {
        OutputStream o = s.getOutputStream();
        String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Status") + "\r\n"
                + "Content-Type: " + type.replace("\r", "").replace("\n", "") + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        o.write(head.getBytes(StandardCharsets.UTF_8));
        o.write(body);
        o.flush();
        s.close();
    }

    /** hands the request to the page that holds the data, waits for its answer */
    static Pending forward(String method, String url, String headers, byte[] body) {
        String id = UUID.randomUUID().toString();
        Pending p = new Pending();
        waits.put(id, p);
        final String js = "(typeof MizanServe==='function')?(MizanServe(" + JSONObject.quote(id) + "," + JSONObject.quote(method) + ","
                + JSONObject.quote(url) + "," + JSONObject.quote(headers) + "," + JSONObject.quote(Base64.encodeToString(body, Base64.NO_WRAP)) + "),'1'):'0'";
        long end = System.currentTimeMillis() + 90000;
        boolean sent = false;
        try {
            while (!sent && System.currentTimeMillis() < end - 60000) {
                final MainActivity a = MainActivity.live;
                if (a == null || a.web == null) { Thread.sleep(500); continue; }
                final CountDownLatch c = new CountDownLatch(1);
                final String[] res = {null};
                a.runOnUiThread(() -> {
                    try { a.web.evaluateJavascript(js, v -> { res[0] = v; c.countDown(); }); }
                    catch (Exception e) { c.countDown(); }
                });
                c.await(10, TimeUnit.SECONDS);
                if ("\"1\"".equals(res[0])) sent = true; else Thread.sleep(400);
            }
            if (!sent) return null;
            if (!p.done.await(Math.max(1000, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS)) return null;
            return p;
        } catch (InterruptedException e) {
            return null;
        } finally {
            waits.remove(id);
        }
    }

    static void reply(String id, int status, String type, String b64) {
        Pending p = waits.get(id);
        if (p == null) return;
        p.status = status;
        p.type = type == null ? "application/json" : type;
        try { p.body = Base64.decode(b64 == null ? "" : b64, Base64.DEFAULT); } catch (Exception e) { p.body = new byte[0]; }
        p.done.countDown();
    }

    /* ---------------- discovery ---------------- */
    void serveUdp() {
        while (running) {
            try {
                udp = new DatagramSocket(null);
                udp.setReuseAddress(true);
                udp.setBroadcast(true);
                udp.bind(new InetSocketAddress(UDP));
                byte[] buf = new byte[512];
                while (running) {
                    DatagramPacket pk = new DatagramPacket(buf, buf.length);
                    udp.receive(pk);
                    String msg = new String(pk.getData(), 0, pk.getLength(), StandardCharsets.UTF_8);
                    if (!msg.startsWith("MIZAN?")) continue;
                    JSONObject cfg = Config.get(this);
                    if (!"main".equals(cfg.optString("mode"))) continue;
                    JSONObject o = new JSONObject();
                    o.put("id", cfg.optString("id"));
                    o.put("name", Config.deviceName());
                    o.put("port", PORT);
                    byte[] out = ("MIZAN!" + o).getBytes(StandardCharsets.UTF_8);
                    udp.send(new DatagramPacket(out, out.length, pk.getAddress(), pk.getPort()));
                }
            } catch (Exception e) {
                if (!running) return;
                try { Thread.sleep(2000); } catch (InterruptedException x) { return; }
            } finally {
                try { if (udp != null) udp.close(); } catch (Exception e) { /* */ }
            }
        }
    }
}
