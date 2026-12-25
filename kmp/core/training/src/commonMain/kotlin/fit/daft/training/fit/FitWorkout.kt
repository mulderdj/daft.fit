package fit.daft.training.fit

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.workouts.secondsForDistance
import fit.daft.fit.FitCodec
import fit.daft.fit.FitValue
import fit.daft.fit.doubleOrNull
import fit.daft.fit.intOrNull
import fit.daft.fit.stringOrNull
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/fit-workout.js`.
 * Supports repeat steps (`repeat_until_steps_cmplt`, cap 50), power zones,
 * `watts + 1000` custom power targets, ramps (10s slicing), and open steps (`OPEN_S = 300`).
 */
object FitWorkout {
    const val OPEN_S: Int = 300
    const val RAMP_SLICE_S: Int = 10
    val ZONES: DoubleArray = doubleArrayOf(0.5, 0.65, 0.83, 0.98, 1.13, 1.35, 1.6)
    const val MAX_REPEATS: Int = 50
    /** The middle of the running pace zones, as a share of threshold pace. */
    private val RUN_ZONES: DoubleArray = doubleArrayOf(0.7, 0.82, 0.91, 0.97, 1.03, 1.1, 1.2)

    private fun Map<String, FitValue>.dbl(key: String): Double? = this.doubleOrNull(key)
    private fun Map<String, FitValue>.str(key: String): String? = this.stringOrNull(key)
    private fun Map<String, FitValue>.int(key: String): Int? = this.intOrNull(key)

    private fun frac(v: Double?, ftp: Double): Double? {
        if (v == null || !v.isFinite() || v < 0.0) return null
        val f = if (v >= 1000.0) (v - 1000.0) / ftp else v / 100.0
        return if (f > 0.0) jsRoundDecimals(f, 3) else null
    }

    private fun targetPowerOf(st: Map<String, FitValue>, ftp: Double): Pair<Double?, Double?> {
        if (st.str("target_type") != "power") return null to null
        val zone = st.int("target_value")
        if (zone != null && zone in 1..ZONES.size) {
            val z = ZONES[zone - 1]
            return z to z
        }
        val lo = frac(st.dbl("custom_target_value_low"), ftp)
        val hi = frac(st.dbl("custom_target_value_high"), ftp)
        return when {
            lo != null && hi != null -> lo to hi
            lo != null -> lo to lo
            hi != null -> hi to hi
            else -> null to null
        }
    }

    /** A run's speed target (m/s times 1000) as a share of threshold pace. */
    private fun targetSpeedOf(st: Map<String, FitValue>, pace: Double?): Pair<Double?, Double?> {
        val zone = st.int("target_value")
        if (zone != null && zone in 1..RUN_ZONES.size) return RUN_ZONES[zone - 1] to RUN_ZONES[zone - 1]
        fun share(key: String): Double? = st.dbl(key)?.takeIf { it > 0.0 }
            ?.let { jsRoundDecimals(it / 1000.0 / ActivityKind.speedForShare(1.0, pace), 3) }?.takeIf { it <= 5.0 }
        val lo = share("custom_target_value_low")
        val hi = share("custom_target_value_high")
        // A pace is a range to stay in, not a ramp.
        val mid = if (lo != null && hi != null) jsRoundDecimals((lo + hi) / 2.0, 3) else lo ?: hi
        return mid to mid
    }

    private fun stepInterval(st: Map<String, FitValue>, ftp: Double, run: Boolean, pace: Double?): SimpleWorkoutInterval {
        val durType = st.str("duration_type")
        val targets = if (run && st.str("target_type") == "speed") targetSpeedOf(st, pace) else targetPowerOf(st, ftp)
        // Metres times 100. A run's step by distance keeps its metres.
        val meters = if (run && durType == "distance") st.dbl("duration_value")?.div(100.0)?.takeIf { it > 0.0 } else null
        val duration = when (durType) {
            "time" -> jsRoundInt((st.dbl("duration_value") ?: 0.0) / 1000.0).let { if (it > 0) it else OPEN_S }
            "distance" -> meters?.let { secondsForDistance(it, targets.first, pace).toInt() } ?: OPEN_S
            "open", "repeat_until_steps_cmplt" -> OPEN_S
            else -> jsRoundInt((st.dbl("duration_value") ?: 0.0) / 1000.0).let { if (it > 0) it else OPEN_S }
        }
        val name = st.str("wkt_step_name")?.trim()?.takeIf { it.isNotEmpty() }
        val (lo, hi) = targets
        if (lo == null || hi == null) {
            return SimpleWorkoutInterval(
                duration = duration.toDouble(),
                steps = listOf(SimpleWorkoutStep(duration = duration.toDouble(), power = null, distance = meters, name = name)),
                name = name,
            )
        }
        if (lo == hi || duration <= RAMP_SLICE_S) {
            val p = jsRoundDecimals((lo + hi) / 2.0, 3)
            return SimpleWorkoutInterval(
                duration = duration.toDouble(),
                steps = listOf(SimpleWorkoutStep(duration = duration.toDouble(), power = p, distance = meters, name = name)),
                name = name,
            )
        }
        val (from, to) = if (st.str("intensity") == "cooldown") hi to lo else lo to hi
        val n = max(1, duration / RAMP_SLICE_S)
        val sliced = (0 until n).map { i ->
            val sliceDur = if (i == n - 1) duration - (n - 1) * RAMP_SLICE_S else RAMP_SLICE_S
            val t = if (n > 1) i.toDouble() / (n - 1).toDouble() else 0.0
            SimpleWorkoutStep(
                duration = sliceDur.toDouble(),
                power = jsRoundDecimals(from + (to - from) * t, 3),
                distance = meters?.let { it * sliceDur / duration },
                ramp = true,
                name = if (i == 0) name else null,
            )
        }
        return SimpleWorkoutInterval(
            duration = duration.toDouble(),
            steps = sliced,
            powerStart = from,
            powerEnd = to,
            ramp = true,
            name = name,
        )
    }

    fun workoutFromFit(bytes: ByteArray, ftp: Double = 200.0, fallbackName: String = "", thresholdPaceSecPerKm: Double? = null): SimpleWorkout? {
        val decoded = try {
            FitCodec.decodeFit(bytes)
        } catch (_: Exception) {
            return null
        }
        val workoutMeta = decoded.firstOrNull { it.name == "workout" }?.fields
        val steps = decoded
            .filter { it.name == "workout_step" }
            .map { it.fields }
            .sortedBy { it.int("message_index") ?: 0 }
        if (steps.isEmpty()) return null

        val watts = if (ftp.isFinite() && ftp > 0.0) ftp else 200.0
        val sport = workoutMeta?.str("sport")?.trim()?.takeIf { it.isNotEmpty() }
        val run = ActivityKind.isRunSport(sport)
        val out = ArrayList<Pair<Int, SimpleWorkoutInterval>>()
        for (st in steps) {
            val durType = st.str("duration_type")
            val idx = st.int("message_index") ?: out.size
            if (durType == "repeat_until_steps_cmplt") {
                val targetIdx = st.int("duration_value") ?: continue
                val times = min(st.int("target_value") ?: 1, MAX_REPEATS)
                val block = out.filter { it.first >= targetIdx }.map { it.second }
                if (block.isNotEmpty() && times > 1) {
                    repeat(times - 1) {
                        for (iv in block) out.add(idx to iv)
                    }
                }
                continue
            }
            out.add(idx to stepInterval(st, watts, run, thresholdPaceSecPerKm))
        }
        if (out.isEmpty()) return null

        val name = workoutMeta?.str("wkt_name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackName.trim().takeIf { it.isNotEmpty() }
            ?: "Workout"
        val description = workoutMeta?.str("wkt_description")?.trim().orEmpty()

        return SimpleWorkout(
            meta = SimpleWorkoutMeta(
                name = name,
                description = description,
                sport = sport,
            ),
            intervals = out.map { it.second },
            fromFile = true,
        )
    }
}
