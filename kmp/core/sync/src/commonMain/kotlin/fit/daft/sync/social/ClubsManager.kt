package fit.daft.sync.social

import fit.daft.protocol.Award
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.SharingController
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** How an award counts for the one who looks at it. */
enum class ClubTrust(val wire: String) {
    CURATED("curated"),
    PEER_WITNESSED("peer_witnessed"),
    PERSONAL("personal"),
}

/** An organiser the rider follows. */
@Serializable
data class ClubEntry(
    val pubkey: String,
    val name: String = "",
    /** when it was added (ms) */
    val addedAt: Long = 0L,
)

@Serializable
internal data class ClubsState(val clubs: List<ClubEntry> = emptyList(), val sync: Boolean = false)

/**
 * The organisers a rider follows. A challenge from one of them, or from an owner or admin of one of
 * the rider's circles, counts as a club challenge. The list can be kept on the rider's own servers,
 * encrypted to the rider.
 *
 * Ported from `src/daft-backend/clubs.js`; the vault key and shape are the same.
 */
class ClubsManager(
    storage: VaultKeyValue,
    private val sharing: SharingController? = null,
    private val getSecretKey: (() -> ByteArray)? = null,
    private val getPubkey: () -> String = { "" },
    /** the owners and admins of the rider's circles, with the circle's name */
    private val getCircleLeaders: () -> Map<String, String> = { emptyMap() },
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    private val cell = RiderCell(storage, CLUBS_KEY, ClubsState.serializer(), ClubsState())

    private fun load(): ClubsState = cell.get().let { s -> s.copy(clubs = s.clubs.filter { ProtocolValidation.isPubkeyHex(it.pubkey) }) }

    fun list(): List<ClubEntry> = load().clubs

    fun isClub(pubkey: String): Boolean = list().any { it.pubkey == pubkey } || circleLeader(pubkey) != null

    /** The circle this rider leads, by name; nobody vouches for their own challenges. */
    fun circleLeader(pubkey: String): String? =
        if (pubkey.isEmpty() || pubkey == getPubkey()) null else getCircleLeaders()[pubkey]

    /** What to call an organiser: its own name, else the circle it leads. */
    fun nameOf(pubkey: String): String =
        list().firstOrNull { it.pubkey == pubkey }?.name?.ifEmpty { null } ?: circleLeader(pubkey).orEmpty()

    fun subscribe(pubkey: String, name: String = ""): ClubEntry {
        require(ProtocolValidation.isPubkeyHex(pubkey)) { "Not a club" }
        val s = load()
        val clean = name.trim().take(NAME_MAX)
        val old = s.clubs.firstOrNull { it.pubkey == pubkey }
        val entry = old?.copy(name = clean.ifEmpty { old.name }) ?: ClubEntry(pubkey, clean, nowMs())
        if (old == null && s.clubs.size >= MAX_CLUBS) throw ShareException("Too many clubs")
        cell.set(s.copy(clubs = if (old == null) s.clubs + entry else s.clubs.map { if (it.pubkey == pubkey) entry else it }))
        return entry
    }

    fun unsubscribe(pubkey: String) = load().let { s -> cell.set(s.copy(clubs = s.clubs.filter { it.pubkey != pubkey })) }

    val sync: Boolean get() = load().sync
    fun setSync(on: Boolean) = cell.set(load().copy(sync = on))

    /**
     * A club the viewer follows made the challenge; or two riders they know witnessed it; or it is
     * the athlete's own.
     */
    fun trustOf(award: Award, knownPeers: Set<String> = emptySet()): ClubTrust = when {
        isClub(award.issuer) -> ClubTrust.CURATED
        award.witnesses.map { it.pubkey }.toSet().count { it != award.athlete && it in knownPeers } >= WITNESS_QUORUM -> ClubTrust.PEER_WITNESSED
        else -> ClubTrust.PERSONAL
    }

    private inline fun <R> withKey(block: (ByteArray) -> R): R {
        val sk = getSecretKey?.invoke() ?: throw ShareException("This device has no rider key: sync clubs from your phone")
        return try {
            block(sk)
        } finally {
            sk.fill(0)
        }
    }

    /** Publishes the list, encrypted to the rider; nothing when sync is off. */
    suspend fun push(): NostrEvent? {
        val s = load()
        if (!s.sync || sharing == null) return null
        val entries = buildJsonArray { s.clubs.forEach { c -> add(buildJsonArray { add("p"); add(c.pubkey); add(c.name) }) } }
        val content = withKey { Circles.sealForSelf(entries.toString(), it) }
        return sharing.publish(NostrEventTemplate(Challenges.FOLLOW_SET_KIND, nowMs() / 1000L, listOf(listOf("d", Challenges.CLUBS_LIST_D)), content)).event
    }

    /** Adds what the rider's newest synced list has to this device's. */
    suspend fun pull(): List<ClubEntry> {
        if (!sync || sharing == null) return list()
        val me = getPubkey()
        val latest = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(Challenges.FOLLOW_SET_KIND) })
                put("authors", buildJsonArray { add(me) })
                put("#d", buildJsonArray { add(Challenges.CLUBS_LIST_D) })
            },
        ).mapNotNull { Nip01.verifySignedEvent(it) }
            .filter { e -> e.pubkey == me && e.kind == Challenges.FOLLOW_SET_KIND && e.tags.any { it.size > 1 && it[0] == "d" && it[1] == Challenges.CLUBS_LIST_D } }
            .maxByOrNull { it.createdAt } ?: return list()
        val entries = runCatching { socialJson.parseToJsonElement(withKey { Circles.openForSelf(latest.content, it) }) as? JsonArray }.getOrNull()
        for (e in entries.orEmpty()) {
            val f = (e as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull } ?: continue
            val pk = f.getOrNull(1)
            if (f.getOrNull(0) == "p" && ProtocolValidation.isPubkeyHex(pk)) subscribe(pk!!, f.getOrNull(2).orEmpty())
        }
        return list()
    }

    companion object {
        const val CLUBS_KEY: String = "daftfit:clubs.v1"
        const val MAX_CLUBS: Int = 200
        const val NAME_MAX: Int = 60
        const val WITNESS_QUORUM: Int = 2
    }
}
