package fit.daft.feature.training.plan

import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.workouts.secondsForDistance
import fit.daft.ui.designsystem.DaftUnits
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One row of the workout editor (web `views/editor.js` `Row`): a steady part, or a ramp from [power]
 * to [ramp]. Powers are a share of FTP, in a run of threshold pace.
 */
internal data class EditorRow(
    val durationSec: Int = 600,
    val power: Double? = 0.0,
    val ramp: Double? = null,
    val slope: Double? = null,
    val cadence: Double? = null,
    /** Metres, in a run's row by distance; [durationSec] is then what they take at the row's pace. */
    val distance: Double? = null,
    /** The interval this row was read from: unchanged, it is written back as it was, cues included. */
    val source: WorkoutInterval? = null,
) {
    fun toInterval(): WorkoutInterval {
        if (source != null && fromInterval(source).singleOrNull() == this) return source
        val end = ramp ?: return WorkoutInterval(duration = durationSec.toDouble(), steps = listOf(step(durationSec.toDouble(), power, distance)))
        val count = max(2, floor(durationSec / 10.0).toInt())
        val from = power ?: 0.0
        return WorkoutInterval(
            duration = durationSec.toDouble(),
            steps = List(count) { i -> step(durationSec.toDouble() / count, twoDecimals(from + (end - from) * i / (count - 1)), distance?.div(count)) },
        )
    }

    private fun step(duration: Double, power: Double?, distance: Double?) =
        WorkoutStep(duration = duration, power = power, slope = slope, cadence = cadence, distance = distance)

    /** The row with the time its distance takes at this threshold pace. */
    fun timed(thresholdPaceSecPerKm: Double?): EditorRow {
        val meters = distance ?: return this
        val share = ramp?.let { ((power ?: 0.0) + it) / 2.0 } ?: power
        return copy(durationSec = secondsForDistance(meters, share, thresholdPaceSecPerKm).toInt())
    }

    companion object {
        private fun twoDecimals(v: Double): Double = (v * 100.0).roundToInt() / 100.0

        /** [iv] as one row; as a row per step when its steps are neither steady nor one even ramp. */
        fun fromInterval(iv: WorkoutInterval): List<EditorRow> {
            val steps = iv.steps
            if (steps.isEmpty()) return listOf(EditorRow((iv.duration ?: 0.0).roundToInt(), iv.power, null, iv.slope, iv.cadence, source = iv))
            val first = steps.first()
            val slope = first.slope ?: iv.slope
            val cadence = first.cadence ?: iv.cadence
            val from = first.powerStart ?: first.power ?: iv.power
            val to = steps.last().powerEnd ?: steps.last().power ?: from
            val seconds = steps.sumOf { it.duration ?: 0.0 }.takeIf { it > 0.0 } ?: iv.duration ?: 0.0
            val meters = steps.sumOf { it.distance ?: 0.0 }.takeIf { it > 0.0 }
            val sameParts = steps.all { (if (meters != null) it.distance == first.distance else it.duration == first.duration) && it.slope == first.slope && it.cadence == first.cadence }
            val even = steps.size == 1 || (from != null && to != null && sameParts && steps.withIndex().all { (i, s) ->
                abs((s.power ?: s.powerStart ?: return@all false) - (from + (to - from) * i / (steps.size - 1))) <= 0.011
            })
            if (even) return listOf(EditorRow(seconds.roundToInt(), from, to.takeIf { it != from }, slope, cadence, meters, iv))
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

        private val LENGTH = Regex("""^(\d+(?:[.,]\d+)?)\s*(m|km|mi)$""", RegexOption.IGNORE_CASE)

        /** Metres from `800 m`, `1.2 km` or `1 mi`; null when it isn't a distance. */
        fun parseDistance(text: String): Double? = LENGTH.matchEntire(text.trim())?.let { m ->
            m.groupValues[1].replace(',', '.').toDouble() * when (m.groupValues[2].lowercase()) {
                "km" -> 1000.0
                "mi" -> DaftUnits.M_PER_MILE
                else -> 1.0
            }
        }?.takeIf { it > 0.0 }

        /** Track distances stay in metres, longer ones are in the rider's unit. */
        fun distanceText(meters: Double, units: DaftUnits): String {
            val m = meters.roundToInt()
            if (m < 1000 && (units == DaftUnits.METRIC || m % 100 == 0)) return "$m m"
            val hundredths = (units.ofMeters(meters) * 100.0).roundToInt()
            val rest = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
            return "${hundredths / 100}${if (rest.isEmpty()) "" else ".$rest"} ${units.distance}"
        }

        /** A share of threshold pace as `4:30`, per km or mile. */
        fun paceText(share: Double?, thresholdPaceSecPerKm: Double?, units: DaftUnits): String {
            if (share == null || share <= 0.0) return "-"
            return durationText(units.ofSecPerKm(1000.0 / ActivityKind.speedForShare(share, thresholdPaceSecPerKm)).roundToInt())
        }

        /** The share of threshold pace of a typed `4:30` (per km or mile). */
        fun parsePace(text: String, thresholdPaceSecPerKm: Double?, units: DaftUnits): Double? {
            val parts = text.trim().split(':', '.').map { it.trim().toIntOrNull() ?: return null }
            if (parts.size != 2 || parts[1] !in 0..59) return null
            val seconds = (parts[0] * 60 + parts[1]).takeIf { it >= 60 } ?: return null
            val threshold = units.ofSecPerKm(1000.0 / ActivityKind.speedForShare(1.0, thresholdPaceSecPerKm))
            return (threshold / seconds * 10_000.0).roundToInt() / 10_000.0
        }

        fun durationText(seconds: Int): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}
