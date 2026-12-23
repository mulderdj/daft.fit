package fit.daft.sync.social

import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import fit.daft.domain.math.jsRound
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
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A ride ready to be graded: its file, what was ridden, and the rider's numbers on its own day. */
class ChallengeRide(
    val rideId: String,
    val ride: GradeRideInput,
    val fitBytes: ByteArray,
    val athlete: GradeAthlete = GradeAthlete(),
    val summary: GradeSummaryHint? = null,
    /** the workout that was ridden, from the file or the plan */
    val workout: SimpleWorkout? = null,
    val laps: List<LapRange> = emptyList(),
    val name: String = "",
) {
    val startMs: Long get() = if (ride.startMs != 0L) ride.startMs else summary?.startMs ?: 0L

    /** Heart rate drift of a run; null for a ride on the bike, where the grader reads it from power. */
    val runDrift: Double? by lazy {
        if (!RunAnalysis.isOnFoot(ride.sport)) return@lazy null
        val a = ChallengeGraderAdapters
        RunAnalysis.analyseRun(a.toRideSamples(ride.samples), a.toPauseRanges(ride.pauses)).decoupling
    }
}

/**
 * Wires `:core:training` analyzers directly into `:core:protocol`'s
 * [ChallengeGrader] callbacks (`Intervals.intervalsFromSteps`,
 * `RideAnalysis.plannedVsActual`, `RunAnalysis.analyseRun` GAP series, `SessionStats` load).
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
    fun scoresOf(
        ride: GradeRideInput,
        workout: SimpleWorkout,
        ftp: Double,
        laps: List<LapRange> = emptyList(),
    ): Pair<Int?, Int?> {
        if (workout.intervals.isEmpty()) return null to null
        val samples = toRideSamples(ride.samples)
        val pauses = toPauseRanges(ride.pauses)
        val intervals = Intervals.intervalsFromSteps(
            workout = workout,
            samples = samples,
            ftp = ftp,
            pauses = pauses,
            laps = laps,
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

    /** A ride's load as the web app counts it here: its own, else from power, else from running pace. */
    fun tssOf(e: ChallengeRide): Double {
        val ride = e.ride
        val athlete = e.athlete
        if (RunAnalysis.isOnFoot(ride.sport)) {
            val pace = athlete.runningPace ?: e.summary?.runningPace
            val threshold = pace?.takeIf { it > 0.0 }?.let { 1000.0 / it }
            return RunAnalysis.analyseRun(toRideSamples(ride.samples), toPauseRanges(ride.pauses), threshold).rtss ?: 0.0
        }
        val ftp = athlete.ftp ?: ride.ftp ?: e.summary?.ftp ?: 0.0
        val active = ride.samples.filterIndexed { t, _ -> ride.pauses.none { p -> t >= p.start && t < p.end } }
        if (ftp <= 0.0 || active.none { (it.power ?: 0.0) > 0.0 }) return 0.0
        val stats = SessionStats(ftp = ftp, weight = athlete.weight ?: e.summary?.weight ?: 75.0)
        for (s in active) stats.push(TelemetrySample(power = s.power, heartRate = s.heartRate, cadence = s.cadence))
        return stats.summary().tss.takeIf(Double::isFinite) ?: 0.0
    }

    /** gv = 1: a ride against a one-ride challenge, with the workout that was ridden. */
    fun gradeV1(e: ChallengeRide, rules: ChallengeRules): Graded {
        val ftp = e.athlete.ftp ?: e.ride.ftp ?: 0.0
        val compliance = e.workout?.takeIf { ftp > 0.0 }?.let { scoresOf(e.ride, it, ftp, e.laps).first }
        return ChallengeGrader.gradeRide(
            ride = e.ride,
            fitBytes = e.fitBytes,
            rules = rules,
            athlete = e.athlete,
            complianceOverride = compliance,
            driftOverride = e.runDrift,
        )
    }

    /** gv = 2: a ride against a segment, best effort or workout challenge. */
    fun gradeV2(
        e: ChallengeRide,
        sport: String,
        spec: ChallengeSpecV2,
        joinedAt: Long? = null,
        assets: GradeAssetsV2 = GradeAssetsV2(),
    ): GradedV2 = ChallengeGrader.gradeRideV2(
        ride = e.ride,
        fitBytes = e.fitBytes,
        sport = sport,
        spec = spec,
        athlete = e.athlete,
        summary = e.summary,
        joinedAt = joinedAt,
        assets = assets,
        workoutScoreProvider = { ride, workout, ftp -> scoresOf(ride, toSimpleWorkout(workout), ftp, e.laps) },
        paceScoreProvider = ::paceScoreProvider,
        gapProvider = ::gapProvider,
        driftOverride = e.runDrift,
    )

    /** gv = 2: many rides against a totals challenge, given one by one. */
    class Totals(sport: String, spec: ChallengeSpecV2, joinedAt: Long? = null) {
        private var now: ChallengeRide? = null
        private val totals = ChallengeGrader.TotalsV2(sport, spec, joinedAt, tssProvider = { tssOf(now!!) }, driftProvider = { now!!.runDrift })
        var count: Int = 0
            private set

        fun add(e: ChallengeRide) {
            now = e
            totals.add(GradeTotalsEntry(e.rideId, e.ride, e.fitBytes, e.athlete, e.summary))
            now = null
            count++
        }

        fun grade(): GradedV2 = totals.grade()
    }
}
