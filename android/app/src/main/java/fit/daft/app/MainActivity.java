package fit.daft.app;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {

    private static final int MAX_DEEP_LINK = 8192;
    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(
        Arrays.asList("pair", "circle", "challenge", "cp", "club")
    );

    private final Object deepLinkLock = new Object();
    private String pendingDeepLink = null;
    private Uri pendingFileUri = null;
    private String pendingFileName = null;
    private String pendingNotifyOpen = null;

    /**
     * The name an opened or shared file is imported under: its own name when it
     * ends in .fit, .gpx or .tcx, else one from its type (chat apps send .fit as
     * octet-stream: the app checks the bytes). null for any other file.
     */
    static String openedFileName(String name, String mime) {
        String n = name == null ? "" : name.trim().replaceAll("[\\\\/\\p{Cntrl}]", "_");
        if (n.length() > 120) n = n.substring(n.length() - 120);
        if (n.toLowerCase(Locale.ROOT).matches(".*\\.(fit|gpx|tcx)$")) return n;
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String base = n.isEmpty() ? "activity" : n;
        if (m.equals("application/gpx+xml")) return base + ".gpx";
        if (m.equals("application/vnd.garmin.tcx+xml")) return base + ".tcx";
        if (m.equals("application/vnd.ant.fit") || m.equals("application/fit") || m.equals("application/x-fit")
            || m.equals("application/octet-stream")) return base + ".fit";
        return null;
    }

    /** The opened or shared file waiting for the app: {uri, name}, cleared. */
    public Object[] takePendingFile() {
        synchronized (deepLinkLock) {
            Object[] out = pendingFileUri == null ? null : new Object[] { pendingFileUri, pendingFileName };
            pendingFileUri = null;
            pendingFileName = null;
            return out;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
            // no name: the type gives one
        }
        return uri.getLastPathSegment();
    }

    private void captureFile(Intent intent, boolean dispatchIfReady) {
        if (intent == null) return;
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) uri = intent.getData();
        else if (Intent.ACTION_SEND.equals(intent.getAction())) uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) return;
        String mime = intent.getType() != null ? intent.getType() : getContentResolver().getType(uri);
        String name = openedFileName(displayName(uri), mime);
        if (name == null) return;
        synchronized (deepLinkLock) {
            pendingFileUri = uri;
            pendingFileName = name;
        }
        if (dispatchIfReady && getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().evaluateJavascript(
                "window.__daftDeepLinkReady&&window.dispatchEvent(new CustomEvent('daft:openfile'))", null);
        }
    }

    static String sanitizeDeepLinkUrl(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > MAX_DEEP_LINK) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c < 0x20 || c == 0x7f) return null;
        }
        int schemeEnd = s.indexOf("://");
        if (schemeEnd <= 0 || !"daftfit".equalsIgnoreCase(s.substring(0, schemeEnd))) return null;
        String rest = s.substring(schemeEnd + 3);
        int qAt = rest.indexOf('?');
        if (qAt <= 0 || qAt == rest.length() - 1) return null;
        String host = rest.substring(0, qAt).toLowerCase(Locale.ROOT);
        if (!ALLOWED_HOSTS.contains(host)) return null;
        return "daftfit://" + host + rest.substring(qAt);
    }

    static String sanitizeDeepLink(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
        return sanitizeDeepLinkUrl(intent.getDataString());
    }

    public String takePendingDeepLink() {
        synchronized (deepLinkLock) {
            String url = pendingDeepLink;
            pendingDeepLink = null;
            return url;
        }
    }

    private void captureDeepLink(Intent intent, boolean dispatchIfReady) {
        String url = sanitizeDeepLink(intent);
        if (url == null) return;
        if (dispatchIfReady && getBridge() != null && getBridge().getWebView() != null) {
            String js = "(function(u){if(window.__daftDeepLinkReady){window.dispatchEvent(new CustomEvent('daft:deeplink',{detail:u}));return true;}return false;})("
                + JSONObject.quote(url) + ")";
            getBridge().getWebView().evaluateJavascript(js, result -> {
                if (!"true".equals(result)) {
                    synchronized (deepLinkLock) {
                        pendingDeepLink = url;
                    }
                }
            });
            return;
        }
        synchronized (deepLinkLock) {
            pendingDeepLink = url;
        }
    }

    /** Where the tapped notification points (NotifyPlugin), cleared. */
    public String takePendingNotifyOpen() {
        synchronized (deepLinkLock) {
            String open = pendingNotifyOpen;
            pendingNotifyOpen = null;
            return open;
        }
    }

    /** A notification's target from a tap's intent, or null for any other intent. */
    static String notifyOpenOf(String action, String open) {
        if (!NotifyPlugin.ACTION_OPEN.equals(action)) return null;
        return NotifyPlugin.sanitizeOpen(open);
    }

    private void captureNotifyOpen(Intent intent, boolean dispatchIfReady) {
        if (intent == null) return;
        String open = notifyOpenOf(intent.getAction(), intent.getStringExtra(NotifyPlugin.EXTRA_OPEN));
        if (open == null) return;
        synchronized (deepLinkLock) {
            pendingNotifyOpen = open;
        }
        if (dispatchIfReady && getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().evaluateJavascript(
                "(function(o){if(window.__daftDeepLinkReady){window.dispatchEvent(new CustomEvent('daft:notifyopen',{detail:o}));return true;}return false;})("
                    + JSONObject.quote(open) + ")",
                result -> {
                    if ("true".equals(result)) takePendingNotifyOpen();
                });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CutoutPlugin.class);   // where the camera hole is (native-app.js)
        registerPlugin(KeyVaultPlugin.class); // the rider's key, sealed by the Keystore (key-vault.js)
        registerPlugin(TtsPlugin.class);      // native offline Text-to-Speech (voice-coach/speech.js)
        registerPlugin(BackupFolderPlugin.class); // the backup folder the rider picked (backup/folders.js)
        registerPlugin(NotifyPlugin.class);   // system notifications, a channel per kind (notify/index.js)
        registerPlugin(BackgroundPlugin.class); // sync, challenges, backups with the app closed (background/app.js)
        registerPlugin(fit.daft.app.phonelink.PhoneLinkPlugin.class); // "Connect a computer" (phone-host.js)
        registerPlugin(RidePlugin.class);     // the ride kept going in the background (ride-service.js)
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        captureDeepLink(getIntent(), false);
        captureFile(getIntent(), false);
        captureNotifyOpen(getIntent(), false);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (getBridge() != null && getBridge().getWebView() != null) {
                    getBridge().getWebView().evaluateJavascript(
                        "(function(){var ev=new CustomEvent('daft:back',{cancelable:true});window.dispatchEvent(ev);return ev.defaultPrevented;})()",
                        result -> {
                            if (!"true".equals(result)) {
                                moveTaskToBack(true);
                            }
                        }
                    );
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureDeepLink(intent, true);
        captureFile(intent, true);
        captureNotifyOpen(intent, true);
    }
}
