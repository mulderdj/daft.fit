package fit.daft.training.analysis

import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import fit.daft.domain.date.LocalDates
import fit.daft.training.history.Summary
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.LapRange
import fit.daft.training.model.MatchInfo
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin port of `src/analysis/ride.js`.
 * Reuses `:core:domain`'s [SessionStats] directly for live vs. post-ride parity.
 */
object RideAnalysis {
    val HR_ZONES: DoubleArray = doubleArrayOf(0.81, 0.90, 0.94, 1.00, Double.POSITIVE_INFINITY)
    val DURABILITY_KJ: IntArray = Summary.DURABILITY_KJ
    private const val SHORT: Int = 20
    private const val RECENT_DAYS: Int = 42
    private const val ON_TARGET: Double = 0.05
    private const val ON_TARGET_MIN_W: Double = 5.0
    private const val STEADY_VI: Double = 1.05
    private const val DECOUPLING_MIN: Int = 30 * 60
    private const val DECOUPLING_SKIP: Int = 10 * 60

    data class IntervalMetrics(
        val duration: Int,
        val avgPower: Int?,
        val np: Int?,
        val maxPower: Int?,
        val avgHr: Int?,
        val maxHr: Int?,
        val avgCadence: Int?,
        val intensityFactor: Double?,
        val vi: Double?,
        val adherence: Int?,
        val avgSpeed: Double?,
        /** Average power as % of FTP. */
        val pctFtp: Double? = null,
        /** Second half's power against the first's (0.05 = 5 % up); 20 s or longer. */
        val fade: Double? = null,
        /** Second half's heart rate minus the first's, bpm; 20 s or longer. */
        val hrDrift: Double? = null,
        /** Average target watts over the seconds that had one. */
        val avgTarget: Int? = null,
        /** A run's pace, s/km, from the distance covered (RunCards.withPace). */
        val pace: Double? = null,
    )

    data class AnalysedInterval(
        val interval: Intervals.RawInterval,
        val stats: IntervalMetrics?,
    )

    data class PlannedRepComparison(
        val rep: Int?,
        val start: Int?,
        val end: Int?,
        val planned: Double,
        val actual: Int?,
        val plannedDuration: Int?,
        val actualDuration: Int?,
        val delta: Int?,
        val status: String,
    )

    data class WbalResult(
        val series: List<Int?>,
        val min: Int,
        val wprime: Double,
        val cp: Double,
        val matches: List<MatchInfo>,
    )

    data class ZoneBucket(
        val short: String,
        val name: String,
        val seconds: Int,
    )

    data class BestEffortEntry(
        val seconds: Int,
        val label: String,
        val watts: Int,
        val record: String? = null,
    )

    data class DurabilityEntry(
        val kj: Int,
        /** Sample index where the mark was reached. */
        val at: Int,
        val best5: Int?,
        val best20: Int?,
        val fresh5: Int?,
        val fresh20: Int?,
    )

    data class AnalysedClimb(
        val climb: Climbs.DetectedClimb,
        val paused: Int,
        val stats: IntervalMetrics?,
        val vam: Int?,
        val wkg: Double?,
    )

    data class RideAnalysisResult(
        val hasPower: Boolean,
        val hasHr: Boolean,
        val intervalSource: String,
        val intervalChoice: String?,
        val intervals: List<AnalysedInterval>,
        val reps: List<PlannedRepComparison>,
        val sets: List<RunIntervals.RepSet>,
        val climbs: List<AnalysedClimb>,
        val wbal: WbalResult?,
        val powerZones: List<ZoneBucket>?,
        val hrZones: List<ZoneBucket>?,
        val bests: List<BestEffortEntry>,
        val decoupling: Double?,
        val ef: Double?,
        val durability: List<DurabilityEntry>,
        val np: Int?,
        val avgHr: Int?,
        val activeSeconds: Int,
    )

