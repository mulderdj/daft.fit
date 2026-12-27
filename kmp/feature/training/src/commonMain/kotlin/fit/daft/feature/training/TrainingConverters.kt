package fit.daft.feature.training

import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.ui.charts.WorkoutProfileBlock
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared workout model converters and formatting helpers for `:feature:training`.
 * Strictly zero emojis and deterministic formatting across Android + Desktop JVM.
 */
object TrainingConverters {

    fun toSimpleWorkout(workout: Workout): SimpleWorkout = SimpleWorkout(
        id = workout.id,
        meta = SimpleWorkoutMeta(
            name = workout.meta.name.ifBlank { "Workout" },
            author = workout.meta.author.takeIf { it.isNotBlank() },
            category = workout.meta.category.takeIf { it.isNotBlank() },
            description = workout.meta.description,
            sport = workout.meta.sportType.takeIf { it.isNotBlank() },
            test = workout.meta.test,
        ),
        intervals = workout.intervals.map { iv ->
            SimpleWorkoutInterval(
                duration = iv.duration,
                power = iv.power,
                cadence = iv.cadence,
                ramp = iv.ramp,
                name = iv.name,
                steps = iv.steps.map { step ->
                    SimpleWorkoutStep(
                        duration = step.duration ?: 0.0,
                        power = step.power,
                        powerStart = step.powerStart,
                        powerEnd = step.powerEnd,
                        cadence = step.cadence,
                        ramp = step.ramp,
                        name = step.name,
                        text = step.text,
                        slope = step.slope,
                        distance = step.distance,
                        messages = step.messages,
                    )
                },
            )
        },
        fromFile = false,
    )

    fun fromSimpleWorkout(simple: SimpleWorkout): Workout = Workout(
        id = simple.id,
        meta = WorkoutMeta(
            name = simple.meta.name.ifBlank { "Workout" },
            author = simple.meta.author.orEmpty(),
            category = simple.meta.category.orEmpty(),
            description = simple.meta.description,
            sportType = simple.meta.sport ?: "bike",
            test = simple.meta.test,
        ),
        intervals = simple.intervals.map { iv ->
            WorkoutInterval(
                duration = iv.duration,
                power = iv.power,
                cadence = iv.cadence,
                ramp = iv.ramp,
                name = iv.name,
                steps = iv.steps.map { s ->
                    WorkoutStep(
                        duration = s.duration,
                        power = s.power,
                        powerStart = s.powerStart,
                        powerEnd = s.powerEnd,
                        cadence = s.cadence,
                        ramp = s.ramp,
                        name = s.name,
                        text = s.text,
                        slope = s.slope,
                        distance = s.distance,
                        messages = s.messages,
                    )
                },
            )
        },
    )

    fun workoutDurationSec(workout: Workout): Int {
        val raw = workout.intervals.sumOf { iv ->
            val stepSum = iv.steps.sumOf { it.duration ?: 0.0 }
            if (stepSum > 0.0) stepSum else (iv.duration ?: 0.0)
        }
        return raw.roundToInt().coerceAtLeast(0)
    }

    fun buildProfileBlocks(workout: Workout, ftp: Double = 250.0): List<WorkoutProfileBlock> {
        val safeFtp = if (ftp.isFinite() && ftp > 0.0) ftp else 250.0
        val out = ArrayList<WorkoutProfileBlock>()
        for (iv in workout.intervals) {
            if (iv.steps.isNotEmpty()) {
                for (step in iv.steps) {
                    val dur = (step.duration ?: 0.0).roundToInt()
                    if (dur <= 0) continue
                    fun norm(raw: Double): Double = if (raw >= 10.0) min(2.5, raw / safeFtp) else raw
                    val p0 = norm(step.powerStart ?: step.power ?: 0.5)
                    val p1 = norm(step.powerEnd ?: step.power ?: p0)
                    out.add(WorkoutProfileBlock(durationSeconds = dur, startPowerPct = p0, endPowerPct = p1))
                }
            } else {
                val dur = (iv.duration ?: 0.0).roundToInt()
                if (dur <= 0) continue
                fun norm(raw: Double): Double = if (raw >= 10.0) min(2.5, raw / safeFtp) else raw
                val p = norm(iv.power ?: 0.5)
                out.add(WorkoutProfileBlock(durationSeconds = dur, startPowerPct = p, endPowerPct = p))
            }
        }
        return out
    }

    fun formatDuration(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) {
            "${h}h ${m.toString().padStart(2, '0')}m"
        } else if (m > 0) {
            "${m}m ${sec.toString().padStart(2, '0')}s"
        } else {
            "${sec}s"
        }
    }

    fun formatPace(secPerKm: Int?): String {
        if (secPerKm == null || secPerKm <= 0) return "--"
        val m = secPerKm / 60
        val s = secPerKm % 60
        return "$m:${s.toString().padStart(2, '0')} /km"
    }

    fun formatOneDec(v: Double): String {
        val scaled = (v * 10.0).roundToInt()
        val sign = if (scaled < 0) "-" else ""
        val a = abs(scaled)
        return "$sign${a / 10}.${a % 10}"
    }

    fun formatTwoDec(v: Double): String {
        val scaled = (v * 100.0).roundToInt()
        val sign = if (scaled < 0) "-" else ""
        val a = abs(scaled)
        return "$sign${a / 100}.${(a % 100).toString().padStart(2, '0')}"
    }
}
