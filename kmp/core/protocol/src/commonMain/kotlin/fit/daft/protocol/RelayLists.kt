package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip19Entity
import kotlinx.serialization.json.JsonElement

/**
 * NIP-65 peer relay lists (`kind 10002`) and `daftfit://rider?` link parsing.
 * Ported from `src/daft-protocol/relay-lists.ts`.
 */
data class ParsedRelayList(
    val pubkey: String,
    val relays: List<String>,
    val createdAt: Long,
)

data class ParsedRider(
    val pubkey: String,
    val name: String,
    val relays: List<String>,
)

object RelayLists {
    const val RELAY_LIST_KIND = 10002
    const val RELAYS_PER_RIDER = 4

    fun isPeerRelay(url: String): Boolean {
        val u = ByteEncoding.parseUrl(url) ?: return false
        return u.scheme == "wss" && !ShareEndpointRules.isOwnNetworkHost(u.hostname)
    }

    fun cleanRelays(list: List<String>?, max: Int = RELAYS_PER_RIDER): List<String> {
        val filtered = (list ?: emptyList()).filter { isPeerRelay(it.trim()) }
        return ShareEndpointRules.normalizeShareEndpoints(relays = filtered).endpoints.relays.take(max)
    }

    fun relayListTemplate(relays: List<String>, nowS: Long): NostrEventTemplate =
        NostrEventTemplate(
            kind = RELAY_LIST_KIND,
            createdAt = nowS,
            tags = cleanRelays(relays).map { listOf("r", it) },
            content = "",
        )

    fun readRelayList(event: NostrEvent): ParsedRelayList? {
        val v = Nip01.verifySignedEvent(event) ?: return null
        if (v.kind != RELAY_LIST_KIND) return null
        val relays = cleanRelays(
            v.tags.filter { it.firstOrNull() == "r" && it.getOrNull(2) != "read" }
                .mapNotNull { it.getOrNull(1) },
        )
        return ParsedRelayList(pubkey = v.pubkey, relays = relays, createdAt = v.createdAt)
    }

    fun readRelayList(raw: JsonElement): ParsedRelayList? = try {
        readRelayList(ProtocolValidation.assertValidNostrEventShape(raw))
    } catch (_: Throwable) {
        null
    }

    fun riderLink(pubkey: String, name: String = "", relays: List<String> = emptyList()): String {
        require(ProtocolValidation.isPubkeyHex(pubkey)) { "bad pubkey" }
        val params = ArrayList<Pair<String, String>>()
        params.add("p" to pubkey)
        val n = name.trim().take(40)
        if (n.isNotEmpty()) params.add("n" to n)
        for (r in cleanRelays(relays)) params.add("r" to r)
        return "daftfit://rider?${ByteEncoding.encodeQueryParams(params)}"
    }

    fun parseRider(text: String?): ParsedRider? = try {
        val s = (text ?: "").trim().removePrefix("nostr:")
        when {
            ProtocolValidation.isPubkeyHex(s.lowercase()) ->
                ParsedRider(pubkey = s.lowercase(), name = "", relays = emptyList())
            s.startsWith("daftfit://rider?") -> {
                val params = ByteEncoding.parseQueryParams(s.removePrefix("daftfit://rider?"))
                val pubkey = params.firstOrNull { it.first == "p" }?.second?.lowercase() ?: return null
                if (!ProtocolValidation.isPubkeyHex(pubkey)) return null
                val name = (params.firstOrNull { it.first == "n" }?.second ?: "").trim().take(40)
                val relays = cleanRelays(params.filter { it.first == "r" }.map { it.second })
                ParsedRider(pubkey = pubkey, name = name, relays = relays)
            }
            s.startsWith("npub1") || s.startsWith("nprofile1") -> when (val d = Nip19.decode(s)) {
                is Nip19Entity.NPub -> ParsedRider(pubkey = d.pubkeyHex, name = "", relays = emptyList())
                is Nip19Entity.NProfile -> ParsedRider(pubkey = d.pubkeyHex, name = "", relays = cleanRelays(d.relays))
                else -> null
            }
            else -> null
        }
    } catch (_: Throwable) {
        null
    }
}
