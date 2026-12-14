package com.omar.students;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public class MainActivity extends Activity {

    /* ===== مكان التحديثات على GitHub (المستودع لازم يكون Public) ===== */
    static final String REPO_RAW = "https://raw.githubusercontent.com/omartyassin-web/omar-students/main/update/";

    static final String HOST = "appassets.androidplatform.net";
    static final String START_URL = "https://" + HOST + "/app/index.html";
    static final int REQ_FILE = 11, REQ_MIC = 12;

    WebView web;
    SharedPreferences prefs;
    ValueCallback<Uri[]> fileCb;
    Uri camUri;
    SpeechRecognizer sr;
    boolean listening = false;
    final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#13113A"));
        getWindow().setNavigationBarColor(Color.parseColor("#13113A"));
        prefs = getSharedPreferences("ota", MODE_PRIVATE);
        syncBundledVersion();

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#13113A"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        // نفس العنوان دائماً (https://appassets...) حتى البيانات المحفوظة تبقى بعد كل تحديث
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/app/", this::serveAppFile)
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); }
                catch (ActivityNotFoundException e) { toast("ما كو تطبيق يفتح هذا الرابط"); }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                return openChooser(cb, p);
            }
        });

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        if (b != null) web.restoreState(b); else web.loadUrl(START_URL);

        checkUpdate(false);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (sr != null) { sr.destroy(); sr = null; }
        super.onDestroy();
    }

    /* ================= ملفات الصفحة: المحدّثة أولاً ثم المدمجة ================= */
    WebResourceResponse serveAppFile(@NonNull String path) {
        try {
            InputStream in;
            File f = new File(getFilesDir(), "app/" + path);
            if (f.exists()) in = new FileInputStream(f);
            else in = getAssets().open("app/" + path);
            String ext = MimeTypeMap.getFileExtensionFromUrl(path);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (path.endsWith(".html")) mime = "text/html";
            if (path.endsWith(".js")) mime = "application/javascript";
            if (path.endsWith(".json")) mime = "application/json";
            if (mime == null) mime = "application/octet-stream";
            return new WebResourceResponse(mime, "utf-8", in);
        } catch (Exception e) {
            return null;
        }
    }

    /* ================= التحديث الداخلي (OTA) ================= */
    int bundledVersion() {
        try (InputStream in = getAssets().open("app/version.json")) {
            return new JSONObject(new String(readAll(in), StandardCharsets.UTF_8)).optInt("version", 1);
        } catch (Exception e) { return 1; }
    }

    int currentVersion() { return prefs.getInt("ver", bundledVersion()); }

    // إذا انبنى APK أحدث من آخر تحديث منزّل، نعتمد النسخة المدمجة
    void syncBundledVersion() {
        int bv = bundledVersion();
        if (prefs.getInt("ver", 0) < bv) {
            new File(getFilesDir(), "app/index.html").delete();
            prefs.edit().putInt("ver", bv).apply();
        }
    }

    void checkUpdate(final boolean manual) {
        new Thread(() -> {
            try {
                String t = "?t=" + System.currentTimeMillis();
                JSONObject v = new JSONObject(new String(get(REPO_RAW + "version.json" + t), StandardCharsets.UTF_8));
                final int remote = v.optInt("version", 0);
                final String notes = v.optString("notes", "");
                if (remote <= currentVersion()) {
                    if (manual) ui.post(() -> toast("عندك آخر نسخة ✔ (" + currentVersion() + ")"));
                    return;
                }
                byte[] html = get(REPO_RAW + "index.html" + t);
                String head = new String(html, 0, Math.min(html.length, 600), StandardCharsets.UTF_8).toLowerCase();
                if (html.length < 2000 || !head.contains("<html")) throw new Exception("ملف التحديث غير صالح");
                File dir = new File(getFilesDir(), "app");
                dir.mkdirs();
                File tmp = new File(dir, "index.html.tmp");
                try (OutputStream o = new FileOutputStream(tmp)) { o.write(html); }
                File dst = new File(dir, "index.html");
                if (!tmp.renameTo(dst)) throw new Exception("تعذر حفظ التحديث");
                prefs.edit().putInt("ver", remote).apply();
                ui.post(() -> new AlertDialog.Builder(this)
                        .setTitle("تحديث جديد ✨ (نسخة " + remote + ")")
                        .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + "بياناتك ما تتأثر بالتحديث.")
                        .setPositiveButton("تحديث الآن", (d, w) -> { web.clearCache(false); web.loadUrl(START_URL); })
                        .setNegativeButton("لاحقاً", null)
                        .show());
            } catch (Exception e) {
                if (manual) ui.post(() -> toast("ما گدرت أفحص التحديث، تأكد من الإنترنت"));
            }
        }).start();
    }

    static byte[] get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setUseCaches(false);
        c.setRequestProperty("Cache-Control", "no-cache");
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) { return readAll(in); }
        } finally { c.disconnect(); }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }

    /* ================= اختيار ملف / تصوير ================= */
    boolean openChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams p) {
        if (fileCb != null) fileCb.onReceiveValue(null);
        fileCb = cb;
        camUri = null;
        String[] acc = p.getAcceptTypes();
        boolean image = acc != null && acc.length > 0 && acc[0] != null && acc[0].startsWith("image");

        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType(image ? "image/*" : "*/*");
        Intent chooser = Intent.createChooser(pick, image ? "صورة ورقة الدرجات" : "اختر الملف");

        if (image) {
            try {
                File f = File.createTempFile("grades_", ".jpg", getCacheDir());
                camUri = FileProvider.getUriForFile(this, getPackageName() + ".fp", f);
                Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                cam.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
                cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam});
            } catch (Exception ignored) { camUri = null; }
        }
        try {
            startActivityForResult(chooser, REQ_FILE);
        } catch (Exception e) {
            fileCb = null;
            toast("ما گدرت أفتح اختيار الملفات");
            return false;
        }
        return true;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK) {
            if (data != null && data.getData() != null) out = new Uri[]{data.getData()};
            else if (data != null && data.getClipData() != null && data.getClipData().getItemCount() > 0)
                out = new Uri[]{data.getClipData().getItemAt(0).getUri()};
            else if (camUri != null) out = new Uri[]{camUri};
        }
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    /* ================= الإدخال الصوتي ================= */
    void beginListen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("error", "unavailable"); return; }
        listening = true;
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float v) {}
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {}
                public void onEvent(int t, Bundle p) {}

                public void onPartialResults(Bundle p) {
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty()) js("partial", r.get(0));
                }

                public void onResults(Bundle p) {
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty()) js("final", r.get(0));
                    if (listening) ui.postDelayed(MainActivity.this::listenOnce, 150);
                }

                public void onError(int e) {
                    if (!listening) return;
                    if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        ui.postDelayed(MainActivity.this::listenOnce, 150);
                    } else if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                        ui.postDelayed(() -> { if (listening) { sr.cancel(); listenOnce(); } }, 400);
                    } else {
                        listening = false;
                        js("error", (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                                || e == SpeechRecognizer.ERROR_SERVER) ? "network"
                                : e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ? "not-allowed" : "unavailable");
                    }
                }
            });
        }
        listenOnce();
    }

    void listenOnce() {
        if (!listening || sr == null) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-IQ");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-IQ");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L);
        try { sr.startListening(i); } catch (Exception e) { listening = false; js("error", "unavailable"); }
    }

    void stopListen() {
        listening = false;
        if (sr != null) { try { sr.stopListening(); sr.cancel(); } catch (Exception ignored) {} }
        js("end", "");
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] p, @NonNull int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        if (req == REQ_MIC) {
            if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) beginListen();
            else js("error", "not-allowed");
        }
    }

    void js(String type, String text) {
        final String code = "window.nativeSpeech && window.nativeSpeech(" + JSONObject.quote(type) + "," + JSONObject.quote(text) + ")";
        ui.post(() -> web.evaluateJavascript(code, null));
    }

    /* ================= حفظ الملفات (نسخة احتياطية / إكسل) ================= */
    void saveFile(String name, String mime, String b64) {
        try {
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            Uri uri;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/إدارة طلابي");
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("insert");
                try (OutputStream o = getContentResolver().openOutputStream(uri)) { o.write(bytes); }
            } else {
                File f = new File(getCacheDir(), name);
                try (OutputStream o = new FileOutputStream(f)) { o.write(bytes); }
                uri = FileProvider.getUriForFile(this, getPackageName() + ".fp", f);
            }
            final Uri u = uri;
            ui.post(() -> new AlertDialog.Builder(this)
                    .setTitle("✔ انحفظ الملف")
                    .setMessage(Build.VERSION.SDK_INT >= 29
                            ? "انحفظ «" + name + "» داخل مجلد التنزيلات ← إدارة طلابي.\nتگدر هم ترسله لنفسك على واتساب أو Drive."
                            : "تگدر ترسله لنفسك على واتساب أو Drive حتى يبقى محفوظ.")
                    .setPositiveButton("مشاركة", (d, w) -> share(u, mime))
                    .setNegativeButton("تمام", null)
                    .show());
        } catch (Exception e) {
            ui.post(() -> toast("تعذر حفظ الملف"));
        }
    }

    void share(Uri u, String mime) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType(mime);
        s.putExtra(Intent.EXTRA_STREAM, u);
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(s, "مشاركة الملف")); } catch (Exception e) { toast("ما كو تطبيق للمشاركة"); }
    }

    void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }

    /* ================= الجسر بين الصفحة والتطبيق ================= */
    class Bridge {
        @JavascriptInterface
        public void startSpeech() {
            ui.post(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                else beginListen();
            });
        }

        @JavascriptInterface
        public void stopSpeech() { ui.post(MainActivity.this::stopListen); }

        @JavascriptInterface
        public void saveFile(String name, String mime, String b64) { MainActivity.this.saveFile(name, mime, b64); }

        @JavascriptInterface
        public void print(String title) {
            ui.post(() -> {
                PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                String job = (title == null || title.isEmpty()) ? "كشف الدرجات" : title;
                pm.print(job, web.createPrintDocumentAdapter(job), new PrintAttributes.Builder().build());
            });
        }

        @JavascriptInterface
        public void checkUpdate() { MainActivity.this.checkUpdate(true); }

        @JavascriptInterface
        public String appVersion() { return String.valueOf(currentVersion()); }
    }
}
