package fit.daft.training.analysis

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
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
    private val CURVE_WINDOWS = intArrayOf(5, 15, 30, 60, 120, 300, 600, 1200, 1800, 3600)

    data class EffortSummary(
        val start: Int?,
        val end: Int?,
        val duration: Int,
        val avgPower: Int?,
        val pctFtp: Int?,
        val avgHr: Int?,
        val avgCadence: Int?,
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

    private fun rollingMean(points: List<TrendPoint>, rollDays: Int): List<TrendPoint> {
        return points.mapIndexed { i, p ->
            val from = LocalDates.addDays(p.day, -(rollDays - 1))
            var sum = 0.0
            var n = 0
            var j = i
            while (j >= 0 && points[j].day >= from) {
                sum += points[j].value
                n++
                j--
            }
            p.copy(rolling = if (n > 0) jsRoundDecimals(sum / n, 2) else null)
        }
    }

    fun efficiency(summaries: List<RideSummary>, rollDays: Int = 28): List<TrendPoint> {
        val pts = summaries
            .filter { !it.hidden && it.ef != null && it.ef > 0.0 }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id, it.ef!!, null) }
        return rollingMean(pts, rollDays)
    }

    fun decouplingTrend(summaries: List<RideSummary>, rollDays: Int = 28): List<TrendPoint> {
        val pts = summaries
            .filter { !it.hidden && it.decoupling != null }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id, it.decoupling!!, null) }
        return rollingMean(pts, rollDays)
    }

    fun durabilityTrend(
        summaries: List<RideSummary>,
        today: String,
        kj: Int = 1000,
        duration: Int = 300,
        weeks: Int = 52,
    ): List<TrendPoint> {
        val from = LocalDates.addDays(today, -weeks * 7)
        val key = "$kj:$duration"
        val pts = summaries
            .filter { !it.hidden && it.day >= from && it.day <= today && it.durability.containsKey(key) }
            .sortedBy { it.day }
            .map { TrendPoint(it.day, it.id, it.durability[key]!!, null) }
        return rollingMean(pts, 28)
    }

    fun readinessPairs(
        summaries: List<RideSummary>,
        wellness: List<WellnessDay>,
        metric: String = "hrv",
        minRides: Int = 12,
    ): List<XYPoint> {
        val byDay = wellness.associateBy { it.day }
        val pairs = ArrayList<XYPoint>()
        for (s in summaries) {
            if (s.hidden || s.ef == null || !(s.ef > 0.0)) continue
            val w = byDay[s.day] ?: continue
            val x = when (metric) {
                "hrv" -> w.hrv
                "rhr" -> w.rhr ?: w.restingHR
                "sleep" -> w.sleepSeconds ?: w.sleep
                "bodyBattery" -> w.bodyBattery
                else -> w.hrv
            } ?: continue
            pairs.add(XYPoint(x, s.ef))
        }
        return if (pairs.size >= minRides) pairs else emptyList()
    }

    fun polarised(summaries: List<RideSummary>, today: String, weeks: Int = 52): List<PolarisedWeek> {
        val current = LocalDates.weekStart(today)
        val out = (0 until weeks).map { i ->
            val w = LocalDates.addDays(current, -7 * (weeks - 1 - i))
            val end = LocalDates.addDays(w, 6)
            var low = 0.0; var mid = 0.0; var high = 0.0
            for (s in summaries) {
                if (s.hidden || s.day < w || s.day > end) continue
                val z = s.zoneSeconds
                if (z.size >= 7) {
                    low += z[0] + z[1]
                    mid += z[2] + z[3]
                    high += z[4] + z[5] + z[6]
                } else if (s.duration > 0.0) {
                    low += s.duration
                }
            }
            PolarisedWeek(w, low, mid, high, low + mid + high)
        }
        return out
    }

    fun classifyIntensity(summaries: List<RideSummary>, today: String, weeks: Int = 4): String {
        val rows = polarised(summaries, today, weeks)
        val low = rows.sumOf { it.low }
        val mid = rows.sumOf { it.mid }
        val high = rows.sumOf { it.high }
        val total = low + mid + high
        if (!(total > 0.0)) return "none"
        val pLow = low / total
        val pMid = mid / total
        val pHigh = high / total
        return when {
            pLow >= 0.7 && pHigh > pMid -> "polarised"
            pMid >= 0.35 -> "pyramidal-tempo"
            pLow >= 0.75 -> "base"
            else -> "mixed"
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
