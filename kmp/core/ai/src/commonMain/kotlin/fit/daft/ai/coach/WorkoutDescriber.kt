package fit.daft.ai.coach

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.workouts.secondsForDistance
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Pure-Kotlin port of `src/coach/describe.js`: validates structured AI workout
 * descriptions and turns them into [SimpleWorkout] instances (ramps sliced to 10 s steps).
 */
object WorkoutDescriber {
    const val RAMP_STEP_S: Int = 10
    const val MAX_STEPS: Int = 1000
    private val CONTROL_CHARS = Regex("""[\u0000-\u0008\u000b\u000c\u000e-\u001f]""")

    private fun plain(s: String): String = CONTROL_CHARS.replace(s, "")
    private fun r2(x: Double): Double = jsRoundDecimals(x, 2)

    private fun requireNumber(el: JsonElement?, min: Double, max: Double, name: String, where: String): Double {
        val prim = el as? JsonPrimitive ?: throw CoachError("$where: $name must be a number from $min to $max.")
        if (prim.isString) throw CoachError("$where: $name must be a number from $min to $max.")
        val v = prim.doubleOrNull
        if (v == null || !v.isFinite() || v < min || v > max) {
            throw CoachError("$where: $name must be a number from $min to $max.")
        }
        return v
    }

    /** A run's step: a share of threshold pace, by time or by distance, with the treadmill's incline. */
    private fun buildRunInterval(s: JsonElement, where: String, thresholdPace: Double?): SimpleWorkoutInterval {
        val obj = s as? JsonObject ?: throw CoachError("$where: a step is {duration_s or distance_m, pace_pct} or similar.")
        fun has(key: String) = obj[key] != null && obj[key] !is JsonNull
        if (has("power_pct") || has("power_pct_from") || has("power_pct_to")) throw CoachError("$where: a run's step takes pace_pct (% of threshold pace), not power_pct.")
        if (has("duration_s") == has("distance_m")) throw CoachError("$where: give either duration_s or distance_m.")
        val free = (obj["free_ride"] as? JsonPrimitive)?.booleanOrNull == true
        val ramp = has("pace_pct_from") || has("pace_pct_to")
        if (listOf(free, has("pace_pct"), ramp).count { it } != 1) {
            throw CoachError("$where: give one of pace_pct, pace_pct_from with pace_pct_to, or free_ride.")
        }
        fun share(key: String) = jsRoundDecimals(requireNumber(obj[key], 30.0, 200.0, key, where) / 100.0, 3)
        val from = if (free) 0.0 else share(if (ramp) "pace_pct_from" else "pace_pct")
        val to = if (ramp) share("pace_pct_to") else from
        val meters = if (has("distance_m")) requireNumber(obj["distance_m"], 20.0, 100_000.0, "distance_m", where) else null
        val duration = if (meters != null) {
            secondsForDistance(meters, (from + to) / 2.0, thresholdPace)
        } else {
            jsRoundInt(requireNumber(obj["duration_s"], 1.0, 21600.0, "duration_s", where)).toDouble()
        }
        val incline = if (has("incline_pct")) requireNumber(obj["incline_pct"], -5.0, 25.0, "incline_pct", where) else null
        val cadence = if (has("cadence_rpm")) jsRoundInt(requireNumber(obj["cadence_rpm"], 30.0, 250.0, "cadence_rpm", where)).toDouble() else null
        val n = if (ramp) maxOf(2, (duration / RAMP_STEP_S).toInt()) else 1
        return SimpleWorkoutInterval(
            duration = duration,
            ramp = ramp,
            steps = List(n) { i ->
                SimpleWorkoutStep(
                    duration = duration / n,
                    power = if (n == 1) from else r2(from + (to - from) * i / (n - 1)),
                    cadence = cadence,
                    ramp = ramp,
                    slope = incline,
                    distance = meters?.div(n),
                )
            },
        )
    }

