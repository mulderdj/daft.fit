package fit.daft.training.history

import fit.daft.training.fit.FitRecords
import fit.daft.training.model.Bike
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.WellnessDay
import kotlinx.datetime.TimeZone

/**
 * Storage-agnostic contracts and pure helper transforms for Slice 5 (`:core:storage`)
 * and Slice 7 (`:core:sync`). No Room, SQLite, or platform imports live here.
 */
interface TrainingHistoryRepository {
    suspend fun ownSummaries(): List<RideSummary>
    suspend fun externalRides(): List<RideSummary>
    suspend fun ignoredExternalIds(): Set<String>
    suspend fun hiddenRideIds(): Set<String>
    suspend fun planEntries(): List<PlanEntry>
    suspend fun wellnessDays(riderId: String = "default"): List<WellnessDay>
    suspend fun bikes(): List<Bike>
    suspend fun shoes(): List<Shoe>
    suspend fun saveSummary(summary: RideSummary)
    suspend fun saveExternalRide(summary: RideSummary)
    suspend fun ignoreExternalId(id: String)
    suspend fun setRideHidden(id: String, hidden: Boolean)
    suspend fun savePlanEntry(entry: PlanEntry)
    suspend fun upsertWellnessDay(day: WellnessDay)
    suspend fun saveBike(bike: Bike)
    suspend fun saveShoe(shoe: Shoe)
}

object HistoryTransforms {
    fun summaryFromFit(
        bytes: ByteArray,
        id: String,
        name: String? = null,
        workoutId: String? = null,
        fallbackTimestampMs: Long = 0L,
        ftp: Double? = null,
        weight: Double = 75.0,
        lthr: Int? = null,
        runningPace: Int? = null,
        sportOverride: String? = null,
        subSportOverride: String? = null,
        outside: Boolean = false,
        thresholdsOnDay: ThresholdValues? = null,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): RideSummary? {
        val read = try {
            FitRecords.fitToSamples(bytes)
        } catch (_: Exception) {
            return null
        }
        if (read.samples.isEmpty()) return null
        val start = read.start ?: (fallbackTimestampMs - read.samples.size * 1000L)
        val sport = sportOverride ?: read.sport ?: "cycling"
        val subSport = subSportOverride ?: read.subSport
        val effFtp = if (outside) {
            thresholdsOnDay?.ftp?.takeIf { it > 0.0 }
                ?: ftp?.takeIf { it > 0.0 }
                ?: read.ftp?.takeIf { it > 0.0 }
                ?: 200.0
        } else {
            read.ftp?.takeIf { it > 0.0 }
                ?: ftp?.takeIf { it > 0.0 }
                ?: 200.0
        }
        val effLthr = lthr?.takeIf { it > 0 } ?: when {
            sport.lowercase().contains("run") -> thresholdsOnDay?.running?.toInt()
            else -> thresholdsOnDay?.cycling?.toInt()
        }
        val effPace = runningPace?.takeIf { it > 0 } ?: if (sport.lowercase().contains("run")) {
            thresholdsOnDay?.runningPace?.toInt()
        } else {
            null
        }
        return Summary.rideSummary(
            samples = read.samples,
            id = id,
            start = start,
            name = name,
            workoutId = workoutId,
            ftp = effFtp,
            weight = weight,
            distance = read.distance,
            sport = sport,
            subSport = subSport,
            lthr = effLthr,
            runningPace = effPace,
            timeZone = timeZone,
        )
    }

    fun durationOnly(
        id: String,
        timestampMs: Long,
        durationS: Int,
        name: String? = null,
        workoutId: String? = null,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        sport: String = "cycling",
        lthr: Int? = null,
        runningPace: Int? = null,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): RideSummary {
        val dur = durationS.coerceAtLeast(0)
        val start = timestampMs - dur * 1000L
        val s = Summary.rideSummary(
            samples = List(dur) { RideSample(power = 0.0) },
            id = id,
            start = start,
            name = name,
            workoutId = workoutId,
            ftp = ftp,
            weight = weight,
            distance = null,
            sport = sport,
            lthr = lthr,
            runningPace = runningPace,
            timeZone = timeZone,
        )
        return s.copy(unreadable = true)
    }
}

/**
 * Pure port of `todayChecker` in `src/training/today.js`: selects today's planned
 * workout once per day unless riding or hand-picked.
 */
class TodayWorkoutSelector {
    private var selectedDay: String? = null

    fun selectIfDue(
        entries: List<PlanEntry>,
        today: String,
        watchStatus: String,
        handPickedDay: String?,
        select: (SimpleWorkout) -> Unit,
    ): SimpleWorkout? {
        if (selectedDay == today) return null
        val wk = Plan.autoSelectWorkout(entries, today, watchStatus, handPickedDay) ?: return null
        selectedDay = today
        select(wk)
        return wk
    }

    fun reset() {
        selectedDay = null
    }
}
