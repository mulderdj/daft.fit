package fit.daft.sync.phonelink

import kotlinx.serialization.json.JsonElement

/**
 * Bidirectional JSON message transport carried over a pinned WSS connection
 * (or a deterministic fake transport in `commonTest`).
 */
interface PhoneTransport {
    fun send(message: JsonElement)
    fun close()
    fun onMessage(listener: (JsonElement) -> Unit)
    fun onClose(listener: (Throwable?) -> Unit)
}

/** Why the phone's server could not start, as a plain code for the screens. */
class PhoneLinkStartException(
    val code: String, // "no-network" | "local-network-denied" | "local-network-undeclared" | "unavailable"
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class StartedPhoneLink(
    val hosts: List<String>,
    val port: Int,
    val fingerprintBase64Url: String,
)

/**
 * Phone-side WSS link interface implemented by [PhoneLinkServer] on Android
 * (or a fake link in `commonTest`).
 */
interface NativePhoneLink {
    suspend fun start(port: Int = 0, awake: Boolean = false, ask: Boolean = false): StartedPhoneLink
    suspend fun send(connectionId: String, data: String): Boolean
    suspend fun disconnect(connectionId: String)
    suspend fun stop()
    suspend fun awake(on: Boolean) {}

    fun onOpen(listener: (connectionId: String, remote: String) -> Unit): () -> Unit
    fun onMessage(listener: (connectionId: String, data: String) -> Unit): () -> Unit
    fun onClose(listener: (connectionId: String, code: Int, reason: String) -> Unit): () -> Unit
}
