package app.soigneur.studio.spike;

// SPIKE (Phase 3, Batch 0) — throwaway. Serves WSS whose TLS key lives in the
// Android Keystore (never exportable) and checks a client that pins the
// certificate's SHA-256 accepts it while a wrong pin is refused.
//
//   ./gradlew connectedDebugAndroidTest \
//     -Pandroid.testInstrumentationRunnerArguments.class=app.soigneur.studio.spike.KeystoreWssSpikeTest
// Hold the server open for the Electron check (spikes/phase3/electron-phone.mjs):
//   adb shell am instrument -w -e class app.soigneur.studio.spike.KeystoreWssSpikeTest \
//     -e holdSeconds 120 app.soigneur.studio.test/androidx.test.runner.AndroidJUnitRunner
//   adb logcat -s DaftSpike      (prints the address and the pin)

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.server.DefaultSSLWebSocketServerFactory;
import org.java_websocket.server.WebSocketServer;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

@RunWith(AndroidJUnit4.class)
public class KeystoreWssSpikeTest {
    private static final String TAG = "DaftSpike";
    private static final String ALIAS = "daftfit.spike.tls.v1";
    private static final int PORT = 48731;

    @Test
    public void servesPinnedWssFromKeystoreKey() throws Exception {
        if (Build.VERSION.SDK_INT >= 37) {
            // API 37: LAN sockets (in and out) need ACCESS_LOCAL_NETWORK at runtime
            InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(
                InstrumentationRegistry.getInstrumentation().getTargetContext().getPackageName(),
                "android.permission.ACCESS_LOCAL_NETWORK");
        }

        // 1. an EC P-256 key made inside the Keystore, with its self-signed certificate
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        ks.deleteEntry(ALIAS);
        KeyPairGenerator gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        long now = System.currentTimeMillis();
        gen.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setCertificateSubject(new X500Principal("CN=daftfit-phone"))
            .setCertificateSerialNumber(BigInteger.valueOf(now))
            .setCertificateNotBefore(new Date(now - 60_000))
            .setCertificateNotAfter(new Date(now + 365L * 24 * 3600 * 1000))
            .build());
        gen.generateKeyPair();

        PrivateKey key = (PrivateKey) ks.getKey(ALIAS, null);
        X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
        assertNull("Keystore key must not be exportable", key.getEncoded());
        cert.verify(cert.getPublicKey());   // really self-signed by the Keystore key
        byte[] fp = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        String fpB64 = Base64.encodeToString(fp, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);

        // 2. TLS server with that key
        SSLContext serverCtx = SSLContext.getInstance("TLS");
        serverCtx.init(new KeyManager[]{new KeystoreKeyManager(key, cert)}, null, null);
        WebSocketServer server = new WebSocketServer(new InetSocketAddress("0.0.0.0", PORT)) {
            @Override public void onOpen(WebSocket c, ClientHandshake h) { Log.i(TAG, "open from " + c.getRemoteSocketAddress()); }
            @Override public void onClose(WebSocket c, int code, String r, boolean remote) { }
            @Override public void onMessage(WebSocket c, String m) { c.send("echo:" + m); }
            @Override public void onError(WebSocket c, Exception e) { Log.w(TAG, "server error", e); }
            @Override public void onStart() { }
        };
        server.setReuseAddr(true);
        server.setWebSocketFactory(new DefaultSSLWebSocketServerFactory(serverCtx));
        server.start();
        Thread.sleep(500);

        String host = lanIPv4();
        String url = "wss://" + host + ":" + PORT + "/";
        Log.i(TAG, "PIN " + url + " fp=" + fpB64 + " tls=" + Build.VERSION.SDK_INT);

        try {
            // 3. a client pinned to the right fingerprint gets an echo
            assertEquals("echo:ping", roundTrip(url, fp));
            // 4. a client pinned to anything else never gets a connection
            byte[] wrong = Arrays.copyOf(fp, fp.length);
            wrong[0] ^= 1;
            assertNull(roundTrip(url, wrong));

            String hold = InstrumentationRegistry.getArguments().getString("holdSeconds");
            if (hold != null) {
                Log.i(TAG, "holding " + hold + " s for the desktop: " + Uri.encode(url));
                Thread.sleep(Long.parseLong(hold) * 1000);
            }
        } finally {
            server.stop(1000);
            ks.deleteEntry(ALIAS);
        }
    }

    private static String roundTrip(String url, byte[] pin) throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{new PinTrustManager(pin)}, null);
        AtomicReference<String> reply = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        WebSocketClient client = new WebSocketClient(new URI(url)) {
            @Override public void onOpen(ServerHandshake h) { send("ping"); }
            @Override public void onMessage(String m) { reply.set(m); done.countDown(); }
            @Override public void onClose(int code, String r, boolean remote) { done.countDown(); }
            @Override public void onError(Exception e) { Log.i(TAG, "client refused: " + e); done.countDown(); }
        };
        client.setSocketFactory(ctx.getSocketFactory());
        client.connect();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        client.close();
        return reply.get();
    }

    private static String lanIPv4() throws Exception {
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback()) continue;
            for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
            }
        }
        assertFalse("no private IPv4 address: join Wi-Fi or turn on the hotspot", true);
        return null;
    }

    /** Hands the Keystore key to TLS without it ever leaving the Keystore. */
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

    /** Trusts exactly one certificate, by the SHA-256 of its DER encoding. */
    private static final class PinTrustManager implements X509TrustManager {
        private final byte[] pin;
        PinTrustManager(byte[] pin) { this.pin = pin; }
        @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            try {
                byte[] got = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                if (!MessageDigest.isEqual(got, pin)) throw new CertificateException("pin mismatch");
            } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
        }
        @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
