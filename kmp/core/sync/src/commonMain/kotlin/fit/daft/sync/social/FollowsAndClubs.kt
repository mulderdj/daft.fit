package fit.daft.sync.social

import fit.daft.protocol.Award
import fit.daft.protocol.Challenge
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.Follow
import fit.daft.protocol.FollowList
import fit.daft.protocol.FollowLists
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.PeerRelays
import fit.daft.sync.relay.SharingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Following riders: the rider's follow list, the private notices that make follows mutual
 * ([ShareCirclesManager.followed]), and the private list that keeps a rider's devices and a fresh
 * install in step (NIP-51 `kind 30000`, `d = daft.fit:follows`, sealed to the rider). No public
 * contact list is ever published. Ported from `src/daft-backend/follows.js`.
 */
class FollowsManager(
    private val storage: VaultKeyValue,
    private val sharing: SharingController,
    private val getSecretKey: () -> ByteArray,
    private val getPubkey: () -> String,
    private val circles: ShareCirclesManager,
    private val peerRelays: PeerRelays? = null,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /** One change at a time, so quick follow and unfollow taps keep their order. */
    private val mutex = Mutex()

    fun list(): List<Follow> = readFollows(storage, json)

    private fun save(follows: List<Follow>) =
        storage.setItem(FOLLOWS_KEY, json.encodeToString(follows.take(FollowLists.FOLLOWS_MAX)))

    private fun localAt(): Long = storage.getItem(AT_KEY)?.toDoubleOrNull()?.toLong() ?: 0L

    /** Later than the last change, also when the clock was set back. */
    private fun touch() = storage.setItem(AT_KEY, maxOf(nowMs(), localAt() + 1).toString())

    private suspend fun publish() {
        val list = FollowList(
            at = localAt().takeIf { it > 0 } ?: nowMs(),
            mutual = circles.mutualId(),
            follows = list(),
            followers = circles.followers(),
        )
        val sk = getSecretKey()
        val signed = try {
            FollowLists.signFollowList(list, sk, nowMs() / 1000L)
        } finally {
            sk.fill(0)
        }
        sharing.publishSigned(signed)
    }

    private fun put(pubkey: String, label: String) {
        val cur = list()
        val name = label.trim().take(40)
        save(
            if (cur.any { it.pubkey == pubkey }) {
                cur.map { if (it.pubkey == pubkey && name.isNotEmpty()) it.copy(label = name) else it }
            } else {
                cur + Follow(pubkey, name, nowMs())
            },
        )
    }

    /** Follows a rider: kept here, told privately, mutual if they follow back. */
    suspend fun follow(pubkey: String, label: String = "", relays: List<String> = emptyList()): Unit = mutex.withLock {
        if (!ProtocolValidation.isPubkeyHex(pubkey) || pubkey == getPubkey()) throw ShareException("Not a rider key")
        put(pubkey, label)
        peerRelays?.learn(pubkey, relays)
        touch()
        quietly { peerRelays?.refresh() }
        circles.followed(pubkey)
        quietly { publish() }
    }

    /** Unfollows: told privately; the mutual circle gets a new key without them at once. */
    suspend fun unfollow(pubkey: String): Unit = mutex.withLock {
        if (!ProtocolValidation.isPubkeyHex(pubkey)) throw ShareException("Not a rider key")
        save(list().filterNot { it.pubkey == pubkey })
        touch()
        circles.unfollowed(pubkey)
        quietly { publish() }
    }

    /**
     * Reads the rider's private list back from the relays. A newer one (another device) replaces the
     * follows here and brings its mutual circle id and followers; an older or missing one gets this
     * device's list. Returns "pulled", "pushed" or "same".
     */
    suspend fun pull(): String = mutex.withLock {
        val me = getPubkey()
        val events = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(JsonPrimitive(FollowLists.FOLLOW_LIST_KIND)) })
                put("authors", buildJsonArray { add(JsonPrimitive(me)) })
                put("#d", buildJsonArray { add(JsonPrimitive(FollowLists.FOLLOW_LIST_D)) })
            },
        )
        val sk = getSecretKey()
        val newest = try {
            events.mapNotNull { FollowLists.openFollowList(it, sk, me) }.maxByOrNull { it.at }
        } finally {
            sk.fill(0)
        }
        when {
            newest != null && newest.at > localAt() -> {
                val kept = list().associateBy { it.pubkey }
                save(newest.follows.map { f -> kept[f.pubkey]?.copy(label = f.label.ifEmpty { kept.getValue(f.pubkey).label }) ?: f })
                storage.setItem(AT_KEY, newest.at.toString())
                newest.mutual?.let { circles.adoptMutual(it) }
                circles.mergeFollowers(newest.followers)
                circles.reconcileMutual()
                "pulled"
            }
            newest == null && list().isEmpty() -> "same"
            newest == null || newest.at < localAt() -> {
                if (localAt() == 0L) touch()
                publish()
                "pushed"
            }
            else -> "same"
        }
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    companion object {
        const val FOLLOWS_KEY: String = "daftfit:nostr:follows.v1"
        const val AT_KEY: String = "daftfit:share:follows-at.v1"

        /** The stored list. Earlier builds of this app kept `{at, follows}` around it. */
        fun readFollows(storage: VaultKeyValue, json: Json = Json { ignoreUnknownKeys = true }): List<Follow> {
            val raw = storage.getItem(FOLLOWS_KEY) ?: return emptyList()
            return runCatching {
                val el = json.parseToJsonElement(raw)
                val follows = if (el is JsonArray) el else el.jsonObject["follows"] ?: JsonArray(emptyList())
                FollowLists.readFollowListValue(JsonObject(mapOf("at" to JsonPrimitive(1), "follows" to follows)))?.follows
            }.getOrNull().orEmpty()
        }
    }
}

