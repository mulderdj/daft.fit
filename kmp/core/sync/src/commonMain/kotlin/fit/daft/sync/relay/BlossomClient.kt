package fit.daft.sync.relay

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class BlossomErrorCode(val wire: String) {
    BLOCKED("blocked"),
    REFUSED("refused"),
    MISMATCH("mismatch"),
    TOO_LARGE("too-large"),
    NOT_FOUND("not-found"),
    NETWORK("network"),
}

class BlossomException(
    val code: BlossomErrorCode,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class BlossomUploadResult(
    val sha256: String,
    val size: Long,
    val url: String,
    val server: String,
)

/**
 * Blossom content-addressed blob client (`kind 24242` auth, SHA-256 verification,
 * 16 MiB cap, redirects disabled so `Nostr` auth headers are never forwarded).
 * Ported from `src/daft-backend/blossom-client.js`.
 */
class BlossomClient(
    private val canContact: (String) -> Boolean,
    private val signer: (NostrEventTemplate) -> NostrEvent,
    private val httpClient: HttpClient = HttpClient { followRedirects = false },
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
) {
    private fun baseUrl(server: String): String {
        val trimmed = server.trim().trimEnd('/')
        if (!canContact(trimmed)) {
            throw BlossomException(BlossomErrorCode.BLOCKED, "blocked: not one of your servers")
        }
        return trimmed
    }

    private fun authHeader(verb: String, sha256: String): String {
        val template = NostrEventTemplate(
            kind = BLOSSOM_AUTH_KIND,
            createdAt = nowS(),
            tags = listOf(
                listOf("t", verb),
                listOf("x", sha256),
                listOf("expiration", (nowS() + AUTH_TTL_S).toString()),
            ),
            content = "$verb ${sha256.take(12)}",
        )
        val signed = signer(template)
        val jsonText = Nip01.json.encodeToString(signed)
        return "Nostr ${ByteEncoding.bytesToBase64(jsonText.encodeToByteArray())}"
    }

    private fun hostName(base: String): String = ShareEndpointRules.hostOf(base).substringAfter("://")

    private fun checkNoRedirect(status: HttpStatusCode) {
        if (status.value in 300..399) {
            throw BlossomException(BlossomErrorCode.REFUSED, "Redirect refused (${status.value})")
        }
    }

    private fun validateReturnedUrl(returned: String?, serverBase: String, sha256: String): String {
        if (returned.isNullOrBlank()) return "$serverBase/$sha256"
        val rUrl = ByteEncoding.parseUrl(returned)
            ?: return "$serverBase/$sha256"
        val sUrl = ByteEncoding.parseUrl(serverBase)
            ?: return "$serverBase/$sha256"
        val sameOrigin = rUrl.scheme == sUrl.scheme && rUrl.host.lowercase() == sUrl.host.lowercase()
        val safeScheme = rUrl.scheme == "https" ||
            (rUrl.scheme == "http" && ShareEndpointRules.isOwnNetworkHost(rUrl.host))
        return if (sameOrigin && safeScheme && canContact(returned)) returned else "$serverBase/$sha256"
    }

    suspend fun upload(
        server: String,
        bytes: ByteArray,
        mimeType: String = "application/octet-stream",
    ): BlossomUploadResult {
        val base = baseUrl(server)
        if (bytes.size.toLong() > BLOSSOM_MAX_BYTES) {
            throw BlossomException(BlossomErrorCode.TOO_LARGE, "File exceeds 16 MiB Blossom limit")
        }
        val sha256 = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))
        val auth = authHeader("upload", sha256)
        val resp = try {
            httpClient.put("$base/upload") {
                header(HttpHeaders.Authorization, auth)
                header("X-SHA-256", sha256)
                contentType(ContentType.parse(mimeType))
                setBody(bytes)
            }
        } catch (t: Throwable) {
            throw BlossomException(BlossomErrorCode.NETWORK, "${hostName(base)} can't be reached", t)
        }
        checkNoRedirect(resp.status)
        if (resp.status.value !in 200..299) {
            val reason = resp.headers["X-Reason"]?.trim()?.take(REASON_MAX).orEmpty()
            throw BlossomException(
                BlossomErrorCode.REFUSED,
                "${hostName(base)} refused the file (${listOf(resp.status.value.toString(), reason).filter { it.isNotEmpty() }.joinToString(" ")})",
            )
        }
        val bodyText = runCatching { resp.readRawBytes().decodeToString() }.getOrDefault("")
        val descriptor = runCatching { Nip01.json.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
        val returnedSha = (descriptor?.get("sha256") as? JsonPrimitive)?.contentOrNull?.lowercase()
        if (returnedSha != null && returnedSha != sha256) {
            throw BlossomException(BlossomErrorCode.MISMATCH, "Blossom server returned mismatched SHA-256")
        }
        val returnedUrl = (descriptor?.get("url") as? JsonPrimitive)?.contentOrNull
        return BlossomUploadResult(
            sha256 = sha256,
            size = bytes.size.toLong(),
            url = validateReturnedUrl(returnedUrl, base, sha256),
            server = base,
        )
    }

    suspend fun get(server: String, sha256: String): ByteArray {
        val base = baseUrl(server)
        val hash = sha256.lowercase()
        if (!ProtocolValidation.isSha256Hex(hash)) {
            throw BlossomException(BlossomErrorCode.REFUSED, "Invalid SHA-256 hash")
        }
        var resp = try {
            httpClient.get("$base/$hash")
        } catch (t: Throwable) {
            throw BlossomException(BlossomErrorCode.NETWORK, "Blossom download failed", t)
        }
        checkNoRedirect(resp.status)
        if (resp.status == HttpStatusCode.Unauthorized) {
            val auth = authHeader("get", hash)
            resp = try {
                httpClient.get("$base/$hash") {
                    header(HttpHeaders.Authorization, auth)
                }
            } catch (t: Throwable) {
                throw BlossomException(BlossomErrorCode.NETWORK, "Blossom authenticated download failed", t)
            }
            checkNoRedirect(resp.status)
        }
        if (resp.status == HttpStatusCode.NotFound) {
            throw BlossomException(BlossomErrorCode.NOT_FOUND, "Blob not found")
        }
        if (resp.status.value !in 200..299) {
            throw BlossomException(BlossomErrorCode.REFUSED, "Blossom download refused (${resp.status.value})")
        }
        val bytes = try {
            resp.readRawBytes()
        } catch (t: Throwable) {
            throw BlossomException(BlossomErrorCode.NETWORK, "Failed reading Blossom body", t)
        }
        if (bytes.size.toLong() > BLOSSOM_MAX_BYTES) {
            throw BlossomException(BlossomErrorCode.TOO_LARGE, "Downloaded blob exceeds 16 MiB limit")
        }
        val actual = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))
        if (actual != hash) {
            throw BlossomException(BlossomErrorCode.MISMATCH, "Blob SHA-256 mismatch")
        }
        return bytes
    }

    suspend fun has(server: String, sha256: String): Boolean {
        val base = baseUrl(server)
        val hash = sha256.lowercase()
        if (!ProtocolValidation.isSha256Hex(hash)) return false
        val resp = try {
            httpClient.head("$base/$hash")
        } catch (t: Throwable) {
            throw BlossomException(BlossomErrorCode.NETWORK, "Blossom HEAD failed", t)
        }
        checkNoRedirect(resp.status)
        return resp.status.value in 200..299
    }

    suspend fun remove(server: String, sha256: String): Boolean {
        val base = baseUrl(server)
        val hash = sha256.lowercase()
        if (!ProtocolValidation.isSha256Hex(hash)) {
            throw BlossomException(BlossomErrorCode.REFUSED, "Invalid SHA-256 hash")
        }
        val auth = authHeader("delete", hash)
        val resp = try {
            httpClient.delete("$base/$hash") {
                header(HttpHeaders.Authorization, auth)
            }
        } catch (t: Throwable) {
            throw BlossomException(BlossomErrorCode.NETWORK, "Blossom DELETE failed", t)
        }
        checkNoRedirect(resp.status)
        if (resp.status == HttpStatusCode.NotFound || resp.status.value in 200..299) {
            return true
        }
        throw BlossomException(BlossomErrorCode.REFUSED, "Blossom DELETE refused (${resp.status.value})")
    }

    companion object {
        const val BLOSSOM_AUTH_KIND: Int = 24242
        const val AUTH_TTL_S: Long = 300L
        private const val REASON_MAX = 120
        const val BLOSSOM_MAX_BYTES: Long = 16L * 1024L * 1024L
    }
}
