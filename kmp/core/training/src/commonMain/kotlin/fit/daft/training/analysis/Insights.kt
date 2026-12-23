package fit.daft.training.analysis

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Summary
import fit.daft.training.history.Wellness
import fit.daft.training.model.PauseRange
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.TrainingStrings
import fit.daft.training.model.WellnessDay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin port of `src/analysis/insights.js`.
 */
object Insights {
    val DURABILITY_KJ: Int = 1000
    private const val STEADY_IF = 0.85
    private const val STEADY_MIN = 30 * 60
    private val CURVE_WINDOWS = intArrayOf(5, 15, 30, 60, 120, 300, 600, 1200, 1800, 3600)

    data class EffortSummary(
        val start: Int?,
        val end: Int?,
        val duration: Int,
        val avgPower: Int?,
        val pctFtp: Int?,
        val avgHr: Int?,
        val avgCadence: Int?,
        val maxHr: Int? = null,
    )

    data class RepSummary(
        val rep: Int,
        val avgPower: Int?,
        val planned: Double?,
        val pctTarget: Int?,
        val fadePct: Double?,
    )

    data class HrRecoveryItem(
        val start: Int,
        val end: Int,
        val peakHr: Int,
        val hrAt60s: Int?,
        val drop60s: Int?,
    )

    data class CurvePoint(val seconds: Int, val value: Double)
    data class PowerHrPoint(val t: Int, val power: Double, val hr: Double)
    data class XYPoint(val x: Double, val y: Double)

    data class TrendPoint(
        val day: String,
        val id: String,
        val value: Double,
        val rolling: Double?,
    )

    data class PolarisedWeek(
        val week: String,
        val low: Double,
        val mid: Double,
        val high: Double,
        val total: Double,
    )

    data class ComplianceSummary(
        val weeks: Int,
        val blockWeeks: Int,
        val done: Int,
        val missed: Int,
        val due: Int,
        val pct: Int?,
        val loadPct: Int?,
    )

    data class WeeklySummaryResult(
        val thisWeekHours: Double,
        val thisWeekTss: Double,
        val thisWeekCount: Int,
        val lastWeekHours: Double,
        val lastWeekTss: Double,
        val avg4wHours: Double,
        val avg4wTss: Double,
        val ctl: Double?,
        val ctlDelta: Double?,
        val compliance: ComplianceSummary,
        val items: List<String>,
    )

    fun weekOf(day: String): String = LocalDates.weekStart(day)

