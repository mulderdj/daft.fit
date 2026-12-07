package fit.daft.app.phonelink;

import org.java_websocket.WebSocket;
import org.java_websocket.WebSocketAdapter;
import org.java_websocket.WebSocketImpl;
import org.java_websocket.WebSocketServerFactory;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.protocols.IProtocol;
import org.java_websocket.protocols.Protocol;
import org.java_websocket.server.DefaultSSLWebSocketServerFactory;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.channels.ByteChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;

/**
 * The phone's WSS server for pairing v2 (Phase 3). It never reads what it
 * carries: frames are already sealed end to end by the page (pairing-v2.ts),
 * and it only passes text through, both ways. Rules it enforces itself:
 *
 *   - TLS with the given context (the Keystore certificate the link pins)
 *   - only connections the policy allows (private LAN or hotspot addresses)
 *   - one computer at a time; others are refused at TCP accept (Gate)
 *   - text frames up to maxFrameBytes; anything else closes the connection
 *
 * Pure Java (no android.*), so the rules are unit-tested on the JVM.
 */
public final class PhoneLinkServer {

    /** What the page hears. Called on the server's threads. */
    public interface Listener {
        void onOpen(String id, String remote);
        void onMessage(String id, String text);
        void onClose(String id, int code, String reason);
    }

    /** Which connections may open. */
    public interface Policy {
        boolean allow(InetSocketAddress local, InetSocketAddress remote);
    }