    private fun meanOf(values: List<Double>): Double? =
        if (values.isNotEmpty()) values.sum() / values.size else null

    private fun roundNullable(x: Double?, decimals: Int = 0): Double? =
        if (x != null && x.isFinite()) jsRoundDecimals(x, decimals) else null

    private fun roundIntNullable(x: Double?): Int? =
        if (x != null && x.isFinite()) jsRoundInt(x) else null

    private fun npOf(powers: List<Double>): Double? {
        if (powers.size < 30) return null
        var sum = 0.0
        var sum4 = 0.0
        var n = 0
        for (i in powers.indices) {
            sum += powers[i]
            if (i >= 30) sum -= powers[i - 30]
            if (i >= 29) {
                val avg = sum / 30.0
                sum4 += avg * avg * avg * avg
                n++
            }
        }
        return if (n > 0) (sum4 / n).pow(0.25) else null
    }

    fun intervalStats(
        samples: List<RideSample>,
        start: Int?,
        end: Int?,
        ftp: Double,
        target: Double? = null,
        planned: Double? = null,
    ): IntervalMetrics? {
        if (start == null || end == null || end <= start) return null
        val lo = max(0, start)
        val hi = min(samples.size, end)
        if (hi <= lo) return null
        val duration = hi - lo

        val powers = ArrayList<Double>()
        val hrs = ArrayList<Double>()
        val cads = ArrayList<Double>()
        val speeds = ArrayList<Double>()
        var onTarget = 0
        var targetCount = 0
        val effTarget = target ?: planned

        for (i in lo until hi) {
            val s = samples[i]
            val p = s.power
            if (p != null && p.isFinite()) {
                powers.add(p)
                if (effTarget != null && effTarget > 0.0) {
                    targetCount++
                    val tol = max(ON_TARGET_MIN_W, effTarget * ON_TARGET)
                    if (abs(p - effTarget) <= tol) onTarget++
                }
            }
            val hr = s.heartRate
            if (hr != null && hr.isFinite() && hr > 0.0) hrs.add(hr)
            val cad = s.cadence
            if (cad != null && cad.isFinite() && cad > 0.0) cads.add(cad)
            val spd = s.speed
            if (spd != null && spd.isFinite() && spd >= 0.0) speeds.add(spd)
        }

        val avgP = meanOf(powers)
        val maxP = powers.maxOrNull()
        val np = npOf(powers)
        val ifVal = if (np != null && ftp > 0.0) np / ftp else null
        val vi = if (np != null && avgP != null && avgP > 0.0) np / avgP else null
        val adh = if (targetCount > 0) jsRoundInt(onTarget.toDouble() / targetCount * 100.0) else null
        val long = duration >= SHORT
        fun halves(list: List<Double>): Pair<Double?, Double?> {
            val h = list.size / 2
            return meanOf(list.subList(0, h)) to meanOf(list.subList(h, list.size))
        }
        val (p1, p2) = halves(powers)
        val (h1, h2) = halves(hrs)
        val hasPower = powers.any { it > 0.0 }

        return IntervalMetrics(
            duration = duration,
            avgPower = roundIntNullable(avgP),
            np = roundIntNullable(np),
            maxPower = roundIntNullable(maxP),
            avgHr = roundIntNullable(meanOf(hrs)),
            maxHr = roundIntNullable(hrs.maxOrNull()),
            avgCadence = roundIntNullable(meanOf(cads)),
            intensityFactor = roundNullable(ifVal, 2),
            vi = roundNullable(vi, 2),
            adherence = adh,
            avgSpeed = roundNullable(meanOf(speeds), 2),
            pctFtp = if (hasPower && avgP != null && ftp > 0.0) roundNullable(avgP / ftp * 100.0, 1) else null,
            fade = if (long && hasPower && p1 != null && p2 != null && p1 > 0.0) roundNullable(p2 / p1 - 1.0, 3) else null,
            hrDrift = if (long && h1 != null && h2 != null) roundNullable(h2 - h1, 1) else null,
            avgTarget = if (targetCount > 0 && effTarget != null) jsRoundInt(effTarget) else null,
        )
    }

