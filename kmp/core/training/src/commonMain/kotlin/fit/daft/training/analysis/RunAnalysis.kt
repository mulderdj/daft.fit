package fit.daft.training.analysis

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RunningDynamics
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin port of `src/analysis/run.js`.
 * Uses Minetti et al. (2002) energy cost polynomial clamped to `[-0.25, +0.15]`
 * with floor `0.8` (`cost / 3.6`), plus Hampel + RTS Kalman smoothing from [GpsKalman].
 */
object RunAnalysis {
    const val MOVING: Double = 0.5
    const val SLOWEST: Double = 1000.0 / (20.0 * 60.0)
    const val ROLL: Int = 30
    const val KM: Double = 1000.0
    const val MILE: Double = 1609.344
    const val LAST_SPLIT_MIN: Double = 100.0
    const val DECOUPLING_MIN: Int = 30 * 60
    const val RUN_VERSION: Int = 4
    private const val SPIKE_WINDOW: Int = 15
    private const val SPIKE_M: Double = 8.0
    private const val GRADE_UNKNOWN: Double = 0.45

    val RUN_DURATIONS: IntArray = intArrayOf(15, 30, 60, 120, 180, 300, 420, 600, 720, 900, 1200, 1800, 2700, 3600, 5400, 7200)
    val EFFORT_DISTANCES: IntArray = intArrayOf(400, 1000, 1609, 3000, 5000, 10_000, 21_097, 42_195)

    private val ON_FOOT_REGEX = Regex("run|jog|walk|hik|trail|treadmill", RegexOption.IGNORE_CASE)
    private val RUN_SPORT_REGEX = Regex("run|jog", RegexOption.IGNORE_CASE)

    data class RunSplit(
        val index: Int,
        val distance: Double,
        val seconds: Int,
        val pace: Double?,
        val gapPace: Double?,
        val avgHr: Int?,
        val gain: Int?,
        val cadence: Int?,
        val loss: Int? = null,
        /** Net gradient in %, up positive. */
        val grade: Double? = null,
        /** Sample range, for zooming the chart. */
        val start: Int = 0,
        val end: Int = 0,
    )

    data class RunSeries(
        val speed: List<Double?>,
        val gap: List<Double?>,
        val grade: List<Double?>,
        val altitude: List<Double?>,
    )

    data class RunAnalysisResult(
        val movingSeconds: Int,
        val distance: Int,
        val avgSpeed: Double?,
        val pace: Double?,
        val gapSpeed: Double?,
        val gapPace: Double?,
        val ngp: Double?,
        val ngpPace: Double?,
        val intensity: Double?,
        val rtss: Double?,
        val gain: Int,
        val loss: Int,
        val avgHr: Int?,
        val maxHr: Int?,
        val avgPower: Int?,
        val dynamics: RunningDynamics,
        val decoupling: Double?,
        val bestGap: Map<Int, Double>,
        val bestPace: Map<Int, Double>,
        val bestRunPower: Map<Int, Double>,
        val splits: List<RunSplit>,
        val mileSplits: List<RunSplit>,
        val series: RunSeries,
    )

    fun isRunSport(sport: String?): Boolean =
        sport != null && RUN_SPORT_REGEX.containsMatchIn(sport)

    fun isOnFoot(sport: String?): Boolean =
        sport != null && ON_FOOT_REGEX.containsMatchIn(sport)

    fun paceOf(speedMps: Double?): Double? {
        if (speedMps == null || !speedMps.isFinite() || speedMps < SLOWEST) return null
        return 1000.0 / speedMps
    }

    fun fmtPace(secondsPerKm: Double?): String {
        if (secondsPerKm == null || !secondsPerKm.isFinite() || secondsPerKm <= 0.0) return "—"
        val total = jsRoundInt(secondsPerKm)
        val m = total / 60
        val s = total % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }

    /** Minetti et al. (2002) energy cost ratio relative to flat (3.6 J/kg/m). */
    fun gapFactor(gradeDecimal: Double): Double {
        if (!gradeDecimal.isFinite()) return 1.0
        val i = gradeDecimal.coerceIn(-0.25, 0.15)
        val cost = 155.4 * i.pow(5) - 30.4 * i.pow(4) - 43.3 * i.pow(3) + 46.3 * i.pow(2) + 19.5 * i + 3.6
        return max(0.8, cost / 3.6)
    }

