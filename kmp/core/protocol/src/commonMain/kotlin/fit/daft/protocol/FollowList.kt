package fit.daft.protocol

import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Private NIP-51-style follow list (`kind 30000`, `d = "daft.fit:follows"`),
 * encrypted to the rider themselves with NIP-44 v2.
 * Ported from `src/daft-protocol/follow-list.ts`.
 */
@Serializable
data class Follow(
    val pubkey: String,
    val label: String = "",
    val addedAt: Long,
)

@Serializable
data class Follower(
    val circle: String,
    val at: Long,
    val on: Boolean,
)

@Serializable
data class FollowList(
    val at: Long,
    val mutual: String? = null,
    val follows: List<Follow> = emptyList(),
    val followers: Map<String, Follower> = emptyMap(),
)

object FollowLists {
    const val FOLLOW_LIST_KIND = 30000
    const val FOLLOW_LIST_D = "daft.fit:follows"
    const val FOLLOWS_MAX = 1000

    fun readFollowListValue(value: JsonElement?): FollowList? {
        val obj = value as? JsonObject ?: return null
        val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
        val follows = ArrayList<Follow>()
        val fArr = obj["follows"] as? JsonArray
        if (fArr != null) {
            for (el in fArr) {
                if (follows.size >= FOLLOWS_MAX) break
                val fo = el as? JsonObject ?: continue
                val pk = (fo["pubkey"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: continue
                if (!ProtocolValidation.isPubkeyHex(pk) || follows.any { it.pubkey == pk }) continue
                val label = (fo["label"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.take(40) ?: ""
                val addedAt = (fo["addedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: at
                follows.add(Follow(pk, label, addedAt))
            }
        }
        val followers = LinkedHashMap<String, Follower>()
        val followersObj = obj["followers"] as? JsonObject
        if (followersObj != null) {
            for ((pk, el) in followersObj.entries.take(FOLLOWS_MAX)) {
                if (!ProtocolValidation.isPubkeyHex(pk)) continue
                val fo = el as? JsonObject ?: continue
                val circle = (fo["circle"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: continue
                val fAt = (fo["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: continue
                val on = (fo["on"] as? JsonPrimitive)?.booleanOrNull ?: continue
                if (ProtocolValidation.isHex32(circle)) {
                    followers[pk] = Follower(circle, fAt, on)
                }
            }
        }
        val mutual = (obj["mutual"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isHex32(it) }
        return FollowList(at = at, mutual = mutual, follows = follows, followers = followers)
    }

    fun signFollowList(list: FollowList, secretKey: ByteArray, nowS: Long): NostrEvent {
        val clean = readFollowListValue(Nip01.json.parseToJsonElement(Nip01.json.encodeToString(list)))
            ?: throw IllegalArgumentException("bad follow list")
        val content = Circles.sealForSelf(Nip01.json.encodeToString(clean), secretKey)
        return Nip01.finalizeEvent(
            NostrEventTemplate(
                kind = FOLLOW_LIST_KIND,
                createdAt = nowS,
                tags = listOf(listOf("d", FOLLOW_LIST_D)),
                content = content,
            ),
            secretKey,
        )
    }

    fun openFollowList(event: NostrEvent, secretKey: ByteArray, pubkey: String): FollowList? = try {
        val v = Nip01.verifySignedEvent(event) ?: return null
        if (v.kind != FOLLOW_LIST_KIND || v.pubkey != pubkey) return null
        if (v.tags.none { it.size >= 2 && it[0] == "d" && it[1] == FOLLOW_LIST_D }) return null
        val text = Circles.openForSelf(v.content, secretKey)
        readFollowListValue(Nip01.json.parseToJsonElement(text))
    } catch (_: Throwable) {
        null
    }
}
