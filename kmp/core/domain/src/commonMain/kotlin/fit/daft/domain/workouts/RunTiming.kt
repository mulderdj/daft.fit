package fit.daft.domain.workouts

import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutStep
import kotlin.math.roundToInt

val Workout.isRun: Boolean get() = ActivityKind.isRunSport(meta.sportType)

/** The share of threshold pace a step asks for over its whole length, or null without one. */
private fun shareOf(step: WorkoutStep): Double? {
    val ends = listOfNotNull(step.powerStart, step.powerEnd)
    return (step.power ?: ends.takeIf { it.size == 2 }?.average())?.takeIf { it > 0.0 && it <= 5.0 }
}

/** What a run step without a pace is taken to be run at. */
const val EASY_RUN_SHARE: Double = 0.75

/** Seconds [meters] take at [share] of threshold pace. */
fun secondsForDistance(meters: Double, share: Double?, thresholdPaceSecPerKm: Double?): Double =
    (meters / ActivityKind.speedForShare(share?.takeIf { it > 0.0 && it <= 5.0 } ?: EASY_RUN_SHARE, thresholdPaceSecPerKm))
        .roundToInt().coerceAtLeast(1).toDouble()

/**
 * A step by distance also has a duration, for the graphs, the load and the time left. It is only an
 * estimate, so it is worked out again for the rider's own threshold pace.
 */
fun Workout.timedFor(thresholdPaceSecPerKm: Double?): Workout {
    if (!isRun || intervals.none { iv -> iv.steps.any { (it.distance ?: 0.0) > 0.0 } }) return this
    val next = intervals.map { iv ->
        if (iv.steps.none { (it.distance ?: 0.0) > 0.0 }) return@map iv
        val steps = iv.steps.map { s ->
            val meters = s.distance?.takeIf { it > 0.0 } ?: return@map s
            s.copy(duration = secondsForDistance(meters, shareOf(s), thresholdPaceSecPerKm))
        }
        iv.copy(duration = steps.sumOf { it.duration ?: 0.0 }, steps = steps)
    }
    return copy(meta = meta.copy(duration = next.sumOf { it.duration ?: 0.0 }), intervals = next)
}

/** About how far the workout goes at this threshold pace, in metres. */
fun Workout.runMeters(thresholdPaceSecPerKm: Double?): Double = intervals.sumOf { iv ->
    iv.steps.sumOf { s ->
        s.distance?.takeIf { it > 0.0 }
            ?: ((s.duration ?: 0.0) * ActivityKind.speedForShare(shareOf(s) ?: EASY_RUN_SHARE, thresholdPaceSecPerKm))
    }
}
