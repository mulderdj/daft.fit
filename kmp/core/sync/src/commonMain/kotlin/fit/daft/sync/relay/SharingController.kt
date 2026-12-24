package fit.daft.sync.relay

import fit.daft.protocol.NormalizedEndpoints
import fit.daft.protocol.Circles
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.VaultKeyValue
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
private data class StoredEndpoints(
    val relays: List<String> = emptyList(),
    val blossom: List<String> = emptyList(),
    val onlyMyHosts: Boolean = true,
    val peerRelays: Boolean = true,
)

data class PublishedShareResult(
    val event: NostrEvent,
    val waiting: Boolean,
    val results: List<PublishResult> = emptyList(),
)

/**
 * Central sharing coordinator uniting relay pool, Room-backed [ShareOutbox],
 * [BlossomClient], endpoint allowlist checks, and NIP-65 peer relays.
 *
 * Ported from `src/daft-backend/sharing.js`.
 */
class SharingController(
    private val storage: VaultKeyValue,
    private val outbox: ShareOutbox,
    private val getSecretKey: () -> ByteArray,
    private val socketFactory: RelaySocketFactory = KtorRelaySocketFactory(),
    private val httpClient: HttpClient = HttpClient { followRedirects = false },
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val log: (String) -> Unit = {},
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var peerRelays: PeerRelays? = null

    val relayClient: RelayClient = RelayClient(
        canContact = ::canContact,
        signer = ::sign,
        socketFactory = socketFactory,
        nowS = nowS,
        log = log,
    )

    val blossomClient: BlossomClient = BlossomClient(
        canContact = ::canContact,
        signer = ::sign,
        httpClient = httpClient,
        nowS = nowS,
    )

    fun setPeerRelays(peerRelays: PeerRelays?) {
        this.peerRelays = peerRelays
    }

    fun getEndpoints(): ShareEndpoints {
        val raw = storage.getItem(ENDPOINTS_KEY) ?: return ShareEndpointRules.emptyShareEndpoints()
        val stored = runCatching { json.decodeFromString(StoredEndpoints.serializer(), raw) }.getOrNull()
            ?: return ShareEndpointRules.emptyShareEndpoints()
        return ShareEndpointRules.normalizeShareEndpoints(
            relays = stored.relays,
            blossom = stored.blossom,
            onlyMyHosts = stored.onlyMyHosts,
            peerRelays = stored.peerRelays,
        ).endpoints.let { it.copy(blossom = ShareEndpointRules.replaceRetiredBlossom(it.blossom)) }
    }

    fun setEndpoints(next: ShareEndpoints): ShareEndpoints = saveEndpoints(next).endpoints

    /** Keeps the rider's servers; `problems` names the addresses that were left out. */
    fun saveEndpoints(next: ShareEndpoints): NormalizedEndpoints {
        val result = ShareEndpointRules.normalizeShareEndpoints(
            relays = next.relays,
            blossom = next.blossom,
            onlyMyHosts = next.onlyMyHosts,
            peerRelays = next.peerRelays,
        )
        val normalized = result.endpoints
        storage.setItem(
            ENDPOINTS_KEY,
            json.encodeToString(
                StoredEndpoints.serializer(),
                StoredEndpoints(
                    relays = normalized.relays,
                    blossom = normalized.blossom,
                    onlyMyHosts = normalized.onlyMyHosts,
                    peerRelays = normalized.peerRelays,
                ),
            ),
        )
        return result
    }

    fun canContact(url: String): Boolean {
        val ep = getEndpoints()
        if (ShareEndpointRules.canContact(url, ep)) return true
        if (!ep.peerRelays) return false
        val known = peerRelays?.allPeerRelays().orEmpty()
        val origin = originOf(url) ?: return false
        return known.any { originOf(it) == origin }
    }

    private fun originOf(url: String): String? {
        val u = fit.daft.protocol.crypto.ByteEncoding.parseUrl(url) ?: return null
        return "${u.scheme}://${u.host.lowercase()}"
    }

    fun sign(template: NostrEventTemplate): NostrEvent {
        val sk = getSecretKey()
        return try {
            Nip01.finalizeEvent(template, sk)
        } finally {
            sk.fill(0)
        }
    }

    /** Signs, persists in the Room outbox, and flushes immediately. */
    suspend fun publish(
        template: NostrEventTemplate,
        extraRelays: List<String> = emptyList(),
    ): PublishedShareResult = publishSigned(sign(template), extraRelays)

    /** Persists a signed event in the Room outbox and flushes (direct fanout for gift wraps). */
    suspend fun publishSigned(
        event: NostrEvent,
        extraRelays: List<String> = emptyList(),
    ): PublishedShareResult {
        val own = getEndpoints().relays
        outbox.enqueue(event, (own + extraRelays).distinct())
        // A gift wrap also goes once, straight to where its recipient reads.
        if (event.kind == Circles.GIFT_WRAP_KIND) {
            val to = event.tags.filter { it.size >= 2 && it[0] == "p" }
                .flatMap { peerRelays?.relaysFor(it[1]).orEmpty() }
                .filter { it !in own && canContact(it) }.distinct()
            if (to.isNotEmpty()) runCatching { relayClient.publish(to, event) }.onFailure { if (it is CancellationException) throw it }
        }
        val report = flush()
        val stillPending = outbox.pending().any { it.event.id == event.id }
        return PublishedShareResult(
            event = event,
            waiting = stillPending || report.delivered == 0 && report.remaining > 0,
        )
    }

    /** Direct publish without touching the outbox (used by live beacon). */
    suspend fun publishNow(
        event: NostrEvent,
        relays: List<String> = getEndpoints().relays,
    ): List<PublishResult> = relayClient.publish(relays, event)

    suspend fun publishTo(
        relays: List<String>,
        event: NostrEvent,
    ): List<PublishResult> = relayClient.publish(relays.filter(::canContact), event)

    suspend fun query(
        filter: JsonObject,
        extraRelays: List<String> = emptyList(),
        timeoutMs: Long = RelayClient.QUERY_TIMEOUT_MS,
    ): List<NostrEvent> {
        val ep = getEndpoints()
        val peerUrls = if (ep.peerRelays) peerRelays?.allPeerRelays().orEmpty() else emptyList()
        val targets = (ep.relays + extraRelays + peerUrls).distinct()
        if (targets.isEmpty()) return emptyList()
        return relayClient.query(targets, filter, timeoutMs)
    }

    /** Uploads to all configured Blossom servers; succeeds if at least one accepts. */
    suspend fun uploadBlob(
        bytes: ByteArray,
        mimeType: String = "application/octet-stream",
    ): BlossomUploadResult {
        val servers = getEndpoints().blossom
        if (servers.isEmpty()) {
            throw BlossomException(BlossomErrorCode.BLOCKED, "No Blossom servers configured")
        }
        val errors = ArrayList<Throwable>()
        var firstSuccess: BlossomUploadResult? = null
        for (server in servers) {
            try {
                val res = blossomClient.upload(server, bytes, mimeType)
                if (firstSuccess == null) firstSuccess = res
            } catch (t: Throwable) {
                errors.add(t)
                log("blossom ${ShareEndpointRules.hostOf(server)}: ${t.message}")
            }
        }
        firstSuccess?.let { return it }
        // Every server's own reason: they can refuse for different ones.
        val first = errors.first()
        throw BlossomException(
            (first as? BlossomException)?.code ?: BlossomErrorCode.NETWORK,
            errors.joinToString(", ") { it.message ?: "Blossom upload failed" },
            first,
        )
    }

    /** Downloads from the first Blossom server returning verified bytes matching [sha256]. */
    suspend fun getBlob(
        sha256: String,
        preferredServers: List<String> = emptyList(),
    ): ByteArray {
        val servers = (preferredServers + getEndpoints().blossom).distinct()
        if (servers.isEmpty()) {
            throw BlossomException(BlossomErrorCode.NOT_FOUND, "No Blossom servers configured")
        }
        var lastError: Throwable? = null
        for (server in servers) {
            try {
                return blossomClient.get(server, sha256)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw (lastError as? BlossomException
            ?: BlossomException(BlossomErrorCode.NOT_FOUND, "Blob not found on any Blossom server", lastError))
    }

    suspend fun removeBlob(sha256: String): Boolean {
        val servers = getEndpoints().blossom
        if (servers.isEmpty()) return false
        var allOk = true
        for (server in servers) {
            val ok = runCatching { blossomClient.remove(server, sha256) }.getOrDefault(false)
            if (!ok) allOk = false
        }
        return allOk
    }

    /** The same, and a server that can't be reached now is no reason to stop. */
    suspend fun removeBlobQuietly(sha256: String) {
        runCatching { removeBlob(sha256) }.onFailure { if (it is CancellationException) throw it }
    }

    /** Never sent yet: it needn't go any more. */
    suspend fun drop(eventId: String) = outbox.remove(eventId)

    suspend fun flush(): OutboxFlushReport =
        outbox.flush(getEndpoints().relays) { urls, ev -> relayClient.publish(urls, ev) }

    suspend fun close() {
        relayClient.close()
    }

    companion object {
        const val ENDPOINTS_KEY: String = "daftfit:share:endpoints.v1"
    }
}
