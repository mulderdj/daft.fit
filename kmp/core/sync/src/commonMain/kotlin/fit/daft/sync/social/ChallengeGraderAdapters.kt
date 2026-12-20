package fit.daft.sync.social

import fit.daft.domain.math.jsRound
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.grading.ChallengeGrader
import fit.daft.protocol.grading.GradeAssetsV2
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradePause
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.protocol.grading.GradeSummaryHint
import fit.daft.protocol.grading.GradeTotalsEntry
import fit.daft.protocol.grading.Graded
import fit.daft.protocol.grading.GradedV2
import fit.daft.protocol.grading.PlannedWorkout
import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.history.LoadSources
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.ThresholdValues
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Wires `:core:training` analyzers directly into `:core:protocol`'s
 * [ChallengeGrader] callbacks (`Intervals.intervalsFromSteps`,
 * `RideAnalysis.plannedVsActual`, `RunAnalysis.analyseRun` GAP series,
 * and `LoadSources.effectiveLoad`).
 *
 * Parity reference: `src/daft-backend/challenge-grader.js`.
 */
object ChallengeGraderAdapters {
    fun toRideSamples(samples: List<GradeSample>): List<RideSample> =
        samples.map { s ->
            RideSample(
                power = s.power,
                heartRate = s.heartRate,
                cadence = s.cadence,
                speed = s.speed,
                distance = s.distance,
                altitude = s.altitude,
                lat = s.lat,
                lon = s.lon,
            )
        }

    fun toPauseRanges(pauses: List<GradePause>): List<PauseRange> =
        pauses.map { p -> PauseRange(start = p.start.toInt(), end = p.end.toInt()) }

    fun toSimpleWorkout(workout: PlannedWorkout): SimpleWorkout =
        SimpleWorkout(
            meta = SimpleWorkoutMeta(name = workout.name, description = workout.description),
            intervals = workout.intervals.map { iv ->
                SimpleWorkoutInterval(
                    duration = iv.duration.toDouble(),
                    steps = iv.powerSteps.map { (dur, watts) ->
                        SimpleWorkoutStep(duration = dur.toDouble(), power = watts.toDouble())
                    },
                )
            },
        )

    /**
     * Cycling workout compliance & completion scores (`Pair(compliancePct, completedPct)`)
     * using [Intervals.intervalsFromSteps] + [RideAnalysis.plannedVsActual].
     */
    fun workoutScoreProvider(
        ride: GradeRideInput,
        workout: PlannedWorkout,
        ftp: Double,
    ): Pair<Int?, Int?> {
        if (workout.intervals.isEmpty()) return null to null
        val samples = toRideSamples(ride.samples)
        val pauses = toPauseRanges(ride.pauses)
        val intervals = Intervals.intervalsFromSteps(
            workout = toSimpleWorkout(workout),
            samples = samples,
            ftp = ftp,
            pauses = pauses,
            laps = emptyList(),
        )
        val reps = RideAnalysis.plannedVsActual(intervals, samples)
        val planned = reps.sumOf { (it.plannedDuration ?: 0).toDouble() }
        if (planned <= 0.0) return null to null

        val onTarget = reps.filter { rep ->
            val actual = rep.actual
            if (rep.status != "done" || actual == null || rep.planned <= 0.0) return@filter false
            val diffPct = ((actual.toDouble() - rep.planned) / rep.planned) * 100.0
            abs(diffPct) <= ChallengeGrader.ON_TARGET_PCT.toDouble()
        }.sumOf { rep ->
            min(rep.actualDuration ?: 0, rep.plannedDuration ?: 0).toDouble()
        }

        val ridden = reps.sumOf { rep ->
            min(max(0, rep.actualDuration ?: 0), rep.plannedDuration ?: 0).toDouble()
        }

        val compliance = jsRound((onTarget / planned) * 100.0).toInt()
        val completed = jsRound((ridden / planned) * 100.0).toInt()
        return compliance to completed
    }

    /** Grade-adjusted pace (GAP) series in m/s from [RunAnalysis.analyseRun]. */
    fun gapProvider(ride: GradeRideInput): List<Double?> {
        val samples = toRideSamples(ride.samples)
        val pauses = toPauseRanges(ride.pauses)
        return RunAnalysis.analyseRun(samples, pauses).series.gap
    }