    private fun isPaused(t: Int, pauses: List<PauseRange>): Boolean =
        pauses.any { t >= it.start && t < it.end }

    private fun rawSpeedsOf(samples: List<RideSample>): List<Double?> =
        samples.mapIndexed { i, s ->
            val sp = s.speed
            if (sp != null && sp.isFinite()) return@mapIndexed sp
            if (i > 0) {
                val d0 = samples[i - 1].distance
                val d1 = s.distance
                if (d0 != null && d0.isFinite() && d1 != null && d1.isFinite()) {
                    return@mapIndexed max(0.0, d1 - d0)
                }
            }
            null
        }

    private fun steadySpeedsOf(samples: List<RideSample>, speed: List<Double?>, pauses: List<PauseRange>): List<Double?> =
        GpsKalman.smoothScalarRTS(
            values = speed,
            dt = 1.0,
            paused = { isPaused(it, pauses) },
            cadence = samples.map { s -> s.cadence?.takeIf { it.isFinite() } },
            hampel = true,
            hampelHalf = 4,
            hampelMinDelta = 0.6,
            hampelSigma = 3.0,
            processNoise = 0.25,
            measNoise = 0.35,
            rateDecayTau = 6.0,
            initRateVar = 0.5,
            minValue = 0.0,
            maxValue = 15.0,
            maxRate = 6.0,
        )

    private fun despikedSamples(samples: List<RideSample>): List<RideSample> {
        val half = SPIKE_WINDOW / 2
        var changed = false
        val base = samples.mapIndexed { i, s ->
            val a = s.altitude
            if (a == null || !a.isFinite()) return@mapIndexed s
            val xs = ArrayList<Double>()
            val lo = max(0, i - half)
            val hi = min(samples.size - 1, i + half)
            for (k in lo..hi) {
                val ak = samples[k].altitude
                if (ak != null && ak.isFinite()) xs.add(ak)
            }
            if (xs.size < 3) return@mapIndexed s
            xs.sort()
            val m = xs[xs.size / 2]
            if (kotlin.math.abs(a - m) <= SPIKE_M) return@mapIndexed s
            changed = true
            s.copy(altitude = m)
        }
        val alts = base.map { it.altitude?.takeIf { v -> v.isFinite() } }
        val smoothed = GpsKalman.smoothScalarRTS(
            values = alts,
            dt = 1.0,
            hampel = false,
            processNoise = 0.04,
            measNoise = 1.2,
            rateDecayTau = 15.0,
            initRateVar = 0.25,
            gateReject = 4.5,
            gateHuber = 2.5,
            minValue = -500.0,
            maxValue = 9000.0,
            maxRate = 5.0,
        )
        val out = base.mapIndexed { i, s ->
            val sm = smoothed[i]
            if (sm == null || !sm.isFinite() || sm == s.altitude) return@mapIndexed s
            changed = true
            s.copy(altitude = sm)
        }
        return if (changed) out else samples
    }

    private fun fourthPowerMean(values: List<Double>, window: Int): Double? {
        if (values.isEmpty()) return null
        val rolled = ArrayList<Double>()
        var sum = 0.0
        val q = ArrayDeque<Double>()
        for (v in values) {
            q.addLast(v)
            sum += v
            if (q.size > window) sum -= q.removeFirst()
            if (q.size == window) rolled.add(sum / window)
        }
        if (rolled.isEmpty()) return values.average()
        return (rolled.sumOf { it.pow(4) } / rolled.size).pow(0.25)
    }

