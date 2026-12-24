package fit.daft.app.shared

import kotlin.math.roundToInt
import fit.daft.training.model.ThresholdValues
import fit.daft.sync.phonelink.RiderRecords
import fit.daft.protocol.CollectedPhoneData
import fit.daft.protocol.CollectionBatch
import fit.daft.protocol.PhoneDataSource
import fit.daft.protocol.SyncRecord
import fit.daft.protocol.SyncTombstone
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.phonelink.PhoneRecords
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Phone-side data source for paired computers, ported from `src/daft-backend/phone-data.js`.
 *
 * Each record gets a stable fingerprint; its `updatedAt` stamp only moves when the content
 * changes, and records that disappear become tombstones stamped once. Stamps live in the rider's
 * vault storage so they survive restarts.
 */
class StorePhoneDataSource(
    private val store: DaftStore,
    private val kv: VaultKeyValue,
    private val riderId: () -> String?,
    private val records: RiderRecords,
    /** The rider's FTP and heart-rate thresholds now. */
    private val thresholds: () -> ThresholdValues,
    private val nowMs: () -> Long,
    /** The rider's challenges, organisers and circles, for a computer; the store holds none of them. */
    private val social: (String) -> List<Pair<String, JsonObject>> = { emptyList() },
    private val run: String = "run-${CryptoPrimitives.currentEpochSeconds()}",
    private val json: Json = Json { ignoreUnknownKeys = true },
) : PhoneDataSource {
    private val stampsSerializer = MapSerializer(
        String.serializer(),
        MapSerializer(String.serializer(), ListSerializer(String.serializer())),
    )
    private val emptySerializer = MapSerializer(String.serializer(), String.serializer())

    private suspend fun entries(name: String): List<Pair<String, JsonObject?>> {
        if (name in SOCIAL) return social(name)
        if (name != "profile") return records.all(name)
        val values = thresholds()
        fun whole(v: Double?) = v?.takeIf { it.isFinite() && it in 80.0..230.0 }?.let { JsonPrimitive(it.roundToInt()) }
        val lthr = listOfNotNull(whole(values.cycling)?.let { "cycling" to it }, whole(values.running)?.let { "running" to it }).toMap()
        val data = buildJsonObject {
            values.ftp?.takeIf { it.isFinite() }?.let { put("ftp", JsonPrimitive(it)) }
            store.kvGet("daft.rider.weight")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { put("weight", JsonPrimitive(it)) }
            if (lthr.isNotEmpty()) put("lthr", JsonObject(lthr))
        }
        return listOf("self" to data)
    }

    /** Whether computers were told that this record is gone. */
    suspend fun isDeleted(name: String, id: String): Boolean {
        val r = riderId() ?: return false
        val stamps = kv.getItem("$STAMPS_KEY:$r")?.let { runCatching { json.decodeFromString(stampsSerializer, it) }.getOrNull() }
        return stamps?.get(name)?.get(id)?.firstOrNull() == DELETED
    }

    override suspend fun collect(collections: List<String>): CollectedPhoneData {
        val r = riderId() ?: throw IllegalStateException("No rider on this phone")
        val stampsKey = "$STAMPS_KEY:$r"
        val kept = kv.getItem(stampsKey)?.let { runCatching { json.decodeFromString(stampsSerializer, it) }.getOrNull() }
        var epoch = if (kept != null) kv.getItem("$EPOCH_KEY:$r") else null
        if (epoch == null || !EPOCH.matches(epoch)) {
            epoch = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(16))
            kv.setItem("$EPOCH_KEY:$r", epoch)
        }
        val stamps = LinkedHashMap<String, Map<String, List<String>>>(kept.orEmpty())
        var last = stamps.values.flatMap { c -> c.values.mapNotNull { it.getOrNull(1)?.toLongOrNull() } }.maxOrNull() ?: 0L
        last = last.coerceAtLeast(0L)
        fun next(): Long {
            last = maxOf(last + 1, nowMs())
            return last
        }
        val empty = LinkedHashMap<String, String>(
            kv.getItem("$EMPTY_KEY:$r")?.let { runCatching { json.decodeFromString(emptySerializer, it) }.getOrNull() }.orEmpty(),
        )

        val data = LinkedHashMap<String, CollectionBatch>()
        for (name in collections) {
            val before = stamps[name].orEmpty()
            val after = LinkedHashMap<String, List<String>>()
            val records = ArrayList<SyncRecord>()
            val tombstones = ArrayList<SyncTombstone>()
            val found = entries(name)
            val gone = found.isEmpty() && before.values.any { it.firstOrNull() != DELETED }
            if (!gone) {
                empty.remove(name)
            } else if (empty[name] == null || empty[name] == run) {
                // A collection that suddenly reads empty is held back once per run (storage glitch guard).
                empty[name] = run
                data[name] = CollectionBatch(
                    records = emptyList(),
                    tombstones = before.filter { it.value.firstOrNull() == DELETED }
                        .map { (id, s) -> SyncTombstone(id, s.getOrNull(1)?.toLongOrNull() ?: 0L) },
                )
                continue
            }
            for ((id, value) in found) {
                val fp = if (value == null) DELETED else fingerprint(PhoneRecords.stableJson(value))
                val prev = before[id]
                val at = if (prev?.firstOrNull() == fp) prev.getOrNull(1)?.toLongOrNull() ?: next() else next()
                after[id] = listOf(fp, at.toString())
                if (value == null) tombstones += SyncTombstone(id, at) else records += SyncRecord(id, at, value)
            }
            if (name != "profile") {
                for ((id, s) in before) {
                    if (after.containsKey(id)) continue
                    val deletedAt = if (s.firstOrNull() == DELETED) s.getOrNull(1)?.toLongOrNull() ?: next() else next()
                    after[id] = listOf(DELETED, deletedAt.toString())
                    tombstones += SyncTombstone(id, deletedAt)
                }
            }
            stamps[name] = after
            data[name] = CollectionBatch(records, tombstones)
        }
        kv.setItem(stampsKey, json.encodeToString(stampsSerializer, stamps))
        kv.setItem("$EMPTY_KEY:$r", json.encodeToString(emptySerializer, empty))
        return CollectedPhoneData(data = data, cursor = last, epoch = epoch)
    }

    override suspend fun rideFile(ride: String): ByteArray? {
        if (riderId() == null) return null
        if (!records.hasRide(ride)) return null // deleted here: its file stays here too
        return store.getActivityFitBlob(ride)
    }

    companion object {
        const val STAMPS_KEY: String = "daftfit:phone-sync:stamps.v1"
        const val EMPTY_KEY: String = "daftfit:phone-sync:empty.v1"
        const val EPOCH_KEY: String = "daftfit:phone-sync:epoch.v1"
        private val SOCIAL = setOf("challenges", "clubs", "circle-directory")
        private const val DELETED = "deleted"
        private val EPOCH = Regex("^[0-9a-f]{32}$")

        /** FNV-1a (52-bit mask) fingerprint in base36, same as the JS source. */
        fun fingerprint(text: String): String {
            var h = 0xcbf29ce484222325uL
            val mask = 0xfffffffffffffuL
            for (ch in text) {
                h = h xor ch.code.toULong()
                h = (h * 0x100000001b3uL) and mask
            }
            return h.toString(36)
        }
    }
}
