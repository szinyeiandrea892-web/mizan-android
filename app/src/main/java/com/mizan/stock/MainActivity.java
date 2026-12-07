package com.mizan.stock;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * Mizan Stock for Android: the whole program runs inside this WebView (assets/www/index.html).
 * The database lives in the app's private storage (files/mizan.db, previous version kept as mizan.db.prev);
 * backups are written to files/backups and copied to Documents/MizanStock (kept after uninstall).
 */
public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    static final String START = "https://" + HOST + "/index.html";
    static final int REQ_FILE = 7, REQ_PERM = 8;

    static volatile MainActivity live;
    WebView web;
    ValueCallback<Uri[]> fileCb;
    final ExecutorService net = Executors.newCachedThreadPool();
    final ArrayList<WebView> printing = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        live = this;
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setTextZoom(100);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "MizanNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String p = u.getPath();
                if (p == null || p.equals("/") || p.isEmpty()) p = "/index.html";
                try {
                    InputStream in = getAssets().open("www" + p);
                    return new WebResourceResponse(mime(p), "utf-8", in);
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { toast("Impossible d'ouvrir le lien."); }
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                recreate();
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                String[] acc = params.getAcceptTypes();
                String type = "*/*";
                if (acc != null && acc.length > 0 && acc[0] != null && acc[0].startsWith("image")) type = "image/*";
                i.setType(type);
                if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(Intent.createChooser(i, "Choisir un fichier"), REQ_FILE); }
                catch (Exception e) { fileCb = null; return false; }
                return true;
            }
        });
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        if ("main".equals(Config.get(this).optString("mode"))) startServer();
        web.loadUrl(START);
    }

    void startServer() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_PERM + 1);
        try { MizanService.start(this); } catch (Exception e) { toast("Le serveur du téléphone principal n'a pas pu démarrer : " + e.getMessage()); }
    }

    @Override
    protected void onDestroy() {
        if (live == this) live = null;
        net.shutdown();
        super.onDestroy();
    }

    void js(final String code) { runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); }); }

    static String q(String s) { return JSONObject.quote(s == null ? "" : s); }

    static String mime(String p) {
        p = p.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE) {
            if (fileCb == null) return;
            Uri[] out = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    out = new Uri[n];
                    for (int k = 0; k < n; k++) out[k] = data.getClipData().getItemAt(k).getUri();
                } else if (data.getData() != null) out = new Uri[]{data.getData()};
            }
            fileCb.onReceiveValue(out);
            fileCb = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("(window.MizanBack && window.MizanBack()) ? '1' : '0'", v -> {
            if (!"\"1\"".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onPause() {
        if (web != null) web.evaluateJavascript("window.MizanFlush && window.MizanFlush()", null);
        super.onPause();
    }


    void toast(final String m) { runOnUiThread(() -> Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show()); }

    /* ---------------- files ---------------- */
    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return bo.toByteArray();
    }

    static void writeSync(File f, byte[] data) throws IOException {
        FileOutputStream fo = new FileOutputStream(f);
        try { fo.write(data); fo.flush(); fo.getFD().sync(); } finally { fo.close(); }
    }

    File priv(String rel) {
        if (rel == null || rel.contains("..")) throw new IllegalArgumentException("bad path");
        return new File(getFilesDir(), rel);
    }

    File backupsDir() { File d = new File(getFilesDir(), "backups"); d.mkdirs(); return d; }

    static boolean okName(String n) { return n != null && n.matches("[\\w.-]+"); }

    /** copy to Documents/MizanStock (stays after uninstall) */
    boolean publicCopy(String name, byte[] data, String dir, String mimeType) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContentResolver();
                Uri coll = Environment.DIRECTORY_DOWNLOADS.equals(dir) ? MediaStore.Downloads.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, dir + "/MizanStock");
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri u = cr.insert(coll, cv);
                if (u == null) return false;
                OutputStream os = cr.openOutputStream(u);
                if (os == null) return false;
                try { os.write(data); os.flush(); } finally { os.close(); }
                cv.clear();
                cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(u, cv, null, null);
                return true;
            } else {
                File d = new File(Environment.getExternalStoragePublicDirectory(dir), "MizanStock");
                d.mkdirs();
                writeSync(new File(d, name), data);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    void publicDelete(String name) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                getContentResolver().delete(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{name, Environment.DIRECTORY_DOCUMENTS + "/MizanStock%"});
            } else {
                new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "MizanStock"), name).delete();
            }
        } catch (Exception e) { /* ignore */ }
    }

    /* ---------------- JavaScript bridge ---------------- */
    class Bridge {
        @JavascriptInterface
        public String readFile(String rel) {
            try {
                File f = priv(rel);
                if (!f.exists()) return "";
                return Base64.encodeToString(readAll(new FileInputStream(f)), Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public synchronized boolean writeFile(String rel, String b64) {
            try {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                File f = priv(rel);
                File parent = f.getParentFile();
                if (parent != null) parent.mkdirs();
                File tmp = new File(f.getPath() + ".tmp");
                writeSync(tmp, data);
                if (rel.equals("mizan.db") && f.exists()) {
                    File prev = new File(f.getPath() + ".prev");
                    prev.delete();
                    if (!f.renameTo(prev)) f.delete();
                } else f.delete();
                return tmp.renameTo(f);
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean deleteFile(String rel) {
            try { return priv(rel).delete(); } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String listFiles(String dir) {
            JSONArray a = new JSONArray();
            try {
                File[] l = priv(dir).listFiles();
                if (l != null) for (File f : l) if (f.isFile() && !f.getName().endsWith(".tmp")) a.put(f.getName());
            } catch (Exception e) { /* empty */ }
            return a.toString();
        }

        @JavascriptInterface
        public synchronized boolean backupSave(String name, String b64) {
            if (!okName(name)) return false;
            try {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                File tmp = new File(backupsDir(), name + ".tmp");
                writeSync(tmp, data);
                File f = new File(backupsDir(), name);
                f.delete();
                boolean ok = tmp.renameTo(f);
                publicCopy(name, data, Environment.DIRECTORY_DOCUMENTS, "application/octet-stream");
                return ok;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String backupList() {
            JSONArray a = new JSONArray();
            File[] l = backupsDir().listFiles();
            if (l == null) return "[]";
            Arrays.sort(l, (x, y) -> y.getName().compareTo(x.getName()));
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
            for (File f : l) {
                if (!f.getName().endsWith(".db")) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", f.getName());
                    o.put("date", fmt.format(new Date(f.lastModified())));
                    o.put("size", f.length());
                    a.put(o);
                } catch (Exception e) { /* skip */ }
            }
            return a.toString();
        }

        @JavascriptInterface
        public String backupRead(String name) {
            if (!okName(name)) return "";
            try {
                File f = new File(backupsDir(), name);
                if (!f.exists()) return "";
                return Base64.encodeToString(readAll(new FileInputStream(f)), Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public boolean backupDelete(String name) {
            if (!okName(name)) return false;
            boolean r = new File(backupsDir(), name).delete();
            publicDelete(name);
            return r;
        }

        @JavascriptInterface
        public boolean saveDownload(String name, String b64, String mimeType) {
            if (!okName(name)) return false;
            try {
                return publicCopy(name, Base64.decode(b64, Base64.DEFAULT), Environment.DIRECTORY_DOWNLOADS, mimeType == null ? "application/octet-stream" : mimeType);
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void print(final String html, final String title, final boolean ticket) {
            runOnUiThread(() -> {
                final WebView pw = new WebView(MainActivity.this);
                printing.add(pw);
                pw.setWebViewClient(new WebViewClient() {
                    boolean done = false;

                    @Override
                    public void onPageFinished(WebView view, String url) {
                        if (done) return;
                        done = true;
                        try {
                            PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                            String t = (title == null || title.isEmpty()) ? "Mizan Stock" : title;
                            PrintDocumentAdapter ad = view.createPrintDocumentAdapter(t);
                            PrintAttributes.Builder b = new PrintAttributes.Builder();
                            if (ticket) b.setMediaSize(new PrintAttributes.MediaSize("MZ_TICKET_80", "Ticket 80 mm", 3150, 11690));
                            pm.print(t, ad, b.build());
                        } catch (Exception e) { toast("Impression impossible : " + e.getMessage()); }
                        view.postDelayed(() -> printing.remove(pw), 120000);
                    }
                });
                pw.loadDataWithBaseURL("https://" + HOST + "/", html, "text/html", "utf-8", null);
            });
        }

        @JavascriptInterface
        public String version() { return "1.0.0"; }

        /* ----- several phones ----- */
        @JavascriptInterface
        public String getConfig() { return Config.get(MainActivity.this).toString(); }

        @JavascriptInterface
        public boolean setConfig(String json) {
            boolean ok = Config.set(MainActivity.this, json);
            final boolean main = "main".equals(Config.get(MainActivity.this).optString("mode"));
            runOnUiThread(() -> { if (main) startServer(); else MizanService.stop(MainActivity.this); });
            return ok;
        }

        @JavascriptInterface
        public String localIps() {
            JSONArray a = new JSONArray();
            try {
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InetAddress ad : Collections.list(ni.getInetAddresses()))
                        if (ad instanceof Inet4Address && !ad.isLoopbackAddress()) a.put(ad.getHostAddress());
                }
            } catch (Exception e) { /* none */ }
            return a.toString();
        }

        @JavascriptInterface
        public void reply(String id, int status, String type, String b64) { MizanService.reply(id, status, type, b64); }

        @JavascriptInterface
        public void httpAsync(final String id, final String url, final String method, final String headers, final String b64) {
            net.execute(() -> {
                int status = 0;
                String type = "";
                byte[] out = new byte[0];
                HttpURLConnection c = null;
                try {
                    byte[] body = Base64.decode(b64 == null ? "" : b64, Base64.DEFAULT);
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(4000);
                    c.setReadTimeout(95000);
                    c.setUseCaches(false);
                    c.setRequestMethod(method);
                    JSONObject h = new JSONObject(headers == null ? "{}" : headers);
                    Iterator<String> it = h.keys();
                    while (it.hasNext()) { String k = it.next(); c.setRequestProperty(k, h.optString(k)); }
                    c.setRequestProperty("x-mz-name", Config.deviceName());
                    if (!"GET".equals(method)) {
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(body.length);
                        OutputStream os = c.getOutputStream();
                        os.write(body);
                        os.close();
                    }
                    status = c.getResponseCode();
                    type = c.getContentType() == null ? "" : c.getContentType();
                    InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                    if (in != null) out = readAll(in);
                } catch (Exception e) {
                    status = 0;
                } finally {
                    if (c != null) c.disconnect();
                }
                js("window.MizanHttpDone && window.MizanHttpDone(" + q(id) + "," + status + "," + q(type) + "," + q(Base64.encodeToString(out, Base64.NO_WRAP)) + ")");
            });
        }

        @JavascriptInterface
        public void discover() {
            net.execute(() -> {
                JSONArray found = new JSONArray();
                ArrayList<String> ids = new ArrayList<>();
                DatagramSocket ds = null;
                try {
                    ds = new DatagramSocket();
                    ds.setBroadcast(true);
                    ds.setSoTimeout(300);
                    byte[] ask = "MIZAN?".getBytes(StandardCharsets.UTF_8);
                    ArrayList<InetAddress> targets = new ArrayList<>();
                    targets.add(InetAddress.getByName("255.255.255.255"));
                    for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                    }
                    long end = System.currentTimeMillis() + 2500;
                    int round = 0;
                    while (System.currentTimeMillis() < end) {
                        if (round++ % 3 == 0) for (InetAddress t : targets) {
                            try { ds.send(new DatagramPacket(ask, ask.length, t, MizanService.UDP)); } catch (Exception e) { /* next */ }
                        }
                        try {
                            byte[] buf = new byte[1024];
                            DatagramPacket pk = new DatagramPacket(buf, buf.length);
                            ds.receive(pk);
                            String m = new String(pk.getData(), 0, pk.getLength(), StandardCharsets.UTF_8);
                            if (!m.startsWith("MIZAN!")) continue;
                            JSONObject o = new JSONObject(m.substring(6));
                            String oid = o.optString("id");
                            if (ids.contains(oid)) continue;
                            ids.add(oid);
                            o.put("host", pk.getAddress().getHostAddress());
                            found.put(o);
                        } catch (java.net.SocketTimeoutException e) { /* keep listening */ }
                    }
                } catch (Exception e) { /* nothing found */ }
                finally { if (ds != null) ds.close(); }
                js("window.MizanDiscovered && window.MizanDiscovered(" + q(found.toString()) + ")");
            });
        }
    }
}
