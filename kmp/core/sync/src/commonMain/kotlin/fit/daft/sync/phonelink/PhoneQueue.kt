package fit.daft.sync.phonelink

import fit.daft.protocol.DeviceRelay
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.WriteCode
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class QueuedChange(
    val collection: String,
    val id: String,
    val op: String = "put", // "put" | "delete"
    val base: String = "none",
    val data: JsonObject? = null,
    val sha256: String? = null,
    val start: Long = 0L,
    val updatedAt: Long = 0L,
    val state: String = "waiting", // "waiting" | "sent" | "accepted" | "restricted" | "error"
    val eventId: String? = null,
    val code: String? = null,
)

@Serializable
data class ConflictNotice(
    val collection: String,
    val id: String,
    val reason: String, // "conflict" | "deleted" | "invalid" | "restricted"
    val at: Long,
    /** What it was called, and its day, when known. */
    val name: String? = null,
    val day: String? = null,
)

/**
 * Desktop queued signed mutations with `base` content hashes and conflict notices.
 * On conflict or deletion on the phone, the phone's version always wins and a
 * [ConflictNotice] is recorded (capped at [MAX_NOTICES]).
 *
 * Ported from `src/daft-backend/phone-queue.js`.
 */
class PhoneQueue(
    private val kv: VaultKeyValue,
    private val replica: PhoneReplicaStore,
    private val onChange: () -> Unit = {},
    private val onNotice: (ConflictNotice) -> Unit = {},
    private val nowMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private fun queueKey(rider: String): String = "$rider:queue"
    private fun noticesKey(rider: String): String = "$rider:notices"

    private fun loadItems(rider: String): MutableList<QueuedChange> {
        val raw = kv.getItem(queueKey(rider)) ?: return ArrayList()
        return runCatching { json.decodeFromString<List<QueuedChange>>(raw).toMutableList() }
            .getOrDefault(ArrayList())
    }

    private fun saveItems(rider: String, items: List<QueuedChange>) {
        kv.setItem(queueKey(rider), json.encodeToString(items))
    }

    private fun loadNotices(rider: String): MutableList<ConflictNotice> {
        val raw = kv.getItem(noticesKey(rider)) ?: return ArrayList()
        return runCatching { json.decodeFromString<List<ConflictNotice>>(raw).toMutableList() }
            .getOrDefault(ArrayList())
    }

    private fun addNotice(rider: String, collection: String, id: String, reason: String) {
        val notice = ConflictNotice(collection = collection, id = id, reason = reason, at = nowMs())
        val list = loadNotices(rider)
        list.add(notice)
        kv.setItem(noticesKey(rider), json.encodeToString(list.takeLast(MAX_NOTICES)))
        onNotice(notice)
    }

    /** Tells the rider about a change the phone didn't take. */
    fun addNotice(rider: String, notice: ConflictNotice) {
        kv.setItem(noticesKey(rider), json.encodeToString((loadNotices(rider) + notice).takeLast(MAX_NOTICES)))
        onNotice(notice)
    }

    fun items(rider: String): List<QueuedChange> = loadItems(rider)

    fun notices(rider: String): List<ConflictNotice> = loadNotices(rider).reversed()

    fun clearNotices(rider: String) {
        kv.removeItem(noticesKey(rider))
    }

    fun clear(rider: String) {
        kv.removeItem(queueKey(rider))
    }

    /** Enqueues a single change per `(collection, id)`, computing `base` from the replica copy. */
    suspend fun put(
        rider: String,
        collection: String,
        id: String,
        op: String = "put",
        data: JsonObject? = null,
        sha256: String? = null,
        start: Long = 0L,
        baseOverride: String? = null,
    ): QueuedChange {
        val base = baseOverride ?: when {
            collection == "rides" || collection in PhoneRecords.ASKS -> "none"
            else -> PhoneRecords.versionOf(collection, replica.get(rider, collection, id)?.data)
        }
        val existing = loadItems(rider)
        // Preserve original base if an unaccepted edit is already queued for this record.
        val prev = existing.firstOrNull { it.collection == collection && it.id == id && it.state != "accepted" }
        val effectiveBase = prev?.base ?: base
        val item = QueuedChange(
            collection = collection,
            id = id,
            op = op,
            base = effectiveBase,
            data = data,
            sha256 = sha256,
            start = start,
            updatedAt = nowMs(),
            state = "waiting",
        )
        val next = existing.filterNot { it.collection == collection && it.id == id } + item
        saveItems(rider, next)
        onChange()
        return item
    }

    fun drop(rider: String, collection: String, id: String) {
        val next = loadItems(rider).filterNot { it.collection == collection && it.id == id }
        saveItems(rider, next)
    }

    fun sign(
        rider: String,
        item: QueuedChange,
        grantId: String,
        deviceSecretKey: ByteArray,
    ): NostrEvent {
        val event = DeviceRelay.createWriteEvent(
            collection = item.collection,
            id = item.id,
            op = item.op,
            base = item.base,
            sha256 = item.sha256,
            data = item.data,
            grantId = grantId,
            deviceSecretKey = deviceSecretKey,
            nowS = nowMs() / 1000L,
        )
        val next = loadItems(rider).map {
            if (it.collection == item.collection && it.id == item.id) {
                it.copy(eventId = event.id, state = "sent")
            } else {
                it
            }
        }
        saveItems(rider, next)
        return event
    }

    fun answered(rider: String, item: QueuedChange, eventId: String?, code: WriteCode?) {
        val list = loadItems(rider)
        val next = ArrayList<QueuedChange>(list.size)
        for (it in list) {
            if (it.collection != item.collection || it.id != item.id) {
                next.add(it)
                continue
            }
            when (code) {
                null -> next.add(it.copy(state = "accepted", eventId = eventId, code = null))
                WriteCode.RESTRICTED -> next.add(it.copy(state = "restricted", eventId = eventId, code = code.wire))
                WriteCode.CONFLICT, WriteCode.DELETED, WriteCode.INVALID -> {
                    addNotice(rider, it.collection, it.id, code.wire)
                    // Phone's version wins: drop queued edit.
                }
                else -> next.add(it.copy(state = "error", eventId = eventId, code = code.wire))
            }
        }
        saveItems(rider, next)
    }

    /**
     * Checks every waiting edit against the latest replica copy:
     * - If the phone deleted the record -> drop edit + notice(`"deleted"`)
     * - If the phone's `versionOf` diverged from `base` -> drop edit + notice(`"conflict"`)
     * - If accepted and now reflected in replica -> drop cleanly
     */
    suspend fun reconcile(rider: String): List<ConflictNotice> {
        val list = loadItems(rider)
        val kept = ArrayList<QueuedChange>()
        val emitted = ArrayList<ConflictNotice>()

        for (item in list) {
            if (item.collection == "rides" || item.collection in PhoneRecords.ASKS) {
                if (item.state != "accepted") kept.add(item)
                continue
            }
            if (item.state == "accepted") {
                continue
            }
            if (replica.isDeleted(rider, item.collection, item.id)) {
                val n = ConflictNotice(item.collection, item.id, "deleted", nowMs())
                addNotice(rider, item.collection, item.id, "deleted")
                emitted.add(n)
                continue
            }
            val currentRec = replica.get(rider, item.collection, item.id)
            val currentVersion = PhoneRecords.versionOf(item.collection, currentRec?.data)
            if (item.base != "none" && currentVersion != item.base) {
                val n = ConflictNotice(item.collection, item.id, "conflict", nowMs())
                addNotice(rider, item.collection, item.id, "conflict")
                emitted.add(n)
                continue
            }
            kept.add(item)
        }

        saveItems(rider, kept)
        return emitted
    }

    companion object {
        const val MAX_NOTICES: Int = 20
    }
}
