package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip44
import fit.daft.protocol.crypto.Nip59
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Training circles: NIP-59 gift-wrapped control messages, AES-256-GCM posts/comments/files,
 * self-sealing helpers, and `daftfit://circle?` invite links.
 * Ported from `src/daft-protocol/circles.ts`.
 */
@Serializable
data class CircleRules(
    val announce: String = "admins",
    val rides: String = "all",
    val challenges: String = "all",
    val live: String? = null,
)

@Serializable
data class CirclePostFile(
    val url: String,
    val sha256: String,
    val size: Long,
    val key: String,
)

@Serializable
data class ParsedCircleFile(val sha256: String, val key: String)
@Serializable
data class ParsedCirclePhoto(val sha256: String, val key: String, val w: Int, val h: Int)
@Serializable
data class ParsedCircleRoute(
    val sha256: String,
    val key: String,
    val format: String,
    val name: String,
    val distanceM: Int,
    val climbM: Int?,
)
@Serializable
data class ParsedCircleGroupRide(
    val title: String,
    val startAt: Long,
    val place: String,
    val route: ParsedCircleRoute?,
)
@Serializable
data class ParsedCircleChallengeAsset(
    val sha256: String,
    val key: String,
    val kind: String,
    val plainSha256: String,
)
data class ParsedCircleNote(
    val type: String,
    val text: String,
    val photo: ParsedCirclePhoto?,
    val photos: List<ParsedCirclePhoto>,
    val ride: ParsedCircleGroupRide? = null,
    val challenge: NostrEvent? = null,
    val asset: ParsedCircleChallengeAsset? = null,
    val children: List<NostrEvent>? = null,
    val postedAt: Long? = null,
    val mentions: List<String> = emptyList(),
)

sealed interface CircleMessage {
    val circle: String

    data class Invite(override val circle: String, val name: String, val code: String, val mutual: Boolean) : CircleMessage
    data class Accept(override val circle: String, val code: String) : CircleMessage
    data class Key(
        override val circle: String,
        val name: String,
        val epoch: String,
        val key: String,
        val members: List<String>,
        val at: Long? = null,
        val admins: List<String>? = null,
        val rules: CircleRules? = null,
    ) : CircleMessage
    data class RulesUpdate(override val circle: String, val admins: List<String>, val rules: CircleRules, val at: Long) : CircleMessage
    data class Leave(override val circle: String) : CircleMessage
    data class Removed(override val circle: String) : CircleMessage
    data class WitnessMsg(override val circle: String, val coordinate: String, val proof: String, val sig: String) : CircleMessage
    data class FollowToggle(val type: String, override val circle: String, val at: Long) : CircleMessage

    /** "You are my coach": where the sender puts their figures ([circle]) and the key to read them. */
    data class Coach(override val circle: String, val epoch: String, val key: String, val at: Long) : CircleMessage

    /** The sender no longer shares figures with this coach. */
    data class CoachEnd(override val circle: String, val at: Long) : CircleMessage
}

data class UnwrappedCircleMessage(
    val from: String,
    val msg: CircleMessage,
    val sentAt: Long,
)

data class OpenedCirclePost(
    val circle: String,
    val post: String,
    val author: String,
    val createdAt: Long,
    val payload: JsonObject,
)

data class OpenedCircleComment(
    val on: String,
    val author: String,
    val createdAt: Long,
    val text: String,
    val by: String,
    val rsvp: String? = null,
    val react: String? = null,
    val mentions: List<String> = emptyList(),
)

data class CircleInvite(
    val circle: String,
    val owner: String,
    val name: String,
    val code: String,
    val mutual: Boolean,
    val relays: List<String>,
)

data class EncryptedCircleFile(val data: ByteArray, val keyB64: String)

