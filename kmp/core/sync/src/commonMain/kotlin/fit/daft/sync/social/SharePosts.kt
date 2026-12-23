package fit.daft.sync.social

import fit.daft.protocol.CategorySwitches
import fit.daft.protocol.Circles
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.RedactedRide
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.WorkoutFile
import fit.daft.protocol.WorkoutPost
import fit.daft.protocol.WorkoutRecord
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.PublishedShareResult
import fit.daft.sync.relay.SharingController
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class PublicShareOutcome(
    val redacted: RedactedRide,
    val published: PublishedShareResult,
    val file: WorkoutFile? = null,
)

/** A ride this device shared publicly; [dTag] stays the same when it is shared again. */
@Serializable
data class PublishedPost(
    val rideId: String,
    val eventId: String,
    val dTag: String,
    val fileSha256: String? = null,
    val at: Long = 0L,
)

/** A refusal in words for the rider. */
class ShareException(message: String) : Exception(message)

/**
 * Public ride publishing (`kind 1301`), deletion (`kind 5`), and feed queries.
 *
 * Mandatory invariant: every outbound public share MUST pass through
 * [SharePrivacy.redactForShare] before building, signing, uploading, or publishing. A post keeps a
 * random id of its own; the app's ride id stays on the device.
 *
 * Ported from `src/daft-backend/share-posts.js`.
 */
