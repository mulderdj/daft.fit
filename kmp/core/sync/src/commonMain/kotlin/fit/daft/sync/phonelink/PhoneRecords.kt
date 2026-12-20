package fit.daft.sync.phonelink

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Canonical field allowlists and deterministic content hashing (`versionOf`) for
 * phone-computer replica conflict detection.
 *
 * Ported from `src/daft-backend/phone-records.js`.
 */
object PhoneRecords {
    val FIELDS: Map<String, List<String>> = mapOf(
        "plan" to listOf("date", "workoutId", "name", "type", "duration", "tss", "notes", "completed", "completedRideId"),
        "ratings" to listOf("rpe", "feel", "notes", "tags"),
        "bikes" to listOf("name", "brand", "model", "weight", "default", "retired", "notes", "distance", "components"),
        "shoes" to listOf("name", "brand", "model", "default", "retired", "notes", "distance", "maxDistance"),
        "wellness" to listOf("day", "hrv", "rhr", "sleep", "sleepScore", "readiness", "weight", "soreness", "fatigue", "stress", "mood", "notes", "sources"),
        "share-requests" to listOf("kind", "rideId", "circle", "note", "withFile", "audience"),
        "sign-requests" to listOf("kind", "rideId", "coordinate", "bundle", "award", "payload", "note"),
    )

    val ASKS: Set<String> = setOf("share-requests", "sign-requests")

    fun contentOf(collection: String, record: JsonObject?): JsonObject {
        if (record == null) return JsonObject(emptyMap())
        val allowed = FIELDS[collection] ?: return record
        return buildJsonObject {
            for (k in allowed) {
                record[k]?.let { put(k, it) }
            }
        }
    }

    /** Deterministic sorted-key JSON encoding matching JS `stable()`. */
    fun stableJson(el: JsonElement): String = when (el) {
        JsonNull -> "null"
        is JsonPrimitive -> el.toString()
        is JsonArray -> el.joinToString(prefix = "[", postfix = "]", separator = ",") { stableJson(it) }
        is JsonObject -> el.keys.sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { k ->
            "${JsonPrimitive(k)}:${stableJson(el[k]!!)}"
        }
    }

    fun versionOf(collection: String, record: JsonObject?): String {
        if (record == null) return "none"
        val canonical = stableJson(contentOf(collection, record))
        return ByteEncoding.bytesToHex(CryptoPrimitives.sha256(canonical.encodeToByteArray()))
    }
}
