package fit.daft.sync.relay

import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.RelayLists
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class CachedPeerRelayList(
    val relays: List<String> = emptyList(),
    @SerialName("at") val createdAt: Long = 0L,
)

@Serializable
data class PublishedRelayList(val relays: String = "", val at: Long = 0L)

@Serializable
data class PeerRelayState(
    val lists: Map<String, CachedPeerRelayList> = emptyMap(),
    val hints: Map<String, List<String>> = emptyMap(),
    val published: PublishedRelayList? = null,
)

/**
 * Where the riders you follow and your circle members write (NIP-65, `kind 10002`), so their posts
 * can be read and a gift wrap reaches them. The rider's own list goes out when it changes, and weekly.
 *
 * Ported from `src/daft-backend/peer-relays.js`.
 *
 * @param getPeers the riders followed and the circle members
 */
class PeerRelays(
    private val storage: VaultKeyValue,
    private val sharing: SharingController,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
    private val getPeers: () -> Collection<String> = { emptyList() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private fun load(): PeerRelayState {
        val raw = storage.getItem(STORAGE_KEY) ?: return PeerRelayState()
        return runCatching { json.decodeFromString(PeerRelayState.serializer(), raw) }
            .getOrDefault(PeerRelayState())
    }

    private fun save(state: PeerRelayState) {
        storage.setItem(STORAGE_KEY, json.encodeToString(PeerRelayState.serializer(), state))
    }

    private fun peers(): List<String> = getPeers().distinct().filter { ProtocolValidation.isPubkeyHex(it) }

    private fun of(state: PeerRelayState, pubkey: String): List<String> =
        state.lists[pubkey]?.relays ?: state.hints[pubkey].orEmpty()

    /** Where one rider writes: their relay list, else what a link or an invite named. */
    fun relaysFor(pubkey: String): List<String> =
        RelayLists.cleanRelays(of(load(), pubkey.lowercase()), RelayLists.RELAYS_PER_RIDER)

    /** Every peer's relays (not the rider's own), at most [PEER_RELAYS_MAX]. */
    fun allPeerRelays(): List<String> {
        val state = load()
        val own = sharing.getEndpoints().relays.toSet()
        return peers().asSequence().flatMap { of(state, it) }
            .filter { it !in own && RelayLists.isPeerRelay(it) }
            .distinct().take(PEER_RELAYS_MAX).toList()
    }

    /** Relays a link or an invite named for a rider. */
    fun learn(pubkey: String, relays: List<String>) {
        if (!ProtocolValidation.isPubkeyHex(pubkey)) return
        val clean = RelayLists.cleanRelays(relays, RelayLists.RELAYS_PER_RIDER)
        if (clean.isEmpty()) return
        val state = load()
        save(state.copy(hints = state.hints + (pubkey to clean)))
    }

    /** Asks for the peers' newest relay lists and keeps them. */
    suspend fun refresh(): Boolean {
        val wanted = peers()
        if (wanted.isEmpty()) return false
        val events = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(JsonPrimitive(RelayLists.RELAY_LIST_KIND)) })
                put("authors", buildJsonArray { wanted.forEach { add(JsonPrimitive(it)) } })
            },
        )
        val state = load()
        val lists = LinkedHashMap(state.lists)
        var changed = false
        for (ev in events) {
            val r = RelayLists.readRelayList(ev) ?: continue
            if (r.pubkey !in wanted || r.relays.isEmpty() || (lists[r.pubkey]?.createdAt ?: 0L) >= r.createdAt) continue
            lists[r.pubkey] = CachedPeerRelayList(r.relays, r.createdAt)
            changed = true
        }
        if (changed) save(state.copy(lists = lists))
        return changed
    }

    /** Publishes the rider's own relay list when it changed or a week went by. */
    suspend fun publishOwn(): Boolean {
        val own = RelayLists.cleanRelays(sharing.getEndpoints().relays)
        if (own.isEmpty()) return false
        val sig = own.joinToString(" ")
        val now = nowMs()
        load().published?.let { if (it.relays == sig && now - it.at < REPUBLISH_MS) return false }
        val event = sharing.publish(RelayLists.relayListTemplate(own, now / 1000L)).event
        // And to the peers' relays, so a circle owner finds a new member's.
        val theirs = allPeerRelays()
        if (theirs.isNotEmpty()) runCatching { sharing.publishTo(theirs, event) }.onFailure { if (it is CancellationException) throw it }
        save(load().copy(published = PublishedRelayList(sig, now)))
        return true
    }

    companion object {
        const val STORAGE_KEY: String = "daftfit:share:peer-relays.v1"
        const val PEER_RELAYS_MAX: Int = 20
        const val REPUBLISH_MS: Long = 7L * 24L * 3600L * 1000L
    }
}