class SharePosts(
    private val sharing: SharingController,
    private val storage: VaultKeyValue,
    private val getFollows: () -> List<String> = { emptyList() },
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun stored(): JsonObject? =
        storage.getItem(SETTINGS_KEY)?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun JsonObject?.audienceChosen(): Boolean = (this?.get("audienceChosen") as? JsonPrimitive)?.booleanOrNull == true

    /**
     * The stored settings. Who new shares go to: mutual follows by default, but only once the rider
     * has a relay; without one, Private. A choice the rider made counts, except Mutual or Public
     * without a relay.
     */
    fun getSettings(): ShareSettings {
        val raw = stored()
        val s = SharePrivacy.normalizeShareSettings(raw)
        val relay = sharing.getEndpoints().relays.isNotEmpty()
        return when {
            !relay && s.defaultAudience != "private" -> s.copy(defaultAudience = "private")
            relay && !raw.audienceChosen() -> s.copy(defaultAudience = "mutual")
            else -> s
        }
    }

    /** Saves the whole settings object. A default audience other than the one shown before counts as the rider's choice. */
    fun setSettings(next: ShareSettings): ShareSettings {
        val chosen = stored().audienceChosen() || next.defaultAudience != getSettings().defaultAudience
        val body = shareSettingsJson(SharePrivacy.normalizeShareSettings(next))
        storage.setItem(SETTINGS_KEY, (if (chosen) JsonObject(body + ("audienceChosen" to JsonPrimitive(true))) else body).toString())
        return getSettings()
    }

    /** The rides this device shared publicly. */
    fun posts(): List<PublishedPost> =
        storage.getItem(POSTS_KEY)?.let { runCatching { json.decodeFromString<List<PublishedPost>>(it) }.getOrNull() }.orEmpty()

    private fun savePosts(list: List<PublishedPost>) = storage.setItem(POSTS_KEY, json.encodeToString(list))

    /** What the rider would share, without sharing it; [categories] for this ride only. */
    fun preview(ride: RideToShare, samples: List<SampleToShare>, categories: Map<String, Boolean>? = null): RedactedRide? =
        SharePrivacy.redactForShare(ride, samples, "public", settingsWith(categories))

    private fun settingsWith(categories: Map<String, Boolean>?): ShareSettings {
        val s = getSettings()
        return if (categories == null) s else s.copy(categories = s.categories.copy(public = switchesOf(categories, s.categories.public)))
    }

    /**
     * Shares a ride publicly: redacts it, optionally uploads a fresh .fit, and publishes a `kind 1301`.
     * Sharing the same ride again replaces the post.
     */
    suspend fun sharePublic(
        rideId: String,
        ride: RideToShare,
        samples: List<SampleToShare>,
        withFile: Boolean = false,
        categories: Map<String, Boolean>? = null,
    ): PublicShareOutcome {
        val redacted = preview(ride, samples, categories) ?: throw ShareException("Nothing to share")
        val file = if (withFile && redacted.samples.isNotEmpty()) {
            sharing.uploadBlob(RedactedFit.encode(redacted), WorkoutRecord.FIT_MIME).let { WorkoutFile(url = it.url, sha256 = it.sha256, size = it.size) }
        } else {
            null
        }
        val before = posts().firstOrNull { it.rideId == rideId }
        val dTag = before?.dTag ?: Circles.newCircleId()
        val published = sharing.publish(WorkoutRecord.buildWorkoutRecord(ride = redacted, dTag = dTag, file = file, nowS = nowMs() / 1000L))
        savePosts(posts().filter { it.rideId != rideId } + PublishedPost(rideId, published.event.id, dTag, file?.sha256, nowMs()))
        if (before != null) removeFromRelays(before, keepFile = file?.sha256)
        return PublicShareOutcome(redacted = redacted, published = published, file = file)
    }

    private suspend fun removeFromRelays(post: PublishedPost, keepFile: String? = null) {
        sharing.drop(post.eventId)
        sharing.publish(
            NostrEventTemplate(
                kind = DELETE_KIND,
                createdAt = nowMs() / 1000L,
                tags = listOf(listOf("e", post.eventId), listOf("k", ShareEndpointRules.WORKOUT_RECORD_KIND.toString())),
                content = "Deleted by the rider",
            ),
        )
        if (post.fileSha256 != null && post.fileSha256 != keepFile) sharing.removeBlobQuietly(post.fileSha256)
    }

    /** Takes a shared ride back: a deletion to the rider's relays and the .fit off their servers. */
    suspend fun unshare(rideId: String): Boolean {
        val post = posts().firstOrNull { it.rideId == rideId } ?: return false
        removeFromRelays(post)
        savePosts(posts().filter { it.rideId != rideId })
        return true
    }

    /** Public posts of the riders this rider follows, newest first, without those their author deleted. */
    suspend fun fetchFeed(limit: Int = 50): List<WorkoutPost> {
        val authors = getFollows().map { it.lowercase() }.filter { ProtocolValidation.isPubkeyHex(it) }.distinct()
        if (authors.isEmpty()) return emptyList()
        fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
        val posts = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(JsonPrimitive(ShareEndpointRules.WORKOUT_RECORD_KIND)) })
                put("authors", strings(authors))
                put("limit", limit)
            },
        ).mapNotNull { WorkoutRecord.parseWorkoutRecord(it) }.filter { it.pubkey in authors }
        if (posts.isEmpty()) return emptyList()
        val byId = posts.associateBy { it.id }
        val gone = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(JsonPrimitive(DELETE_KIND)) })
                put("authors", strings(authors))
                put("#e", strings(byId.keys.toList()))
            },
        ).filter { it.kind == DELETE_KIND }
            .flatMap { d -> d.tags.filter { it.size >= 2 && it[0] == "e" && byId[it[1]]?.pubkey == d.pubkey }.map { it[1] } }.toSet()
        return posts.filter { it.id !in gone }.sortedByDescending { it.createdAt }.take(limit)
    }

    companion object {
        const val SETTINGS_KEY: String = "daftfit:share:settings.v1"
        const val POSTS_KEY: String = "daftfit:share:posts.v1"
        const val DELETE_KIND: Int = 5
    }
}

/** [categories] laid over [base]; what isn't named stays as in [base]. */
internal fun switchesOf(categories: Map<String, Boolean>, base: CategorySwitches): CategorySwitches =
    SharePrivacy.shareSwitches(JsonObject(categories.mapValues { JsonPrimitive(it.value) }), base)

internal fun shareSettingsJson(s: ShareSettings): JsonObject = buildJsonObject {
    put("defaultAudience", s.defaultAudience)
    putJsonObject("categories") {
        for ((audience, switches) in listOf("circle" to s.categories.circle, "mutual" to s.categories.mutual, "public" to s.categories.public)) {
            putJsonObject(audience) { switches.toMap().forEach { (k, v) -> put(k, v) } }
        }
    }
    putJsonArray("zones") {
        s.zones.forEach { z -> addJsonObject { put("lat", z.lat); put("lon", z.lon); put("radiusM", z.radiusM) } }
    }
    put("trimM", s.trimM)
}