    fun plannedVsActual(
        intervals: List<Intervals.RawInterval>,
        samples: List<RideSample>,
    ): List<PlannedRepComparison> {
        return intervals
            .filter { it.kind == "work" && it.target != null && it.target.isFinite() }
            .map { iv ->
                val planned = iv.target!!
                if (iv.start == null || iv.end == null) {
                    return@map PlannedRepComparison(
                        rep = iv.rep,
                        start = null,
                        end = null,
                        planned = planned,
                        actual = null,
                        plannedDuration = iv.planned,
                        actualDuration = 0,
                        delta = null,
                        status = "skipped",
                    )
                }
                val lo = max(0, iv.start)
                val hi = min(samples.size, iv.end)
                val ridden = max(0, hi - lo)
                val powers = (lo until hi).mapNotNull { samples[it].power?.takeIf { p -> p.isFinite() } }
                val avgP = meanOf(powers)
                val actual = roundIntNullable(avgP)
                val status = if (iv.planned != null && ridden < iv.planned * 0.5) "cut-short" else "done"
                PlannedRepComparison(
                    rep = iv.rep,
                    start = iv.start,
                    end = iv.end,
                    planned = planned,
                    actual = actual,
                    plannedDuration = iv.planned,
                    actualDuration = ridden,
                    delta = actual?.let { it - jsRoundInt(planned) },
                    status = status,
                )
            }
    }

    private fun hrZonesOf(active: List<RideSample>, lthr: Double?): List<ZoneBucket>? {
        if (lthr == null || !(lthr > 0.0)) return null
        val names = listOf("Recovery", "Aerobic", "Tempo", "Sub-threshold", "VO2 / Max")
        val counts = IntArray(HR_ZONES.size)
        for (s in active) {
            val hr = s.heartRate ?: continue
            if (!hr.isFinite() || !(hr > 0.0)) continue
            val pct = hr / lthr
            val idx = HR_ZONES.indexOfFirst { pct < it }.let { if (it < 0) HR_ZONES.lastIndex else it }
            counts[idx]++
        }
        return counts.mapIndexed { i, sec -> ZoneBucket("Z${i + 1}", names[i], sec) }
    }

    private fun decouplingOf(active: List<RideSample>): Double? {
        if (active.size < DECOUPLING_MIN) return null
        val use = if (active.size >= DECOUPLING_MIN + DECOUPLING_SKIP) active.subList(DECOUPLING_SKIP, active.size) else active
        val mid = use.size / 2
        if (mid < SHORT) return null
        fun ef(slice: List<RideSample>): Double? {
            var pSum = 0.0
            var hSum = 0.0
            var n = 0
            for (s in slice) {
                val p = s.power
                val h = s.heartRate
                if (p != null && p.isFinite() && h != null && h.isFinite() && h > 0.0) {
                    pSum += p
                    hSum += h
                    n++
                }
            }
            return if (n >= SHORT && hSum > 0.0) pSum / hSum else null
        }
        val e1 = ef(use.subList(0, mid)) ?: return null
        val e2 = ef(use.subList(mid, use.size)) ?: return null
        if (!(e1 > 0.0)) return null
        return jsRoundDecimals((1.0 - e2 / e1) * 100.0, 1)
    }