    private fun buildInterval(s: JsonElement, where: String): SimpleWorkoutInterval {
        val obj = s as? JsonObject ?: throw CoachError("$where: a step is {duration_s, power_pct} or similar.")
        val duration = jsRoundInt(requireNumber(obj["duration_s"], 1.0, 21600.0, "duration_s", where)).toDouble()
        val cadence = if (obj.containsKey("cadence_rpm") && obj["cadence_rpm"] != null) {
            jsRoundInt(requireNumber(obj["cadence_rpm"], 30.0, 150.0, "cadence_rpm", where)).toDouble()
        } else {
            null
        }
        val isFree = (obj["free_ride"] as? JsonPrimitive)?.booleanOrNull == true
        val hasPower = obj.containsKey("power_pct")
        val hasRamp = obj.containsKey("power_pct_from") || obj.containsKey("power_pct_to")
        val kinds = listOf(isFree, hasPower, hasRamp).count { it }
        if (kinds != 1) {
            throw CoachError("$where: give one of power_pct, power_pct_from with power_pct_to, or free_ride.")
        }
        if (isFree) {
            return SimpleWorkoutInterval(
                duration = duration,
                steps = listOf(SimpleWorkoutStep(duration = duration, power = 0.0, cadence = cadence)),
                power = 0.0,
                cadence = cadence,
            )
        }
        if (hasPower) {
            val power = r2(requireNumber(obj["power_pct"], 0.0, 300.0, "power_pct", where) / 100.0)
            return SimpleWorkoutInterval(
                duration = duration,
                steps = listOf(SimpleWorkoutStep(duration = duration, power = power, cadence = cadence)),
                power = power,
                cadence = cadence,
            )
        }
        val from = requireNumber(obj["power_pct_from"], 0.0, 300.0, "power_pct_from", where) / 100.0
        val to = requireNumber(obj["power_pct_to"], 0.0, 300.0, "power_pct_to", where) / 100.0
        if (duration < 2.0 * RAMP_STEP_S) {
            throw CoachError("$where: a ramp takes at least ${2 * RAMP_STEP_S} s.")
        }
        val n = maxOf(2, (duration / RAMP_STEP_S).toInt())
        val durInt = duration.toInt()
        val steps = (0 until n).map { i ->
            val stepDur = if (i == n - 1) (durInt - (n - 1) * RAMP_STEP_S).toDouble() else RAMP_STEP_S.toDouble()
            val p = r2(from + (to - from) * i.toDouble() / (n - 1).toDouble())
            SimpleWorkoutStep(duration = stepDur, power = p, cadence = cadence, ramp = true)
        }
        return SimpleWorkoutInterval(
            duration = duration,
            steps = steps,
            powerStart = r2(from),
            powerEnd = r2(to),
            cadence = cadence,
            ramp = true,
        )
    }

    fun buildWorkout(el: JsonElement?, thresholdPace: Double? = null): SimpleWorkout {
        val w = el as? JsonObject ?: throw CoachError("workout must be {name, steps}.")
        val rawName = (w["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
        val name = plain(rawName).replace(Regex("""\s+"""), " ").trim().take(80)
        if (name.isEmpty()) throw CoachError("The workout needs a name.")
        val stepsArr = w["steps"] as? JsonArray
        if (stepsArr == null || stepsArr.isEmpty() || stepsArr.size > 100) {
            throw CoachError("\"$name\" needs 1 to 100 steps.")
        }
        val sport = (w["sport"] as? JsonPrimitive)?.contentOrNull ?: "cycling"
        if (sport != "cycling" && sport != "running") throw CoachError("sport is \"cycling\" or \"running\".")
        val run = sport == "running"
        fun interval(s: JsonElement, where: String) = if (run) buildRunInterval(s, where, thresholdPace) else buildInterval(s, where)
        val intervals = ArrayList<SimpleWorkoutInterval>()
        fun push(iv: SimpleWorkoutInterval) {
            if (intervals.size >= MAX_STEPS) throw CoachError("\"$name\" has more than $MAX_STEPS steps.")
            intervals += iv
        }
        stepsArr.forEachIndexed { i, b ->
            val where = "\"$name\", step ${i + 1}"
            val nested = (b as? JsonObject)?.get("steps") as? JsonArray
            if (nested == null) {
                push(interval(b, where))
                return@forEachIndexed
            }
            val repeatD = requireNumber((b)["repeat"], 2.0, 50.0, "repeat", where)
            val repeat = repeatD.toInt()
            if (repeat.toDouble() != repeatD || nested.isEmpty() || nested.size > 20) {
                throw CoachError("$where: a block repeats 1 to 20 steps a whole number of times.")
            }
            repeat(repeat) {
                for (stepEl in nested) push(interval(stepEl, where))
            }
        }
        val desc = (w["description"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.let { plain(it).trim().take(500) }
            .orEmpty()
        return SimpleWorkout(
            meta = SimpleWorkoutMeta(
                name = name,
                author = "AI",
                category = "AI",
                description = desc,
                sport = if (run) "run" else "cycling",
            ),
            intervals = intervals,
        )
    }

    fun resolveWorkout(spec: JsonObject, library: List<SimpleWorkout>, thresholdPace: Double? = null): SimpleWorkout {
        val hasId = spec.containsKey("workout_id") && spec["workout_id"] != null
        val hasWorkout = spec.containsKey("workout") && spec["workout"] != null
        if (hasId == hasWorkout) {
            throw CoachError("Give either a workout_id from list_workouts, or a workout with steps.")
        }
        if (hasWorkout) return buildWorkout(spec["workout"], thresholdPace)
        val wid = (spec["workout_id"] as? JsonPrimitive)?.contentOrNull
        val found = library.firstOrNull { it.id == wid }
            ?: throw CoachError("No workout with id ${wid.orEmpty().take(80)} in the library; list_workouts gives the ids.")
        return found.copy(id = null)
    }
}
