package com.rdr2.prdrconverter;

import android.app.Activity;
import android.app.WallpaperManager;
import java.nio.file.Files;
import java.util.Arrays;
import java.net.HttpURLConnection;
import java.net.URL;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.*;
import java.io.*;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private final ArrayList<Uri> pending = new ArrayList<>();
    private boolean ready = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF0B0716);
        getWindow().setNavigationBarColor(0xFF0B0716);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        web.setBackgroundColor(0xFF0B0716);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String u) { ready = true; flush(); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                chooser = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, 7);
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        takeShare(getIntent());
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (chooser == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && d != null) {
            if (d.getClipData() != null) {
                out = new Uri[d.getClipData().getItemCount()];
                for (int k = 0; k < out.length; k++) out[k] = d.getClipData().getItemAt(k).getUri();
            } else if (d.getData() != null) out = new Uri[]{d.getData()};
        }
        chooser.onReceiveValue(out);
        chooser = null;
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); takeShare(i); }

    private void takeShare(Intent i) {
        if (i == null) return;
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) pending.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) pending.addAll(l);
        }
        flush();
    }

    private void flush() {
        if (!ready || pending.isEmpty()) return;
        for (Uri u : pending) {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                String b64 = Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
                web.evaluateJavascript("addIncoming(" + quote(name(u)) + ",'" + b64 + "')", null);
            } catch (Exception ignored) {}
        }
        pending.clear();
    }

    private String name(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return "PRDR_shared";
    }

    private static String quote(String s) { return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"; }

    private Uri store(String name, String mime, String b64) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, mime);
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RDR2 Photos");
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri out = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        try (OutputStream os = getContentResolver().openOutputStream(out)) { os.write(Base64.decode(b64, Base64.DEFAULT)); }
        v.clear();
        v.put(MediaStore.Images.Media.IS_PENDING, 0);
        getContentResolver().update(out, v, null, null);
        return out;
    }

    class Bridge {
        @JavascriptInterface public boolean save(String name, String mime, String b64) {
            try { store(name, mime, b64); return true; } catch (Exception e) { return false; }
        }
        @JavascriptInterface public void share(String name, String mime, String b64) {
            try {
                Uri u = store(name, mime, b64);
                Intent i = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(Intent.createChooser(i, "Share photo")));
            } catch (Exception ignored) {}
        }
        private File dir() { File d = new File(getFilesDir(), "gallery"); d.mkdirs(); return d; }
        @JavascriptInterface public void persist(String id, String b64, String json) {
            try { Files.write(new File(dir(), id + ".jpg").toPath(), Base64.decode(b64, Base64.DEFAULT));
                  Files.write(new File(dir(), id + ".json").toPath(), json.getBytes("UTF-8")); } catch (Exception ignored) {}
        }
        @JavascriptInterface public void meta(String id, String json) {
            try { Files.write(new File(dir(), id + ".json").toPath(), json.getBytes("UTF-8")); } catch (Exception ignored) {}
        }
        @JavascriptInterface public String list() {
            StringBuilder sb = new StringBuilder("[");
            File[] fs = dir().listFiles((d, n) -> n.endsWith(".json"));
            if (fs != null) {
                Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
                for (File f : fs) try {
                    String j = new String(Files.readAllBytes(f.toPath()), "UTF-8");
                    if (sb.length() > 1) sb.append(',');
                    sb.append(j);
                } catch (Exception ignored) {}
            }
            return sb.append(']').toString();
        }
        @JavascriptInterface public String load(String id) {
            try { return Base64.encodeToString(Files.readAllBytes(new File(dir(), id + ".jpg").toPath()), Base64.NO_WRAP); }
            catch (Exception e) { return ""; }
        }
        @JavascriptInterface public void remove(String id) {
            new File(dir(), id + ".jpg").delete(); new File(dir(), id + ".json").delete();
        }
        @JavascriptInterface public void wallpaper(String b64, int which) {
            new Thread(() -> {
                String msg;
                try {
                    WallpaperManager.getInstance(MainActivity.this)
                        .setStream(new ByteArrayInputStream(Base64.decode(b64, Base64.DEFAULT)), null, true, which);
                    msg = "✓ Wallpaper set";
                } catch (Exception e) { msg = "✗ Could not set wallpaper"; }
                String m = msg;
                web.post(() -> web.evaluateJavascript("toast('" + m + "')", null));
            }).start();
        }
        @JavascriptInterface public String http(String url) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(60000);
                if (c.getResponseCode() != 200) return "ERR:HTTP " + c.getResponseCode();
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
                }
            } catch (Exception e) { return "ERR:" + e.getMessage(); }
        }
        private final ArrayList<Uri> drive = new ArrayList<>();
        @JavascriptInterface public void driveAdd(String name, String mime, String b64) {
            try { drive.add(store(name, mime, b64)); } catch (Exception ignored) {}
        }
        @JavascriptInterface public void driveSend() {
            ArrayList<Uri> l = new ArrayList<>(drive); drive.clear();
            if (l.isEmpty()) return;
            Intent i = new Intent(l.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (l.size() == 1) i.putExtra(Intent.EXTRA_STREAM, l.get(0)); else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, l);
            i.setPackage("com.google.android.apps.docs");
            runOnUiThread(() -> {
                try { startActivity(i); }
                catch (Exception e) { i.setPackage(null); startActivity(Intent.createChooser(i, "Upload to")); }
            });
        }
        @JavascriptInterface public String pref(String k) { return getSharedPreferences("p", 0).getString(k, ""); }
        @JavascriptInterface public void setPref(String k, String v) { getSharedPreferences("p", 0).edit().putString(k, v).apply(); }
        @JavascriptInterface public void haptic() { web.post(() -> web.performHapticFeedback(1)); }
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("closeViewer()", r -> { if (!"true".equals(r)) MainActivity.super.onBackPressed(); });
    }
}
