package fit.daft.connectors

import fit.daft.domain.date.LocalDates
import fit.daft.domain.history.ServiceIds
import fit.daft.storage.db.DaftStore
import fit.daft.training.fit.FileSummary
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.Merge
import fit.daft.training.model.RideSummary
import fit.daft.training.model.StoredRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** What a round of file downloads did; [problem] is the first reason a file didn't come. */
data class FilesResult(val stored: Int = 0, val missing: Int = 0, val problem: String? = null)

/**
 * The original .fit files of activities from Garmin and intervals.icu (`src/connectors/garmin-files.js`
 * and `downloadMissingFits`): which activities still miss theirs, keeping a downloaded one, and
 * reading files that are here again when the maths or the rider's thresholds change.
 */
class ActivityFiles(private val store: DaftStore) {
    private val json = Json { encodeDefaults = false }

    /** One file asked of a service: the bytes, or why not and whether the service simply has none. */
    class Download(val bytes: ByteArray?, val problem: String? = null, val none: Boolean = false, val stop: Boolean = false)

    suspend fun row(id: String): RideSummary? = store.get(DaftStore.STORE_EXTERNAL_RIDES, id)?.let(StoredRows::ride)

    suspend fun save(row: RideSummary, storeName: String = DaftStore.STORE_EXTERNAL_RIDES) {
        store.put(storeName, json.encodeToJsonElement(RideSummary.serializer(), row).jsonObject)
    }

    private suspend fun blob(id: String): ByteArray? = store.getActivityFitBlob(id)?.takeIf { it.isNotEmpty() }

    suspend fun ignoredIds(): Set<String> = store.read(DaftStore.STORE_IGNORED_EXTERNAL_IDS)
        .mapNotNull { (it["id"] as? JsonPrimitive)?.contentOrNull }
        .toSet()

    /** Keeps a file and links it to its activity; the problem when it can't be read. */
    suspend fun keep(row: RideSummary, bytes: ByteArray, profileOn: (String) -> FileSummary.Profile): String? {
        val ride = runCatching { FitRecords.readRide(bytes) }
            .getOrElse { e -> return "could not read the .fit (${e.message})" }
        if (ride.samples.isEmpty()) return "the .fit has no data points"
        val next = FileSummary.read(row, ride, profileOn)
        store.put(
            DaftStore.STORE_ACTIVITY,
            buildJsonObject {
                put("id", next.id)
                put("start", next.start)
                put("day", next.day)
                put("source", next.source)
            },
            fitBlob = bytes,
        )
        save(next)
        return null
    }