    fun bestMeans(series: List<Double?>, durations: IntArray = RUN_DURATIONS): Map<Int, Double> {
        val out = LinkedHashMap<Int, Double>()
        val n = series.size
        val vals = DoubleArray(n) { i -> series[i]?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0 }
        val valid = IntArray(n) { i -> if (vals[i] > 0.0) 1 else 0 }
        val pref = DoubleArray(n + 1)
        val prefV = IntArray(n + 1)
        for (i in 0 until n) {
            pref[i + 1] = pref[i] + vals[i]
            prefV[i + 1] = prefV[i] + valid[i]
        }
        for (d in durations) {
            if (d > n) continue
            var best = 0.0
            for (i in d..n) {
                if (prefV[i] - prefV[i - d] < d * 0.9) continue
                val avg = (pref[i] - pref[i - d]) / d
                if (avg > best) best = avg
            }
            if (best > 0.0) out[d] = jsRoundDecimals(best, 4)
        }
        return out
    }

    fun bestEfforts(
        samples: List<RideSample>,
        pauses: List<PauseRange> = emptyList(),
        distances: IntArray = EFFORT_DISTANCES,
    ): Map<Int, Double> {
        val out = LinkedHashMap<Int, Double>()
        val dists = ArrayList<Double>()
        val times = ArrayList<Int>()
        var elapsed = 0
        for (i in samples.indices) {
            if (isPaused(i, pauses)) continue
            elapsed++
            val d = samples[i].distance ?: continue
            if (!d.isFinite()) continue
            dists.add(d)
            times.add(elapsed)
        }
        if (dists.size < 2) return out
        val total = dists.last() - dists.first()
        for (target in distances) {
            if (total < target) continue
            var j = 0
            var best: Double? = null
            for (i in dists.indices) {
                while (j < i && dists[i] - dists[j + 1] >= target) j++
                if (dists[i] - dists[j] >= target) {
                    val dt = (times[i] - times[j]).toDouble()
                    if (dt > 0.0 && (best == null || dt < best)) best = dt
                }
            }
            if (best != null) out[target] = jsRoundDecimals(best, 1)
        }
        return out
    }

    private fun decouplingOf(gap: List<Double?>, samples: List<RideSample>, pauses: List<PauseRange>): Double? {
        val pairs = ArrayList<Pair<Double, Double>>()
        for (i in samples.indices) {
            if (isPaused(i, pauses)) continue
            val g = gap[i] ?: continue
            val hr = samples[i].heartRate ?: continue
            if (g >= MOVING && hr > 0.0) pairs.add(g to hr)
        }
        if (pairs.size < DECOUPLING_MIN) return null
        val mid = pairs.size / 2
        val first = pairs.subList(0, mid)
        val second = pairs.subList(mid, pairs.size)
        val ef1 = first.sumOf { it.first } / first.sumOf { it.second }
        val ef2 = second.sumOf { it.first } / second.sumOf { it.second }
        if (!(ef1 > 0.0)) return null
        return jsRoundDecimals((1.0 - ef2 / ef1) * 100.0, 1)
    }

    private fun splitsFor(
        samples: List<RideSample>,
        gap: List<Double?>,
        alts: List<Double?>,
        pauses: List<PauseRange>,
        unitM: Double,
    ): List<RunSplit> {
        val out = ArrayList<RunSplit>()
        var startIdx = 0
        var startD = samples.firstNotNullOfOrNull { it.distance } ?: return emptyList()
        var nextMark = startD + unitM

        fun addSplit(from: Int, to: Int, d: Double, idx: Int) {
            var sec = 0
            var hrSum = 0.0; var hrN = 0
            var cadSum = 0.0; var cadN = 0
            var gapSum = 0.0; var gapN = 0
            var gain = 0.0; var loss = 0.0; var prevAlt: Double? = null
            for (k in from until to) {
                if (isPaused(k, pauses)) { prevAlt = null; continue }
                sec++
                samples[k].heartRate?.takeIf { it > 0.0 }?.let { hrSum += it; hrN++ }
                samples[k].cadence?.takeIf { it > 0.0 }?.let { cadSum += it; cadN++ }
                gap[k]?.takeIf { it >= MOVING }?.let { gapSum += it; gapN++ }
                val a = alts[k]
                if (a != null) {
                    if (prevAlt != null && a > prevAlt) gain += (a - prevAlt)
                    if (prevAlt != null && a < prevAlt) loss += (prevAlt - a)
                    prevAlt = a
                }
            }
            if (sec <= 0 || d <= 0.0) return
            val avgSpd = d / sec
            val avgGap = if (gapN > 0) gapSum / gapN else null
            out.add(
                RunSplit(
                    index = idx,
                    distance = jsRoundDecimals(d, 1),
                    seconds = sec,
                    pace = paceOf(avgSpd)?.let { jsRoundDecimals(it, 1) },
                    gapPace = paceOf(avgGap)?.let { jsRoundDecimals(it, 1) },
                    avgHr = if (hrN > 0) jsRoundInt(hrSum / hrN) else null,
                    gain = jsRoundInt(gain),
                    cadence = if (cadN > 0) jsRoundInt(cadSum / cadN) else null,
                    loss = jsRoundInt(loss),
                    grade = jsRoundDecimals((gain - loss) / d * 100.0, 1),
                    start = from,
                    end = to,
                ),
            )
        }

        for (i in samples.indices) {
            val d = samples[i].distance ?: continue
            if (d >= nextMark) {
                addSplit(startIdx, i + 1, d - startD, out.size + 1)
                startIdx = i + 1
                startD = d
                nextMark = d + unitM
            }
        }
        val endD = samples.asReversed().firstNotNullOfOrNull { it.distance } ?: startD
        if (endD - startD >= LAST_SPLIT_MIN && startIdx < samples.size) {
            addSplit(startIdx, samples.size, endD - startD, out.size + 1)
        }
        return out
    }

