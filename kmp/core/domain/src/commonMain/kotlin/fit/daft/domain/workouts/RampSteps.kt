package fit.daft.domain.workouts

import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutStep
import kotlin.math.floor
import kotlin.math.max

private const val RAMP_STEP_S = 10.0

/**
 * A ramp given as one step from [WorkoutStep.powerStart] to [WorkoutStep.powerEnd] (as intervals.icu
 * sends it) in steps of about 10 s with a power each, so that the trainer gets a target.
 */
fun Workout.withRampSteps(): Workout {
    fun isRamp(s: WorkoutStep) = s.power == null && s.powerStart != null && s.powerEnd != null && (s.duration ?: 0.0) > 0.0
    if (intervals.none { iv -> iv.steps.any(::isRamp) }) return this
    return copy(intervals = intervals.map { iv -> iv.copy(steps = iv.steps.flatMap { if (isRamp(it)) slices(it) else listOf(it) }) })
}

private fun slices(step: WorkoutStep): List<WorkoutStep> {
    val duration = step.duration!!
    val from = step.powerStart!!
    val to = step.powerEnd!!
    val n = max(2, floor(duration / RAMP_STEP_S).toInt())
    return List(n) { i ->
        step.copy(
            duration = duration / n,
            power = from + (to - from) * i / (n - 1),
            powerStart = null,
            powerEnd = null,
            distance = step.distance?.div(n),
            text = step.text.takeIf { i == 0 },
            messages = if (i == 0) step.messages else emptyList(),
        )
    }
}
