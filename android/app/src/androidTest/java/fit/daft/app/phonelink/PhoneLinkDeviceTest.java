package fit.daft.app.phonelink;

// Phase 3 Batch 3, on the phone: the production pieces (KeystoreIdentity,
// PhoneLinkServer with the private-LAN policy) serve WSS on the phone's own
// Wi-Fi or hotspot address; a client pinned to the certificate connects and
// gets frames through untouched, a wrong pin never connects, one at a time.
//
//   ./gradlew connectedDebugAndroidTest \
//     -Pandroid.testInstrumentationRunnerArguments.class=fit.daft.app.phonelink.PhoneLinkDeviceTest

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.URI;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

@RunWith(AndroidJUnit4.class)
public class PhoneLinkDeviceTest {
    private static final String TAG = "DaftPhoneLink";
    private PhoneLinkServer server;

    @After
    public void tearDown() {
        if (server != null) server.stop();
    }

    static final class Client extends WebSocketClient {
        final BlockingQueue<String> q = new LinkedBlockingQueue<>();
        Client(String url, byte[] pin) throws Exception {
            super(new URI(url));
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkServerTrusted(X509Certificate[] chain, String a) throws CertificateException {
                    try {
                        if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()), pin)) throw new CertificateException("pin mismatch");
                    } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
                }
                @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            setSocketFactory(ctx.getSocketFactory());
        }
        @Override protected void onSetSSLParameters(SSLParameters p) { }   // the pin is the identity check
        @Override public void onOpen(ServerHandshake h) { }
        @Override public void onMessage(String m) { q.add(m); }
        @Override public void onClose(int code, String reason, boolean remote) { }
        @Override public void onError(Exception e) { Log.i(TAG, "client: " + e); }
    }

    @Test
    public void servesPinnedWssFromTheKeystoreOnTheLan() throws Exception {
        if (LocalNetworkAccess.enforced(Build.VERSION.SDK_INT, InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationInfo().targetSdkVersion)) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(
                InstrumentationRegistry.getInstrumentation().getTargetContext().getPackageName(), LocalNetworkAccess.PERMISSION);
        }
        List<String> hosts = PrivateNetwork.hosts(java.util.Collections.emptySet());
        assertFalse("join Wi-Fi or turn on the hotspot", hosts.isEmpty());

        KeystoreIdentity id = KeystoreIdentity.load();
        assertNull("the TLS key never leaves the Keystore", id.key.getEncoded());
        assertArrayEquals("the same key next time (the pin stays valid)", id.fingerprint, KeystoreIdentity.load().fingerprint);

        BlockingQueue<String> page = new LinkedBlockingQueue<>();
        server = new PhoneLinkServer(id.serverContext(), 0, PhoneLinkPlugin.MAX_FRAME_BYTES,
            PhoneLinkServer.privateLan(new HashSet<>(hosts)), new PhoneLinkServer.Listener() {
                @Override public void onOpen(String c, String remote) { page.add("open " + c); }
                @Override public void onMessage(String c, String text) { page.add("message " + c + " " + text); }
                @Override public void onClose(String c, int code, String reason) { page.add("close " + c); }
            });
        int port = server.start();
        String url = "wss://" + hosts.get(0) + ":" + port + "/";
        Log.i(TAG, "serving " + url + " fp=" + id.fingerprintBase64Url() + " sdk=" + Build.VERSION.SDK_INT);

        Client good = new Client(url, id.fingerprint);
        assertTrue("right pin connects", good.connectBlocking(10, TimeUnit.SECONDS));
        String open = page.poll(5, TimeUnit.SECONDS);
        assertTrue(String.valueOf(open), open != null && open.startsWith("open "));
        String cid = open.substring(5);
        good.send("{\"seq\":0,\"ct\":\"sealed\"}");
        assertEquals("message " + cid + " {\"seq\":0,\"ct\":\"sealed\"}", page.poll(5, TimeUnit.SECONDS));
        assertTrue(server.send(cid, "{\"seq\":0,\"ct\":\"reply\"}"));
        assertEquals("{\"seq\":0,\"ct\":\"reply\"}", good.q.poll(5, TimeUnit.SECONDS));

        Client second = new Client(url, id.fingerprint);
        assertFalse("one computer at a time", second.connectBlocking(5, TimeUnit.SECONDS));

        good.closeBlocking();
        assertEquals("close " + cid, page.poll(5, TimeUnit.SECONDS));

        byte[] wrong = id.fingerprint.clone();
        wrong[0] ^= 1;
        Client bad = new Client(url, wrong);
        assertFalse("wrong pin never connects", bad.connectBlocking(10, TimeUnit.SECONDS));
        assertNull("the page never hears of it", page.poll(1, TimeUnit.SECONDS));

        server.stop();
        assertFalse(server.running());
        Log.i(TAG, "PASS");
    }
}
