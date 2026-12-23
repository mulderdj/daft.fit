package fit.daft.sync.phonelink

import fit.daft.protocol.BlobErrorCode
import fit.daft.protocol.BlobException
import fit.daft.protocol.BlobSync
import fit.daft.protocol.CollectionState
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.MergeResult
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PhoneMessage
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.SyncRecord
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.ReplicaBlobEntity
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.ReplicaRecordEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

@Serializable
private data class StoredReplicaBlobMeta(
    val ride: String,
    val sha256: String,
    val size: Long,
    val fetchedAt: Long,
)

data class StoredRideFile(
    val ride: String,
    val sha256: String,
    val size: Long,
    val bytes: ByteArray,
)

/**
 * Read-only desktop replica store persisted directly in `:core:storage`'s
 * [ReplicaDatabaseManager] (`replica_<phoneId>.db`).
 *
 * Forgetting a phone closes and deletes `replica_<phoneId>.db` cleanly without
 * touching any local rider database (`store.db` / `store_<riderId>.db`).
 *
 * Ported from `src/daft-backend/device-sync.js:createReplicaStore`.
 */
class PhoneReplicaStore(
    private val replicaManager: ReplicaDatabaseManager,
    private val nowMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private fun dao(phoneId: String) = replicaManager.open(phoneId).replicaDao()

    private fun checkCollection(name: String) {
        if (!DeviceSync.SYNC_COLLECTIONS.containsKey(name)) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unknown collection: $name")
        }
    }

    private suspend fun loadState(phoneId: String, collection: String): CollectionState {
        val rows = dao(phoneId).recordsInScope(collection)
        val state = CollectionState()
        for (row in rows) {
            if (row.deleted) {
                state.tombstones[row.recordId] = row.seq
            } else {
                val rec = runCatching {
                    json.decodeFromString(SyncRecord.serializer(), row.payloadJson)
                }.getOrNull() ?: continue
                state.records[row.recordId] = rec
            }
        }
        return state
    }

    /** Validates and merges an incoming phone message into `replica_<phoneId>.db`. */
    suspend fun apply(phoneId: String, rider: String, rawMessage: JsonElement): Map<String, MergeResult> {
        val msg = DeviceSync.validatePhoneMessage(rawMessage, rider)
        if (msg !is PhoneMessage.Data) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Not a data message")
        }
        val d = dao(phoneId)
        val changed = LinkedHashMap<String, MergeResult>()
        for ((name, batch) in msg.message.collections) {
            checkCollection(name)
            val rule = DeviceSync.SYNC_COLLECTIONS[name]!!
            val state = loadState(phoneId, name)
            val result = DeviceSync.mergeCollection(state, batch, rule)
            changed[name] = result

            for (id in result.upserted) {
                val rec = state.records[id] ?: continue
                d.putRecord(
                    ReplicaRecordEntity(
                        scope = name,
                        recordId = id,
                        seq = rec.updatedAt,
                        deleted = false,
                        payloadJson = json.encodeToString(SyncRecord.serializer(), rec),
                    ),
                )
            }
            for (id in result.deleted) {
                val ts = state.tombstones[id] ?: nowMs()
                d.putRecord(
                    ReplicaRecordEntity(
                        scope = name,
                        recordId = id,
                        seq = ts,
                        deleted = true,
                        payloadJson = "{}",
                    ),
                )
                if (name == "rides") {
                    removeRideFile(phoneId, id)
                }
            }
        }
        return changed
    }

    suspend fun list(phoneId: String, collection: String): List<SyncRecord> {
        checkCollection(collection)
        if (!replicaManager.exists(phoneId)) return emptyList()
        return loadState(phoneId, collection).records.values
            .sortedWith(compareByDescending<SyncRecord> { it.updatedAt }.thenBy { it.id })
    }

    suspend fun get(phoneId: String, collection: String, id: String): SyncRecord? {
        checkCollection(collection)
        if (!replicaManager.exists(phoneId)) return null
        val row = dao(phoneId).getRecord(collection, id) ?: return null
        if (row.deleted) return null
        return runCatching { json.decodeFromString(SyncRecord.serializer(), row.payloadJson) }.getOrNull()
    }

    suspend fun isDeleted(phoneId: String, collection: String, id: String): Boolean {
        checkCollection(collection)
        if (!replicaManager.exists(phoneId)) return false
        return dao(phoneId).getRecord(collection, id)?.deleted == true
    }

    suspend fun deletedIds(phoneId: String, collection: String): List<String> {
        checkCollection(collection)
        if (!replicaManager.exists(phoneId)) return emptyList()
        return dao(phoneId).recordsInScope(collection).filter { it.deleted }.map { it.recordId }
    }

    suspend fun putRideFile(phoneId: String, rideId: String, sha256: String, bytes: ByteArray): StoredRideFile {
        if (!ProtocolValidation.isSha256Hex(sha256)) {
            throw BlobException(BlobErrorCode.BAD_MESSAGE, "Invalid SHA-256 hash")
        }
        if (bytes.size.toLong() > BlobSync.BLOB_MAX_BYTES) {
            throw BlobException(BlobErrorCode.TOO_LARGE, "This ride's file is too large")
        }
        if (BlobSync.sha256Hex(bytes) != sha256) {
            throw BlobException(BlobErrorCode.HASH_MISMATCH, "The file doesn't match its hash")
        }
        if (isDeleted(phoneId, "rides", rideId)) {
            throw BlobException(BlobErrorCode.NOT_FOUND, "This ride was deleted on the phone")
        }
        if (get(phoneId, "rides", rideId) == null) {
            throw BlobException(BlobErrorCode.NOT_FOUND, "This ride isn't in the copy")
        }
        val d = dao(phoneId)
        val meta = StoredReplicaBlobMeta(rideId, sha256, bytes.size.toLong(), nowMs())
        d.putBlob(ReplicaBlobEntity(hash = sha256, sizeBytes = bytes.size.toLong(), data = bytes.copyOf()))
        d.putRecord(
            ReplicaRecordEntity(
                scope = BLOB_INDEX_SCOPE,
                recordId = rideId,
                seq = meta.fetchedAt,
                deleted = false,
                payloadJson = json.encodeToString(StoredReplicaBlobMeta.serializer(), meta),
            ),
        )
        return StoredRideFile(rideId, sha256, bytes.size.toLong(), bytes)
    }

    suspend fun rideFile(phoneId: String, rideId: String): StoredRideFile? {
        if (!replicaManager.exists(phoneId)) return null
        if (isDeleted(phoneId, "rides", rideId)) return null
        val d = dao(phoneId)
        val idxRow = d.getRecord(BLOB_INDEX_SCOPE, rideId) ?: return null
        if (idxRow.deleted) return null
        val meta = runCatching { json.decodeFromString(StoredReplicaBlobMeta.serializer(), idxRow.payloadJson) }
            .getOrNull() ?: return null
        val blob = d.getBlob(meta.sha256) ?: return null
        if (BlobSync.sha256Hex(blob.data) != meta.sha256) return null
        return StoredRideFile(rideId, meta.sha256, blob.sizeBytes, blob.data)
    }

    suspend fun rideFileStatus(phoneId: String, rideId: String): String {
        if (isDeleted(phoneId, "rides", rideId)) return "deleted"
        if (!replicaManager.exists(phoneId)) return "missing"
        val idxRow = dao(phoneId).getRecord(BLOB_INDEX_SCOPE, rideId)
        return if (idxRow != null && !idxRow.deleted) "available" else "missing"
    }

    /** The computer keeps the file with its own rides from here on. */
    suspend fun dropRideFile(phoneId: String, rideId: String) = removeRideFile(phoneId, rideId)

    private suspend fun removeRideFile(phoneId: String, rideId: String) {
        val d = dao(phoneId)
        val idxRow = d.getRecord(BLOB_INDEX_SCOPE, rideId) ?: return
        val meta = runCatching { json.decodeFromString(StoredReplicaBlobMeta.serializer(), idxRow.payloadJson) }
            .getOrNull()
        if (meta != null) {
            d.deleteBlob(meta.sha256)
        }
        d.deleteRecord(BLOB_INDEX_SCOPE, rideId)
    }

    suspend fun drop(phoneId: String, collection: String) {
        checkCollection(collection)
        if (!replicaManager.exists(phoneId)) return
        val d = dao(phoneId)
        for (row in d.recordsInScope(collection)) {
            d.deleteRecord(collection, row.recordId)
        }
    }

    /** Closes and deletes `replica_<phoneId>.db` cleanly without touching rider tables. */
    fun forget(phoneId: String): Boolean = replicaManager.forget(phoneId)

    companion object {
        const val BLOB_INDEX_SCOPE: String = "__ride_files__"
    }
}
