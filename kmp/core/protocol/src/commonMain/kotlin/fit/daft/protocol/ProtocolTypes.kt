package fit.daft.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

object ProtocolKinds {
    const val ACTIVITY_EVENT_KIND: Int = 1301
    const val KEY_GRANT_EVENT_KIND: Int = 1303
    const val CIRCLE_RUMOR_KIND: Int = 1304
    const val CIRCLE_COMMENT_KIND: Int = 1305
    const val GIFT_WRAP_EVENT_KIND: Int = 1059
    const val SEAL_EVENT_KIND: Int = 13
    const val DELETION_EVENT_KIND: Int = 5
    const val AWARD_EVENT_KIND: Int = 8
    const val RELAY_LIST_KIND: Int = 10002
    const val TROPHY_CASE_KIND: Int = 10008
    const val FOLLOW_LIST_KIND: Int = 30000
    const val CHALLENGE_EVENT_KIND: Int = 30009
    const val APP_DATA_KIND: Int = 30078
    const val SIGN_IN_KIND: Int = 22242
    const val UPLOAD_AUTH_KIND: Int = 24242

    const val ACTIVITY_MANIFEST_TYPE: String = "activity.v1"
    const val ENCRYPTED_ACTIVITY_TYPE: String = "activity.enc.v1"
    const val TELEMETRY_SCHEMA_VERSION: String = "telemetry.v1"
    const val BLOB_ENCRYPTION_SCHEME_V1: String = "aes-256-gcm.v1"

    const val MANIFEST_TARGET_BYTES: Int = 4096
    const val MANIFEST_MAX_BYTES: Int = 8192
}

enum class ProtocolErrorCode {
    INVALID_JSON,
    INVALID_TYPE,
    UNKNOWN_VERSION,
    INVALID_VALUE,
    FORBIDDEN_FIELD,
    MANIFEST_TOO_LARGE,
    INVALID_EVENT_SHAPE,
    INVALID_KIND,
    INVALID_SIGNATURE,
    TAG_MISMATCH,
}

open class ProtocolValidationException(
    val code: ProtocolErrorCode,
    message: String,
) : IllegalArgumentException(message)

class ManifestSizeException(
    val byteLength: Int,
    val maxBytes: Int = ProtocolKinds.MANIFEST_MAX_BYTES,
) : ProtocolValidationException(
    ProtocolErrorCode.MANIFEST_TOO_LARGE,
    "Serialized manifest size ($byteLength bytes) exceeds hard limit ($maxBytes bytes)",
)

@Serializable
data class NostrEvent(
    val id: String,
    val pubkey: String,
    @SerialName("created_at") val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String,
)

@Serializable
data class NostrEventTemplate(
    val kind: Int,
    @SerialName("created_at") val createdAt: Long,
    val tags: List<List<String>>,
    val content: String,
)

@Serializable
data class BlobEncryptionV1(
    val scheme: String = ProtocolKinds.BLOB_ENCRYPTION_SCHEME_V1,
    @SerialName("dek_b64") val dekB64: String,
)

@Serializable
data class BlobReferenceV1(
    val hash: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    val encoding: String = "gzip",
    val schema: String = ProtocolKinds.TELEMETRY_SCHEMA_VERSION,
    val encryption: BlobEncryptionV1? = null,
)

@Serializable
data class ActivityPrivacyV1(
    val mode: String, // "public" | "followers"
    val redacted: Boolean,
)

@Serializable
data class ActivityPreviewV1(
    val segments: List<List<List<Double>>> = emptyList(),
    val bbox: List<Double>? = null,
)

@Serializable
data class ActivityManifestV1(
    val type: String = ProtocolKinds.ACTIVITY_MANIFEST_TYPE,
    val sport: String,
    @SerialName("start_time") val startTime: Long,
    @SerialName("end_time") val endTime: Long,
    @SerialName("duration_s") val durationS: Long,
    @SerialName("distance_m") val distanceM: Double,
    @SerialName("elevation_gain_m") val elevationGainM: Double,
    val preview: ActivityPreviewV1,
    val extensions: Map<String, JsonElement> = emptyMap(),
    val blob: BlobReferenceV1,
    val privacy: ActivityPrivacyV1,
)