    /**
     * Running pace workout compliance & completion scores (`Pair(compliancePct, completedPct)`)
     * laid over the run from its first finite GAP sample (pauses excluded).
     */
    fun paceScoreProvider(
        ride: GradeRideInput,
        steps: List<WorkoutStepV2>,
        thresholdSpeed: Double?,
    ): Pair<Int?, Int?> {
        if (steps.isEmpty()) return null to null
        val gap = gapProvider(ride)
        if (gap.isEmpty()) return null to null

        val activeIndices = ride.samples.indices.filter { i ->
            val t = ride.samples[i].t ?: i.toDouble()
            ride.pauses.none { p -> t >= p.start && t < p.end }
        }
        val firstFinite = activeIndices.indexOfFirst { idx ->
            val v = gap.getOrNull(idx)
            v != null && v.isFinite()
        }
        if (firstFinite < 0) return null to null
        val timeline = activeIndices.subList(firstFinite, activeIndices.size)

        fun speedOf(value: Double, unit: String?): Double =
            when (unit) {
                "spk" -> if (value > 0.0) 1000.0 / value else Double.NaN
                else -> if (thresholdSpeed != null && thresholdSpeed > 0.0) (value / 100.0) * thresholdSpeed else Double.NaN
            }

        val targets = steps.map { st ->
            (speedOf(st.from, st.unit) + speedOf(st.to ?: st.from, st.unit)) / 2.0
        }
        if (targets.any { !it.isFinite() || it <= 0.0 }) return null to null

        val easiest = targets.min()
        val allEqual = targets.all { abs(it - easiest) < 1e-9 }
        val counts = targets.map { it > easiest * 1.0001 || allEqual }

        var pos = 0
        var planned = 0.0
        var ridden = 0.0
        var on = 0.0

        steps.forEachIndexed { k, st ->
            val end = (pos + st.d).coerceAtMost(timeline.size)
            val window = if (pos < end) timeline.subList(pos, end) else emptyList()
            pos += st.d
            if (!counts[k]) return@forEachIndexed

            val vals = window.mapNotNull { idx -> gap.getOrNull(idx)?.takeIf { it.isFinite() } }
            val done = min(st.d, vals.size)
            planned += st.d.toDouble()
            ridden += done.toDouble()
            if (vals.isNotEmpty() && done >= st.d * 0.5) {
                val mean = vals.sum() / vals.size
                val diffPct = abs(mean / targets[k] - 1.0) * 100.0
                if (diffPct <= ChallengeGrader.ON_TARGET_PCT.toDouble()) {
                    on += done.toDouble()
                }
            }
        }

        if (planned <= 0.0) return null to null
        return jsRound((on / planned) * 100.0).toInt() to jsRound((ridden / planned) * 100.0).toInt()
    }

    /** TSS lookup / estimation via [LoadSources.effectiveLoad]. */
    fun tssProvider(entry: GradeTotalsEntry): Double {
        val hint = entry.summary
        val avgHr = entry.ride.samples.mapNotNull { it.heartRate?.takeIf { v -> v.isFinite() && v > 0.0 } }
            .takeIf { it.isNotEmpty() }
            ?.average()
        val avgSpeed = entry.ride.samples.mapNotNull { it.speed?.takeIf { v -> v.isFinite() && v > 0.0 } }
            .takeIf { it.isNotEmpty() }
            ?.average()
        val sampleDistance = entry.ride.samples.lastOrNull { it.distance != null && it.distance!!.isFinite() }?.distance
            ?: entry.ride.samples.sumOf { it.speed?.takeIf { v -> v.isFinite() && v > 0.0 } ?: 0.0 }.takeIf { it > 0.0 }
        val durationS = entry.ride.samples.size.toDouble()
        val dayStr = Instant.fromEpochMilliseconds(entry.ride.startMs)
            .toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()
        val summary = RideSummary(
            id = entry.rideId ?: hint?.id ?: "grade",
            day = dayStr,
            start = entry.ride.startMs,
            sport = hint?.sport ?: entry.ride.sport ?: "cycling",
            subSport = hint?.subSport ?: entry.ride.subSport,
            source = hint?.source,
            duration = durationS,
            distance = hint?.distanceM ?: sampleDistance,
            tss = hint?.tss,
            avgHr = avgHr,
            avgSpeed = avgSpeed,
            ftp = entry.ride.ftp ?: hint?.ftp ?: entry.athlete.ftp,
            lthr = (hint?.lthr ?: entry.athlete.lthr)?.let { jsRound(it).toInt() },
            runningPace = (hint?.runningPace ?: entry.athlete.runningPace)?.let { jsRound(it).toInt() },
        )
        val thresholds = ThresholdValues(
            ftp = entry.ride.ftp ?: hint?.ftp ?: entry.athlete.ftp,
            runningPace = hint?.runningPace ?: entry.athlete.runningPace,
        )
        return LoadSources.effectiveLoad(summary = summary, thresholds = thresholds).tss
    }

    fun gradeRideV1(
        ride: GradeRideInput,
        fitBytes: ByteArray,
        rules: ChallengeRules,
        athlete: GradeAthlete = GradeAthlete(),
        plannedWorkout: PlannedWorkout? = null,
    ): Graded {
        val ftp = athlete.ftp ?: ride.ftp ?: 0.0
        val compliance = plannedWorkout?.let { workoutScoreProvider(ride, it, ftp).first }
        val drift = if (RunAnalysis.isOnFoot(ride.sport)) {
            RunAnalysis.analyseRun(toRideSamples(ride.samples), toPauseRanges(ride.pauses)).decoupling
        } else {
            null
        }
        return ChallengeGrader.gradeRide(
            ride = ride,
            fitBytes = fitBytes,
            rules = rules,
            athlete = athlete,
            complianceOverride = compliance,
            driftOverride = drift,
        )
    }

    fun gradeRideV2(
        ride: GradeRideInput,
        fitBytes: ByteArray,
        sport: String,
        spec: ChallengeSpecV2,
        athlete: GradeAthlete = GradeAthlete(),
        summary: GradeSummaryHint? = null,
        joinedAt: Long? = null,
        assets: GradeAssetsV2 = GradeAssetsV2(),
    ): GradedV2 = ChallengeGrader.gradeRideV2(
        ride = ride,
        fitBytes = fitBytes,
        sport = sport,
        spec = spec,
        athlete = athlete,
        summary = summary,
        joinedAt = joinedAt,
        assets = assets,
        workoutScoreProvider = ::workoutScoreProvider,
        paceScoreProvider = ::paceScoreProvider,
        gapProvider = ::gapProvider,
    )

    fun gradeTotalsV2(
        sport: String,
        spec: ChallengeSpecV2,
        entries: List<GradeTotalsEntry>,
        joinedAt: Long? = null,
    ): GradedV2 = ChallengeGrader.gradeTotalsV2(
        sport = sport,
        spec = spec,
        entries = entries,
        joinedAt = joinedAt,
        tssProvider = ::tssProvider,
    )
}
