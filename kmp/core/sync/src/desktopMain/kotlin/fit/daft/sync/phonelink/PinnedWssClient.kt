package fit.daft.sync.phonelink

import fit.daft.protocol.CertificatePin
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.crypto.Nip01
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Pure JVM cert-pinned Ktor OkHttp WSS client replacing Electron's hidden BrowserWindow
 * transport (`electron/pairing-transport.cjs`).
 *
 * Pinning invariants:
 * - Enforces exact DER SHA-256 match against `pin.fingerprint` inside a custom
 *   [X509TrustManager] AND re-verifies `hostname == dialHost` + pin inside [HostnameVerifier].
 * - Aborts the TLS handshake immediately on mismatch BEFORE any HTTP/WebSocket frame is sent.
 * - Uses fresh non-pooled connections, disables redirects, and forces HTTP/1.1.
 * - `pin-mismatch` always outranks `unreachable` across candidate hosts.
 */
class PinnedWssClient(
    private val connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
    private val maxFrameBytes: Long = MAX_FRAME_BYTES,
    internal val dialHostMapper: ((String) -> String)? = null,
) {
    fun checkPin(pin: CertificatePin) {
        if (pin.hosts.size !in 1..2 || pin.hosts.toSet().size != pin.hosts.size) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Pin must have 1 or 2 unique hosts")
        }
        if (!pin.hosts.all { PairingV2.isPrivateIPv4(it) }) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Hosts must be private IPv4 addresses")
        }
        if (pin.port !in 1024..65535) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Invalid port: ${pin.port}")
        }
        if (pin.fingerprint.size != 32) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Fingerprint must be 32 bytes")
        }
    }

    suspend fun connect(pin: CertificatePin): PhoneTransport {
        checkPin(pin)
        val expectedFp = pin.fingerprint.copyOf()
        var sawPinMismatch = false
        var lastError: Throwable? = null

        for (candidate in pin.hosts) {
            val dialHost = dialHostMapper?.invoke(candidate) ?: candidate
            val pinMismatch = AtomicBoolean(false)
            val okHttp = buildPinnedOkHttpClient(dialHost, expectedFp, pinMismatch)
            val ktorClient = HttpClient(OkHttp) {
                followRedirects = false
                engine {
                    preconfigured = okHttp
                }
                install(WebSockets)
            }
            try {
                val url = "wss://$dialHost:${pin.port}/"
                val session = ktorClient.webSocketSession(url)
                return KtorPinnedTransport(ktorClient, okHttp, session, maxFrameBytes.toInt())
            } catch (t: Throwable) {
                runCatching { ktorClient.close() }
                runCatching { okHttp.connectionPool.evictAll() }
                if (pinMismatch.get() || isPinMismatchCause(t)) {
                    sawPinMismatch = true
                }
                lastError = t
            }
        }

        if (sawPinMismatch) {
            throw PairingException(
                PairingErrorCode.PIN_MISMATCH,
                "Something answered at the phone's address, but its certificate did not match the pairing link",
            )
        }
        throw PairingException(
            PairingErrorCode.UNREACHABLE,
            "Couldn't reach the phone: ${lastError?.javaClass?.simpleName}: ${lastError?.message}",
        )
    }

    private fun isPinMismatchCause(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is CertificateException && cur.message?.contains("pin mismatch", ignoreCase = true) == true) {
                return true
            }
            if (cur is SSLException && cur.message?.contains("pin mismatch", ignoreCase = true) == true) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun buildPinnedOkHttpClient(
        dialHost: String,
        expectedFp: ByteArray,
        pinMismatch: AtomicBoolean,
    ): OkHttpClient {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: run {
                    pinMismatch.set(true)
                    throw CertificateException("Certificate pin mismatch: empty chain")
                }
                val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                if (!MessageDigest.isEqual(actual, expectedFp)) {
                    pinMismatch.set(true)
                    throw CertificateException("Certificate pin mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())

        val hostnameVerifier = HostnameVerifier { hostname, session ->
            if (hostname != dialHost) {
                pinMismatch.set(true)
                return@HostnameVerifier false
            }
            val peer = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                ?: run {
                    pinMismatch.set(true)
                    return@HostnameVerifier false
                }
            val actual = MessageDigest.getInstance("SHA-256").digest(peer.encoded)
            val ok = MessageDigest.isEqual(actual, expectedFp)
            if (!ok) pinMismatch.set(true)
            ok
        }

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(hostnameVerifier)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(0, 1L, TimeUnit.MILLISECONDS))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .build()
    }

    private class KtorPinnedTransport(
        private val client: HttpClient,
        private val okHttp: OkHttpClient,
        private val session: WebSocketSession,
        private val maxFrameBytes: Int,
    ) : PhoneTransport {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val earlyMessages = ArrayList<JsonElement>()
        private var messageListener: ((JsonElement) -> Unit)? = null
        private var closeListener: ((Throwable?) -> Unit)? = null
        private var closedEarly: Pair<Boolean, Throwable?>? = null
        private var closed = false
        private val readerJob: Job

        private val outgoingTexts = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        private val senderJob: Job

        init {
            senderJob = scope.launch {
                for (text in outgoingTexts) {
                    runCatching { session.send(Frame.Text(text)) }
                        .onFailure {
                            finish(PairingException(PairingErrorCode.CLOSED, "Send failed"))
                            break
                        }
                }
            }
            readerJob = scope.launch {
                var closeReason: Throwable? = null
                try {
                    while (true) {
                        val frame = session.incoming.receiveCatching().getOrNull() ?: break
                        if (frame is Frame.Text) {
                            val text = frame.readText()
                            if (text.encodeToByteArray().size > maxFrameBytes) {
                                closeReason = PairingException(PairingErrorCode.CLOSED, "Frame exceeded limit")
                                break
                            }
                            val parsed = runCatching { Nip01.json.parseToJsonElement(text) }.getOrNull()
                            if (parsed == null) {
                                closeReason = PairingException(PairingErrorCode.BAD_MESSAGE, "Unreadable message")
                                break
                            }
                            val cb = synchronized(this@KtorPinnedTransport) {
                                if (messageListener == null) {
                                    earlyMessages.add(parsed)
                                    null
                                } else {
                                    messageListener
                                }
                            }
                            cb?.invoke(parsed)
                        }
                    }
                } catch (t: Throwable) {
                    closeReason = t
                } finally {
                    finish(closeReason ?: PairingException(PairingErrorCode.CLOSED, "The phone disconnected"))
                }
            }
        }

        private fun finish(reason: Throwable?) {
            val cb = synchronized(this) {
                if (closed) return
                closed = true
                outgoingTexts.close()
                val listener = closeListener
                if (listener == null) {
                    closedEarly = true to reason
                }
                listener
            }
            runCatching { client.close() }
            runCatching { okHttp.connectionPool.evictAll() }
            cb?.invoke(reason)
        }

        override fun send(message: JsonElement) {
            if (synchronized(this) { closed }) {
                throw PairingException(PairingErrorCode.CLOSED, "The connection was closed")
            }
            val text = Nip01.json.encodeToString(message)
            if (text.encodeToByteArray().size > maxFrameBytes) {
                throw PairingException(PairingErrorCode.BAD_MESSAGE, "Message too large")
            }
            outgoingTexts.trySend(text)
        }

        override fun close() {
            val alreadyClosed = synchronized(this) {
                if (closed) true else {
                    closed = true
                    outgoingTexts.close()
                    false
                }
            }
            if (alreadyClosed) return
            senderJob.cancel()
            readerJob.cancel()
            scope.launch {
                runCatching { session.close(CloseReason(CloseReason.Codes.NORMAL, "bye")) }
                runCatching { client.close() }
                runCatching { okHttp.connectionPool.evictAll() }
            }
        }

        override fun onMessage(listener: (JsonElement) -> Unit) {
            val drained = synchronized(this) {
                messageListener = listener
                val copy = earlyMessages.toList()
                earlyMessages.clear()
                copy
            }
            drained.forEach(listener)
        }

        override fun onClose(listener: (Throwable?) -> Unit) {
            val early = synchronized(this) {
                closeListener = listener
                closedEarly
            }
            if (early != null) listener(early.second)
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS: Long = 8_000L
        const val MAX_FRAME_BYTES: Long = 5L * 1024L * 1024L
    }
}