    private fun meanPositive(values: List<Double?>, pauses: List<PauseRange>): Double? {
        var sum = 0.0
        var n = 0
        for (i in values.indices) {
            if (isPaused(i, pauses)) continue
            val v = values[i] ?: continue
            if (v.isFinite() && v > 0.0) {
                sum += v
                n++
            }
        }
        return if (n > 0) sum / n else null
    }

    fun withPace(samples: List<RideSample>, pauses: List<PauseRange> = emptyList()): RunSeries {
        val rawSpeed = rawSpeedsOf(samples)
        val despiked = despikedSamples(samples)
        val alts = despiked.map { it.altitude?.takeIf { v -> v.isFinite() } }
        val gradeRaw = Climbs.gradeAlong(despiked)
        val grade = gradeRaw.map { g ->
            if (g == null || !g.isFinite() || kotlin.math.abs(g) > GRADE_UNKNOWN) null else g
        }
        val steady = steadySpeedsOf(samples, rawSpeed, pauses)
        val gap = steady.mapIndexed { i, sp ->
            if (sp == null || !sp.isFinite()) return@mapIndexed null
            val g = grade[i] ?: 0.0
            sp * gapFactor(g)
        }
        return RunSeries(speed = steady, gap = gap, grade = grade, altitude = alts)
    }

