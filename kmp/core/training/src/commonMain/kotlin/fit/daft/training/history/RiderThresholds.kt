package fit.daft.training.history

import fit.daft.training.fit.FileSummary
import fit.daft.training.model.RideSummary
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.WellnessDay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The rider's thresholds now and on any day, from the settings, Garmin's threshold heart rates and
 * [ThresholdHistory]: what rides are read with and what heart-rate and pace load are worked out from.
 */
class RiderThresholds(
    private val kv: KeyValueStore,
    private val today: () -> String,
) {
    val history: ThresholdHistory = ThresholdHistory(store = kv, todayProvider = today)

    private fun number(key: String): Double? = kv.getString(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

    /** The rider's own values first, else Garmin's. */
    fun current(ftp: Double): ThresholdValues {
        val garmin = kv.getString(GARMIN_LTHR_KEY)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        fun garminLthr(sport: String) = (garmin?.get(sport) as? JsonPrimitive)?.doubleOrNull
        val own = number(LTHR_KEY)
        return ThresholdValues(
            ftp = ftp,
            cycling = own ?: garminLthr("cycling"),
            running = own ?: garminLthr("running"),
            runningPace = number(RUNNING_PACE_KEY),
        )
    }

    /**
     * Seeds the history once from the rides recorded here (never from what a watch or a service had),
     * then records what the rider changed since.
     */
    fun update(ownRides: List<RideSummary>, ftp: Double) {
        if (kv.getString(SEED_KEY) != SEED_VERSION) {
            // the first seed also took FTPs from Garmin, intervals.icu and imported files
            if (history.seeded()) kv.putString(HISTORY_KEY, "{}")
            kv.putString(SEED_KEY, SEED_VERSION)
        }
        val now = current(ftp)
        if (!history.seeded()) history.seed(ownRides.filterNot { FileSummary.isFromFile(it) }, now) else history.record(now)
    }

    /** The thresholds on a day, for many days at once: the history is read one time. */
    fun byDay(ftp: Double): (String) -> ThresholdValues {
        val entries = history.list()
        val now = current(ftp)
        return { day -> LoadSources.mergeThresholds(ThresholdHistory.valuesOn(entries, day), now) }
    }

    companion object {
        const val HISTORY_KEY: String = "training:thresholdHistory"
        const val LTHR_KEY: String = "daft.rider.lthr"
        const val GARMIN_LTHR_KEY: String = "daft.rider.garminLthr"
        const val RUNNING_PACE_KEY: String = "daft.rider.runningPace"
        private const val SEED_KEY = "training:thresholdSeed"
        private const val SEED_VERSION = "2"
    }
}

/** What the Progress charts count, as Capacitor's `history.summaries()`. */
object CountedRides {
    /**
     * Each ride with its effective load in [RideSummary.tss] (power, a service's, pace, heart rate,
     * rating or an estimate), where it came from and the original, and the rider's rating of it.
     */
    fun withLoad(
        merged: List<RideSummary>,
        ratings: Map<String, Int>,
        thresholdsOn: (String) -> ThresholdValues,
        wellnessByDay: Map<String, WellnessDay>,
    ): List<RideSummary> = merged.map { s ->
        val rating = ratings[s.id] ?: s.mergedIds.firstNotNullOfOrNull { ratings[it] } ?: s.rating ?: s.rpe
        val load = LoadSources.effectiveLoad(s, rating, thresholdsOn(s.day), LoadSources.restingHrOn(s.day, wellnessByDay))
        s.copy(rawTss = s.tss, tss = load.tss, loadSource = load.loadSource, rating = rating)
    }
}