object Circles {
    const val CIRCLE_RUMOR_KIND = 1304
    const val GIFT_WRAP_KIND = 1059
    const val CIRCLE_MAX_MEMBERS = 50
    const val CIRCLE_COMMENT_KIND = 1305
    const val CIRCLE_COMMENT_MAX = 1000
    const val CIRCLE_POST_VERSION = 1
    const val CIRCLE_PROFILE_POST = "00000000000000000000000000000001"
    /** The rider's figures (totals, form, ...) for mutual followers or a coach. */
    const val CIRCLE_CARD_POST = "00000000000000000000000000000002"
    const val CIRCLE_AVATAR_MAX_BYTES = 80_000
    const val CIRCLE_NOTE_MAX = 4000
    const val CIRCLE_PHOTO_MAX_BYTES = 600_000
    const val CIRCLE_PHOTOS_MAX = 6
    const val CIRCLE_ROUTE_MAX_BYTES = 3_000_000
    const val CIRCLE_MENTIONS_MAX = 20

    val CIRCLE_REACTIONS = listOf("like", "heart", "fire", "clap", "strong")
    private val COORD_RE = Regex("""^30009:[0-9a-f]{64}:daft\.fit:challenge:[0-9a-f]{16}$""")

    fun defaultCircleRules(): CircleRules = CircleRules()

    fun readCircleRules(value: JsonElement?): CircleRules {
        val obj = value as? JsonObject ?: return defaultCircleRules()
        fun who(k: String, d: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it == "admins" || it == "all" } ?: d
        return CircleRules(
            announce = who("announce", "admins"),
            rides = who("rides", "all"),
            challenges = who("challenges", "all"),
            live = if ((obj["live"] as? JsonPrimitive)?.contentOrNull == "coach") "coach" else null,
        )
    }

    fun readMentions(value: JsonElement?): List<String> {
        val arr = value as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
            .filter { ProtocolValidation.isPubkeyHex(it) }
            .distinct()
            .take(CIRCLE_MENTIONS_MAX)
    }

    private fun isKey(b64: String?): Boolean = try {
        b64 != null && ByteEncoding.base64ToBytes(b64).size == 32
    } catch (_: Throwable) {
        false
    }