object ProtocolValidation {
    private val SHA256_HEX_RE = Regex("^[0-9a-f]{64}$")
    private val PUBKEY_HEX_RE = Regex("^[0-9a-f]{64}$")
    private val SIG_HEX_RE = Regex("^[0-9a-f]{128}$")
    private val HEX32_RE = Regex("^[0-9a-f]{32}$")
    private val HEX16_RE = Regex("^[0-9a-f]{16}$")

    fun isSha256Hex(v: String?): Boolean = v != null && SHA256_HEX_RE.matches(v)
    fun isPubkeyHex(v: String?): Boolean = v != null && PUBKEY_HEX_RE.matches(v)
    fun isSigHex(v: String?): Boolean = v != null && SIG_HEX_RE.matches(v)
    fun isHex32(v: String?): Boolean = v != null && HEX32_RE.matches(v)
    fun isHex16(v: String?): Boolean = v != null && HEX16_RE.matches(v)

    fun assertValidNostrEventShape(event: NostrEvent) {
        if (!isSha256Hex(event.id)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Nostr event id must be 64 lowercase hex chars")
        }
        if (!isPubkeyHex(event.pubkey)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Nostr event pubkey must be 64 lowercase hex chars")
        }
        if (!isSigHex(event.sig)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Nostr event sig must be 128 lowercase hex chars")
        }
    }