enum class ClubTrust(val wire: String) {
    CURATED("curated"),
    PEER_WITNESSED("peer_witnessed"),
    PERSONAL("personal"),
}

@Serializable
data class ClubEntry(
    val pubkey: String,
    val name: String,
    val addedAt: Long,
    val curated: Boolean = false,
)

/**
 * Clubs directory & challenge trust classifier (`curated` / `peer_witnessed` / `personal`).
 * Ported from `src/daft-backend/clubs.js`.
 */
class ClubsManager(
    private val storage: VaultKeyValue,
    private val sharing: SharingController? = null,
    private val getSecretKey: (() -> ByteArray)? = null,
    private val getCircleLeaders: () -> Map<String, String> = { emptyMap() },
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun list(): List<ClubEntry> {
        val raw = storage.getItem(CLUBS_KEY) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<ClubEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun save(entries: List<ClubEntry>) {
        storage.setItem(CLUBS_KEY, json.encodeToString(entries.take(MAX_CLUBS)))
    }

    fun add(pubkey: String, name: String, curated: Boolean = false): List<ClubEntry> {
        val cleanPk = pubkey.trim().lowercase()
        require(ProtocolValidation.isPubkeyHex(cleanPk)) { "Invalid club pubkey" }
        val cleanName = name.trim().take(NAME_MAX).ifEmpty { cleanPk.take(12) }
        val current = list().filterNot { it.pubkey == cleanPk }
        val next = listOf(ClubEntry(cleanPk, cleanName, nowS(), curated)) + current
        save(next)
        return next.take(MAX_CLUBS)
    }

    fun remove(pubkey: String): List<ClubEntry> {
        val cleanPk = pubkey.trim().lowercase()
        val next = list().filterNot { it.pubkey == cleanPk }
        save(next)
        return next
    }

    /**
     * Classifies trust for a challenge award:
     * - `CURATED`: issued by a followed curated club or an active circle leader
     * - `PEER_WITNESSED`: at least [WITNESS_QUORUM] valid witness signatures
     * - `PERSONAL`: self-graded without quorum
     */
    fun trustOf(
        challenge: Challenge,
        award: Award? = null,
        knownLeaders: Map<String, String> = getCircleLeaders(),
    ): ClubTrust {
        val issuer = challenge.issuer.lowercase()
        val clubSet = list()
        if (clubSet.any { it.pubkey == issuer } || knownLeaders.containsKey(issuer)) {
            return ClubTrust.CURATED
        }
        val witnessCount = award?.witnesses?.size ?: 0
        if (witnessCount >= WITNESS_QUORUM) {
            return ClubTrust.PEER_WITNESSED
        }
        return ClubTrust.PERSONAL
    }

    /** Syncs the rider's club list to their own relays as a self-sealed `kind 30000` event. */
    suspend fun pushToRelays(): Boolean {
        val sh = sharing ?: return false
        val skFn = getSecretKey ?: return false
        if (sh.getEndpoints().relays.isEmpty()) return false
        val sk = skFn()
        val signed = try {
            val sealed = Circles.sealForSelf(json.encodeToString(list()), sk)
            val template = NostrEventTemplate(
                kind = Challenges.FOLLOW_SET_KIND,
                createdAt = nowS(),
                tags = listOf(listOf("d", Challenges.CLUBS_LIST_D)),
                content = sealed,
            )
            Nip01.finalizeEvent(template, sk)
        } finally {
            sk.fill(0)
        }
        sh.publishSigned(signed)
        return true
    }

    companion object {
        const val CLUBS_KEY: String = "daftfit:clubs.v1"
        const val MAX_CLUBS: Int = 200
        const val NAME_MAX: Int = 60
        const val WITNESS_QUORUM: Int = 2
    }
}
