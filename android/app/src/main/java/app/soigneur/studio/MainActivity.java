package app.soigneur.studio;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CutoutPlugin.class);   // where the camera hole is (native-app.js)
        registerPlugin(KeyVaultPlugin.class); // the rider's key, sealed by the Keystore (key-vault.js)
        registerPlugin(app.soigneur.studio.phonelink.PhoneLinkPlugin.class); // "Connect a computer" (phone-host.js)
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (getBridge() != null && getBridge().getWebView() != null) {
                    getBridge().getWebView().evaluateJavascript(
                        "(function(){var ev=new CustomEvent('soigneur:back',{cancelable:true});window.dispatchEvent(ev);return ev.defaultPrevented;})()",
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