    fun readCirclePostFile(value: JsonElement?): ParsedCircleFile? {
        val obj = value as? JsonObject ?: return null
        val sha = (obj["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        val key = (obj["key"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        return if (ProtocolValidation.isSha256Hex(sha) && isKey(key)) ParsedCircleFile(sha, key) else null
    }

    private fun readPhoto(value: JsonElement?): ParsedCirclePhoto? {
        val obj = value as? JsonObject ?: return null
        val file = readCirclePostFile(obj) ?: return null
        val w = (obj["w"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 1..8000 } ?: return null
        val h = (obj["h"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 1..8000 } ?: return null
        return ParsedCirclePhoto(file.sha256, file.key, w, h)
    }

    fun readCirclePhotos(value: JsonElement?, first: ParsedCirclePhoto? = null): List<ParsedCirclePhoto> {
        val list = ArrayList<ParsedCirclePhoto?>()
        list.add(first)
        if (value is JsonArray) {
            value.take(CIRCLE_PHOTOS_MAX * 2).forEach { list.add(readPhoto(it)) }
        }
        val out = ArrayList<ParsedCirclePhoto>()
        for (p in list) {
            if (p != null && out.none { it.sha256 == p.sha256 } && out.size < CIRCLE_PHOTOS_MAX) out.add(p)
        }
        return out
    }

    fun readCircleProfile(value: JsonElement?): Pair<Boolean, ParsedCircleFile?>? {
        val obj = value as? JsonObject ?: return null
        val av = obj["avatar"]
        return true to (if (av != null) readCirclePostFile(av) else null)
    }

    private fun readAdmins(value: JsonElement?, members: List<String>?): List<String>? {
        val arr = value as? JsonArray ?: return null
        if (arr.size > CIRCLE_MAX_MEMBERS) return null
        val strs = arr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.takeIf { s -> ProtocolValidation.isPubkeyHex(s) } ?: return null }
        return strs.distinct().filter { members == null || it in members }
    }

    fun readCircleNote(value: JsonElement?): ParsedCircleNote? {
        val obj = value as? JsonObject ?: return null
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (type !in setOf("post", "announce", "ride", "challenge")) return null
        val text = (obj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.take(CIRCLE_NOTE_MAX) ?: ""
        val photos = readCirclePhotos(obj["photos"], readPhoto(obj["photo"]))
        val photo = photos.firstOrNull()
        val mentions = readMentions(obj["mentions"])
        val postedAt = (obj["postedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 }
        return when (type) {
            "ride" -> {
                val rObj = obj["ride"] as? JsonObject ?: return null
                val title = (rObj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(120).orEmpty()
                val place = (rObj["place"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(200).orEmpty()
                val startAt = (rObj["startAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
                if (title.isEmpty()) return null
                val rtObj = rObj["route"] as? JsonObject
                val route = rtObj?.let { rt ->
                    val file = readCirclePostFile(rt) ?: return@let null
                    val fmt = (rt["format"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("gpx", "tcx", "fit") } ?: return@let null
                    val dist = (rt["distanceM"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..2_000_000 }?.toInt() ?: return@let null
                    val climb = (rt["climbM"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 0..100_000 }?.toInt()
                    val rName = (rt["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(120).orEmpty()
                    ParsedCircleRoute(file.sha256, file.key, fmt, rName, dist, climb)
                }
                ParsedCircleNote("ride", text, photo, photos, ParsedCircleGroupRide(title, startAt, place, route), postedAt = postedAt, mentions = mentions)
            }
            "challenge" -> {
                val chEl = obj["challenge"] ?: return null
                val ev = try { ProtocolValidation.assertValidNostrEventShape(chEl) } catch (_: Throwable) { return null }
                val c = Challenges.parseChallenge(ev) ?: return null
                val asset = obj["asset"]?.let { aEl ->
                    val af = readCirclePostFile(aEl)
                    if (af != null && c.blob != null) ParsedCircleChallengeAsset(af.sha256, af.key, c.blob.kind, c.blob.sha256) else null
                }
                val children = (obj["children"] as? JsonArray)?.take(12)?.mapNotNull { ch ->
                    try { Challenges.parseChallenge(ProtocolValidation.assertValidNostrEventShape(ch))?.event } catch (_: Throwable) { null }
                }?.takeIf { it.isNotEmpty() }
                ParsedCircleNote("challenge", text, photo, photos, challenge = c.event, asset = asset, children = children, postedAt = postedAt, mentions = mentions)
            }
            else -> if (text.isNotEmpty() || photo != null) {
                ParsedCircleNote(type, text, photo, photos, postedAt = postedAt, mentions = mentions)
            } else null
        }
    }

    fun readCircleMessage(value: JsonElement?): CircleMessage? {
        val obj = value as? JsonObject ?: return null
        val circle = (obj["circle"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (!ProtocolValidation.isHex32(circle)) return null
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.take(60) ?: ""
        return when (val t = (obj["t"] as? JsonPrimitive)?.contentOrNull) {
            "invite" -> {
                val code = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isHex32(it) } ?: return null
                val mutual = (obj["mutual"] as? JsonPrimitive)?.booleanOrNull ?: return null
                CircleMessage.Invite(circle, name, code, mutual)
            }
            "accept" -> {
                val code = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isHex32(it) } ?: return null
                CircleMessage.Accept(circle, code)
            }
            "key" -> {
                val epoch = (obj["epoch"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isHex16(it) } ?: return null
                val key = (obj["key"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::isKey) ?: return null
                val mArr = obj["members"] as? JsonArray ?: JsonArray(emptyList())
                if (mArr.size > CIRCLE_MAX_MEMBERS) return null
                val members = mArr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.takeIf { s -> ProtocolValidation.isPubkeyHex(s) } ?: return null }
                val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 }
                val admins = readAdmins(obj["admins"], members)
                val rules = (obj["rules"] as? JsonObject)?.let { readCircleRules(it) }
                CircleMessage.Key(circle, name, epoch, key, members, at, if (admins != null && rules != null) admins else null, if (admins != null && rules != null) rules else null)
            }
            "rules" -> {
                val admins = readAdmins(obj["admins"], null) ?: return null
                val rObj = obj["rules"] as? JsonObject ?: return null
                val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
                CircleMessage.RulesUpdate(circle, admins, readCircleRules(rObj), at)
            }
            "leave" -> CircleMessage.Leave(circle)
            "removed" -> CircleMessage.Removed(circle)
            "follow", "unfollow" -> {
                val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
                CircleMessage.FollowToggle(t, circle, at)
            }
            "coach" -> {
                val epoch = (obj["epoch"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isHex16(it) } ?: return null
                val key = (obj["key"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::isKey) ?: return null
                val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
                CircleMessage.Coach(circle, epoch, key, at)
            }
            "uncoach" -> {
                val at = (obj["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
                CircleMessage.CoachEnd(circle, at)
            }
            "witness" -> {
                val coord = (obj["coordinate"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { COORD_RE.matches(it) } ?: return null
                val proof = (obj["proof"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.length <= 1000 } ?: return null
                val sig = (obj["sig"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isSigHex(it) } ?: return null
                CircleMessage.WitnessMsg(circle, coord, proof, sig)
            }
            else -> null
        }
    }

    private fun encodeCircleMessageJson(msg: CircleMessage): String = when (msg) {
        is CircleMessage.Invite ->
            """{"t":"invite","circle":${Nip01.escapeJsonString(msg.circle)},"name":${Nip01.escapeJsonString(msg.name)},"code":${Nip01.escapeJsonString(msg.code)},"mutual":${msg.mutual}}"""
        is CircleMessage.Accept ->
            """{"t":"accept","circle":${Nip01.escapeJsonString(msg.circle)},"code":${Nip01.escapeJsonString(msg.code)}}"""
        is CircleMessage.Key -> buildString {
            append("""{"t":"key","circle":${Nip01.escapeJsonString(msg.circle)},"name":${Nip01.escapeJsonString(msg.name)},"epoch":${Nip01.escapeJsonString(msg.epoch)},"key":${Nip01.escapeJsonString(msg.key)},"members":[${msg.members.joinToString(",") { Nip01.escapeJsonString(it) }}]""")
            msg.at?.let { append(",\"at\":$it") }
            if (msg.admins != null && msg.rules != null) {
                append(",\"admins\":[${msg.admins.joinToString(",") { Nip01.escapeJsonString(it) }}]")
                append(",\"rules\":${Nip01.json.encodeToString(msg.rules)}")
            }
            append('}')
        }
        is CircleMessage.RulesUpdate ->
            """{"t":"rules","circle":${Nip01.escapeJsonString(msg.circle)},"admins":[${msg.admins.joinToString(",") { Nip01.escapeJsonString(it) }}],"rules":${Nip01.json.encodeToString(msg.rules)},"at":${msg.at}}"""
        is CircleMessage.Leave -> """{"t":"leave","circle":${Nip01.escapeJsonString(msg.circle)}}"""
        is CircleMessage.Removed -> """{"t":"removed","circle":${Nip01.escapeJsonString(msg.circle)}}"""
        is CircleMessage.WitnessMsg ->
            """{"t":"witness","circle":${Nip01.escapeJsonString(msg.circle)},"coordinate":${Nip01.escapeJsonString(msg.coordinate)},"proof":${Nip01.escapeJsonString(msg.proof)},"sig":${Nip01.escapeJsonString(msg.sig)}}"""
        is CircleMessage.Coach ->
            """{"t":"coach","circle":${Nip01.escapeJsonString(msg.circle)},"epoch":${Nip01.escapeJsonString(msg.epoch)},"key":${Nip01.escapeJsonString(msg.key)},"at":${msg.at}}"""
        is CircleMessage.CoachEnd -> """{"t":"uncoach","circle":${Nip01.escapeJsonString(msg.circle)},"at":${msg.at}}"""
        is CircleMessage.FollowToggle ->
            """{"t":${Nip01.escapeJsonString(msg.type)},"circle":${Nip01.escapeJsonString(msg.circle)},"at":${msg.at}}"""
    }

    fun wrapCircleMessage(msg: CircleMessage, senderSecretKey: ByteArray, recipient: String, nowS: Long): NostrEvent {
        require(ProtocolValidation.isPubkeyHex(recipient)) { "recipient must be a hex pubkey" }
        return Nip59.wrapEvent(
            rumorTemplate = NostrEventTemplate(
                kind = CIRCLE_RUMOR_KIND,
                createdAt = nowS,
                tags = listOf(listOf("p", recipient)),
                content = encodeCircleMessageJson(msg),
            ),
            senderSecretKey = senderSecretKey,
            recipientPubkey = recipient,
            nowS = nowS,
        )
    }

    fun unwrapCircleMessage(wrap: NostrEvent, secretKey: ByteArray): UnwrappedCircleMessage? = try {
        val w = Nip01.verifySignedEvent(wrap) ?: return null
        if (w.kind != GIFT_WRAP_KIND) return null
        val me = Nip01.derivePublicKey(secretKey)
        if (w.tags.none { it.size >= 2 && it[0] == "p" && it[1] == me }) return null
        val rumor = Nip59.unwrapEvent(w, secretKey)
        if (rumor.kind != CIRCLE_RUMOR_KIND || !ProtocolValidation.isPubkeyHex(rumor.pubkey)) return null
        val msg = readCircleMessage(Nip01.json.parseToJsonElement(rumor.content)) ?: return null
        UnwrappedCircleMessage(rumor.pubkey, msg, rumor.createdAt)
    } catch (_: Throwable) {
        null
    }

    fun newEpochId(): String = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(8))
    fun newCircleId(): String = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(16))
    fun newEpochKey(): String = ByteEncoding.bytesToBase64(CryptoPrimitives.randomBytes(32))

    fun circlePostDTag(circle: String, post: String): String = "${ShareEndpointRules.CIRCLE_POST_D_PREFIX}$circle:$post"

    fun readCirclePostDTag(d: String?): Pair<String, String>? {
        if (d == null || !d.startsWith(ShareEndpointRules.CIRCLE_POST_D_PREFIX)) return null
        val parts = d.removePrefix(ShareEndpointRules.CIRCLE_POST_D_PREFIX).split(':')
        val circle = parts.getOrNull(0) ?: ""
        val post = parts.getOrNull(1) ?: ""
        return if (ProtocolValidation.isHex32(circle) && ProtocolValidation.isHex32(post)) circle to post else null
    }

    fun circlePostCoordinate(circle: String, post: String, author: String): String =
        "${ShareEndpointRules.CIRCLE_POST_KIND}:$author:${circlePostDTag(circle, post)}"

    fun buildCirclePost(
        circle: String,
        post: String,
        epoch: String,
        keyB64: String,
        payloadJson: String,
        nowS: Long,
    ): NostrEventTemplate {
        val d = circlePostDTag(circle, post)
        val nonce = CryptoPrimitives.randomBytes(12)
        val ct = CryptoPrimitives.aes256GcmEncrypt(
            payloadJson.encodeToByteArray(),
            ByteEncoding.base64ToBytes(keyB64),
            nonce,
            d.encodeToByteArray(),
        )
        return NostrEventTemplate(
            kind = ShareEndpointRules.CIRCLE_POST_KIND,
            createdAt = nowS,
            tags = listOf(
                listOf("d", d),
                listOf("epoch", epoch),
                listOf("alt", "Encrypted DAFT.fit training circle post"),
            ),
            content = "${ByteEncoding.bytesToBase64(nonce)}.${ByteEncoding.bytesToBase64(ct)}",
        )
    }

    fun openCirclePost(event: NostrEvent, keyFor: (String, String) -> String?): OpenedCirclePost? = try {
        val verified = Nip01.verifySignedEvent(event) ?: return null
        if (verified.kind != ShareEndpointRules.CIRCLE_POST_KIND) return null
        val d = verified.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: return null
        val (circle, post) = readCirclePostDTag(d) ?: return null
        val epoch = verified.tags.firstOrNull { it.firstOrNull() == "epoch" }?.getOrNull(1) ?: return null
        if (!ProtocolValidation.isHex16(epoch)) return null
        val keyB64 = keyFor(circle, epoch) ?: return null
        val parts = verified.content.split('.')
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
        val plain = CryptoPrimitives.aes256GcmDecrypt(
            ByteEncoding.base64ToBytes(parts[1]),
            ByteEncoding.base64ToBytes(keyB64),
            ByteEncoding.base64ToBytes(parts[0]),
            d.encodeToByteArray(),
        )
        val payload = Nip01.json.parseToJsonElement(plain.decodeToString()) as? JsonObject ?: return null
        if ((payload["v"] as? JsonPrimitive)?.intOrNull != CIRCLE_POST_VERSION) return null
        val valid = payload["summary"] != null ||
            readCircleNote(payload["note"]) != null ||
            (post == CIRCLE_PROFILE_POST && readCircleProfile(payload["profile"]) != null) ||
            (post == CIRCLE_CARD_POST && payload["card"] is JsonObject)
        if (!valid) return null
        OpenedCirclePost(circle, post, verified.pubkey, verified.createdAt, payload)
    } catch (_: Throwable) {
        null
    }

    fun buildCircleComment(
        circle: String,
        post: String,
        author: String,
        epoch: String,
        keyB64: String,
        text: String,
        by: String,
        nowS: Long,
        rsvp: String? = null,
        react: String? = null,
        mentions: List<String> = emptyList(),
    ): NostrEventTemplate {
        val a = circlePostCoordinate(circle, post, author)
        val named = mentions.filter { ProtocolValidation.isPubkeyHex(it) }.distinct().take(CIRCLE_MENTIONS_MAX)
        val body = buildString {
            append("""{"v":$CIRCLE_POST_VERSION,"text":${Nip01.escapeJsonString(text)}""")
            if (by.isNotEmpty()) append(""","by":${Nip01.escapeJsonString(by)}""")
            rsvp?.let { append(""","rsvp":${Nip01.escapeJsonString(it)}""") }
            react?.let { append(""","react":${Nip01.escapeJsonString(it)}""") }
            if (named.isNotEmpty()) append(""","mentions":[${named.joinToString(",") { Nip01.escapeJsonString(it) }}]""")
            append('}')
        }
        val nonce = CryptoPrimitives.randomBytes(12)
        val ct = CryptoPrimitives.aes256GcmEncrypt(
            body.encodeToByteArray(),
            ByteEncoding.base64ToBytes(keyB64),
            nonce,
            a.encodeToByteArray(),
        )
        return NostrEventTemplate(
            kind = CIRCLE_COMMENT_KIND,
            createdAt = nowS,
            tags = listOf(
                listOf("a", a),
                listOf("epoch", epoch),
                listOf("alt", "Encrypted DAFT.fit training circle comment"),
            ),
            content = "${ByteEncoding.bytesToBase64(nonce)}.${ByteEncoding.bytesToBase64(ct)}",
        )
    }

    fun openCircleComment(
        event: NostrEvent,
        rides: Map<String, Triple<String, String, String>>, // coord -> (circle, post, author)
        keyFor: (String, String) -> String?,
    ): OpenedCircleComment? = try {
        val verified = Nip01.verifySignedEvent(event) ?: return null
        if (verified.kind != CIRCLE_COMMENT_KIND) return null
        val a = verified.tags.firstOrNull { it.firstOrNull() == "a" }?.getOrNull(1) ?: return null
        val epoch = verified.tags.firstOrNull { it.firstOrNull() == "epoch" }?.getOrNull(1) ?: return null
        val ride = rides[a] ?: return null
        val keyB64 = if (ProtocolValidation.isHex16(epoch)) keyFor(ride.first, epoch) else null
        if (keyB64 == null) return null
        val parts = verified.content.split('.')
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
        val plain = CryptoPrimitives.aes256GcmDecrypt(
            ByteEncoding.base64ToBytes(parts[1]),
            ByteEncoding.base64ToBytes(keyB64),
            ByteEncoding.base64ToBytes(parts[0]),
            a.encodeToByteArray(),
        )
        val p = Nip01.json.parseToJsonElement(plain.decodeToString()) as? JsonObject ?: return null
        if ((p["v"] as? JsonPrimitive)?.intOrNull != CIRCLE_POST_VERSION) return null
        val text = (p["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(CIRCLE_COMMENT_MAX).orEmpty()
        val rsvp = (p["rsvp"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("going", "no", "joined") }
        val react = (p["react"] as? JsonPrimitive)?.contentOrNull?.takeIf { it == "none" || it in CIRCLE_REACTIONS }
        if (text.isEmpty() && rsvp == null && react == null) return null
        val by = (p["by"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val mentions = if (rsvp != null || react != null) emptyList() else readMentions(p["mentions"])
        OpenedCircleComment(a, verified.pubkey, verified.createdAt, if (rsvp != null || react != null) "" else text, by, rsvp, react, mentions)
    } catch (_: Throwable) {
        null
    }

    fun encryptFile(bytes: ByteArray): EncryptedCircleFile {
        val key = CryptoPrimitives.randomBytes(32)
        val nonce = CryptoPrimitives.randomBytes(12)
        return try {
            val ct = CryptoPrimitives.aes256GcmEncrypt(bytes, key, nonce)
            EncryptedCircleFile(ByteEncoding.concatBytes(nonce, ct), ByteEncoding.bytesToBase64(key))
        } finally {
            key.fill(0)
        }
    }

    fun decryptFile(data: ByteArray, keyB64: String): ByteArray {
        val key = ByteEncoding.base64ToBytes(keyB64)
        return try {
            CryptoPrimitives.aes256GcmDecrypt(data.copyOfRange(12, data.size), key, data.copyOfRange(0, 12))
        } finally {
            key.fill(0)
        }
    }

    fun sealForSelf(jsonText: String, secretKey: ByteArray): String {
        val ck = Nip44.getConversationKey(secretKey, Nip01.derivePublicKey(secretKey))
        return try {
            Nip44.encrypt(jsonText, ck)
        } finally {
            ck.fill(0)
        }
    }

    fun openForSelf(sealed: String, secretKey: ByteArray): String {
        val ck = Nip44.getConversationKey(secretKey, Nip01.derivePublicKey(secretKey))
        return try {
            Nip44.decrypt(sealed, ck)
        } finally {
            ck.fill(0)
        }
    }

    fun circleInviteUrl(
        circle: String,
        owner: String,
        name: String,
        code: String,
        mutual: Boolean,
        relays: List<String> = emptyList(),
    ): String {
        val params = ArrayList<Pair<String, String>>()
        params.add("c" to circle)
        params.add("o" to owner)
        params.add("n" to name)
        params.add("k" to code)
        params.add("m" to if (mutual) "1" else "0")
        for (r in RelayLists.cleanRelays(relays)) params.add("r" to r)
        return "daftfit://circle?${ByteEncoding.encodeQueryParams(params)}"
    }

    fun parseCircleInviteUrl(text: String?): CircleInvite? = try {
        val s = (text ?: "").trim()
        if (!s.startsWith("daftfit://circle?")) null
        else {
            val params = ByteEncoding.parseQueryParams(s.removePrefix("daftfit://circle?"))
            val circle = params.firstOrNull { it.first == "c" }?.second ?: ""
            val owner = params.firstOrNull { it.first == "o" }?.second ?: ""
            val code = params.firstOrNull { it.first == "k" }?.second ?: ""
            if (!ProtocolValidation.isHex32(circle) || !ProtocolValidation.isPubkeyHex(owner) || !ProtocolValidation.isHex32(code)) {
                null
            } else {
                val name = (params.firstOrNull { it.first == "n" }?.second ?: "").trim().take(60)
                val mutual = params.firstOrNull { it.first == "m" }?.second != "0"
                val relays = RelayLists.cleanRelays(params.filter { it.first == "r" }.map { it.second })
                CircleInvite(circle, owner, name, code, mutual, relays)
            }
        }
    } catch (_: Throwable) {
        null
    }
}