    /** Best 5 and 20 min after each kJ mark against the same before it ("fresh"), as the web app. */
    private fun durabilityOf(active: List<RideSample>): List<DurabilityEntry> {
        val powers = active.map { it.power?.takeIf { p -> p.isFinite() } ?: 0.0 }
        fun bestAvg(list: List<Double>, seconds: Int): Int? {
            if (list.size < seconds) return null
            var sum = 0.0
            var best = Double.NEGATIVE_INFINITY
            for (i in list.indices) {
                sum += list[i]
                if (i >= seconds) sum -= list[i - seconds]
                if (i >= seconds - 1 && sum > best) best = sum
            }
            return jsRoundInt(best / seconds)
        }
        val out = ArrayList<DurabilityEntry>()
        var kj = 0.0
        var next = 0
        for (i in powers.indices) {
            if (next >= DURABILITY_KJ.size) break
            kj += powers[i] / 1000.0
            if (kj >= DURABILITY_KJ[next]) {
                val before = powers.subList(0, i + 1)
                val after = powers.subList(i + 1, powers.size)
                out.add(
                    DurabilityEntry(
                        kj = DURABILITY_KJ[next], at = i,
                        best5 = bestAvg(after, 300), best20 = bestAvg(after, 1200),
                        fresh5 = bestAvg(before, 300), fresh20 = bestAvg(before, 1200),
                    ),
                )
                next++
            }
        }
        return out
    }

