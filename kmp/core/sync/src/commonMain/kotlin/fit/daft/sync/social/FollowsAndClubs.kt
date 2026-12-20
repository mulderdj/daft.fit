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
import fit.daft.sync.relay.SharingController
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Private NIP-51 (`kind 30000`, `d = daft.fit:follows`) follow list manager.
 * Ported from `src/daft-backend/follows.js`.
 */
class FollowsManager(
    private val storage: VaultKeyValue,
    private val sharing: SharingController,
    private val getSecretKey: () -> ByteArray,
    private val getPubkey: () -> String,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val mutex = Mutex()

    fun getList(): FollowList {
        val raw = storage.getItem(FOLLOWS_KEY) ?: return FollowList(at = 0L)
        return runCatching {
            val arr = json.parseToJsonElement(raw)
            FollowLists.readFollowListValue(arr) ?: FollowList(at = 0L)
        }.getOrDefault(FollowList(at = 0L))
    }

    private fun saveList(list: FollowList) {
        val encoded = buildJsonObject {
            put("at", list.at)
            list.mutual?.let { put("mutual", it) }
            put(
                "follows",
                buildJsonArray {
                    for (f in list.follows) {
                        add(
                            buildJsonObject {
                                put("pubkey", f.pubkey)
                                put("label", f.label)
                                put("addedAt", f.addedAt)
                            },
                        )
                    }
                },
            )
            put("followers", buildJsonObject {})
        }
        storage.setItem(FOLLOWS_KEY, json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), encoded))
    }

    suspend fun follow(pubkey: String, label: String = ""): FollowList = mutex.withLock {
        val clean = pubkey.trim().lowercase()
        require(ProtocolValidation.isPubkeyHex(clean)) { "Invalid 64-character hex pubkey" }
        val cur = getList()
        val now = nowS()
        val nextFollows = if (cur.follows.any { it.pubkey == clean }) {
            cur.follows.map { if (it.pubkey == clean) it.copy(label = label.ifBlank { it.label }) else it }
        } else {
            (cur.follows + Follow(pubkey = clean, label = label.ifBlank { clean.take(12) }, addedAt = now))
                .take(FollowLists.FOLLOWS_MAX)
        }
        val next = cur.copy(at = now, follows = nextFollows)
        saveList(next)
        pushLocked(next)
        next
    }

    suspend fun unfollow(pubkey: String): FollowList = mutex.withLock {
        val clean = pubkey.trim().lowercase()
        val cur = getList()
        val next = cur.copy(at = nowS(), follows = cur.follows.filterNot { it.pubkey == clean })
        saveList(next)
        pushLocked(next)
        next
    }

    private suspend fun pushLocked(list: FollowList) {
        if (sharing.getEndpoints().relays.isEmpty()) return
        val sk = getSecretKey()
        val signed = try {
            FollowLists.signFollowList(list, sk, nowS())
        } finally {
            sk.fill(0)
        }
        sharing.publishSigned(signed)
        storage.setItem(AT_KEY, list.at.toString())
    }

    /** Pulls the latest encrypted follow list from relays (`"pulled"` | `"same"`). */
    suspend fun pull(): String = mutex.withLock {
        if (sharing.getEndpoints().relays.isEmpty()) return@withLock "same"
        val pk = getPubkey().lowercase()
        val filter = buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(FollowLists.FOLLOW_LIST_KIND)) })
            put("authors", buildJsonArray { add(JsonPrimitive(pk)) })
            put("#d", buildJsonArray { add(JsonPrimitive(FollowLists.FOLLOW_LIST_D)) })
        }
        val events = sharing.query(filter)
        val sk = getSecretKey()
        return@withLock try {
            val remote = events.firstNotNullOfOrNull { ev ->
                FollowLists.openFollowList(ev, sk, pk)
            } ?: return@withLock "same"
            val local = getList()
            if (remote.at > local.at) {
                saveList(remote)
                storage.setItem(AT_KEY, remote.at.toString())
                "pulled"
            } else {
                "same"
            }
        } finally {
            sk.fill(0)
        }
    }

    companion object {
        const val FOLLOWS_KEY: String = "daftfit:nostr:follows.v1"
        const val AT_KEY: String = "daftfit:share:follows-at.v1"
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
