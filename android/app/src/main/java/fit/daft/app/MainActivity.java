package fit.daft.app;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CutoutPlugin.class);   // where the camera hole is (native-app.js)
        registerPlugin(KeyVaultPlugin.class); // the rider's key, sealed by the Keystore (key-vault.js)
        registerPlugin(TtsPlugin.class);      // native offline Text-to-Speech (voice-coach/speech.js)
        registerPlugin(BackupFolderPlugin.class); // the backup folder the rider picked (backup/folders.js)
        registerPlugin(fit.daft.app.phonelink.PhoneLinkPlugin.class); // "Connect a computer" (phone-host.js)
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);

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
}
