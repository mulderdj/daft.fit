package fit.daft.sync.relay

import fit.daft.protocol.RelayLists
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class CachedPeerRelayList(
    val relays: List<String>,
    val createdAt: Long,
)

@Serializable
data class PeerRelayState(
    val lists: Map<String, CachedPeerRelayList> = emptyMap(),
    val hints: Map<String, List<String>> = emptyMap(),
    val publishedAtMs: Long = 0L,
)

/**
 * NIP-65 peer relay discovery and caching (`kind 10002`).
 * Ported from `src/daft-backend/peer-relays.js`.
 */
class PeerRelays(
    private val storage: VaultKeyValue,
    private val sharing: SharingController,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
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

    fun relaysFor(pubkey: String): List<String> {
        val state = load()
        val pk = pubkey.lowercase()
        val fromList = state.lists[pk]?.relays.orEmpty()
        val fromHints = state.hints[pk].orEmpty()
        return RelayLists.cleanRelays(fromList + fromHints, RelayLists.RELAYS_PER_RIDER)
    }

    fun allPeerRelays(): List<String> {
        val state = load()
        val out = LinkedHashSet<String>()
        for (entry in state.lists.values) {
            for (r in entry.relays) {
                if (RelayLists.isPeerRelay(r)) out.add(r)
                if (out.size >= PEER_RELAYS_MAX) return out.toList()
            }
        }
        for (hintList in state.hints.values) {
            for (r in hintList) {
                if (RelayLists.isPeerRelay(r)) out.add(r)
                if (out.size >= PEER_RELAYS_MAX) return out.toList()
            }
        }
        return out.toList()
    }

    fun addHints(pubkey: String, relays: List<String>) {
        val clean = RelayLists.cleanRelays(relays, RelayLists.RELAYS_PER_RIDER)
        if (clean.isEmpty()) return
        val state = load()
        val nextHints = LinkedHashMap(state.hints)
        nextHints[pubkey.lowercase()] = clean
        save(state.copy(hints = nextHints))
    }

    suspend fun refresh(peers: List<String>): Int {
        val cleanPeers = peers.map { it.lowercase() }.distinct()
        if (cleanPeers.isEmpty()) return 0
        val filter = buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(RelayLists.RELAY_LIST_KIND)) })
            put("authors", buildJsonArray { cleanPeers.forEach { add(JsonPrimitive(it)) } })
        }
        val events = sharing.query(filter)
        val state = load()
        val nextLists = LinkedHashMap(state.lists)
        var updated = 0
        for (ev in events) {
            val parsed = RelayLists.readRelayList(ev) ?: continue
            val prev = nextLists[parsed.pubkey]
            if (prev == null || parsed.createdAt >= prev.createdAt) {
                nextLists[parsed.pubkey] = CachedPeerRelayList(parsed.relays, parsed.createdAt)
                updated++
            }
        }
        if (updated > 0) save(state.copy(lists = nextLists))
        return updated
    }

    suspend fun publishOwn(force: Boolean = false): Boolean {
        val endpoints = sharing.getEndpoints()
        if (endpoints.relays.isEmpty()) return false
        val state = load()
        val now = nowMs()
        if (!force && state.publishedAtMs > 0L && now - state.publishedAtMs < REPUBLISH_MS) {
            return false
        }
        val template = RelayLists.relayListTemplate(endpoints.relays, now / 1000L)
        sharing.publish(template)
        save(state.copy(publishedAtMs = now))
        return true
    }

    companion object {
        const val STORAGE_KEY: String = "daftfit:share:peer-relays.v1"
        const val PEER_RELAYS_MAX: Int = 20
        const val REPUBLISH_MS: Long = 7L * 24L * 3600L * 1000L
    }
}
