package fit.daft.app.shared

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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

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
    private val nowMs: () -> Long,
    private val run: String = "run-${CryptoPrimitives.currentEpochSeconds()}",
    private val json: Json = Json { ignoreUnknownKeys = true },
) : PhoneDataSource {
    private val stampsSerializer = MapSerializer(
        String.serializer(),
        MapSerializer(String.serializer(), ListSerializer(String.serializer())),
    )
    private val emptySerializer = MapSerializer(String.serializer(), String.serializer())

    private suspend fun entries(name: String): List<Pair<String, JsonObject?>> {
        fun idOf(o: JsonObject): String? = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return when (name) {
            "rides" -> store.getAll(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull { r -> idOf(r)?.let { it to clean(r) } }
            "workouts" -> store.getAll(DaftStore.STORE_WORKOUTS).mapNotNull { r -> idOf(r)?.let { it to clean(r) } }
            "plan" -> store.getAll(DaftStore.STORE_PLAN).mapNotNull { r ->
                val deleted = r["deleted"]?.jsonPrimitive?.contentOrNull == "true"
                idOf(r)?.let { it to (if (deleted) null else clean(r)) }
            }
            "ratings" -> store.getAll(DaftStore.STORE_RIDE_RATINGS).mapNotNull { r ->
                idOf(r)?.let { it to PhoneRecords.contentOf("ratings", r) }
            }
            "wellness" -> store.getAll(DaftStore.STORE_WELLNESS).mapNotNull { r ->
                val day = r["day"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!DAY.matches(day)) return@mapNotNull null
                val values = PhoneRecords.contentOf("wellness", r)
                if (values.isEmpty()) null else day to values
            }
            "profile" -> {
                val data = buildJsonObject {
                    store.kvGet("daft.rider.ftp")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { put("ftp", JsonPrimitive(it)) }
                    store.kvGet("daft.rider.weight")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { put("weight", JsonPrimitive(it)) }
                }
                listOf("self" to data)
            }
            else -> emptyList()
        }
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
        val current = entries("rides").any { it.first == ride }
        if (!current) return null
        return store.getActivityFitBlob(ride)
    }

    companion object {
        const val STAMPS_KEY: String = "daftfit:phone-sync:stamps.v1"
        const val EMPTY_KEY: String = "daftfit:phone-sync:empty.v1"
        const val EPOCH_KEY: String = "daftfit:phone-sync:epoch.v1"
        private const val DELETED = "deleted"
        private val LOCAL_ONLY = setOf("dirty", "from")
        private val DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val EPOCH = Regex("^[0-9a-f]{32}$")

        private fun clean(r: JsonObject): JsonObject = JsonObject(r.filterKeys { it !in LOCAL_ONLY })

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
