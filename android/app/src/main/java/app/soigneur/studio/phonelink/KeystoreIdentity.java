package app.soigneur.studio.phonelink;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.math.BigInteger;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/**
 * The phone's TLS identity for pairing: an EC P-256 key made inside the
 * Android Keystore (it never leaves it, getEncoded() is null) and its
 * self-signed certificate. The computer trusts exactly this certificate, by
 * the SHA-256 of its DER encoding (the fp in the daftfit://pair link).
 *
 * This is not the rider's identity: that key never comes near pairing.
 */
public final class KeystoreIdentity {
    static final String KEYSTORE = "AndroidKeyStore";
    static final String ALIAS = "daftfit.phonelink.tls.v1";
    private static final long DAY_MS = 24L * 3600 * 1000;

    public final PrivateKey key;
    public final X509Certificate certificate;
    public final byte[] fingerprint;

    private KeystoreIdentity(PrivateKey key, X509Certificate certificate) throws Exception {
        this.key = key;
        this.certificate = certificate;
        this.fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
    }

    /** The phone's key, made the first time (or again once its certificate runs out). */
    public static synchronized KeystoreIdentity load() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
            PrivateKey key = (PrivateKey) ks.getKey(ALIAS, null);
            if (cert != null && key != null && cert.getNotAfter().getTime() > System.currentTimeMillis() + 30 * DAY_MS) {
                return new KeystoreIdentity(key, cert);
            }
            ks.deleteEntry(ALIAS);
        }
        long now = System.currentTimeMillis();
        KeyPairGenerator gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE);
        gen.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setCertificateSubject(new X500Principal("CN=daftfit-phone"))
            .setCertificateSerialNumber(BigInteger.valueOf(now))
            .setCertificateNotBefore(new Date(now - DAY_MS))
            .setCertificateNotAfter(new Date(now + 5 * 365 * DAY_MS))
            .build());
        gen.generateKeyPair();
        return new KeystoreIdentity((PrivateKey) ks.getKey(ALIAS, null), (X509Certificate) ks.getCertificate(ALIAS));
    }

    /** base64url without padding, as in the link. */
    public String fingerprintBase64Url() {
        return Base64.encodeToString(fingerprint, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    /** A TLS server context that signs with the Keystore key, never exporting it. */
    public SSLContext serverContext() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{new KeystoreKeyManager(key, certificate)}, null, null);
        return ctx;
    }

    private static final class KeystoreKeyManager extends X509ExtendedKeyManager {
        private final PrivateKey key;
        private final X509Certificate cert;
        KeystoreKeyManager(PrivateKey key, X509Certificate cert) { this.key = key; this.cert = cert; }
        @Override public String chooseEngineServerAlias(String t, Principal[] i, SSLEngine e) { return ALIAS; }
        @Override public String chooseServerAlias(String t, Principal[] i, Socket s) { return ALIAS; }
        @Override public String[] getServerAliases(String t, Principal[] i) { return new String[]{ALIAS}; }
        @Override public String chooseClientAlias(String[] t, Principal[] i, Socket s) { return null; }
        @Override public String[] getClientAliases(String t, Principal[] i) { return null; }
        @Override public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{cert}; }
        @Override public PrivateKey getPrivateKey(String a) { return key; }
    }
}
