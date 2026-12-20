package fit.daft.sync.phonelink

import fit.daft.protocol.SyncRecord
import kotlinx.serialization.json.JsonObject

/**
 * Read-only replica overlay paired with queued outbound mutations gated by the
 * phone's granted scopes and advertised features.
 *
 * Ported from `src/daft-backend/phone-layer.js`.
 */
class PhoneLayer(
    private val phoneId: () -> String?,
    private val replica: PhoneReplicaStore,
    private val queue: PhoneQueue,
    private val scopes: () -> List<String> = { listOf("read") },
    private val features: () -> List<String> = { emptyList() },
) {
    fun active(): Boolean = phoneId() != null

    fun canWrite(collection: String): Boolean {
        val sc = scopes()
        val ft = features()
        return when (collection) {
            "plan", "workouts" -> "write:plan" in sc
            "rides", "ratings" -> "write:rides" in sc
            "bikes" -> "write:rides" in sc && "bikes" in ft
            "shoes" -> "write:rides" in sc && "shoes" in ft
            "wellness" -> "write:wellness" in sc
            "share-requests" -> "share" in sc && "share" in ft
            "sign-requests" -> "share" in sc && "sign" in ft
            else -> false
        }
    }

    suspend fun list(collection: String): List<SyncRecord> {
        val id = phoneId() ?: return emptyList()
        return replica.list(id, collection)
    }

    suspend fun get(collection: String, recordId: String): SyncRecord? {
        val id = phoneId() ?: return null
        return replica.get(id, collection, recordId)
    }

    suspend fun enqueueChange(
        collection: String,
        recordId: String,
        op: String = "put",
        data: JsonObject? = null,
        sha256: String? = null,
        start: Long = 0L,
    ): QueuedChange? {
        val id = phoneId() ?: return null
        if (!canWrite(collection)) return null
        return queue.put(
            rider = id,
            collection = collection,
            id = recordId,
            op = op,
            data = data,
            sha256 = sha256,
            start = start,
        )
    }

    suspend fun rideFile(rideId: String): StoredRideFile? {
        val id = phoneId() ?: return null
        return replica.rideFile(id, rideId)
    }
}
