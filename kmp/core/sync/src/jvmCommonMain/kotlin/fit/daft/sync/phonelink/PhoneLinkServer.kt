package fit.daft.sync.phonelink

import org.java_websocket.WebSocket
import org.java_websocket.WebSocketAdapter
import org.java_websocket.WebSocketImpl
import org.java_websocket.WebSocketServerFactory
import org.java_websocket.drafts.Draft
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.framing.CloseFrame
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.protocols.IProtocol
import org.java_websocket.protocols.Protocol
import org.java_websocket.server.DefaultSSLWebSocketServerFactory
import org.java_websocket.server.WebSocketServer
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ByteChannel
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext

/**
 * Direct Kotlin port of `PhoneLinkServer.java` over `org.java-websocket:Java-WebSocket:1.6.0`.
 *
 * Enforces:
 * - TLS with the supplied [SSLContext] (Android Keystore cert or test cert)
 * - [Policy] check AND single-client gate **at TCP accept before TLS** (refusing at WS
 *   handshake stalls Java-WebSocket's TLS server)
 * - Text frames only (binary closes with [CloseFrame.REFUSE])
 * - Max frame size check (oversize closes with [CloseFrame.TOOBIG])
 */
class PhoneLinkServer(
    private val tls: SSLContext,
    private val requestedPort: Int,
    private val maxFrameBytes: Int,
    private val policy: Policy,
    private val listener: Listener,
    private val bindHost: String? = null,
) {
    interface Listener {
        fun onOpen(id: String, remote: String)
        fun onMessage(id: String, text: String)
        fun onClose(id: String, code: Int, reason: String)
    }

    fun interface Policy {
        fun allow(local: InetSocketAddress, remote: InetSocketAddress): Boolean

        companion object {
            /** Only to one of the addresses in the pairing link, from the same network kind (LAN or Tailscale). */
            fun privateLan(hosts: Set<String>): Policy = Policy { local, remote ->
                val lAddr = local.address?.hostAddress ?: return@Policy false
                val rAddr = remote.address?.hostAddress ?: return@Policy false
                hosts.contains(lAddr) &&
                    if (PrivateNetwork.isTailnetIPv4(lAddr)) {
                        PrivateNetwork.isTailnetIPv4(rAddr)
                    } else {
                        PrivateNetwork.isPrivateIPv4(rAddr)
                    }
            }
        }
    }

    private val lock = Any()
    private var server: Server? = null
    private var current: WebSocket? = null
    private var currentId: String? = null

    fun start(): Int {
        synchronized(lock) {
            check(server == null) { "already running" }
            val addr = if (bindHost != null) InetSocketAddress(bindHost, requestedPort) else InetSocketAddress(requestedPort)
            val s = Server(addr)
            s.isReuseAddr = true
            s.connectionLostTimeout = 30
            s.setWebSocketFactory(Gate(DefaultSSLWebSocketServerFactory(tls)))
            s.start()
            if (!s.started.await(5, TimeUnit.SECONDS) || s.failure.get() != null) {
                val err = s.failure.get()
                runCatching { s.stop(500) }
                throw err ?: IllegalStateException("server did not start")
            }
            server = s
            return s.port
        }
    }

    fun stop() {
        val s = synchronized(lock) {
            val existing = server
            server = null
            existing
        } ?: return
        try {
            s.stop(1000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(lock) {
            current = null
            currentId = null
        }
    }

    fun running(): Boolean = synchronized(lock) { server != null }

    fun connections(): Int = synchronized(lock) {
        if (current != null && current!!.isOpen) 1 else 0
    }

    fun send(id: String?, text: String): Boolean {
        val ws = synchronized(lock) {
            if (id != null && id == currentId) current else null
        } ?: return false
        if (!ws.isOpen) return false
        if (text.toByteArray(StandardCharsets.UTF_8).size > maxFrameBytes) return false
        ws.send(text)
        return true
    }

    fun disconnect(id: String?) {
        val ws = synchronized(lock) {
            if (id != null && id == currentId) current else null
        }
        ws?.close(CloseFrame.NORMAL, "bye")
    }

    private fun newId(): String {
        val b = ByteArray(6)
        RANDOM.nextBytes(b)
        val sb = StringBuilder("c")
        for (x in b) {
            sb.append(String.format("%02x", x))
        }
        return sb.toString()
    }

    /**
     * TCP accept gate before TLS: enforces [policy] and single-computer exclusivity.
     */
    private inner class Gate(
        private val tlsFactory: WebSocketServerFactory,
    ) : WebSocketServerFactory {
        @Throws(IOException::class)
        override fun wrapChannel(channel: SocketChannel, key: SelectionKey): ByteChannel {
            val socket = channel.socket()
            val local = socket.localSocketAddress
            val remote = socket.remoteSocketAddress
            if (local !is InetSocketAddress || remote !is InetSocketAddress || !policy.allow(local, remote)) {
                throw IOException("not allowed")
            }
            synchronized(lock) {
                if (current != null) throw IOException("busy")
            }
            return tlsFactory.wrapChannel(channel, key)
        }

        override fun createWebSocket(a: WebSocketAdapter, d: Draft): WebSocketImpl =
            tlsFactory.createWebSocket(a, d)

        override fun createWebSocket(a: WebSocketAdapter, d: List<Draft>): WebSocketImpl =
            tlsFactory.createWebSocket(a, d)

        override fun close() {
            tlsFactory.close()
        }
    }

    private inner class Server(address: InetSocketAddress) : WebSocketServer(
        address,
        listOf<Draft>(
            Draft_6455(
                emptyList(),
                listOf<IProtocol>(Protocol("")),
                maxFrameBytes,
            ),
        ),
    ) {
        val started = CountDownLatch(1)
        val failure = AtomicReference<Exception?>()

        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            val id: String
            synchronized(lock) {
                if (current != null) {
                    conn.close(CloseFrame.TRY_AGAIN_LATER, "busy")
                    return
                }
                id = newId()
                current = conn
                currentId = id
                conn.setAttachment(id)
            }
            val remote = conn.remoteSocketAddress?.address?.hostAddress.orEmpty()
            listener.onOpen(id, remote)
        }

        override fun onMessage(conn: WebSocket, message: String) {
            val id = conn.getAttachment<String>() ?: return
            if (message.toByteArray(StandardCharsets.UTF_8).size > maxFrameBytes) {
                conn.close(CloseFrame.TOOBIG, "too big")
                return
            }
            listener.onMessage(id, message)
        }

        override fun onMessage(conn: WebSocket, message: ByteBuffer) {
            conn.close(CloseFrame.REFUSE, "text only")
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
            val id = conn.getAttachment<String>() ?: return
            synchronized(lock) {
                if (id == currentId) {
                    current = null
                    currentId = null
                }
            }
            listener.onClose(id, code, reason.orEmpty())
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            if (conn == null && started.count > 0) {
                failure.compareAndSet(null, ex)
                started.countDown()
            }
        }

        override fun onStart() {
            started.countDown()
        }
    }

    companion object {
        private val RANDOM = SecureRandom()
    }
}
