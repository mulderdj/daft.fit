package fit.daft.feature.training.plan

import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutStep
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One row of the workout editor (web `views/editor.js` `Row`): a steady part, or a ramp from [power]
 * to [ramp]. Powers are a share of FTP.
 */
internal data class EditorRow(
    val durationSec: Int = 600,
    val power: Double? = 0.0,
    val ramp: Double? = null,
    val slope: Double? = null,
    val cadence: Double? = null,
    /** The interval this row was read from: unchanged, it is written back as it was, cues included. */
    val source: WorkoutInterval? = null,
) {
    fun toInterval(): WorkoutInterval {
        if (source != null && fromInterval(source).singleOrNull() == this) return source
        val end = ramp ?: return WorkoutInterval(duration = durationSec.toDouble(), steps = listOf(step(durationSec.toDouble(), power)))
        val count = max(2, floor(durationSec / 10.0).toInt())
        val from = power ?: 0.0
        return WorkoutInterval(
            duration = durationSec.toDouble(),
            steps = List(count) { i -> step(durationSec.toDouble() / count, twoDecimals(from + (end - from) * i / (count - 1))) },
        )
    }

    private fun step(duration: Double, power: Double?) = WorkoutStep(duration = duration, power = power, slope = slope, cadence = cadence)

    companion object {
        private fun twoDecimals(v: Double): Double = (v * 100.0).roundToInt() / 100.0

        /** [iv] as one row; as a row per step when its steps are neither steady nor one even ramp. */
        fun fromInterval(iv: WorkoutInterval): List<EditorRow> {
            val steps = iv.steps
            if (steps.isEmpty()) return listOf(EditorRow((iv.duration ?: 0.0).roundToInt(), iv.power, null, iv.slope, iv.cadence, iv))
            val first = steps.first()
            val slope = first.slope ?: iv.slope
            val cadence = first.cadence ?: iv.cadence
            val from = first.powerStart ?: first.power ?: iv.power
            val to = steps.last().powerEnd ?: steps.last().power ?: from
            val seconds = steps.sumOf { it.duration ?: 0.0 }.takeIf { it > 0.0 } ?: iv.duration ?: 0.0
            val sameParts = steps.all { it.duration == first.duration && it.slope == first.slope && it.cadence == first.cadence }
            val even = steps.size == 1 || (from != null && to != null && sameParts && steps.withIndex().all { (i, s) ->
                abs((s.power ?: s.powerStart ?: return@all false) - (from + (to - from) * i / (steps.size - 1))) <= 0.011
            })
            if (even) return listOf(EditorRow(seconds.roundToInt(), from, to.takeIf { it != from }, slope, cadence, iv))
            return steps.flatMap { fromInterval(WorkoutInterval(duration = it.duration, steps = listOf(it))) }
        }

        fun fromWorkout(workout: Workout): List<EditorRow> = workout.intervals.flatMap(::fromInterval)

        /** `mm:ss` or `h:mm:ss`; a bare number is minutes, as in the web editor. */
        fun parseDuration(text: String): Int? {
            val parts = text.trim().split(':').map { it.trim().toIntOrNull() ?: return null }
            if (parts.any { it < 0 }) return null
            return when (parts.size) {
                1 -> parts[0] * 60
                2 -> parts[0] * 60 + parts[1]
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                else -> null
            }
        }

        fun durationText(seconds: Int): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}
