package app.soigneur.studio;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Seals the rider's identity key with an AES-256-GCM key kept in the Android
 * Keystore (hardware-backed where the device has it; it never leaves the
 * Keystore). The page stores only the sealed text (src/storage/key-vault.js).
 *
 *   seal({text}) -> {data}   data: base64(iv || ciphertext+tag)
 *   open({data}) -> {text}
 */
@CapacitorPlugin(name = "KeyVault")
public class KeyVaultPlugin extends Plugin {

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "daftfit.identity.wrap.v1";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return gen.generateKey();
    }

    @PluginMethod
    public void seal(PluginCall call) {
        String text = call.getString("text");
        if (text == null) { call.reject("text is required"); return; }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, key());   // the Keystore picks the IV
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array();
            JSObject res = new JSObject();
            res.put("data", Base64.encodeToString(out, Base64.NO_WRAP));
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not seal the key: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void open(PluginCall call) {
        String data = call.getString("data");
        if (data == null) { call.reject("data is required"); return; }
        try {
            byte[] in = Base64.decode(data, Base64.NO_WRAP);
            if (in.length <= IV_BYTES) { call.reject("Sealed key is too short"); return; }
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            byte[] pt = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            JSObject res = new JSObject();
            res.put("text", new String(pt, StandardCharsets.UTF_8));
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not open the key: " + e.getMessage(), e);
        }
    }
}