    fun analyseRun(
        samples: List<RideSample>,
        pauses: List<PauseRange> = emptyList(),
        thresholdSpeed: Double? = null,
    ): RunAnalysisResult {
        val rawSpeed = rawSpeedsOf(samples)
        val despiked = despikedSamples(samples)
        val alts = despiked.map { it.altitude?.takeIf { v -> v.isFinite() } }
        val gradeRaw = Climbs.gradeAlong(despiked)
        val grade = gradeRaw.map { g ->
            if (g == null || !g.isFinite() || kotlin.math.abs(g) > GRADE_UNKNOWN) null else g
        }
        val steady = steadySpeedsOf(samples, rawSpeed, pauses)
        val gap = steady.mapIndexed { i, sp ->
            if (sp == null || !sp.isFinite()) return@mapIndexed null
            val g = grade[i] ?: 0.0
            sp * gapFactor(g)
        }
        val series = RunSeries(speed = steady, gap = gap, grade = grade, altitude = alts)

        val movingIdx = ArrayList<Int>()
        for (i in samples.indices) {
            val t = i
            val sp = rawSpeed[i]
            if (!isPaused(t, pauses) && sp != null && sp.isFinite() && sp >= MOVING) {
                movingIdx.add(i)
            }
        }
        val movingSeconds = movingIdx.size

        val firstD = samples.firstNotNullOfOrNull { it.distance?.takeIf { d -> d.isFinite() } } ?: 0.0
        val lastD = samples.asReversed().firstNotNullOfOrNull { it.distance?.takeIf { d -> d.isFinite() } } ?: 0.0
        val dist = if (lastD - firstD > 0.0) {
            lastD - firstD
        } else {
            movingIdx.sumOf { rawSpeed[it] ?: 0.0 }
        }
        val avgSpeed = if (movingSeconds > 0) dist / movingSeconds else null
        val gapSpeeds = movingIdx.map { gap[it] ?: 0.0 }
        val gapDistance = gapSpeeds.sum()
        val gapSpeed = if (movingSeconds > 0) gapDistance / movingSeconds else null
        val ngp = fourthPowerMean(gapSpeeds, ROLL)
        val intensity = if (ngp != null && thresholdSpeed != null && thresholdSpeed > 0.0) ngp / thresholdSpeed else null
        val rtss = if (intensity != null && movingSeconds > 0) (movingSeconds / 3600.0) * intensity * intensity * 100.0 else null

        var gainRaw = 0.0
        var lossRaw = 0.0
        for (i in movingIdx) {
            val up = (grade[i] ?: 0.0) * (rawSpeed[i] ?: 0.0)
            if (up > 0.0) gainRaw += up else lossRaw -= up
        }
        val gain = jsRoundInt(gainRaw)
        val loss = jsRoundInt(lossRaw)

        val hrs = movingIdx.mapNotNull { samples[it].heartRate?.takeIf { v -> v.isFinite() && v > 0.0 } }
        val avgHr = if (hrs.isNotEmpty()) jsRoundInt(hrs.average()) else null
        val maxHr = hrs.maxOrNull()?.let { jsRoundInt(it) }
        val avgPower = movingIdx.mapNotNull { samples[it].power?.takeIf { v -> v.isFinite() && v > 0.0 } }
            .takeIf { it.isNotEmpty() }?.let { jsRoundInt(it.average()) }

        val dynamics = RunningDynamics(
            // In the units runners read, as the web app: steps a minute (the file keeps strides), m, ms, cm.
            cadence = meanPositive(samples.map { it.cadence }, pauses)?.let { jsRoundInt(it * 2.0).toDouble() },
            stanceTime = meanPositive(samples.map { it.stanceTime }, pauses)?.let { jsRoundInt(it).toDouble() },
            verticalOscillation = meanPositive(samples.map { it.verticalOscillation }, pauses)?.let { jsRoundDecimals(it / 10.0, 1) },
            stepLength = meanPositive(samples.map { it.stepLength }, pauses)?.let { jsRoundDecimals(it / 1000.0, 2) },
            verticalRatio = meanPositive(samples.map { it.verticalRatio }, pauses)?.let { jsRoundDecimals(it, 1) },
            stanceTimeBalance = meanPositive(samples.map { it.stanceTimeBalance }, pauses)?.let { jsRoundDecimals(it, 1) },
        )

        val movingGap = gap.mapIndexed { i, v -> if (isPaused(i, pauses)) null else v }
        val movingSpeed = steady.mapIndexed { i, v -> if (isPaused(i, pauses)) null else v }
        val movingPower = samples.mapIndexed { i, s -> if (isPaused(i, pauses)) null else s.power }

        return RunAnalysisResult(
            movingSeconds = movingSeconds,
            distance = jsRoundInt(dist),
            avgSpeed = avgSpeed,
            pace = paceOf(avgSpeed),
            gapSpeed = gapSpeed,
            gapPace = paceOf(gapSpeed),
            ngp = ngp,
            ngpPace = paceOf(ngp),
            intensity = intensity?.let { jsRoundDecimals(it, 3) },
            rtss = rtss?.let { jsRoundDecimals(it, 1) },
            gain = gain,
            loss = loss,
            avgHr = avgHr,
            maxHr = maxHr,
            avgPower = avgPower,
            dynamics = dynamics,
            decoupling = decouplingOf(gap, samples, pauses),
            bestGap = bestMeans(movingGap),
            bestPace = bestMeans(movingSpeed),
            bestRunPower = bestMeans(movingPower),
            splits = splitsFor(samples, gap, alts, pauses, KM),
            mileSplits = splitsFor(samples, gap, alts, pauses, MILE),
            series = series,
        )
    }
}