    fun pearson(points: List<XYPoint>): Double? {
        val valid = points.filter { it.x.isFinite() && it.y.isFinite() }
        if (valid.size < 3) return null
        val n = valid.size
        val mx = valid.sumOf { it.x } / n
        val my = valid.sumOf { it.y } / n
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (p in valid) {
            val dx = p.x - mx
            val dy = p.y - my
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        val denom = sqrt(sxx * syy)
        return if (denom > 0.0) sxy / denom else null
    }

    fun efforts(analysis: RideAnalysis.RideAnalysisResult, ftp: Double): List<EffortSummary> {
        return analysis.intervals.filter { it.interval.kind == "work" }.map { ai ->
            val st = ai.stats
            val dur = st?.duration ?: 0
            val p = st?.avgPower
            EffortSummary(
                start = ai.interval.start,
                end = ai.interval.end,
                duration = dur,
                avgPower = p,
                pctFtp = if (p != null && ftp > 0.0) jsRoundInt(p / ftp * 100.0) else null,
                avgHr = st?.avgHr,
                avgCadence = st?.avgCadence,
                maxHr = st?.maxHr,
            )
        }
    }

    fun reps(analysis: RideAnalysis.RideAnalysisResult, ftp: Double): List<RepSummary> {
        val work = analysis.intervals.filter { it.interval.kind == "work" && it.stats?.avgPower != null }
        val firstPower = work.firstOrNull()?.stats?.avgPower
        return work.mapIndexed { idx, ai ->
            val p = ai.stats!!.avgPower!!
            val target = ai.interval.target
            val fade = if (firstPower != null && firstPower > 0) jsRoundDecimals((p - firstPower).toDouble() / firstPower * 100.0, 1) else null
            RepSummary(
                rep = ai.interval.rep ?: (idx + 1),
                avgPower = p,
                planned = target,
                pctTarget = if (target != null && target > 0.0) jsRoundInt(p / target * 100.0) else if (ftp > 0.0) jsRoundInt(p / ftp * 100.0) else null,
                fadePct = fade,
            )
        }
    }

    fun hrRecovery(
        samples: List<RideSample>,
        analysis: RideAnalysis.RideAnalysisResult,
        ftp: Double,
        pauses: List<PauseRange> = emptyList(),
    ): List<HrRecoveryItem> {
        val out = ArrayList<HrRecoveryItem>()
        for (ai in analysis.intervals) {
            if (ai.interval.kind != "work") continue
            val s = ai.interval.start ?: continue
            val e = ai.interval.end ?: continue
            if (e >= samples.size) continue
            val peak = ((max(s, e - 10)) until e).mapNotNull { samples[it].heartRate?.takeIf { h -> h > 0.0 } }.maxOrNull() ?: continue
            val at60 = (e + 60).takeIf { it < samples.size && pauses.none { p -> it >= p.start && it < p.end } }
                ?.let { idx -> samples[idx].heartRate?.takeIf { h -> h > 0.0 } }
            out.add(
                HrRecoveryItem(
                    start = s,
                    end = e,
                    peakHr = jsRoundInt(peak),
                    hrAt60s = at60?.let { jsRoundInt(it) },
                    drop60s = at60?.let { jsRoundInt(peak - it) },
                ),
            )
        }
        return out
    }

    fun rideCurve(
        samples: List<RideSample>,
        run: Boolean = false,
        pauses: List<PauseRange> = emptyList(),
    ): List<CurvePoint> {
        val pausedAt = BooleanArray(samples.size)
        for (p in pauses) for (t in max(0, p.start) until min(samples.size, p.end)) pausedAt[t] = true
        val active = samples.indices.filter { !pausedAt[it] }.map { i ->
            val v = if (run) samples[i].speed else samples[i].power
            v?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        }
        val out = ArrayList<CurvePoint>()
        for (w in CURVE_WINDOWS) {
            if (active.size < w) continue
            var sum = 0.0
            var best = 0.0
            for (i in active.indices) {
                sum += active[i]
                if (i >= w) sum -= active[i - w]
                if (i + 1 >= w) {
                    val avg = sum / w
                    if (avg > best) best = avg
                }
            }
            if (best > 0.0) out.add(CurvePoint(w, if (run) jsRoundDecimals(best, 3) else jsRoundInt(best).toDouble()))
        }
        return out
    }

    fun powerHr(
        samples: List<RideSample>,
        pauses: List<PauseRange> = emptyList(),
        window: Int = 30,
    ): List<PowerHrPoint> {
        val pausedAt = BooleanArray(samples.size)
        for (p in pauses) for (t in max(0, p.start) until min(samples.size, p.end)) pausedAt[t] = true
        val out = ArrayList<PowerHrPoint>()
        val w = max(1, window)
        var t = 0
        while (t + w <= samples.size) {
            var pSum = 0.0; var hSum = 0.0; var n = 0
            for (k in t until t + w) {
                if (pausedAt[k]) continue
                val p = samples[k].power
                val h = samples[k].heartRate
                if (p != null && p.isFinite() && h != null && h.isFinite() && h > 0.0) {
                    pSum += p; hSum += h; n++
                }
            }
            if (n >= w / 2) {
                out.add(PowerHrPoint(t, jsRoundDecimals(pSum / n, 1), jsRoundDecimals(hSum / n, 1)))
            }
            t += w
        }
        return out
    }

    private fun rollingMean(points: List<TrendPoint>, rollDays: Int, digits: Int = 2): List<TrendPoint> {
        // every ride of the day counts, also those listed after this one
        return points.map { p ->
            val from = LocalDates.addDays(p.day, -(rollDays - 1))
            val window = points.filter { it.day >= from && it.day <= p.day }
            p.copy(rolling = jsRoundDecimals(window.sumOf { it.value } / window.size, digits))
        }
    }

    private fun pos(v: Double?): Double? = v?.takeIf { it.isFinite() && it > 0.0 }

    private fun steadyVi(s: RideSummary): Boolean {
        val np = pos(s.np)
        val avg = pos(s.avgPower)
        return np == null || avg == null || np / avg <= Summary.STEADY_VI
    }

    /** Power per heartbeat (NP / average HR) of steady cycling rides: at least 30 min, IF at most 0.85, VI at most 1.10. */
    fun efficiency(summaries: List<RideSummary>, rollDays: Int = 28): List<TrendPoint> {
        val pts = summaries
            .filter {
                !it.hidden && Merge.isCycling(it) && pos(it.np) != null && pos(it.avgHr) != null &&
                    it.duration >= STEADY_MIN && (it.intensity ?: Double.MAX_VALUE) <= STEADY_IF && steadyVi(it)
            }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id, jsRoundDecimals(it.np!! / it.avgHr!!, 2), null) }
        return rollingMean(pts, rollDays)
    }

    /** Aerobic decoupling (%) of long steady cycling rides: at least 45 min, VI at most 1.10. */
    fun decouplingTrend(summaries: List<RideSummary>, rollDays: Int = 28): List<TrendPoint> {
        val pts = summaries
            .filter {
                !it.hidden && Merge.isCycling(it) && it.decoupling?.isFinite() == true &&
                    it.duration >= Summary.DECOUPLING_MIN && steadyVi(it)
            }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id, jsRoundDecimals(it.decoupling!!, 1), null) }
        return rollingMean(pts, rollDays, digits = 1)
    }

    data class DurabilityWeek(val week: String, val watts: Double?, val fresh: Double?, val pct: Double?)

    /**
     * Per week: the best [duration] s power after [kj] kJ of work, as a share of the fresh best at
     * that duration over the [freshDays] days up to that week.
     */
    fun durabilityTrend(
        summaries: List<RideSummary>,
        today: String,
        kj: Int = 1000,
        duration: Int = 300,
        weeks: Int = 52,
        freshDays: Int = 90,
    ): List<DurabilityWeek> {
        val key = "$kj:$duration"
        val rides = summaries.filter { !it.hidden && Merge.isCycling(it) }
        return weekStarts(today, weeks).map { week ->
            val end = minOf(LocalDates.addDays(week, 6), today)
            val from = LocalDates.addDays(end, -(freshDays - 1))
            val watts = rides.filter { it.day in week..end }.mapNotNull { pos(it.durability[key]) }.maxOrNull()
            val fresh = rides.filter { it.day in from..end }.mapNotNull { pos(it.best[duration]) }.maxOrNull()
            val pct = if (watts != null && fresh != null) jsRoundDecimals(min(100.0, watts / fresh * 100.0), 1) else null
            DurabilityWeek(week, watts, fresh, pct)
        }
    }

    private fun weekStarts(today: String, weeks: Int): List<String> {
        val current = LocalDates.weekStart(today)
        return (0 until weeks).map { LocalDates.addDays(current, -7 * (weeks - 1 - it)) }
    }

    data class ReadinessPair(val day: String, val id: String, val x: Double, val y: Double)

    private fun median(xs: List<Double>): Double {
        val s = xs.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    /**
     * That morning's HRV against the middle of its normal range (%), or the night's sleep (h), against
     * the ride's efficiency compared to the median of the comparable rides in the 42 days before it (%).
     * Comparable: steady rides of IF 0.60-0.80 only.
     */
    fun readinessPairs(
        summaries: List<RideSummary>,
        wellness: List<WellnessDay>,
        metric: String = "hrv",
        baseDays: Int = 42,
    ): List<ReadinessPair> {
        val rides = efficiency(summaries.filter { (it.intensity ?: 0.0) in 0.60..0.80 })
        val byDay = wellness.associateBy { it.day }
        val out = ArrayList<ReadinessPair>()
        for (r in rides) {
            val from = LocalDates.addDays(r.day, -baseDays)
            val before = rides.filter { it.day >= from && it.day < r.day }.map { it.value }
            if (before.size < 3) continue
            val night = byDay[r.day] ?: continue
            val x = if (metric == "sleep") {
                (pos(night.sleepSeconds) ?: pos(night.sleep)?.let { if (it <= 24.0) it * 3600.0 else it })?.let { jsRoundDecimals(it / 3600.0, 1) }
            } else {
                val hrv = pos(night.hrv)
                val range = if (hrv != null) Wellness.hrvRangeOn(wellness, r.day) else null
                val mid = range?.let { (it.low + it.high) / 2.0 } ?: 0.0
                if (hrv != null && mid > 0.0) jsRoundDecimals((hrv / mid - 1.0) * 100.0, 1) else null
            } ?: continue
            out.add(ReadinessPair(r.day, r.id, x, jsRoundDecimals((r.value / median(before) - 1.0) * 100.0, 1)))
        }
        return out
    }

    /** Easy (Z1-Z2), middle (Z3-Z5) and hard (Z6-Z7) seconds per week; cycling only, as the zones are against the cycling FTP. */
    fun polarised(summaries: List<RideSummary>, today: String, weeks: Int = 52): List<PolarisedWeek> {
        val byWeek = summaries.filter { !it.hidden && Merge.isCycling(it) && it.zoneSeconds.isNotEmpty() }
            .groupBy { LocalDates.weekStart(it.day) }
        return weekStarts(today, weeks).map { w ->
            var low = 0.0; var mid = 0.0; var high = 0.0
            for (s in byWeek[w].orEmpty()) {
                val z = s.zoneSeconds
                fun at(i: Int) = z.getOrElse(i) { 0.0 }
                low += at(0) + at(1)
                mid += at(2) + at(3) + at(4)
                high += at(5) + at(6)
            }
            PolarisedWeek(w, low, mid, high, low + mid + high)
        }
    }

    /** The last weeks' intensity split in a word: `polarised`, `pyramidal`, `threshold` or `base`; `none` under 30 min of zones. */
    fun classifyIntensity(summaries: List<RideSummary>, today: String, weeks: Int = 4): String {
        val rows = polarised(summaries, today, weeks)
        val total = rows.sumOf { it.total }
        if (total < 1800.0) return "none"
        val easy = rows.sumOf { it.low } / total
        val middle = rows.sumOf { it.mid } / total
        val hard = rows.sumOf { it.high } / total
        return when {
            middle >= 0.30 || middle > easy -> "threshold"
            hard >= 0.05 && hard >= middle && easy >= 0.60 -> "polarised"
            easy >= 0.85 && hard < 0.05 -> "base"
            easy > middle && middle > hard -> "pyramidal"
            hard >= middle && hard >= 0.05 -> "polarised"
            else -> "threshold"
        }
    }

    fun plannedDuration(workout: SimpleWorkout?): Int {
        if (workout == null) return 0
        return jsRoundInt(workout.intervals.sumOf { iv -> iv.duration ?: iv.steps.sumOf { it.duration } })
    }

    fun planCompliance(
        plan: List<PlanEntry>,
        summaries: List<RideSummary>,
        today: String,
        weeks: Int = 12,
        blockWeeks: Int = 4,
        ftp: Double = 250.0,
    ): ComplianceSummary {
        val from = LocalDates.addDays(LocalDates.weekStart(today), -7 * (blockWeeks - 1))
        val active = plan.filter { !it.deleted && it.workout != null && it.day >= from && it.day <= today }
        val done = active.count { Plan.planStatus(it, today) == "done" }
        val missed = active.count { Plan.planStatus(it, today) == "missed" }
        val due = done + missed
        val plannedTssTotal = active.sumOf { Plan.plannedTss(it.workout, ftp) ?: 0.0 }
        val doneTss = summaries.filter { !it.hidden && it.day >= from && it.day <= today }.sumOf { it.tss ?: 0.0 }
        return ComplianceSummary(
            weeks = weeks,
            blockWeeks = blockWeeks,
            done = done,
            missed = missed,
            due = due,
            pct = if (due > 0) jsRoundInt(done.toDouble() / due * 100.0) else null,
            loadPct = if (plannedTssTotal > 0.0) jsRoundInt(doneTss / plannedTssTotal * 100.0) else null,
        )
    }

    fun weightTrend(wellness: List<WellnessDay>, today: String, weeks: Int = 26): List<TrendPoint> {
        val from = LocalDates.addDays(today, -weeks * 7)
        val pts = wellness
            .filter { it.day >= from && it.day <= today && it.weight != null && it.weight > 0.0 }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id ?: it.day, it.weight!!, null) }
        return rollingMean(pts, 14)
    }

    fun weeklySummary(
        summaries: List<RideSummary>,
        plan: List<PlanEntry> = emptyList(),
        today: String,
        ftp: Double = 250.0,
    ): WeeklySummaryResult {
        val countable = Merge.countable(summaries)
        val thisMonday = LocalDates.weekStart(today)
        val lastMonday = LocalDates.addDays(thisMonday, -7)
        val lastSunday = LocalDates.addDays(thisMonday, -1)
        val fourWeeksAgo = LocalDates.addDays(thisMonday, -28)

        val thisWeek = countable.filter { it.day >= thisMonday && it.day <= today }
        val lastWeek = countable.filter { it.day >= lastMonday && it.day <= lastSunday }
        val prev4w = countable.filter { it.day >= fourWeeksAgo && it.day < thisMonday }

        val thisH = thisWeek.sumOf { it.duration } / 3600.0
        val thisT = thisWeek.sumOf { it.tss ?: 0.0 }
        val lastH = lastWeek.sumOf { it.duration } / 3600.0
        val lastT = lastWeek.sumOf { it.tss ?: 0.0 }
        val avg4wH = prev4w.sumOf { it.duration } / 3600.0 / 4.0
        val avg4wT = prev4w.sumOf { it.tss ?: 0.0 } / 4.0

        val tssMap = Load.dailyTss(countable)
        val startDay = LocalDates.addDays(today, -90)
        val pmcRows = Load.pmc(tssMap, startDay, today)
        val ctl = pmcRows.lastOrNull()?.ctl
        val prevCtl = pmcRows.getOrNull(max(0, pmcRows.size - 8))?.ctl
        val ctlDelta = if (ctl != null && prevCtl != null) jsRoundDecimals(ctl - prevCtl, 1) else null

        val compliance = planCompliance(plan, countable, today, weeks = 12, blockWeeks = 4, ftp = ftp)
        val items = ArrayList<String>()
        if (ctl != null && ctlDelta != null) {
            val move = if (abs(ctlDelta) < 0.5) TrainingStrings.get("wk.steady")
            else TrainingStrings.get("wk.ctlVs", mapOf("delta" to (if (ctlDelta > 0) "+$ctlDelta" else "$ctlDelta")))
            items.add(TrainingStrings.get("wk.fitness", mapOf("ctl" to jsRoundDecimals(ctl, 1), "move" to move)))
        }

        return WeeklySummaryResult(
            thisWeekHours = jsRoundDecimals(thisH, 2),
            thisWeekTss = jsRoundDecimals(thisT, 1),
            thisWeekCount = thisWeek.size,
            lastWeekHours = jsRoundDecimals(lastH, 2),
            lastWeekTss = jsRoundDecimals(lastT, 1),
            avg4wHours = jsRoundDecimals(avg4wH, 2),
            avg4wTss = jsRoundDecimals(avg4wT, 1),
            ctl = ctl?.let { jsRoundDecimals(it, 1) },
            ctlDelta = ctlDelta,
            compliance = compliance,
            items = items,
        )
    }
}
