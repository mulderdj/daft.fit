package fit.daft.storage.db

import fit.daft.domain.history.ServiceIds
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Thrown by [DaftStore] when a read or write fails (preserves strict `idb.read()` semantics:
 * callers distinguish storage failure from an empty store).
 */
class DaftStorageException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Room-backed equivalent of `src/storage/idb.js` covering all 13 logical stores
 * (`DEFAULT_STORES`), single-transaction `change()`, multi-store atomic
 * `replaceStoresAtomically()`, and strict `read()` error propagation.
 */
@OptIn(ExperimentalEncodingApi::class)
class DaftStore(
    private val db: DaftDatabase,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var closed: Boolean = false
    private var writeCount: Long = 0L

    fun writes(): Long = writeCount

    fun markClosed() {
        closed = true
    }

    fun close() {
        closed = true
        db.close()
    }

    private fun requireOpen() {
        if (closed) {
            throw DaftStorageException("The database is not open")
        }
    }

    private fun validateStore(storeName: String) {
        if (storeName !in DEFAULT_STORES) {
            throw DaftStorageException("Store \"$storeName\" does not exist")
        }
    }

    suspend fun getAll(storeName: String): List<JsonObject> {
        requireOpen()
        validateStore(storeName)
        return try {
            readRowsInternal(storeName)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw DaftStorageException("Failed to read store \"$storeName\": ${t.message}", t)
        }
    }

    /**
     * Strict read: identical to `idb.read()` in JS — throws [DaftStorageException]
     * on closed DB or SQLite error, never silently returning an empty list.
     */
    suspend fun read(storeName: String): List<JsonObject> = getAll(storeName)

    suspend fun get(storeName: String, id: String): JsonObject? {
        requireOpen()
        validateStore(storeName)
        return try {
            val raw = when (storeName) {
                STORE_SESSION -> db.sessionSampleDao().getById(id)?.payloadJson
                STORE_WORKOUTS -> db.workoutDao().getById(id)?.payloadJson
                STORE_ACTIVITY -> db.activityDao().getById(id)?.payloadJson
                STORE_RIDE_SUMMARIES -> db.rideSummaryDao().getById(id)?.payloadJson
                STORE_PLAN -> db.planEntryDao().getById(id)?.payloadJson
                STORE_EXTERNAL_RIDES -> db.externalRideDao().getById(id)?.payloadJson
                STORE_HIDDEN_RIDES -> db.hiddenRideDao().getById(id)?.payloadJson
                STORE_WELLNESS -> db.wellnessDayDao().getById(id)?.payloadJson
                STORE_RIDE_RATINGS -> db.rideRatingDao().getById(id)?.payloadJson
                STORE_RIDE_INTERVALS -> db.rideIntervalsDao().getById(id)?.payloadJson
                STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().getById(id)?.payloadJson
                STORE_SHOES -> db.shoeDao().getById(id)?.payloadJson
                STORE_BIKES -> db.bikeDao().getById(id)?.payloadJson
                else -> error("Unknown store $storeName")
            }
            raw?.let { json.parseToJsonElement(it).jsonObject }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw DaftStorageException("Failed to read \"$id\" from \"$storeName\": ${t.message}", t)
        }
    }

    suspend fun getActivityFitBlob(id: String): ByteArray? {
        requireOpen()
        return db.activityDao().getById(id)?.fitBlob
    }

    suspend fun put(storeName: String, record: JsonObject, fitBlob: ByteArray? = null) {
        requireOpen()
        validateStore(storeName)
        try {
            putRowInternal(storeName, record, fitBlob)
            writeCount += 1L
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw DaftStorageException("Failed to write to \"$storeName\": ${t.message}", t)
        }
    }

    suspend fun remove(storeName: String, id: String) {
        requireOpen()
        validateStore(storeName)
        try {
            when (storeName) {
                STORE_SESSION -> db.sessionSampleDao().deleteById(id)
                STORE_WORKOUTS -> db.workoutDao().deleteById(id)
                STORE_ACTIVITY -> db.activityDao().deleteById(id)
                STORE_RIDE_SUMMARIES -> db.rideSummaryDao().deleteById(id)
                STORE_PLAN -> db.planEntryDao().deleteById(id)
                STORE_EXTERNAL_RIDES -> db.externalRideDao().deleteById(id)
                STORE_HIDDEN_RIDES -> db.hiddenRideDao().deleteById(id)
                STORE_WELLNESS -> db.wellnessDayDao().deleteById(id)
                STORE_RIDE_RATINGS -> db.rideRatingDao().deleteById(id)
                STORE_RIDE_INTERVALS -> db.rideIntervalsDao().deleteById(id)
                STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().deleteById(id)
                STORE_SHOES -> db.shoeDao().deleteById(id)
                STORE_BIKES -> db.bikeDao().deleteById(id)
            }
            writeCount += 1L
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw DaftStorageException("Failed to remove \"$id\" from \"$storeName\": ${t.message}", t)
        }
    }

    suspend fun clear(storeName: String) {
        requireOpen()
        validateStore(storeName)
        try {
            clearStoreInternal(storeName)
            writeCount += 1L
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw DaftStorageException("Failed to clear \"$storeName\": ${t.message}", t)
        }
    }

    /**
     * Single-transaction read-modify-write equivalent of `idb.change(store, id, fn)`.
     * Returning `null` leaves the record unchanged; returning a new object writes it.
     */
    suspend fun change(
        storeName: String,
        id: String,
        transform: (JsonObject?) -> JsonObject?,
    ): Boolean {
        requireOpen()
        validateStore(storeName)
        var written = false
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                val existing = getInternal(storeName, id)
                val next = transform(existing)
                if (next != null) {
                    putRowInternal(storeName, next, fitBlobOverride = null)
                    written = true
                }
            }
        }
        writeCount += 1L
        return written
    }

    /**
     * Clears and repopulates all specified stores inside a single SQLite `IMMEDIATE`
     * transaction so any failure rolls back every store together.
     */
    suspend fun replaceStoresAtomically(
        stores: List<String>,
        dataByStore: Map<String, List<JsonObject>>,
        onBeforeCommit: (suspend () -> Unit)? = null,
    ): Int {
        requireOpen()
        for (storeName in stores) {
            validateStore(storeName)
        }
        var count = 0
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                for (storeName in stores) {
                    clearStoreInternal(storeName)
                    val rows = dataByStore[storeName].orEmpty()
                    for (row in rows) {
                        putRowInternal(storeName, row, fitBlobOverride = null)
                        count += 1
                    }
                }
                onBeforeCommit?.invoke()
            }
        }
        writeCount += 1L
        return count
    }

    /**
     * Atomically replaces all rows of [storeName] iff the KV value for [revisionKey]
     * equals [expectedRevision] (treating missing key as `0L`), then writes `newRevision`.
     * Returns the new revision, or `null` if the revision check did not match (nothing written).
     */
    suspend fun replaceStoreIfKvEquals(
        storeName: String,
        revisionKey: String,
        expectedRevision: Long?,
        updatedAt: Long = 0L,
        buildRows: suspend (currentRows: List<JsonObject>) -> List<JsonObject>,
    ): Long? {
        requireOpen()
        validateStore(storeName)
        var committedRevision: Long? = null
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                val curRev = db.kvDao().get(revisionKey)?.value?.toLongOrNull() ?: 0L
                if (expectedRevision != null && curRev != expectedRevision) {
                    return@immediateTransaction
                }
                val current = readRowsInternal(storeName)
                val next = buildRows(current)
                clearStoreInternal(storeName)
                for (row in next) {
                    putRowInternal(storeName, row, fitBlobOverride = null)
                }
                val nextRev = curRev + 1L
                db.kvDao().put(KvEntity(key = revisionKey, value = nextRev.toString(), updatedAt = updatedAt))
                committedRevision = nextRev
            }
        }
        if (committedRevision != null) writeCount += 1L
        return committedRevision
    }

    /**
     * Atomically saves a finished ride's `.fit` blob and summary, and clears `session_samples`,
     * inside a single SQLite `IMMEDIATE` transaction.
     */
    suspend fun saveCompletedActivityAtomically(
        activityRecord: JsonObject,
        fitBlob: ByteArray,
        summaryRecord: JsonObject,
    ) {
        requireOpen()
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                putRowInternal(STORE_ACTIVITY, activityRecord, fitBlobOverride = fitBlob)
                putRowInternal(STORE_RIDE_SUMMARIES, summaryRecord, fitBlobOverride = null)
                clearStoreInternal(STORE_SESSION)
            }
        }
        writeCount += 1L
    }

    /**
     * Atomically updates a cropped ride's `.fit` blob, recomputed `RideSummary`, and
     * invalidates any cached `ride_intervals` record inside a single SQLite `IMMEDIATE` transaction.
     */
    suspend fun saveCroppedActivityAtomically(
        activityRecord: JsonObject,
        fitBlob: ByteArray,
        summaryRecord: JsonObject,
        clearIntervalsId: String? = summaryRecord["id"]?.jsonPrimitive?.contentOrNull,
    ) {
        requireOpen()
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                putRowInternal(STORE_ACTIVITY, activityRecord, fitBlobOverride = fitBlob)
                putRowInternal(STORE_RIDE_SUMMARIES, summaryRecord, fitBlobOverride = null)
                if (!clearIntervalsId.isNullOrBlank()) {
                    db.rideIntervalsDao().deleteById(clearIntervalsId)
                }
            }
        }
        writeCount += 1L
    }

    /**
     * Atomically removes an external ride and records its id (plus any absorbed duplicate ids)
     * in `ignored_external_ids` so it is never re-imported, without touching `ride_summaries`.
     */
    suspend fun deleteExternalRideAndIgnoreAtomically(
        idsToIgnore: List<String>,
        externalRideId: String,
        ignoredAt: Long = 0L,
    ) {
        requireOpen()
        val uniqueIds = (idsToIgnore + externalRideId).filter { it.isNotBlank() }.distinct()
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                db.externalRideDao().deleteById(externalRideId)
                for (id in uniqueIds) {
                    val rec = JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(id),
                            "ignoredAt" to JsonPrimitive(ignoredAt),
                        ),
                    )
                    putRowInternal(STORE_IGNORED_EXTERNAL_IDS, rec, fitBlobOverride = null)
                }
            }
        }
        writeCount += 1L
    }

    /**
     * Atomically deletes an own ride across `activities`, `ride_summaries`, `ride_intervals`,
     * `ride_ratings`, and `hidden_rides`, optionally ignoring absorbed external ids.
     */
    suspend fun deleteOwnRideAtomically(
        id: String,
        ignoredExternalIds: List<String> = emptyList(),
        ignoredAt: Long = 0L,
    ) {
        requireOpen()
        val uniqueIgnored = ignoredExternalIds.filter { it.isNotBlank() }.distinct()
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                db.activityDao().deleteById(id)
                db.rideSummaryDao().deleteById(id)
                db.rideIntervalsDao().deleteById(id)
                db.rideRatingDao().deleteById(id)
                db.hiddenRideDao().deleteById(id)
                for (extId in uniqueIgnored) {
                    val rec = JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(extId),
                            "ignoredAt" to JsonPrimitive(ignoredAt),
                        ),
                    )
                    putRowInternal(STORE_IGNORED_EXTERNAL_IDS, rec, fitBlobOverride = null)
                }
            }
        }
        writeCount += 1L
    }

    /** What the ride files here take: those recorded here, and those that came from a connected service. */
    data class FileUsage(val recorded: Int, val recordedBytes: Long, val downloaded: Int, val downloadedBytes: Long)

    private suspend fun filesByOrigin(): Pair<List<ActivitySize>, List<ActivitySize>> =
        db.activityDao().sizesNewestFirst().partition { row ->
            val source = runCatching { (Json.parseToJsonElement(row.payloadJson) as? JsonObject)?.get("source")?.jsonPrimitive?.contentOrNull }.getOrNull()
            source !in DOWNLOADED_SOURCES && !ServiceIds.isDownloaded(row.id)
        }

    suspend fun fileUsage(): FileUsage {
        requireOpen()
        val (own, other) = filesByOrigin()
        return FileUsage(own.size, own.sumOf { it.sizeBytes }, other.size, other.sumOf { it.sizeBytes })
    }

    /**
     * Drops the oldest files recorded here beyond [keepLatest]; `ride_summaries` and files that came
     * from Garmin or intervals.icu stay.
     */
    suspend fun trimActivityBlobs(keepLatest: Int): Int {
        requireOpen()
        require(keepLatest >= 0) { "keepLatest must be >= 0" }
        var deleted = 0
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                val ids = filesByOrigin().first.map { it.id }
                if (ids.size > keepLatest) {
                    val toDrop = ids.subList(keepLatest, ids.size)
                    db.activityDao().deleteByIds(toDrop)
                    deleted = toDrop.size
                }
            }
        }
        if (deleted > 0) writeCount += 1L
        return deleted
    }

    // ---- KV store helpers ----

    suspend fun kvGet(key: String): String? {
        requireOpen()
        return db.kvDao().get(key)?.value
    }

    suspend fun kvPut(key: String, value: String, updatedAt: Long = 0L) {
        requireOpen()
        db.kvDao().put(KvEntity(key = key, value = value, updatedAt = updatedAt))
        writeCount += 1L
    }

    suspend fun kvDelete(key: String) {
        requireOpen()
        db.kvDao().delete(key)
        writeCount += 1L
    }

    suspend fun kvAll(): Map<String, String> {
        requireOpen()
        return db.kvDao().getAll().associate { it.key to it.value }
    }

    // ---- internal helpers ----

    private suspend fun readRowsInternal(storeName: String): List<JsonObject> {
        val rawRows = when (storeName) {
            STORE_SESSION -> db.sessionSampleDao().getAll().map { it.payloadJson }
            STORE_WORKOUTS -> db.workoutDao().getAll().map { it.payloadJson }
            STORE_ACTIVITY -> db.activityDao().getAll().map { it.payloadJson }
            STORE_RIDE_SUMMARIES -> db.rideSummaryDao().getAll().map { it.payloadJson }
            STORE_PLAN -> db.planEntryDao().getAll().map { it.payloadJson }
            STORE_EXTERNAL_RIDES -> db.externalRideDao().getAll().map { it.payloadJson }
            STORE_HIDDEN_RIDES -> db.hiddenRideDao().getAll().map { it.payloadJson }
            STORE_WELLNESS -> db.wellnessDayDao().getAll().map { it.payloadJson }
            STORE_RIDE_RATINGS -> db.rideRatingDao().getAll().map { it.payloadJson }
            STORE_RIDE_INTERVALS -> db.rideIntervalsDao().getAll().map { it.payloadJson }
            STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().getAll().map { it.payloadJson }
            STORE_SHOES -> db.shoeDao().getAll().map { it.payloadJson }
            STORE_BIKES -> db.bikeDao().getAll().map { it.payloadJson }
            else -> error("Unknown store $storeName")
        }
        return rawRows.map { json.parseToJsonElement(it).jsonObject }
    }

    private suspend fun getInternal(storeName: String, id: String): JsonObject? {
        val raw = when (storeName) {
            STORE_SESSION -> db.sessionSampleDao().getById(id)?.payloadJson
            STORE_WORKOUTS -> db.workoutDao().getById(id)?.payloadJson
            STORE_ACTIVITY -> db.activityDao().getById(id)?.payloadJson
            STORE_RIDE_SUMMARIES -> db.rideSummaryDao().getById(id)?.payloadJson
            STORE_PLAN -> db.planEntryDao().getById(id)?.payloadJson
            STORE_EXTERNAL_RIDES -> db.externalRideDao().getById(id)?.payloadJson
            STORE_HIDDEN_RIDES -> db.hiddenRideDao().getById(id)?.payloadJson
            STORE_WELLNESS -> db.wellnessDayDao().getById(id)?.payloadJson
            STORE_RIDE_RATINGS -> db.rideRatingDao().getById(id)?.payloadJson
            STORE_RIDE_INTERVALS -> db.rideIntervalsDao().getById(id)?.payloadJson
            STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().getById(id)?.payloadJson
            STORE_SHOES -> db.shoeDao().getById(id)?.payloadJson
            STORE_BIKES -> db.bikeDao().getById(id)?.payloadJson
            else -> error("Unknown store $storeName")
        }
        return raw?.let { json.parseToJsonElement(it).jsonObject }
    }

    private suspend fun clearStoreInternal(storeName: String) {
        when (storeName) {
            STORE_SESSION -> db.sessionSampleDao().clear()
            STORE_WORKOUTS -> db.workoutDao().clear()
            STORE_ACTIVITY -> db.activityDao().clear()
            STORE_RIDE_SUMMARIES -> db.rideSummaryDao().clear()
            STORE_PLAN -> db.planEntryDao().clear()
            STORE_EXTERNAL_RIDES -> db.externalRideDao().clear()
            STORE_HIDDEN_RIDES -> db.hiddenRideDao().clear()
            STORE_WELLNESS -> db.wellnessDayDao().clear()
            STORE_RIDE_RATINGS -> db.rideRatingDao().clear()
            STORE_RIDE_INTERVALS -> db.rideIntervalsDao().clear()
            STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().clear()
            STORE_SHOES -> db.shoeDao().clear()
            STORE_BIKES -> db.bikeDao().clear()
        }
    }

    private suspend fun putRowInternal(storeName: String, record: JsonObject, fitBlobOverride: ByteArray?) {
        val id = record["id"]?.jsonPrimitive?.contentOrNull
            ?: throw DaftStorageException("Record in \"$storeName\" is missing string field \"id\"")
        if (storeName == STORE_ACTIVITY && "blob" in record) {
            // The web app's activity records and backups hold the .fit as `blob`: here it goes in its own column.
            val file = fitBlobOverride ?: extractBinaryField(record["blob"])
            putRowInternal(storeName, JsonObject(record - "blob"), file)
            return
        }
        val raw = json.encodeToString(JsonObject.serializer(), record)
        when (storeName) {
            STORE_SESSION -> db.sessionSampleDao().put(
                SessionSampleEntity(
                    id = id,
                    ts = record["ts"].asEpochMsOrNull(),
                    payloadJson = raw,
                ),
            )
            STORE_WORKOUTS -> db.workoutDao().put(
                WorkoutEntity(
                    id = id,
                    updatedAt = record["updatedAt"].asEpochMsOrNull(),
                    payloadJson = raw,
                ),
            )
            STORE_ACTIVITY -> {
                val extractedBlob = fitBlobOverride ?: extractBinaryField(record["file"]) ?: extractBinaryField(record["data"])
                val size = record["size"]?.jsonPrimitive?.longOrNull ?: extractedBlob?.size?.toLong() ?: 0L
                db.activityDao().put(
                    ActivityEntity(
                        id = id,
                        name = record["name"]?.jsonPrimitive?.contentOrNull,
                        createdAt = record["createdAt"].asEpochMsOrNull(),
                        sizeBytes = size,
                        fitBlob = extractedBlob,
                        payloadJson = raw,
                    ),
                )
            }
            STORE_RIDE_SUMMARIES -> db.rideSummaryDao().put(
                RideSummaryEntity(
                    id = id,
                    day = record["day"]?.jsonPrimitive?.contentOrNull,
                    startMs = record["start"].asEpochMsOrNull(),
                    sport = record["sport"]?.jsonPrimitive?.contentOrNull,
                    payloadJson = raw,
                ),
            )
            STORE_PLAN -> db.planEntryDao().put(
                PlanEntryEntity(
                    id = id,
                    day = record["day"]?.jsonPrimitive?.contentOrNull,
                    updatedAt = record["updatedAt"].asEpochMsOrNull(),
                    deleted = record["deleted"]?.jsonPrimitive?.booleanOrNull ?: false,
                    payloadJson = raw,
                ),
            )
            STORE_EXTERNAL_RIDES -> db.externalRideDao().put(
                ExternalRideEntity(
                    id = id,
                    day = record["day"]?.jsonPrimitive?.contentOrNull,
                    startMs = record["start"].asEpochMsOrNull(),
                    source = record["source"]?.jsonPrimitive?.contentOrNull,
                    payloadJson = raw,
                ),
            )
            STORE_HIDDEN_RIDES -> db.hiddenRideDao().put(
                HiddenRideEntity(
                    id = id,
                    hiddenAt = record["hiddenAt"].asEpochMsOrNull(),
                    payloadJson = raw,
                ),
            )
            STORE_WELLNESS -> db.wellnessDayDao().put(
                WellnessDayEntity(
                    id = id,
                    day = record["day"]?.jsonPrimitive?.contentOrNull,
                    updatedAt = record["updatedAt"].asEpochMsOrNull(),
                    payloadJson = raw,
                ),
            )
            STORE_RIDE_RATINGS -> db.rideRatingDao().put(
                RideRatingEntity(id = id, payloadJson = raw),
            )
            STORE_RIDE_INTERVALS -> db.rideIntervalsDao().put(
                RideIntervalsEntity(id = id, payloadJson = raw),
            )
            STORE_IGNORED_EXTERNAL_IDS -> db.ignoredExternalIdDao().put(
                IgnoredExternalIdEntity(
                    id = id,
                    ignoredAt = record["ignoredAt"].asEpochMsOrNull(),
                    payloadJson = raw,
                ),
            )
            STORE_SHOES -> db.shoeDao().put(ShoeEntity(id = id, payloadJson = raw))
            STORE_BIKES -> db.bikeDao().put(BikeEntity(id = id, payloadJson = raw))
        }
    }

    /** The recording kept beside a cropped activity, or null when it wasn't cropped here. */
    suspend fun getActivityOriginal(id: String): ByteArray? = extractBinaryField(get(STORE_ACTIVITY, id)?.get(FIELD_ORIGINAL))

    private fun JsonElement?.asEpochMsOrNull(): Long? {
        return when (this) {
            is JsonPrimitive -> longOrNull ?: doubleOrNull?.toLong()
            is JsonObject -> if (this["\$t"]?.jsonPrimitive?.contentOrNull == "date") {
                this["ms"]?.jsonPrimitive?.longOrNull ?: this["ms"]?.jsonPrimitive?.doubleOrNull?.toLong()
            } else null
            else -> null
        }
    }

    private fun extractBinaryField(el: JsonElement?): ByteArray? {
        if (el !is JsonObject) return null
        val tag = el["\$t"]?.jsonPrimitive?.contentOrNull ?: return null
        if (tag == "blob" || tag == "u8" || tag == "ab") {
            val b64 = el["b64"]?.jsonPrimitive?.contentOrNull ?: return null
            return runCatching { Base64.decode(b64) }.getOrNull()
        }
        return null
    }

    companion object {
        /** Fields of a cropped activity, named as in the web app: the first recording, and what was kept of it. */
        const val FIELD_ORIGINAL = "original"
        const val FIELD_CROPPED = "cropped"

        const val STORE_SESSION = "session"
        const val STORE_WORKOUTS = "workouts"
        const val STORE_ACTIVITY = "activity"
        const val STORE_RIDE_SUMMARIES = "rideSummaries"
        const val STORE_PLAN = "plan"
        const val STORE_EXTERNAL_RIDES = "externalRides"
        const val STORE_HIDDEN_RIDES = "hiddenRides"
        const val STORE_WELLNESS = "wellness"
        const val STORE_RIDE_RATINGS = "rideRatings"
        const val STORE_RIDE_INTERVALS = "rideIntervals"
        const val STORE_IGNORED_EXTERNAL_IDS = "ignoredExternalIds"
        const val STORE_SHOES = "shoes"
        const val STORE_BIKES = "bikes"

        val DEFAULT_STORES: List<String> = listOf(
            STORE_SESSION,
            STORE_WORKOUTS,
            STORE_ACTIVITY,
            STORE_RIDE_SUMMARIES,
            STORE_PLAN,
            STORE_EXTERNAL_RIDES,
            STORE_HIDDEN_RIDES,
            STORE_WELLNESS,
            STORE_RIDE_RATINGS,
            STORE_RIDE_INTERVALS,
            STORE_IGNORED_EXTERNAL_IDS,
            STORE_SHOES,
            STORE_BIKES,
        )
    }
}

/** `source` of activities that were not recorded here (web: `isRecordedHere`). */
private val DOWNLOADED_SOURCES = setOf("garmin-fit", "imported-fit", "intervals-fit")
