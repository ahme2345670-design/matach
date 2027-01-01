package com.ahmed.matach;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import android.util.Base64;

public class MainActivity extends Activity {

    // The app ships the site's own files inside the APK and serves them from a
    // virtual origin, so opening the app never depends on the hosted page.
    private static final String ASSET_HOST = "appassets.local";
    private static final String ASSET_URL = "https://appassets.local/index.html";
    // The app loads the live site, so a web deploy reaches it without a new APK.
    // The copy bundled in the APK stays as the offline fallback.
    private static final String LIVE_HOST = "ahme2345670-design.github.io";
    private static final String LIVE_URL = "https://ahme2345670-design.github.io/matach/";
    // Live JSON (tv.json / articles.json) is proxied from here at request time,
    // with the copy bundled in the APK as the fallback.
    private static final String LIVE_BASE = "https://ahme2345670-design.github.io/matach/";
    private static final String BG = "#0b1118";

    private WebView web;
    private ProgressBar bar;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor(BG));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor(BG));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " MatachApp/3.2");

        bar = new ProgressBar(this);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(110, 110);
        bp.gravity = Gravity.CENTER;

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                if (bar == null) return;
                if (p >= 100) { bar.setVisibility(View.GONE); }
                else { bar.setVisibility(View.VISIBLE); }
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r == null ? null : r.getUrl();
                if (u == null) return null;
                String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
                if (!host.equals(ASSET_HOST)) return null;
                String path = u.getPath();
                if (path == null || path.length() == 0 || path.equals("/")) path = "/index.html";
                if (path.startsWith("/data/")) {
                    WebResourceResponse live = fetchLive(path);
                    if (live != null) return live;
                }
                return asset(path);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return handle(r == null ? null : r.getUrl());
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (bar != null) bar.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r == null || !r.isForMainFrame()) return;
                String u = r.getUrl() == null ? "" : r.getUrl().toString();
                // the live site could not be reached: fall back to the copy in the APK
                if (u.startsWith("https://" + LIVE_HOST)) web.loadUrl(ASSET_URL);
                else showOffline();
            }
        });

        web.addJavascriptInterface(new ShareBridge(), "ShareBridge");
        web.addJavascriptInterface(new FavBridge(), "FavBridge");

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(bar, bp);
        setContentView(root);
        web.loadUrl(LIVE_URL);
    }

    private WebResourceResponse asset(String path) {
        try {
            InputStream in = getAssets().open(path.substring(1));
            return new WebResourceResponse(mimeOf(path), encodingOf(path), in);
        } catch (Exception e) {
            return null;
        }
    }

    private WebResourceResponse fetchLive(String path) {
        HttpURLConnection c = null;
        try {
            String url = LIVE_BASE + path.substring(1);
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("Cache-Control", "no-store");
            if (c.getResponseCode() != 200) { c.disconnect(); return null; }
            return new WebResourceResponse(mimeOf(path), "UTF-8", c.getInputStream());
        } catch (Exception e) {
            if (c != null) c.disconnect();
            return null;
        }
    }

    private String mimeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }

    private String encodingOf(String path) {
        String m = mimeOf(path);
        if (m.startsWith("text/") || m.equals("application/json")
                || m.equals("application/javascript") || m.equals("image/svg+xml")) {
            return "UTF-8";
        }
        return null;
    }

    private boolean handle(Uri u) {
        if (u == null) return false;
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
        if (scheme.equals("http") || scheme.equals("https")) {
            if (host.equals(ASSET_HOST)) return false;   // our own bundled pages
            if (host.equals(LIVE_HOST)) return false;    // the live site stays in the app
            openExternal(u);                             // news links, match pages, apk
            return true;
        }
        openExternal(u);
        return true;
    }

    private void openExternal(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) { }
    }

    private void showOffline() {
        if (bar != null) bar.setVisibility(View.GONE);
        String html = "<!doctype html><html dir='rtl' lang='ar'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'></head>"
            + "<body style='margin:0;background:" + BG + ";color:#f3f6fa;font-family:system-ui,sans-serif;"
            + "text-align:center;padding-top:32vh'>"
            + "<div style='font-size:2rem;font-weight:800'>الماتش ⚽</div>"
            + "<p style='color:#93a3b8;margin:10px 0 22px'>مفيش نت دلوقتي، جرب تاني</p>"
            + "<a href='" + ASSET_URL + "' style='display:inline-block;background:#16a34a;color:#fff;"
            + "text-decoration:none;font-weight:700;padding:12px 26px;border-radius:12px'>إعادة المحاولة</a>"
            + "</body></html>";
        web.loadDataWithBaseURL(ASSET_URL, html, "text/html", "UTF-8", null);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 71 && web != null) {
            boolean granted = res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            web.evaluateJavascript("window.__notifPermission=" + granted, null);
        }
    }

    /** Favourites + notification settings, mirrored from the page into prefs. */
    public class FavBridge {
        @JavascriptInterface
        public void save(String json) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(json == null ? "{}" : json);
                org.json.JSONArray teams = o.optJSONArray("teams");
                boolean goals = o.optBoolean("goals", true);
                boolean kickoff = o.optBoolean("kickoff", true);
                boolean remind = o.optBoolean("remind", true);
                getSharedPreferences(MatchWatch.PREFS, MODE_PRIVATE).edit()
                        .putString("teams", teams == null ? "[]" : teams.toString())
                        .putBoolean("goals", goals)
                        .putBoolean("kickoff", kickoff)
                        .putBoolean("remind", remind)
                        .apply();
                MatchWatch.ensureChannel(MainActivity.this);
                boolean active = teams != null && teams.length() > 0 && (goals || kickoff || remind);
                MatchWatch.schedule(MainActivity.this, active);
            } catch (Exception e) { }
        }

        @JavascriptInterface
        public void askNotifications() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 71);
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void notify(String title, String body) {
            MatchWatch.post(MainActivity.this, title, body, (int) (System.currentTimeMillis() % 100000));
        }

        @JavascriptInterface
        public String favourites() {
            return getSharedPreferences(MatchWatch.PREFS, MODE_PRIVATE).getString("teams", "[]");
        }
    }

    public class ShareBridge {
        @JavascriptInterface
        public void shareImage(String dataUrl, String text) {
            try {
                String b64 = dataUrl == null ? "" : dataUrl;
                int comma = b64.indexOf(',');
                if (comma > 0) b64 = b64.substring(comma + 1);
                byte[] png = Base64.decode(b64, Base64.DEFAULT);
                File dir = new File(getCacheDir(), "share");
                if (!dir.exists()) dir.mkdirs();
                String name = "matach-" + System.currentTimeMillis() + ".png";
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(png);
                fo.close();
                Uri uri = Uri.parse("content://com.ahmed.matach.share/" + name);
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("image/png");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                if (text != null && text.length() > 0) send.putExtra(Intent.EXTRA_TEXT, text);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "شارك الماتش"));
            } catch (Exception e) { }
        }
    }
}
