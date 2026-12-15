package fit.daft.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewAssetLoader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The app's page with no window, for a background run while the app is closed
 * (BackgroundWorker): a WebView of its own, never shown, loading the bundled
 * src/background.html at the app's own origin (https://localhost, as
 * Capacitor serves it), so it shares the app's IndexedDB and localStorage.
 *
 * There is no Capacitor bridge here (one needs an Activity). The page reaches
 * the few native parts its jobs need through window.DaftHeadless
 * (src/platform/android/plugins.js):
 *
 *   KeyVault.open/seal         the rider's key, through the same Keystore key
 *   Notify.show/setChannels/checkPermissions
 *   BackupFolder.status/list/remove/writeWhole
 *   Http.request               the connectors' requests (no CORS, as CapacitorHttp)
 *   done(json)                 the run is over
 */
final class HeadlessRunner {

    private static final String TAG = "DaftHeadless";
    static final String ORIGIN_HOST = "localhost";
    private static final int MAX_HTTP_BYTES = 64 * 1024 * 1024;

    private HeadlessRunner() {}

    /** The MIME type of a bundled file; module scripts must be JavaScript. */
    static String mimeOf(String path) {
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "text/javascript";
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json") || p.endsWith(".webmanifest")) return "application/json";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    /** A bundled path the page may load: no way out of the app's web files. */
    static boolean isSafePath(String path) {
        if (path == null || path.isEmpty()) return false;
        return !path.contains("..") && !path.startsWith("/") && !path.contains("\\");
    }

    /** Only the app's own origin, over https. */
    static boolean isOwnOrigin(Uri uri) {
        return uri != null && "https".equals(uri.getScheme()) && ORIGIN_HOST.equals(uri.getHost());
    }

    /**
     * Opens the page, waits for its done() or the timeout, and closes it.
     * The run's result JSON, or null when it gave none in time.
     */
    private static final AtomicReference<CountDownLatch> RUNNING = new AtomicReference<>(null);

    /**
     * The app came to the front: the page with no window stops at once, so the
     * two never work on the same database together. Its run lock stays until it
     * expires, so the app's page won't start a second background run meanwhile.
     */
    static void stop() {
        CountDownLatch running = RUNNING.get();
        if (running != null) running.countDown();
    }

    static String run(Context context, String reason, long timeoutMs) {
        Context app = context.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        CountDownLatch latch = new CountDownLatch(1);
        RUNNING.set(latch);
        AtomicReference<String> result = new AtomicReference<>(null);
        AtomicReference<WebView> view = new AtomicReference<>(null);
        ExecutorService work = Executors.newSingleThreadExecutor();
        main.post(() -> {
            try {
                WebView wv = new WebView(app);
                view.set(wv);
                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setAllowFileAccess(false);
                s.setAllowContentAccess(false);
                WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                    .setDomain(ORIGIN_HOST)
                    .addPathHandler("/", path -> {
                        if (!isSafePath(path)) return null;
                        try {
                            InputStream in = app.getAssets().open("public/" + path);
                            return new WebResourceResponse(mimeOf(path), "utf-8", in);
                        } catch (Exception e) {
                            return null;
                        }
                    })
                    .build();
                wv.setWebViewClient(new WebViewClient() {
                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                        return loader.shouldInterceptRequest(req.getUrl());
                    }

                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        return !isOwnOrigin(req.getUrl()); // the page never goes elsewhere
                    }
                });
                wv.addJavascriptInterface(new Bridge(app, wv, main, work, json -> {
                    result.compareAndSet(null, json == null ? "{}" : json);
                    latch.countDown();
                }), "DaftHeadless");
                wv.loadUrl("https://" + ORIGIN_HOST + "/background.html?reason=" + Uri.encode(reason));
            } catch (Exception e) {
                Log.w(TAG, "could not open the page", e);
                latch.countDown();
            }
        });
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        main.post(() -> {
            WebView wv = view.getAndSet(null);
            if (wv == null) return;
            try {
                wv.stopLoading();
                wv.removeJavascriptInterface("DaftHeadless");
                wv.destroy();
            } catch (Exception ignored) {
                // gone already
            }
        });
        RUNNING.compareAndSet(latch, null);
        work.shutdown();
        return result.get();
    }

    interface Done {
        void done(String json);
    }

    /** window.DaftHeadless: each call answered through window.__daftHeadlessReply(id, ok, json). */
    static final class Bridge {
        private final Context ctx;
        private final WebView wv;
        private final Handler main;
        private final ExecutorService work;
        private final Done onDone;

        Bridge(Context ctx, WebView wv, Handler main, ExecutorService work, Done onDone) {
            this.ctx = ctx;
            this.wv = wv;
            this.main = main;
            this.work = work;
            this.onDone = onDone;
        }

        @JavascriptInterface
        public void done(String json) {
            onDone.done(json);
        }

        @JavascriptInterface
        public void call(String plugin, String method, String options, String id) {
            work.execute(() -> {
                boolean ok = true;
                String out;
                try {
                    out = handle(ctx, plugin, method, new JSONObject(options == null || options.isEmpty() ? "{}" : options)).toString();
                } catch (Exception e) {
                    ok = false;
                    String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    out = "{\"message\":" + JSONObject.quote(msg) + "}";
                }
                String js = "window.__daftHeadlessReply&&window.__daftHeadlessReply(" + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(out) + ")";
                main.post(() -> {
                    try { wv.evaluateJavascript(js, null); } catch (Exception ignored) { /* destroyed */ }
                });
            });
        }
    }

    /** One native call of the page with no window. */
    static JSONObject handle(Context ctx, String plugin, String method, JSONObject o) throws Exception {
        String what = plugin + "." + method;
        switch (what) {
            case "KeyVault.open":
                return new JSONObject().put("text", KeyVaultPlugin.openText(o.getString("data")));
            case "KeyVault.seal":
                return new JSONObject().put("data", KeyVaultPlugin.sealText(o.getString("text")));
            case "Notify.setChannels": {
                JSONArray list = o.optJSONArray("channels");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject c = list.getJSONObject(i);
                    String id = NotifyPlugin.channelId(c.optString("id"));
                    if (id != null) NotifyPlugin.ensureChannel(ctx, id, NotifyPlugin.clip(c.optString("name", c.optString("id")), 40), NotifyPlugin.clip(c.optString("description"), 200));
                }
                return new JSONObject();
            }
            case "Notify.show":
                return new JSONObject().put("shown", NotifyPlugin.showNotification(ctx, o.optString("kind"), o.optString("title"),
                    o.optString("body"), o.optString("open"), o.optString("tag")));
            case "Notify.checkPermissions":
            case "Notify.requestPermissions": // no window to ask from: the state as it is
                return new JSONObject().put("notifications", notificationState(ctx));
            case "Notify.takeOpened":
                return new JSONObject();
            case "BackupFolder.status": {
                Uri tree = BackupFolderPlugin.tree(ctx);
                return new JSONObject().put("ready", tree != null).put("label", tree == null ? JSONObject.NULL : BackupFolderPlugin.label(tree));
            }
            case "BackupFolder.list":
                return new JSONObject().put("names", new JSONArray(BackupFolderPlugin.backupNames(ctx)));
            case "BackupFolder.remove":
                BackupFolderPlugin.removeBackup(ctx, o.getString("name"));
                return new JSONObject();
            case "BackupFolder.writeWhole":
                BackupFolderPlugin.writeWhole(ctx, o.getString("name"), Base64.decode(o.getString("data"), Base64.NO_WRAP));
                return new JSONObject();
            case "Http.request":
                return http(o);
            default:
                throw new UnsupportedOperationException("Not available in the background: " + what);
        }
    }

    static String notificationState(Context ctx) {
        boolean enabled = NotificationManagerCompat.from(ctx).areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return "prompt";
        }
        return enabled ? "granted" : "denied";
    }

    /** Only https to other hosts: the connectors' services. */
    static boolean isAllowedHttpUrl(String url) {
        try {
            URL u = new URL(url);
            return "https".equals(u.getProtocol()) && u.getHost() != null && !u.getHost().isEmpty() && !ORIGIN_HOST.equals(u.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    /** A request for the connectors: {url, method, headers, body} -> {status, headers, data (base64)}. */
    static JSONObject http(JSONObject o) throws Exception {
        String url = o.getString("url");
        if (!isAllowedHttpUrl(url)) throw new IllegalArgumentException("Not an https address.");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(20_000);
            c.setReadTimeout(30_000);
            c.setRequestMethod(o.optString("method", "GET").toUpperCase(Locale.ROOT));
            JSONObject headers = o.optJSONObject("headers");
            if (headers != null) {
                for (Iterator<String> it = headers.keys(); it.hasNext(); ) {
                    String k = it.next();
                    c.setRequestProperty(k, headers.optString(k));
                }
            }
            String body = o.isNull("body") ? null : o.optString("body", null);
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            JSONObject outHeaders = new JSONObject();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                if (h.getKey() == null || h.getValue() == null || h.getValue().isEmpty()) continue;
                outHeaders.put(h.getKey().toLowerCase(Locale.ROOT), String.join(", ", h.getValue()));
            }
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] bytes = new byte[0];
            if (in != null) {
                try (InputStream s = in; ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
                    byte[] chunk = new byte[64 * 1024];
                    int n;
                    while ((n = s.read(chunk)) > 0) {
                        if (buf.size() + n > MAX_HTTP_BYTES) throw new IllegalStateException("Answer too large.");
                        buf.write(chunk, 0, n);
                    }
                    bytes = buf.toByteArray();
                }
            }
            return new JSONObject().put("status", status).put("headers", outHeaders).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP));
        } finally {
            c.disconnect();
        }
    }
}