    /** Only to one of the addresses in the link, from the same kind of network: private, or Tailscale. */
    public static Policy privateLan(final Set<String> hosts) {
        return (local, remote) -> local != null && remote != null
            && local.getAddress() != null && remote.getAddress() != null
            && hosts.contains(local.getAddress().getHostAddress())
            && (PrivateNetwork.isTailnetIPv4(local.getAddress().getHostAddress())
                ? PrivateNetwork.isTailnetIPv4(remote.getAddress().getHostAddress())
                : PrivateNetwork.isPrivateIPv4(remote.getAddress().getHostAddress()));
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SSLContext tls;
    private final int requestedPort;
    private final int maxFrameBytes;
    private final Policy policy;
    private final Listener listener;

    private Server server;
    private WebSocket current;       // the one computer, once open
    private String currentId;

    public PhoneLinkServer(SSLContext tls, int port, int maxFrameBytes, Policy policy, Listener listener) {
        this.tls = tls;
        this.requestedPort = port;
        this.maxFrameBytes = maxFrameBytes;
        this.policy = policy;
        this.listener = listener;
    }

    /** Starts serving; returns the port (an ephemeral one if 0 was asked). Throws if it can't bind. */
    public synchronized int start() throws Exception {
        if (server != null) throw new IllegalStateException("already running");
        Server s = new Server(new InetSocketAddress(requestedPort));
        s.setReuseAddr(true);
        s.setConnectionLostTimeout(30);
        s.setWebSocketFactory(new Gate(new DefaultSSLWebSocketServerFactory(tls)));
        s.start();
        if (!s.started.await(5, TimeUnit.SECONDS) || s.failure.get() != null) {
            Exception e = s.failure.get();
            try { s.stop(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            throw e != null ? e : new IllegalStateException("server did not start");
        }
        server = s;
        return s.getPort();
    }

    /** Stops serving and closes the computer's connection, if any. Safe to call twice. */
    public void stop() {
        Server s;
        synchronized (this) {
            s = server;
            server = null;
        }
        if (s == null) return;
        try { s.stop(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        synchronized (this) {
            current = null;
            currentId = null;
        }
    }

    public synchronized boolean running() {
        return server != null;
    }

    public synchronized int connections() {
        return current != null && current.isOpen() ? 1 : 0;
    }

    /** Sends text to the computer; false if it isn't (or no longer) connected. */
    public boolean send(String id, String text) {
        WebSocket ws;
        synchronized (this) {
            ws = id != null && id.equals(currentId) ? current : null;
        }
        if (ws == null || !ws.isOpen()) return false;
        if (text.getBytes(StandardCharsets.UTF_8).length > maxFrameBytes) return false;
        ws.send(text);
        return true;
    }

    /** Hangs up on the computer (normal close). */
    public void disconnect(String id) {
        WebSocket ws;
        synchronized (this) {
            ws = id != null && id.equals(currentId) ? current : null;
        }
        if (ws != null) ws.close(CloseFrame.NORMAL, "bye");
    }

    private static String newId() {
        byte[] b = new byte[6];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder("c");
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * Refuses at TCP accept, before TLS: who may connect (the policy) and one
     * computer at a time. Refusing later, at the WebSocket handshake, stalls
     * Java-WebSocket's TLS server for everyone (unit test oneComputerAtATime).
     */
    private final class Gate implements WebSocketServerFactory {
        private final WebSocketServerFactory tlsFactory;
        Gate(WebSocketServerFactory tlsFactory) { this.tlsFactory = tlsFactory; }

        @Override
        public ByteChannel wrapChannel(SocketChannel channel, SelectionKey key) throws IOException {
            Socket socket = channel.socket();
            SocketAddress local = socket.getLocalSocketAddress();
            SocketAddress remote = socket.getRemoteSocketAddress();
            if (!(local instanceof InetSocketAddress) || !(remote instanceof InetSocketAddress)
                    || !policy.allow((InetSocketAddress) local, (InetSocketAddress) remote)) {
                throw new IOException("not allowed");
            }
            synchronized (PhoneLinkServer.this) {
                if (current != null) throw new IOException("busy");
            }
            return tlsFactory.wrapChannel(channel, key);
        }

        @Override public WebSocketImpl createWebSocket(WebSocketAdapter a, Draft d) { return tlsFactory.createWebSocket(a, d); }
        @Override public WebSocketImpl createWebSocket(WebSocketAdapter a, List<Draft> d) { return tlsFactory.createWebSocket(a, d); }
        @Override public void close() { tlsFactory.close(); }
    }

    private final class Server extends WebSocketServer {
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicReference<Exception> failure = new AtomicReference<>();

        Server(InetSocketAddress address) {
            super(address, Collections.<Draft>singletonList(new Draft_6455(
                Collections.emptyList(),
                Collections.<IProtocol>singletonList(new Protocol("")),
                maxFrameBytes)));
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            String id;
            synchronized (PhoneLinkServer.this) {
                if (current != null) {   // two handshakes raced: the first one wins
                    conn.close(CloseFrame.TRY_AGAIN_LATER, "busy");
                    return;
                }
                id = newId();
                current = conn;
                currentId = id;
                conn.setAttachment(id);
            }
            InetSocketAddress remote = conn.getRemoteSocketAddress();
            listener.onOpen(id, remote == null ? "" : remote.getAddress().getHostAddress());
        }

        @Override
        public void onMessage(WebSocket conn, String message) {
            String id = conn.getAttachment();
            if (id == null) return;
            if (message.getBytes(StandardCharsets.UTF_8).length > maxFrameBytes) {
                conn.close(CloseFrame.TOOBIG, "too big");
                return;
            }
            listener.onMessage(id, message);
        }

        @Override
        public void onMessage(WebSocket conn, ByteBuffer message) {
            conn.close(CloseFrame.REFUSE, "text only");
        }

        @Override
        public void onClose(WebSocket conn, int code, String reason, boolean remote) {
            String id = conn.getAttachment();
            if (id == null) return;     // refused before it opened
            synchronized (PhoneLinkServer.this) {
                if (id.equals(currentId)) {
                    current = null;
                    currentId = null;
                }
            }
            listener.onClose(id, code, reason == null ? "" : reason);
        }

        @Override
        public void onError(WebSocket conn, Exception ex) {
            if (conn == null && started.getCount() > 0) {   // the server itself: couldn't bind
                failure.compareAndSet(null, ex);
                started.countDown();
            }
        }

        @Override
        public void onStart() {
            started.countDown();
        }
    }
}