    fun assertValidNostrEventShape(raw: JsonElement): NostrEvent {
        val obj = raw as? JsonObject
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Nostr event must be an object")
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Missing event id")
        val pubkey = (obj["pubkey"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Missing event pubkey")
        val createdAt = (obj["created_at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Invalid event.created_at")
        val kind = (obj["kind"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Invalid event.kind")
        val tagsArr = obj["tags"] as? JsonArray
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Invalid event.tags")
        val tags = tagsArr.map { t ->
            val arr = t as? JsonArray
                ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Tag must be array of strings")
            arr.map { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Tag item must be string")
            }
        }
        val content = (obj["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Invalid event.content")
        val sig = (obj["sig"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_EVENT_SHAPE, "Missing event sig")

        val ev = NostrEvent(id = id, pubkey = pubkey, createdAt = createdAt, kind = kind, tags = tags, content = content, sig = sig)
        assertValidNostrEventShape(ev)
        return ev
    }

    private val ALLOWED_MANIFEST_KEYS = setOf(
        "type", "sport", "start_time", "end_time", "duration_s",
        "distance_m", "elevation_gain_m", "preview", "extensions", "blob", "privacy",
    )

    fun assertValidManifestJson(raw: JsonElement): JsonObject {
        val obj = raw as? JsonObject
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "ActivityManifestV1 must be an object")
        if ("source" in obj) {
            throw ProtocolValidationException(ProtocolErrorCode.FORBIDDEN_FIELD, "ActivityManifestV1 must not contain local \"source\" metadata")
        }
        for (k in obj.keys) {
            if (k !in ALLOWED_MANIFEST_KEYS) {
                throw ProtocolValidationException(ProtocolErrorCode.FORBIDDEN_FIELD, "Unexpected manifest field: $k")
            }
        }
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        if (type != ProtocolKinds.ACTIVITY_MANIFEST_TYPE) {
            throw ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported manifest type: $type")
        }
        val sport = (obj["sport"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (sport.isNullOrEmpty()) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected non-empty string for sport")
        }
        val start = (obj["start_time"] as? JsonPrimitive)?.longOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected integer start_time")
        val end = (obj["end_time"] as? JsonPrimitive)?.longOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected integer end_time")
        if (end < start) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "end_time must be >= start_time")
        }
        val dur = (obj["duration_s"] as? JsonPrimitive)?.longOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected integer duration_s")
        if (dur < 0) throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "duration_s must be >= 0")
        val dist = (obj["distance_m"] as? JsonPrimitive)?.doubleOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected finite distance_m")
        if (!dist.isFinite() || dist < 0) throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "distance_m must be >= 0")
        val elev = (obj["elevation_gain_m"] as? JsonPrimitive)?.doubleOrNull
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Expected finite elevation_gain_m")
        if (!elev.isFinite() || elev < 0) throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "elevation_gain_m must be >= 0")

        val preview = obj["preview"] as? JsonObject
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "preview must be an object")
        val segs = preview["segments"] as? JsonArray
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "preview.segments must be an array")
        for (seg in segs) {
            val pts = seg as? JsonArray ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "preview segment must be array")
            for (pt in pts) {
                val pair = pt as? JsonArray
                if (pair == null || pair.size != 2) {
                    throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "preview point must be [lat, lon]")
                }
                val lat = (pair[0] as? JsonPrimitive)?.doubleOrNull
                val lon = (pair[1] as? JsonPrimitive)?.doubleOrNull
                if (lat == null || !lat.isFinite() || lat !in -90.0..90.0 ||
                    lon == null || !lon.isFinite() || lon !in -180.0..180.0
                ) {
                    throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "preview coordinate out of range")
                }
            }
        }
        val bbox = preview["bbox"]
        if (bbox != null && bbox !is JsonNull) {
            val bArr = bbox as? JsonArray
            if (bArr == null || bArr.size != 4 || bArr.any { (it as? JsonPrimitive)?.doubleOrNull?.isFinite() != true }) {
                throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "preview.bbox must be 4 finite numbers or null")
            }
        }

        if (obj["extensions"] !is JsonObject) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "extensions must be an object")
        }

        val blob = obj["blob"] as? JsonObject
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "blob must be an object")
        val hash = (blob["hash"] as? JsonPrimitive)?.contentOrNull
        if (!isSha256Hex(hash)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "blob.hash must be 64 lowercase hex")
        }
        val sizeBytes = (blob["size_bytes"] as? JsonPrimitive)?.longOrNull
        if (sizeBytes == null || sizeBytes < 0) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "blob.size_bytes must be non-negative integer")
        }
        if ((blob["encoding"] as? JsonPrimitive)?.contentOrNull != "gzip") {
            throw ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported blob.encoding")
        }
        if ((blob["schema"] as? JsonPrimitive)?.contentOrNull != ProtocolKinds.TELEMETRY_SCHEMA_VERSION) {
            throw ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported blob.schema")
        }
        val encEl = blob["encryption"]
        val hasEncryption = encEl != null && encEl !is JsonNull
        if (hasEncryption) {
            val encObj = encEl as? JsonObject
                ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "blob.encryption must be object or null")
            if ((encObj["scheme"] as? JsonPrimitive)?.contentOrNull != ProtocolKinds.BLOB_ENCRYPTION_SCHEME_V1) {
                throw ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported blob.encryption.scheme")
            }
            val dekB64 = (encObj["dek_b64"] as? JsonPrimitive)?.contentOrNull
            if (dekB64.isNullOrEmpty()) {
                throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Missing blob.encryption.dek_b64")
            }
        }

        val privacy = obj["privacy"] as? JsonObject
            ?: throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "privacy must be an object")
        val mode = (privacy["mode"] as? JsonPrimitive)?.contentOrNull
        if (mode != "public" && mode != "followers") {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid privacy.mode: $mode")
        }
        if ((privacy["redacted"] as? JsonPrimitive)?.booleanOrNull == null) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "privacy.redacted must be boolean")
        }
        if (mode == "public" && hasEncryption) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Public manifests must have blob.encryption = null")
        }
        if (mode == "followers" && !hasEncryption) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Followers manifests must include blob.encryption")
        }
        return obj
    }

    fun assertValidActivityManifest(manifest: ActivityManifestV1) {
        if (manifest.type != ProtocolKinds.ACTIVITY_MANIFEST_TYPE) {
            throw ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported manifest type: ${manifest.type}")
        }
        if (manifest.sport.trim().isEmpty()) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "sport must be non-empty")
        }
        if (manifest.endTime < manifest.startTime) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "end_time must be >= start_time")
        }
        if (manifest.durationS < 0 || !manifest.distanceM.isFinite() || manifest.distanceM < 0 ||
            !manifest.elevationGainM.isFinite() || manifest.elevationGainM < 0
        ) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid manifest numeric metric")
        }
        if (!isSha256Hex(manifest.blob.hash) || manifest.blob.sizeBytes < 0) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid blob reference")
        }
        if (manifest.privacy.mode == "public" && manifest.blob.encryption != null) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Public manifest must not encrypt blob")
        }
        if (manifest.privacy.mode == "followers" && manifest.blob.encryption == null) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Followers manifest must encrypt blob")
        }
    }
}
