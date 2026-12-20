package fit.daft.sync.social

import fit.daft.protocol.CircleInvite
import fit.daft.protocol.CircleMessage
import fit.daft.protocol.CircleRules
import fit.daft.protocol.Circles
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.OpenedCircleComment
import fit.daft.protocol.OpenedCirclePost
import fit.daft.protocol.RedactedRide
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.relay.PublishedShareResult
import fit.daft.sync.relay.SharingController
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class CircleRecord(
    val id: String,
    val name: String,
    val owner: String,
    val epoch: String,
    val epochKeyB64: String,
    val members: List<String>,
    val admins: List<String>,
    val rules: CircleRules = CircleRules(),
    val status: String = "active", // "active" | "left"
)

data class CircleRideShareOutcome(
    val redacted: RedactedRide,
    val published: PublishedShareResult,
    val postId: String,
)

/**
 * Training circles manager (`kind 30078` encrypted posts, `kind 1304`/`1059`
 * gift-wrapped control messages, `kind 1305` comments).
 *
 * Mandatory invariant: [shareRideToCircle] always passes rides through
 * [SharePrivacy.redactForShare] for the `"circle"` audience before encrypting
 * or publishing anything.
 *
 * Ported from `src/daft-backend/share-circles.js`.
 */
class ShareCirclesManager(
    private val sharing: SharingController,
    private val getSecretKey: () -> ByteArray,
    private val getPubkey: () -> String,
    private val getSettings: () -> ShareSettings,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val circles = LinkedHashMap<String, CircleRecord>()

    fun list(): List<CircleRecord> = circles.values.toList()

    fun get(id: String): CircleRecord? = circles[id]

    fun peers(): Set<String> =
        circles.values.filter { it.status == "active" }
            .flatMap { listOf(it.owner) + it.members }
            .map { it.lowercase() }
            .toSet()

    fun createCircle(name: String): CircleRecord {
        val me = getPubkey().lowercase()
        val id = Circles.newCircleId()
        val epoch = Circles.newEpochId()
        val key = Circles.newEpochKey()
        val rec = CircleRecord(
            id = id,
            name = name.trim().take(60).ifEmpty { "Circle" },
            owner = me,
            epoch = epoch,
            epochKeyB64 = key,
            members = listOf(me),
            admins = listOf(me),
            rules = Circles.defaultCircleRules(),
        )
        circles[id] = rec
        return rec
    }

    fun registerCircle(record: CircleRecord) {
        circles[record.id] = record
    }

    fun rotateEpoch(circleId: String): CircleRecord {
        val cur = circles[circleId] ?: error("Unknown circle: $circleId")
        val next = cur.copy(epoch = Circles.newEpochId(), epochKeyB64 = Circles.newEpochKey())
        circles[circleId] = next
        return next
    }

    fun createInviteUrl(
        circleId: String,
        relays: List<String> = sharing.getEndpoints().relays,
        mutual: Boolean = false,
    ): String {
        val rec = circles[circleId] ?: error("Unknown circle: $circleId")
        return Circles.circleInviteUrl(
            circle = rec.id,
            owner = rec.owner,
            name = rec.name,
            code = Circles.newEpochId(),
            mutual = mutual,
            relays = relays,
        )
    }

    suspend fun sendControlMessage(
        recipient: String,
        message: CircleMessage,
        recipientRelays: List<String> = emptyList(),
    ): PublishedShareResult {
        val sk = getSecretKey()
        val wrap = try {
            Circles.wrapCircleMessage(message, sk, recipient.lowercase(), nowS())
        } finally {
            sk.fill(0)
        }
        return sharing.publishSigned(wrap, extraRelays = recipientRelays)
    }

    fun unwrapControlMessage(wrap: NostrEvent) = run {
        val sk = getSecretKey()
        try {
            Circles.unwrapCircleMessage(wrap, sk)
        } finally {
            sk.fill(0)
        }
    }

    /**
     * Redacts [ride] and [samples] for the `"circle"` audience first, then encrypts
     * the post payload under the circle's current epoch key and publishes `kind 30078`.
     */
    suspend fun shareRideToCircle(
        circleId: String,
        postId: String,
        ride: RideToShare,
        samples: List<SampleToShare>,
        settings: ShareSettings = getSettings(),
        note: String = "",
    ): CircleRideShareOutcome? {
        val rec = circles[circleId] ?: return null
        val redacted = SharePrivacy.redactForShare(
            ride = ride,
            samples = samples,
            audience = "circle",
            settings = settings,
        ) ?: return null

        val rideObj = buildJsonObject {
            put("audience", redacted.audience)
            put("summary", Nip01.json.encodeToJsonElement(fit.daft.protocol.SharedSummary.serializer(), redacted.summary))
            put("hasRoute", redacted.hasRoute)
            put(
                "samples",
                buildJsonArray {
                    for (s in redacted.samples) {
                        add(
                            buildJsonObject {
                                for ((k, v) in s) {
                                    put(k, JsonPrimitive(v))
                                }
                            },
                        )
                    }
                },
            )
            put(
                "laps",
                buildJsonArray {
                    for (lap in redacted.laps) {
                        add(Nip01.json.encodeToJsonElement(fit.daft.protocol.ShareLap.serializer(), lap))
                    }
                },
            )
            put(
                "pauses",
                buildJsonArray {
                    for (p in redacted.pauses) {
                        add(Nip01.json.encodeToJsonElement(fit.daft.protocol.TimeSpan.serializer(), p))
                    }
                },
            )
        }
        val payloadObj = buildJsonObject {
            put("v", Circles.CIRCLE_POST_VERSION)
            put("note", note.take(Circles.CIRCLE_NOTE_MAX))
            put("ride", rideObj)
        }
        val payloadJson = json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), payloadObj)
        val template = Circles.buildCirclePost(
            circle = rec.id,
            post = postId,
            epoch = rec.epoch,
            keyB64 = rec.epochKeyB64,
            payloadJson = payloadJson,
            nowS = nowS(),
        )
        val published = sharing.publish(template)
        return CircleRideShareOutcome(redacted = redacted, published = published, postId = postId)
    }

    suspend fun postComment(
        circleId: String,
        postId: String,
        author: String,
        text: String,
        by: String = "",
    ): PublishedShareResult? {
        val rec = circles[circleId] ?: return null
        val clean = text.trim().take(Circles.CIRCLE_COMMENT_MAX)
        if (clean.isEmpty()) return null
        val template = Circles.buildCircleComment(
            circle = rec.id,
            post = postId,
            author = author.lowercase(),
            epoch = rec.epoch,
            keyB64 = rec.epochKeyB64,
            text = clean,
            by = by,
            nowS = nowS(),
        )
        return sharing.publish(template)
    }

    fun openPost(event: NostrEvent): OpenedCirclePost? =
        Circles.openCirclePost(event) { circleId, epoch ->
            circles[circleId]?.takeIf { it.epoch == epoch }?.epochKeyB64
        }

    fun openComment(
        event: NostrEvent,
        rides: Map<String, Triple<String, String, String>>,
    ): OpenedCircleComment? =
        Circles.openCircleComment(event, rides) { circleId, epoch ->
            circles[circleId]?.takeIf { it.epoch == epoch }?.epochKeyB64
        }

    suspend fun fetchPosts(circleId: String, sinceS: Long? = null): List<OpenedCirclePost> {
        val rec = circles[circleId] ?: return emptyList()
        val filter = buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(ShareEndpointRules.CIRCLE_POST_KIND)) })
            put("authors", buildJsonArray { rec.members.forEach { add(JsonPrimitive(it.lowercase())) } })
            if (sinceS != null) put("since", sinceS)
        }
        return sharing.query(filter).mapNotNull { openPost(it) }
    }

    fun parseInvite(url: String): CircleInvite? = Circles.parseCircleInviteUrl(url)
}
