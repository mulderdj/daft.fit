package fit.daft.app;

import android.content.Intent;
import android.os.Bundle;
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CutoutPlugin.class);   // where the camera hole is (native-app.js)
        registerPlugin(KeyVaultPlugin.class); // the rider's key, sealed by the Keystore (key-vault.js)
        registerPlugin(TtsPlugin.class);      // native offline Text-to-Speech (voice-coach/speech.js)
        registerPlugin(BackupFolderPlugin.class); // the backup folder the rider picked (backup/folders.js)
        registerPlugin(fit.daft.app.phonelink.PhoneLinkPlugin.class); // "Connect a computer" (phone-host.js)
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        captureDeepLink(getIntent(), false);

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
    }
}