    fun analyseRide(
        samples: List<RideSample>,
        pauses: List<PauseRange> = emptyList(),
        laps: List<LapRange> = emptyList(),
        workout: SimpleWorkout? = null,
        ftp: Double = 250.0,
        weight: Double = 75.0,
        wprime: Double = 20_000.0,
        cp: Double? = null,
        lthr: Double? = null,
        summaries: List<RideSummary> = emptyList(),
        day: String? = null,
        id: String? = null,
        gap: List<Double?>? = null,
        choice: Intervals.IntervalChoice? = null,
    ): RideAnalysisResult {
        val pausedAt = BooleanArray(samples.size)
        for (p in pauses) {
            for (t in max(0, p.start) until min(samples.size, p.end)) {
                pausedAt[t] = true
            }
        }
        val activeIndices = ArrayList<Int>(samples.size)
        val active = ArrayList<RideSample>(samples.size)
        for (i in samples.indices) {
            if (!pausedAt[i]) {
                activeIndices.add(i)
                active.add(samples[i])
            }
        }

        val hasPower = active.any { (it.power ?: 0.0) > 0.0 }
        val hasHr = active.any { (it.heartRate ?: 0.0) > 0.0 }

        val picked = Intervals.pickIntervals(
            workout = workout,
            laps = laps,
            samples = samples,
            pauses = pauses,
            ftp = ftp,
            gap = gap,
            choice = choice,
        )
        val sorted = if (gap != null && (picked.source == "laps" || picked.source == "splits")) {
            RunIntervals.classifyLaps(
                picked.intervals.mapNotNull { iv ->
                    if (iv.start != null && iv.end != null) LapRange(iv.start, iv.end) else null
                },
                gap,
            )
        } else {
            picked.intervals
        }
        val analysedIntervals = sorted.map { iv ->
            AnalysedInterval(iv, intervalStats(samples, iv.start, iv.end, ftp, iv.target))
        }
        val sets = if (gap != null) RunIntervals.groupSets(sorted, samples) else emptyList()
        val reps = if (picked.source == "workout") plannedVsActual(picked.intervals, samples) else emptyList()

        val climbs = Climbs.detectClimbs(samples).map { cl ->
            val paused = Intervals.pausedIn(cl.start, cl.end, pauses)
            val stats = intervalStats(samples, cl.start, cl.end, ftp)
            val hours = stats?.duration?.takeIf { it > 0 }?.let { it / 3600.0 }
            AnalysedClimb(
                climb = cl,
                paused = paused,
                stats = stats,
                vam = hours?.let { jsRoundInt(cl.gain / it) },
                wkg = if (stats?.avgPower != null && weight > 0.0) jsRoundDecimals(stats.avgPower / weight, 2) else null,
            )
        }

        var wbal: WbalResult? = null
        var powerZones: List<ZoneBucket>? = null
        var bests: List<BestEffortEntry> = emptyList()
        var np: Double? = null
        var vi = 0.0

        if (hasPower) {
            val stats = SessionStats(
                ftp = ftp,
                weight = weight,
                wprime = wprime,
                cp = cp,
            )
            for (s in active) {
                stats.push(
                    TelemetrySample(
                        power = s.power,
                        heartRate = s.heartRate,
                        cadence = s.cadence,
                    ),
                )
            }
            val sum = stats.summary()
            np = sum.np
            vi = sum.vi

            val series = MutableList<Int?>(samples.size) { null }
            stats.wbalSeries.forEachIndexed { i, w ->
                if (i < activeIndices.size) {
                    series[activeIndices[i]] = jsRoundInt(w)
                }
            }
            val matches = stats.matches.map { m ->
                MatchInfo(
                    start = activeIndices[m.start],
                    end = activeIndices[m.stop],
                    cost = jsRoundInt(m.cost),
                )
            }.toMutableList()
            if (stats.inMatch && stats.matchStartW - stats.matchMinW >= AnalyticsConstants.MATCH_MIN_JOULES && activeIndices.isNotEmpty()) {
                matches.add(
                    MatchInfo(
                        start = activeIndices[stats.matchStart],
                        end = activeIndices.last(),
                        cost = jsRoundInt(stats.matchStartW - stats.matchMinW),
                    ),
                )
            }
            wbal = WbalResult(
                series = series,
                min = jsRoundInt(sum.wbalMin),
                wprime = wprime,
                cp = if (cp != null && cp > 0.0) cp else ftp,
                matches = matches,
            )
            powerZones = sum.zones.map { z -> ZoneBucket(z.short, z.name, z.seconds) }
            bests = sum.best.filter { it.available && it.watts > 0.0 }.map { b ->
                val w = jsRoundInt(b.watts)
                val record = recordOf(b.seconds, w, summaries, day, id)
                BestEffortEntry(b.seconds, b.label, w, record)
            }
        }

        val steady = hasPower && vi > 0.0 && vi <= STEADY_VI
        val hrs = active.mapNotNull { it.heartRate?.takeIf { h -> h.isFinite() && h > 0.0 } }
        val avgHr = meanOf(hrs)

        return RideAnalysisResult(
            hasPower = hasPower,
            hasHr = hasHr,
            intervalSource = picked.source,
            intervalChoice = choice?.mode,
            intervals = analysedIntervals,
            reps = reps,
            sets = sets,
            climbs = climbs,
            wbal = wbal,
            powerZones = powerZones,
            hrZones = if (hasHr) hrZonesOf(active, lthr) else null,
            bests = bests,
            decoupling = if (hasPower && hasHr && steady) decouplingOf(active) else null,
            ef = if (hasPower && hasHr && np != null && np > 0.0 && avgHr != null && avgHr > 0.0) {
                jsRoundDecimals(np / avgHr, 2)
            } else {
                null
            },
            durability = if (hasPower) durabilityOf(active) else emptyList(),
            np = roundIntNullable(np),
            avgHr = roundIntNullable(avgHr),
            activeSeconds = active.size,
        )
    }

    private fun recordOf(
        seconds: Int,
        watts: Int,
        summaries: List<RideSummary>,
        day: String?,
        id: String?,
    ): String? {
        // As the web app: "all" beats every other ride, "recent" every ride of the 6 weeks up to this one.
        val others = summaries.filter { !it.hidden && it.id != id && it.best[seconds]?.isFinite() == true }
        if (others.isEmpty()) return null
        if (watts > others.maxOf { it.best.getValue(seconds) }) return "all"
        if (day != null) {
            val from = LocalDates.addDays(day, -(RECENT_DAYS - 1))
            val recent = others.filter { it.day in from..day }
            if (recent.isNotEmpty() && watts > recent.maxOf { it.best.getValue(seconds) }) return "recent"
        }
        return null
    }
}
