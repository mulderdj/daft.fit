package fit.daft.app.phonelink;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.After;
import org.junit.Test;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** The server's own rules, on the JVM, with a test certificate (the Keystore is Android-only). */
public class PhoneLinkServerTest {
    private static final int CAP = 64 * 1024;
    private static final PhoneLinkServer.Policy ANY = (local, remote) -> true;

    private PhoneLinkServer server;

    /** what the page would hear */
    static final class Events implements PhoneLinkServer.Listener {
        final BlockingQueue<String> q = new LinkedBlockingQueue<>();
        @Override public void onOpen(String id, String remote) { q.add("open " + id); }
        @Override public void onMessage(String id, String text) { q.add("message " + id + " " + text); }
        @Override public void onClose(String id, int code, String reason) { q.add("close " + id + " " + code); }
        String next() throws InterruptedException { return q.poll(5, TimeUnit.SECONDS); }
        String quiet() throws InterruptedException { return q.poll(500, TimeUnit.MILLISECONDS); }
    }

    /** a computer that pins the test certificate */
    static final class Computer extends WebSocketClient {
        final BlockingQueue<String> q = new LinkedBlockingQueue<>();
        volatile int closeCode = -1;
        Computer(int port, byte[] pin) throws Exception {
            super(new URI("wss://127.0.0.1:" + port + "/"));
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new Pin(pin)}, null);
            setSocketFactory(ctx.getSocketFactory());
        }
        // the pin is the identity check (as on the computer): no hostname to verify against an IP
        @Override protected void onSetSSLParameters(javax.net.ssl.SSLParameters p) { }
        @Override public void onOpen(ServerHandshake h) { q.add("open"); }
        @Override public void onMessage(String m) { q.add(m); }
        @Override public void onClose(int code, String reason, boolean remote) { closeCode = code; q.add("closed " + code); }
        @Override public void onError(Exception e) { q.add("error " + e.getClass().getSimpleName()); }
        String next() throws InterruptedException { return q.poll(5, TimeUnit.SECONDS); }
        boolean connected() throws Exception { return connectBlocking(5, TimeUnit.SECONDS); }
    }

    static final class Pin implements X509TrustManager {
        final byte[] pin;
        Pin(byte[] pin) { this.pin = pin; }
        @Override public void checkServerTrusted(X509Certificate[] chain, String a) throws CertificateException {
            try {
                if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()), pin)) {
                    throw new CertificateException("pin mismatch");
                }
            } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
        }
        @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    private static KeyStore testKeys() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = PhoneLinkServerTest.class.getClassLoader().getResourceAsStream("phonelink-test.p12")) {
            assertNotNull("phonelink-test.p12 on the test classpath", in);
            ks.load(in, "testpass".toCharArray());
        }
        return ks;
    }

    private static SSLContext tls() throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(testKeys(), "testpass".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static byte[] pin() throws Exception {
        X509Certificate cert = (X509Certificate) testKeys().getCertificate("phonelink");
        return MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
    }

    private int start(Events ev, PhoneLinkServer.Policy policy) throws Exception {
        server = new PhoneLinkServer(tls(), 0, CAP, policy, ev);
        return server.start();
    }

    @After
    public void tearDown() {
        if (server != null) server.stop();
    }

    @Test
    public void relaysTextBothWaysUntouched() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        assertTrue(port > 0);
        Computer c = new Computer(port, pin());
        assertTrue(c.connected());
        String open = ev.next();
        assertTrue(open, open.startsWith("open c"));
        String id = open.substring(5);
        String sealed = "{\"seq\":0,\"ct\":\"opaque-bytes_-\"}";
        c.send(sealed);
        assertEquals("message " + id + " " + sealed, ev.next());
        assertTrue(server.send(id, "{\"seq\":0,\"ct\":\"back\"}"));
        assertEquals("open", c.next());
        assertEquals("{\"seq\":0,\"ct\":\"back\"}", c.next());
        assertFalse("unknown connection", server.send("c000000000000", "x"));
        assertEquals(1, server.connections());
    }

    @Test
    public void wrongPinNeverConnects() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        byte[] wrong = pin();
        wrong[0] ^= 1;
        Computer c = new Computer(port, wrong);
        assertFalse(c.connected());
        assertNull("the page never hears of it", ev.quiet());
    }

    @Test
    public void oneComputerAtATime() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        Computer first = new Computer(port, pin());
        assertTrue(first.connected());
        String id = ev.next().substring(5);
        Computer second = new Computer(port, pin());
        assertFalse("second computer refused while the first is connected", second.connected());
        assertNull(ev.quiet());
        assertEquals(1, server.connections());
        // the refusal must not stall the first computer
        first.send("still here");
        assertEquals("message " + id + " still here", ev.next());

        first.closeBlocking();
        assertEquals("close " + id + " " + CloseFrame.NORMAL, ev.next());
        assertEquals(0, server.connections());
        Computer third = new Computer(port, pin());
        assertTrue("free again once the first left", third.connected());
        assertTrue(ev.next().startsWith("open "));
    }

    @Test
    public void framesOverTheCapCloseTheConnection() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        Computer c = new Computer(port, pin());
        assertTrue(c.connected());
        String id = ev.next().substring(5);
        StringBuilder ok = new StringBuilder();
        while (ok.length() < CAP - 10) ok.append('a');
        c.send(ok.toString());
        assertTrue(ev.next().startsWith("message " + id + " aaa"));
        assertFalse("nothing goes out over the cap either", server.send(id, ok.toString() + "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
        c.send(ok.toString() + "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        String closed = ev.next();
        assertTrue(closed, closed.startsWith("close " + id));
        assertEquals(0, server.connections());
    }

    @Test
    public void binaryFramesAreRefused() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        Computer c = new Computer(port, pin());
        assertTrue(c.connected());
        String id = ev.next().substring(5);
        c.send(ByteBuffer.wrap(new byte[]{1, 2, 3}));
        assertEquals("close " + id + " " + CloseFrame.REFUSE, ev.next());
    }

    @Test
    public void privateLanPolicyRefusesOtherAddresses() throws Exception {
        PhoneLinkServer.Policy lan = PhoneLinkServer.privateLan(Collections.singleton("192.168.1.20"));
        InetSocketAddress phone = new InetSocketAddress("192.168.1.20", 48731);
        assertTrue(lan.allow(phone, new InetSocketAddress("192.168.1.116", 50000)));
        assertTrue(lan.allow(phone, new InetSocketAddress("10.0.0.5", 50000)));
        assertFalse("public computer", lan.allow(phone, new InetSocketAddress("8.8.8.8", 50000)));
        assertFalse("CGNAT / VPN range", lan.allow(phone, new InetSocketAddress("100.64.1.1", 50000)));
        assertFalse("an address not in the link", lan.allow(new InetSocketAddress("10.2.0.2", 48731), new InetSocketAddress("192.168.1.116", 50000)));
        assertFalse(lan.allow(null, null));
        PhoneLinkServer.Policy tail = PhoneLinkServer.privateLan(Collections.singleton("100.64.0.9"));
        InetSocketAddress overTailscale = new InetSocketAddress("100.64.0.9", 48731);
        assertTrue(tail.allow(overTailscale, new InetSocketAddress("100.101.1.1", 50000)));
        assertFalse("not from outside Tailscale", tail.allow(overTailscale, new InetSocketAddress("192.168.1.116", 50000)));

        // over loopback, the real server refuses at the handshake
        Events ev = new Events();
        int port = start(ev, PhoneLinkServer.privateLan(Collections.singleton("192.168.1.20")));
        Computer c = new Computer(port, pin());
        assertFalse(c.connected());
        assertNull(ev.quiet());
    }

    @Test
    public void stopClosesEverythingAndCanStartAgain() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        Computer c = new Computer(port, pin());
        assertTrue(c.connected());
        String id = ev.next().substring(5);
        server.stop();
        assertFalse(server.running());
        assertEquals(0, server.connections());
        assertTrue(ev.next().startsWith("close " + id));
        assertFalse("disposed: sends go nowhere", server.send(id, "x"));
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            throw new AssertionError("port still open after stop");
        } catch (java.io.IOException expected) {
            // closed
        }
        server.stop();   // twice is fine

        // the same object starts again (a new code), on the same port if asked
        server = new PhoneLinkServer(tls(), port, CAP, ANY, ev);
        assertEquals(port, server.start());
        Computer again = new Computer(port, pin());
        assertTrue(again.connected());
    }

    @Test
    public void disconnectHangsUp() throws Exception {
        Events ev = new Events();
        int port = start(ev, ANY);
        Computer c = new Computer(port, pin());
        assertTrue(c.connected());
        String id = ev.next().substring(5);
        server.disconnect(id);
        assertEquals("close " + id + " " + CloseFrame.NORMAL, ev.next());
        assertEquals("open", c.next());
        assertEquals("closed " + CloseFrame.NORMAL, c.next());
    }
}
