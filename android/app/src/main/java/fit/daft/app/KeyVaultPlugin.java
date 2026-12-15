package fit.daft.app;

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

    @FunctionalInterface
    interface KeySupplier {
        SecretKey get() throws Exception;
    }

    synchronized SecretKey resolveKey(KeySupplier existing, KeySupplier generator) throws Exception {
        SecretKey found = existing.get();
        if (found != null) return found;
        return generator.get();
    }

    private synchronized SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        return resolveKey(
            () -> {
                if (!ks.containsAlias(ALIAS)) return null;
                KeyStore.Entry entry = ks.getEntry(ALIAS, null);
                return entry instanceof KeyStore.SecretKeyEntry ? ((KeyStore.SecretKeyEntry) entry).getSecretKey() : null;
            },
            () -> {
                KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
                gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
                return gen.generateKey();
            }
        );
    }

    static byte[] sealBytes(byte[] plaintext, SecretKey key) throws Exception {
        if (plaintext == null) throw new IllegalArgumentException("plaintext is required");
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key);   // the Keystore picks the IV
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_BYTES) {
            throw new IllegalStateException("Unexpected IV length");
        }
        byte[] ct = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array();
    }

    static byte[] openBytes(byte[] packed, SecretKey key) throws Exception {
        if (packed == null || packed.length <= IV_BYTES + (TAG_BITS / 8)) {
            throw new IllegalArgumentException("Sealed key is too short");
        }
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES));
        return cipher.doFinal(packed, IV_BYTES, packed.length - IV_BYTES);
    }

    /** seal and open with no page around (HeadlessRunner): the same Keystore key */
    static String sealText(String text) throws Exception {
        return Base64.encodeToString(sealBytes(text.getBytes(StandardCharsets.UTF_8), new KeyVaultPlugin().key()), Base64.NO_WRAP);
    }

    static String openText(String data) throws Exception {
        return new String(openBytes(Base64.decode(data, Base64.NO_WRAP), new KeyVaultPlugin().key()), StandardCharsets.UTF_8);
    }

    @PluginMethod
    public void seal(PluginCall call) {
        String text = call.getString("text");
        if (text == null) { call.reject("text is required"); return; }
        try {
            byte[] out = sealBytes(text.getBytes(StandardCharsets.UTF_8), key());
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
            byte[] pt = openBytes(in, key());
            JSObject res = new JSObject();
            res.put("text", new String(pt, StandardCharsets.UTF_8));
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not open the key: " + e.getMessage(), e);
        }
    }
}
