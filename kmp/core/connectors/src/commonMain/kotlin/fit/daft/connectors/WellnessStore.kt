package fit.daft.connectors

import fit.daft.storage.db.DaftStore
import fit.daft.training.history.Wellness
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Room-backed wellness store adapter porting `src/connectors/wellness-store.js`.
 *
 * Enforces strict per-metric precedence (`manual (3) > garmin (2) > intervals (1)`)
 * using `:core:training`'s [Wellness.mergeWellnessRecord] inside serialized transactions.
 */
class WellnessStore(
    private val store: DaftStore,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) {
    private val mutex = Mutex()
    private val listeners = LinkedHashSet<(List<WellnessDay>) -> Unit>()

    fun onSaved(listener: (List<WellnessDay>) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    private fun notify(days: List<WellnessDay>) {
        if (days.isEmpty()) return
        for (l in listeners.toList()) {
            runCatching { l(days) }
        }
    }

    /**
     * Merges a single day's metrics into Room `wellness_days` with source precedence.
     */
    suspend fun upsertDay(
        rider: String = "default",
        day: String,
        source: String,
        metrics: WellnessDay,
        now: Long = 0L,
    ): WellnessDay = mutex.withLock {
        val merged = upsertDayUnlocked(rider, day, source, metrics, now)
        notify(listOf(merged))
        merged
    }

    /**
     * Merges a batch of wellness days under one lock and notifies listeners once.
     */
    suspend fun upsertBatch(
        rider: String = "default",
        source: String,
        days: Iterable<WellnessDay>,
        now: Long = 0L,
    ): List<WellnessDay> = mutex.withLock {
        val saved = ArrayList<WellnessDay>()
        for (row in days) {
            if (!ISO_DAY_RE.matches(row.day)) continue
            saved += upsertDayUnlocked(rider, row.day, source, row, now)
        }
        notify(saved)
        saved
    }

    /**
     * Health-merge hook for `:core:sync`'s replica/background runners: applies incoming
     * [WellnessDay] records preserving each record's declared source (defaulting to `garmin`).
     */
    suspend fun mergeReplicaHealth(
        rider: String = "default",
        incoming: Iterable<WellnessDay>,
        now: Long = 0L,
    ): List<WellnessDay> = mutex.withLock {
        val saved = ArrayList<WellnessDay>()
        for (row in incoming) {
            if (!ISO_DAY_RE.matches(row.day)) continue
            val src = row.source.takeIf { it in Wellness.SOURCE_PRECEDENCE } ?: "garmin"
            saved += upsertDayUnlocked(rider, row.day, src, row, now)
        }
        notify(saved)
        saved
    }

    suspend fun getDay(rider: String = "default", day: String): WellnessDay? {
        val id = Wellness.wellnessRecordId(rider, day)
        val raw = store.get(DaftStore.STORE_WELLNESS, id) ?: return null
        return json.decodeFromJsonElement(WellnessDay.serializer(), raw)
    }

    suspend fun getAllDays(rider: String? = null): List<WellnessDay> {
        val all = store.read(DaftStore.STORE_WELLNESS)
            .map { json.decodeFromJsonElement(WellnessDay.serializer(), it) }
        return if (rider == null) all else all.filter { it.rider == rider.ifBlank { "default" } }
    }

    private suspend fun upsertDayUnlocked(
        rider: String,
        day: String,
        source: String,
        metrics: WellnessDay,
        now: Long,
    ): WellnessDay {
        val r = rider.ifBlank { "default" }
        val id = Wellness.wellnessRecordId(r, day)
        var result: WellnessDay? = null
        store.change(DaftStore.STORE_WELLNESS, id) { existingObj ->
            val existing = existingObj?.let {
                runCatching { json.decodeFromJsonElement(WellnessDay.serializer(), it) }.getOrNull()
            }
            val merged = Wellness.mergeWellnessRecord(
                existing = existing,
                rider = r,
                day = day,
                source = source,
                metrics = metrics,
                now = now,
            )
            result = merged
            encodeDay(merged)
        }
        return requireNotNull(result) { "Wellness merge unexpectedly produced null for $id" }
    }

    private fun encodeDay(day: WellnessDay): JsonObject =
        json.encodeToJsonElement(WellnessDay.serializer(), day).jsonObject

    companion object {
        private val ISO_DAY_RE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    }
}
