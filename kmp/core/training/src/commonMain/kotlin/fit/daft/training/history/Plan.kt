package fit.daft.training.history

import fit.daft.domain.model.ActivityKind
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutStep
import kotlin.math.abs

/**
 * Pure-Kotlin port of `src/training/plan.js`.
 */
object Plan {
    const val SLOPE_ONLY_POWER: Double = 0.65
    private const val WATTS_FROM: Double = 10.0

    fun workoutSteps(workout: SimpleWorkout?): List<SimpleWorkoutStep> {
        if (workout == null) return emptyList()
        val out = ArrayList<SimpleWorkoutStep>()
        for (iv in workout.intervals) {
            if (iv.steps.isNotEmpty()) {
                val fallbackDur = if (iv.duration != null && iv.duration.isFinite() && iv.duration > 0.0) {
                    iv.duration / iv.steps.size
                } else {
                    0.0
                }
                for (s in iv.steps) {
                    val duration = if (s.duration.isFinite() && s.duration > 0.0) s.duration else fallbackDur
                    val power = when {
                        s.power != null && s.power.isFinite() -> s.power
                        iv.power != null && iv.power.isFinite() -> iv.power
                        else -> null
                    }
                    if (duration > 0.0) {
                        out.add(
                            SimpleWorkoutStep(
                                duration = duration,
                                power = power,
                                powerStart = s.powerStart,
                                powerEnd = s.powerEnd,
                                cadence = s.cadence,
                                ramp = s.ramp,
                                name = s.name,
                                slope = s.slope,
                                distance = s.distance,
                            ),
                        )
                    }
                }
            } else if (iv.duration != null && iv.duration.isFinite() && iv.duration > 0.0) {
                out.add(
                    SimpleWorkoutStep(
                        duration = iv.duration,
                        power = iv.power,
                        powerStart = iv.powerStart,
                        powerEnd = iv.powerEnd,
                        cadence = iv.cadence,
                        ramp = iv.ramp,
                        name = iv.name,
                    ),
                )
            }
        }
        return out
    }

    /**
     * TSS = Σ duration × IF² / 3600 × 100.
     * Matches `src/training/plan.js` verbatim (returns unrounded Double; 0.0 for empty workouts).
     */
    fun plannedTss(workout: SimpleWorkout?, ftp: Double = 250.0): Double? {
        val steps = workoutSteps(workout)
        if (steps.isEmpty()) return 0.0
        var tss = 0.0
        for (s in steps) {
            var p = if (s.power != null && s.power.isFinite()) s.power else SLOPE_ONLY_POWER
            if (p >= WATTS_FROM) p = if (ftp > 0.0) p / ftp else 0.0
            tss += s.duration * p * p / 36.0
        }
        return tss
    }

    fun planStatus(entry: PlanEntry?, today: String): String {
        if (entry == null || entry.deleted) return "deleted"
        if (!entry.rideId.isNullOrEmpty()) return "done"
        return if (entry.day < today) "missed" else "planned"
    }

    /** A run doesn't do a planned ride, nor a ride a planned run. Without a sport on the workout, anything may. */
    private fun sameSport(entry: PlanEntry, summary: RideSummary): Boolean {
        val sport = entry.workout?.meta?.sport?.takeIf { it.isNotBlank() } ?: return true
        return ActivityKind.isRunSport(sport) == summary.sport.contains("run", ignoreCase = true)
    }

    fun matchRide(summary: RideSummary, entries: List<PlanEntry>): PlanEntry? {
        if (summary.hidden) return null
        val open = entries.filter { !it.deleted && !Season.isGoalEvent(it) && it.rideId.isNullOrEmpty() && it.day == summary.day && sameSport(it, summary) }
        if (open.isEmpty()) return null
        if (summary.workoutId != null) {
            val byId = open.firstOrNull { it.workout?.id == summary.workoutId }
            if (byId != null) return byId
        }
        val dur = summary.duration
        if (dur > 0.0) {
            val withDur = open.filter { it.workout != null }
            if (withDur.isNotEmpty()) {
                return withDur.minByOrNull { abs(workoutSteps(it.workout).sumOf { s -> s.duration } - dur) }
            }
        }
        return open.firstOrNull()
    }

    fun autoSelectWorkout(
        entries: List<PlanEntry>,
        today: String,
        watchStatus: String,
        handPickedDay: String?,
    ): SimpleWorkout? {
        if (watchStatus == "started" || watchStatus == "paused") return null
        if (handPickedDay == today) return null
        return entries.firstOrNull {
            !it.deleted && !Season.isGoalEvent(it) && it.day == today && it.rideId.isNullOrEmpty() && it.workout != null
        }?.workout
    }
}
