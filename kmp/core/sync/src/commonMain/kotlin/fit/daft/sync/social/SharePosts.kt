package fit.daft.sync.social

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class PublicShareOutcome(
    val redacted: RedactedRide,
    val published: PublishedShareResult,
    val file: WorkoutFile? = null,
)

/**
 * Public ride publishing (`kind 1301`), deletion (`kind 5`), and feed queries.
 *
 * Mandatory invariant: every outbound public share MUST pass through
 * [SharePrivacy.redactForShare] before building, signing, uploading, or publishing.
 *
 * Ported from `src/daft-backend/share-posts.js`.
 */
class SharePosts(
    private val sharing: SharingController,
    private val storage: VaultKeyValue,
    private val getFollows: () -> List<String> = { emptyList() },
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val defaultSettings: () -> ShareSettings = { SharePrivacy.defaultShareSettings() },
) {
    private var cachedSettings: ShareSettings? = null

    fun getSettings(): ShareSettings =
        cachedSettings ?: SharePrivacy.normalizeShareSettings(defaultSettings())

    fun setSettings(next: ShareSettings): ShareSettings {
        val normalized = SharePrivacy.normalizeShareSettings(next)
        cachedSettings = normalized
        storage.setItem(SETTINGS_KEY, """{"defaultAudience":"${normalized.defaultAudience}","trimM":${normalized.trimM}}""")
        return normalized
    }

    /**
     * Redacts [ride] and [samples] for the `public` audience first, then builds
     * and publishes a `kind 1301` workout record. Returns `null` if sharing is refused
     * or redaction rejects the ride.
     */
    suspend fun sharePublic(
        rideId: String,
        ride: RideToShare,
        samples: List<SampleToShare>,
        settings: ShareSettings = getSettings(),
        withFile: Boolean = false,
        fitBytes: ByteArray? = null,
    ): PublicShareOutcome? {
        val redacted = SharePrivacy.redactForShare(
            ride = ride,
            samples = samples,
            audience = "public",
            settings = settings,
        ) ?: return null

        val uploadedFile: WorkoutFile? = if (withFile && fitBytes != null && fitBytes.isNotEmpty()) {
            val upload = sharing.uploadBlob(fitBytes, WorkoutRecord.FIT_MIME)
            WorkoutFile(url = upload.url, sha256 = upload.sha256, size = upload.size)
        } else {
            null
        }

        val template = WorkoutRecord.buildWorkoutRecord(
            ride = redacted,
            dTag = "daft.fit:$rideId",
            file = uploadedFile,
            nowS = nowS(),
        )
        val published = sharing.publish(template)
        return PublicShareOutcome(redacted = redacted, published = published, file = uploadedFile)
    }

    /** Publishes a NIP-09 deletion (`kind 5`) event for a previously shared post. */
    suspend fun deletePublic(eventId: String, reason: String = "deleted by rider"): PublishedShareResult {
        val template = NostrEventTemplate(
            kind = DELETE_KIND,
            createdAt = nowS(),
            tags = listOf(listOf("e", eventId)),
            content = reason,
        )
        return sharing.publish(template)
    }

    suspend fun fetchFeed(
        authors: List<String> = getFollows(),
        sinceS: Long? = null,
        limit: Int = 50,
    ): List<WorkoutPost> {
        val cleanAuthors = authors.map { it.lowercase() }.distinct()
        if (cleanAuthors.isEmpty()) return emptyList()
        val filter = buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(ShareEndpointRules.WORKOUT_RECORD_KIND)) })
            put("authors", buildJsonArray { cleanAuthors.forEach { add(JsonPrimitive(it)) } })
            if (sinceS != null) put("since", sinceS)
            put("limit", limit)
        }
        val events: List<NostrEvent> = sharing.query(filter)
        return events.mapNotNull { WorkoutRecord.parseWorkoutRecord(it) }
    }

    companion object {
        const val SETTINGS_KEY: String = "daftfit:share:settings.v1"
        const val DELETE_KIND: Int = 5
    }
}
