package fit.daft.training.analysis

import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout

/**
 * Pure-Kotlin port of `src/analysis/ride-workout.js`.
 */
object RideWorkout {
    fun rideWorkout(
        summary: RideSummary?,
        entries: List<PlanEntry> = emptyList(),
        library: List<SimpleWorkout> = emptyList(),
    ): SimpleWorkout? {
        if (summary == null) return null
        val ids = buildSet {
            add(summary.id)
            addAll(summary.mergedIds)
        }
        val planned = entries.firstOrNull { !it.deleted && it.workout != null && it.rideId != null && ids.contains(it.rideId) }
        if (planned?.workout != null) return planned.workout
        if (summary.workoutId != null) {
            return library.firstOrNull { it.id == summary.workoutId }
        }
        return null
    }
}
