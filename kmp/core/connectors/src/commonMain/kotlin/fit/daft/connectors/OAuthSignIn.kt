package fit.daft.connectors

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Something a connected service said no to; [message] is for the rider and never holds a key or token. */
class BrandError(
    message: String,
    val status: Int = 0,
    val revoked: Boolean = false,
    val retryAfterMs: Long = 0L,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

internal fun formEncode(params: Map<String, String>): String =
    params.entries.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}" }

/** Proof Key for Code Exchange (RFC 7636): the sign-in works without a secret in the app. */
@OptIn(ExperimentalEncodingApi::class)
internal object Pkce {
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun random(bytes: Int = 32): String = base64.encode(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    fun challenge(verifier: String): String =
        base64.encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}

/**
 * Catches the browser's return from a service's sign-in page (RFC 8252, loopback redirect): a listener
 * on this device only, open just while the rider signs in. Nothing goes through a server of ours.
 */
class LoopbackSignIn(port: Int = PORT) : AutoCloseable {
    private val server = try {
        ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))
    } catch (e: java.io.IOException) {
        throw BrandError("Another sign-in is still open. Finish it or try again in a few minutes.", cause = e)
    }
    val port: Int = server.localPort

    /** The code for the sign-in with this [state]; answers of other sites or older tries are ignored. */
    suspend fun awaitCode(state: String, timeoutMs: Long = TIMEOUT_MS): String = withContext(Dispatchers.IO) { code(state, timeoutMs) }

    private suspend fun code(state: String, timeoutMs: Long): String {
        server.soTimeout = 500
        val until = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            coroutineContext.ensureActive()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                // only now: an answer that came while the phone had put the app aside is still waiting
                if (System.nanoTime() > until) throw BrandError("The sign-in took too long. Try again.")
                continue
            }
            val query = runCatching { socket.use { answer(it, state) } }.getOrNull() ?: continue
            query["error"]?.let { throw BrandError(if (it == "access_denied") "The sign-in was not allowed." else "The sign-in failed.") }
            query["code"]?.let { return it }
        }
    }

    /** What the browser brought, or null when it is not the answer to this sign-in. */
    private fun answer(socket: Socket, state: String): Map<String, String>? {
        socket.soTimeout = 3_000
        val input = socket.getInputStream()
        val line = StringBuilder()
        while (line.length < MAX_LINE) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            line.append(c.toChar())
        }
        val target = line.trim().split(' ').takeIf { it.size >= 2 && it[0] == "GET" }?.get(1)
        val query = target?.takeIf { it.startsWith("$PATH?") }?.substringAfter('?')?.split('&')?.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }?.takeIf { it["state"] == state && ("code" in it || "error" in it) }
        val page = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><title>DAFT.fit</title>" +
            "<body style=\"font:18px sans-serif;margin:3em\">" + if (query != null) "&#10003; DAFT.fit" else "DAFT.fit"
        val body = page.toByteArray()
        val head = "HTTP/1.1 ${if (query != null) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        runCatching { socket.getOutputStream().run { write(head.toByteArray()); write(body); flush() } }
        return query
    }

    override fun close() = server.close()

    companion object {
        /** Riders enter this address with the service, so it can't change. */
        const val PORT: Int = 47653
        const val PATH: String = "/callback"
        const val REDIRECT: String = "http://localhost:$PORT$PATH"
        private const val TIMEOUT_MS = 5 * 60_000L
        private const val MAX_LINE = 8_192
    }
}