    /**
     * A service's activities without their file here, newest first. Not those the rider deleted, those
     * the service has no file for, those also recorded or imported here with their own file, and
     * intervals.icu's copies of activities whose file is here from the brand itself.
     */
    suspend fun missing(source: String): List<RideSummary> {
        val ignored = ignoredIds()
        val external = store.read(DaftStore.STORE_EXTERNAL_RIDES).mapNotNull(StoredRows::ride)
        val rows = external.filter { it.source == source && it.hasFit != true && it.fitStatus != "none" && it.id !in ignored }
        if (rows.isEmpty()) return emptyList()
        val own = store.read(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull(StoredRows::ride)
        val withFile = external.filter { it.source == "fit" || (source == "intervals" && ServiceIds.isDownloaded(it.id) && it.source != source && it.hasFit == true) }
        return rows.sortedByDescending { it.start }.filter { row ->
            withFile.none { Merge.sameRide(it, row) } && own.none { Merge.sameRide(it, row) && blob(it.id) != null }
        }
    }

    /**
     * Gets the .fit of every activity of [source] that misses it, newest first, [FILE_PAUSE_MS] apart and at
     * most [max]. It stops after [FILE_FAILURES] failures in a row; an activity the service has no file
     * for is marked, so it isn't asked for again by itself. [onBatch] after every few, for the screens.
     */
    suspend fun downloadMissing(
        source: String,
        max: Int,
        profileOn: (String) -> FileSummary.Profile,
        sleep: suspend (Long) -> Unit = { delay(it) },
        onBatch: suspend () -> Unit = {},
        download: suspend (RideSummary) -> Download,
    ): FilesResult {
        if (max <= 0) return FilesResult()
        var stored = 0
        var missing = 0
        var failures = 0
        var problem: String? = null
        var asked = 0
        for (listed in missing(source)) {
            // the rider may have opened or deleted it meanwhile
            val row = row(listed.id)?.takeIf { it.hasFit != true } ?: continue
            val here = blob(row.id)
            if (here != null) {
                if (keep(row, here, profileOn) == null) stored += 1
                continue
            }
            if (asked >= max) break
            if (asked > 0) sleep(FILE_PAUSE_MS)
            asked += 1
            val got = try {
                download(row)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Download(null, e.message ?: "no connection")
            }
            val why = if (got.bytes == null) got.problem else keep(row, got.bytes, profileOn)
            if (got.bytes != null && why == null) {
                stored += 1
                failures = 0
                if (stored % NOTIFY_EVERY == 0) onBatch()
                continue
            }
            missing += 1
            problem = problem ?: why
            if (got.stop) break
            if (got.bytes != null || got.none) {
                save(row.copy(fitStatus = "none"))
                failures = 0
            } else if (++failures >= FILE_FAILURES) {
                break
            }
        }
        if (stored % NOTIFY_EVERY != 0) onBatch()
        return FilesResult(stored, missing, problem)
    }

    /**
     * Reads again, from the file already here, every activity read with older maths or another FTP than
     * the rider's of its day, also runs and imported files without their run figures. Local only,
     * newest first, with a pause between them so the app stays responsive. Returns how many changed.
     */
    suspend fun recalc(
        profileOn: (String) -> FileSummary.Profile,
        pauseMs: Long = 20L,
        onBatch: suspend () -> Unit = {},
    ): Int {
        val rows = listOf(DaftStore.STORE_EXTERNAL_RIDES, DaftStore.STORE_RIDE_SUMMARIES).flatMap { name ->
            store.read(name).mapNotNull(StoredRows::ride)
                .filter { (it.hasFit == true || it.source.isNullOrEmpty() || it.source == "fit") && FileSummary.isStale(it, profileOn) }
                .map { name to it.id }
        }
        var n = 0
        for ((name, id) in rows) {
            val bytes = blob(id) ?: continue
            val row = store.get(name, id)?.let(StoredRows::ride) ?: continue
            try {
                save(FileSummary.read(row, bytes, profileOn), name)
                n += 1
                if (n % NOTIFY_EVERY == 0) onBatch()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // a file that can't be read stays as it was
            }
            if (pauseMs > 0) delay(pauseMs)
        }
        if (n % NOTIFY_EVERY != 0) onBatch()
        return n
    }

    companion object {
        /** Between two .fit downloads, and how many failures in a row stop them for this sync. */
        const val FILE_PAUSE_MS: Long = 250L
        const val FILE_FAILURES: Int = 3
        private const val NOTIFY_EVERY = 25
    }
}

/** From which day a sync asks for activities and for health data. */
data class SyncFrom(val activities: String, val health: String)

private const val FIRST_ACTIVITY_DAYS = 365
private const val ACTIVITY_OVERLAP_DAYS = 7
private const val FIRST_HEALTH_DAYS = 90
private const val HEALTH_OVERLAP_DAYS = 3

internal suspend fun syncFrom(store: DaftStore, source: String, today: String, backfilled: Boolean): SyncFrom {
    if (!backfilled) return SyncFrom(LocalDates.addDays(today, -FIRST_ACTIVITY_DAYS), LocalDates.addDays(today, -FIRST_HEALTH_DAYS))
    val newestRide = store.read(DaftStore.STORE_EXTERNAL_RIDES).mapNotNull(StoredRows::ride)
        .filter { it.source == source }.maxOfOrNull { it.day }
    // the newest night the service gave: a watch that hasn't synced for a week is asked about that week again
    val newestNight = store.read(DaftStore.STORE_WELLNESS).mapNotNull(StoredRows::wellness)
        .filter { it.source == source || it.fieldSources.containsValue(source) }.maxOfOrNull { it.day }
    return SyncFrom(
        activities = newestRide?.let { LocalDates.addDays(minOf(it, today), -ACTIVITY_OVERLAP_DAYS) } ?: LocalDates.addDays(today, -FIRST_ACTIVITY_DAYS),
        health = newestNight?.let { LocalDates.addDays(minOf(it, today), -HEALTH_OVERLAP_DAYS) } ?: LocalDates.addDays(today, -FIRST_HEALTH_DAYS),
    )
}
