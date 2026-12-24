package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Sports
import fit.daft.training.model.TrainingStrings
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin port of `src/training/run-progress.js`, `src/training/run-threshold.js`,
 * and `src/training/running.js`.
 */
object RunningProgress {
    const val RECENT_DAYS: Int = 42
    const val FLAT: Double = 15.0
    const val MIN_SECONDS: Double = 15.0 * 60.0
    const val ROLLING_DAYS: Int = 28
    const val CS_FROM: Int = 180
    const val CS_TO: Int = 1200
    const val CP_FROM: Int = 120
    const val CP_TO: Int = 1200
    const val LONG_FROM_KM: Double = 13.0
    const val DECOUPLING_RUN: Double = 45.0 * 60.0
    const val SPIKE: Double = 10.0

    val SHAPE_NEEDED: Map<Int, Double> = mapOf(
        5000 to 0.0,
        10_000 to 0.17,
        21_097 to 0.425,
        42_195 to 1.0,
    )
    val RACES: List<Pair<Int, String>> = listOf(
        5000 to "5 km",
        10_000 to "10 km",
        21_097 to "Half marathon",
        42_195 to "Marathon",
    )
    val BEST_DISTANCES: List<Pair<Int, String>> = listOf(
        1000 to "1 km",
        5000 to "5 km",
        10_000 to "10 km",
        21_097 to "Half marathon",
    )

    data class FormMetricMeta(
        val label: String,
        val unit: String,
        val digits: Int,
        val up: Boolean,
        val bands: DoubleArray?,
    )

    val FORM_METRICS: Map<String, FormMetricMeta> = mapOf(
        "cadence" to FormMetricMeta("Cadence", "spm", 0, true, doubleArrayOf(183.0, 174.0, 164.0, 153.0)),
        "stanceTime" to FormMetricMeta("Ground contact", "ms", 0, false, doubleArrayOf(218.0, 248.0, 277.0, 308.0)),
        "verticalRatio" to FormMetricMeta("Vertical ratio", "%", 1, false, doubleArrayOf(6.1, 7.4, 8.6, 10.1)),
        "stepLength" to FormMetricMeta("Step length", "m", 2, true, null),
    )
    private val BANDS = listOf("purple", "blue", "green", "orange", "red")

    data class SpeedPoint(val seconds: Int, val speed: Double)
    data class CurveEntry(val speed: Double, val id: String, val day: String, val name: String?)
    data class PaceCurveResult(val durations: IntArray, val recent: List<CurveEntry?>, val allTime: List<CurveEntry?>)
    data class CriticalSpeedResult(val cs: Double, val dprime: Int, val pace: Int)
    data class RunningCpResult(val device: String? = null, val cp: Int? = null, val wprime: Int? = null, val runs: Int = 0, val missing: String? = null)
    data class CsTrendRow(val week: String, val cs: Double?, val dprime: Int?, val pace: Int?)
    data class EffortVdot(val vdot: Double, val metres: Int, val seconds: Double, val day: String? = null, val name: String? = null)
    data class VdotTrendRow(val week: String, val vdot: Double?, val effort: EffortVdot?)
    data class VdotTrendResult(val points: List<VdotTrendRow>, val hrMax: Double?, val factor: Double)
    data class MarathonShapeResult(val shape: Double, val weeklyKm: Double, val weeklyTarget: Int, val longTarget: Double, val long: Double)
    data class PredictionRow(val metres: Int, val label: String, val seconds: Int?, val ready: Double?)
    data class EfficiencyRow(val day: String, val id: String, val name: String?, val ef: Double, val score: Double?, val speed: Double, val avgHr: Double, val efRolling: Double?, val scoreRolling: Double?)
    data class DecouplingRow(val day: String, val id: String, val name: String?, val decoupling: Double, val rolling: Double?)
    data class RunLoadRow(val day: String, val tss: Double, val ctl: Double, val atl: Double)
    data class SpikeRow(val day: String, val id: String, val name: String?, val km: Double, val longest: Double, val pct: Int?, val spike: Boolean)
    data class SpikesResult(val runs: List<SpikeRow>, val longest30: Double, val cap: Double?)
    data class ConsistencyResult(val weeks: Int, val weeksRun: Int, val perWeek: Double, val longestBreak: Int?, val sinceLast: Int?, val streak: Int)
    data class FormRunRow(val day: String, val id: String, val name: String?, val value: Double, val raw: Double, val speed: Double, val rolling: Double?)
    data class FormTrendResult(val pace: Int?, val slope: Double?, val runs: List<FormRunRow>)
    data class ThresholdPaceResult(val pace: Int, val speed: Double, val runs: Int, val r2: Double)
    data class WeeklyRunningRow(val week: String, val km: Double, val hours: Double, val runs: Int, val climb: Int)
    data class BestRunRef(val seconds: Double, val day: String, val id: String, val name: String?)
    data class BestRunRow(val metres: Int, val label: String, val recent: BestRunRef?, val ever: BestRunRef?)

    private fun isRun(s: RideSummary): Boolean = !s.hidden && s.sport.lowercase().contains("run")
    private fun groundPace(s: RideSummary): Boolean {
        val sub = Sports.subSportOf(s)
        return sub != "treadmill" && sub != "virtual"
    }

    private fun round(x: Double, d: Int = 0): Double = jsRoundDecimals(x, d)

    fun runs(summaries: List<RideSummary>): List<RideSummary> =
        summaries.filter { isRun(it) && it.day.isNotEmpty() }
            .sortedWith(compareBy<RideSummary> { it.day }.thenBy { it.start })

    fun runSpeed(s: RideSummary): Double? {
        if (!groundPace(s)) return null
        if (s.gapSpeed != null && s.gapSpeed.isFinite() && s.gapSpeed > 0.0) return s.gapSpeed
        val dist = s.distance ?: return null
        if (!(dist > 0.0) || !(s.duration > 0.0)) return null
        if (Sports.subSportOf(s)?.contains("trail") == true) return null
        val gain = s.elevationGain
        if (gain != null && gain.isFinite() && gain / (dist / 1000.0) > FLAT) return null
        if (gain == null && s.source != "fit") return null
        return dist / s.duration
    }

    private fun weekStarts(today: String, weeks: Int): List<String> {
        val current = LocalDates.weekStart(today)
        return List(weeks) { i -> LocalDates.addDays(current, -7 * (weeks - 1 - i)) }
    }

    private fun <T> rollingMean(list: List<T>, dayOf: (T) -> String, valueOf: (T) -> Double, days: Int = ROLLING_DAYS): List<Double?> =
        list.mapIndexed { i, p ->
            val from = LocalDates.addDays(dayOf(p), -(days - 1))
            var sum = 0.0
            var n = 0
            var j = i
            while (j >= 0 && dayOf(list[j]) >= from) {
                sum += valueOf(list[j])
                n++
                j--
            }
            if (n > 0) sum / n else null
        }

    private fun bestsOf(list: List<RideSummary>, field: String): List<CurveEntry?> {
        val durations = RunAnalysis.RUN_DURATIONS
        val out = MutableList<CurveEntry?>(durations.size) { null }
        val maxVal = if (field == "bestRunPower") 2000.0 else 10.0
        for (s in list) {
            val map = when (field) {
                "bestPace" -> s.bestPace
                "bestRunPower" -> s.bestRunPower
                else -> s.bestGap
            }
            durations.forEachIndexed { i, d ->
                val v = map[d] ?: return@forEachIndexed
                if (v.isFinite() && v > 0.0 && v < maxVal && (out[i] == null || v > out[i]!!.speed)) {
                    out[i] = CurveEntry(v, s.id, s.day, s.name)
                }
            }
        }
        var carry: CurveEntry? = null
        for (i in out.lastIndex downTo 0) {
            val cur = out[i]
            if (cur != null && (carry == null || cur.speed >= carry.speed)) {
                carry = cur
            } else if (carry != null && cur != null) {
                out[i] = carry
            }
        }
        return out
    }

    fun paceCurve(
        summaries: List<RideSummary>,
        today: String,
        recentDays: Int = RECENT_DAYS,
        field: String = "bestGap",
    ): PaceCurveResult {
        val list = runs(summaries).filter { groundPace(it) && it.day <= today }
        val from = LocalDates.addDays(today, -(recentDays - 1))
        return PaceCurveResult(
            durations = RunAnalysis.RUN_DURATIONS,
            recent = bestsOf(list.filter { it.day >= from }, field),
            allTime = bestsOf(list, field),
        )
    }

    private fun csPoints(points: List<SpeedPoint>): List<SpeedPoint> =
        points.filter { it.speed.isFinite() && it.speed > 0.0 && it.seconds in CS_FROM..CS_TO }

    fun csMissing(points: List<SpeedPoint>): String? {
        val pts = csPoints(points)
        return when {
            pts.isEmpty() -> TrainingStrings.get("rp.csMiss.none")
            pts.none { it.seconds <= 300 } -> TrainingStrings.get("rp.csMiss.short")
            pts.none { it.seconds >= 600 } -> TrainingStrings.get("rp.csMiss.long")
            pts.size < 3 -> TrainingStrings.get("rp.csMiss.more")
            else -> null
        }
    }

    private data class WorkPt(val seconds: Double, val work: Double)
    private data class EnvEdge(val slope: Double, val intercept: Double, val spans: Boolean, val span: Double)

    private fun envelopeEdge(points: List<WorkPt>, shortMax: Double, longMin: Double, lo: Double, hi: Double): EnvEdge? {
        val hull = ArrayList<WorkPt>()
        for (p in points.sortedBy { it.seconds }) {
            while (hull.size >= 2) {
                val a = hull[hull.size - 2]
                val b = hull[hull.size - 1]
                val cross = (b.seconds - a.seconds) * (p.work - a.work) - (b.work - a.work) * (p.seconds - a.seconds)
                if (cross >= 0.0) hull.removeAt(hull.lastIndex) else break
            }
            hull.add(p)
        }
        var best: EnvEdge? = null
        for (i in 0 until hull.size - 1) {
            val a = hull[i]
            val b = hull[i + 1]
            val dt = b.seconds - a.seconds
            if (dt <= 0.0) continue
            val slope = (b.work - a.work) / dt
            val intercept = a.work - slope * a.seconds
            if (!(slope > 0.0) || intercept < lo || intercept > hi) continue
            val spans = a.seconds <= shortMax && b.seconds >= longMin
            if (best == null || (spans && !best.spans) || (spans == best.spans && dt > best.span)) {
                best = EnvEdge(slope, intercept, spans, dt)
            }
        }
        return best
    }

    fun criticalSpeed(points: List<SpeedPoint>): CriticalSpeedResult? {
        if (csMissing(points) != null) return null
        val all = csPoints(points)
        val env = envelopeEdge(all.map { WorkPt(it.seconds.toDouble(), it.speed * it.seconds) }, 300.0, 600.0, 30.0, 600.0)
        val near = if (env != null) all.filter { it.speed >= (env.slope + env.intercept / it.seconds) * 0.95 } else all
        val pts = if (near.size >= 3) near else all
        val n = pts.size
        val ts = pts.map { it.seconds.toDouble() }
        val ds = pts.map { it.speed * it.seconds }
        val mx = ts.sum() / n
        val my = ds.sum() / n
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            sxx += (ts[i] - mx).pow(2)
            sxy += (ts[i] - mx) * (ds[i] - my)
        }
        if (!(sxx > 0.0)) return null
        val cs = sxy / sxx
        val dprime = my - cs * mx
        if (cs !in 1.5..7.0 || dprime !in 30.0..600.0) return null
        return CriticalSpeedResult(round(cs, 3), jsRoundInt(dprime), jsRoundInt(1000.0 / cs))
    }

    fun runningCp(summaries: List<RideSummary>, today: String, days: Int = 90): RunningCpResult {
        val from = LocalDates.addDays(today, -(days - 1))
        val list = runs(summaries).filter { it.day <= today && it.day >= from && it.bestRunPower.isNotEmpty() }
        if (list.isEmpty()) return RunningCpResult(missing = "No runs with power in the last 90 days.")
        val count = LinkedHashMap<String?, Int>()
        for (s in list) count[s.runPowerDevice] = (count[s.runPowerDevice] ?: 0) + 1
        val device = count.entries.maxByOrNull { it.value }?.key
        val b = bestsOf(list.filter { it.runPowerDevice == device }, "bestRunPower")
        val pts = RunAnalysis.RUN_DURATIONS.toList().mapIndexedNotNull { i, sec ->
            val w = b[i]?.speed ?: return@mapIndexedNotNull null
            if (sec in CP_FROM..CP_TO) SpeedPoint(sec, w) else null
        }
        if (pts.none { it.seconds <= 300 }) return RunningCpResult(device = device, missing = "A hard run with power of 2 to 5 minutes.")
        if (pts.none { it.seconds >= 600 }) return RunningCpResult(device = device, missing = "A hard run with power of 10 to 20 minutes.")
        if (pts.size < 3) return RunningCpResult(device = device, missing = "Hard runs with power at three durations between 2 and 20 minutes at least.")
        val env = envelopeEdge(pts.map { WorkPt(it.seconds.toDouble(), it.speed * it.seconds) }, 300.0, 600.0, 1000.0, 60_000.0)
        val near = if (env != null) pts.filter { it.speed >= (env.slope + env.intercept / it.seconds) * 0.95 } else pts
        val use = if (near.size >= 2) near else pts
        val xs = use.map { 1.0 / it.seconds }
        val ys = use.map { it.speed }
        val n = xs.size
        val mx = xs.sum() / n
        val my = ys.sum() / n
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            sxx += (xs[i] - mx).pow(2)
            sxy += (xs[i] - mx) * (ys[i] - my)
        }
        val wprime = if (sxx > 0.0) sxy / sxx else 0.0
        val cp = my - wprime * mx
        if (!(cp > 50.0 && cp < 800.0) || wprime !in 1000.0..60_000.0) {
            return RunningCpResult(device = device, missing = "The efforts with power give no plausible CP yet.")
        }
        return RunningCpResult(device = device, cp = jsRoundInt(cp), wprime = jsRoundInt(wprime), runs = list.size)
    }

    fun csTrend(summaries: List<RideSummary>, today: String, weeks: Int = 12, windowDays: Int = 56): List<CsTrendRow> {
        val list = runs(summaries).filter { groundPace(it) }
        return weekStarts(today, weeks).map { week ->
            val end = minOf(LocalDates.addDays(week, 6), today)
            val from = LocalDates.addDays(end, -(windowDays - 1))
            val b = bestsOf(list.filter { it.day <= end && it.day >= from }, "bestGap")
            val cs = criticalSpeed(RunAnalysis.RUN_DURATIONS.toList().mapIndexedNotNull { i, s -> b[i]?.let { SpeedPoint(s, it.speed) } })
            CsTrendRow(week, cs?.cs, cs?.dprime, cs?.pace)
        }
    }

    private fun vo2At(v: Double): Double = -4.60 + 0.182258 * v + 0.000104 * v * v
    private fun shareFor(min: Double): Double = 0.8 + 0.1894393 * exp(-0.012778 * min) + 0.2989558 * exp(-0.1932605 * min)

    fun vdot(metres: Double, seconds: Double): Double? {
        if (!(metres > 0.0) || !(seconds > 0.0)) return null
        val m = seconds / 60.0
        return vo2At(metres / m) / shareFor(m)
    }

    fun raceTime(v: Double, metres: Double): Int? {
        if (!v.isFinite() || v <= 0.0) return null
        var lo = 60.0
        var hi = 60.0 * 60.0 * 24.0
        repeat(60) {
            val mid = (lo + hi) / 2.0
            val vm = vdot(metres, mid) ?: 0.0
            if (vm > v) lo = mid else hi = mid
        }
        return jsRoundInt((lo + hi) / 2.0)
    }

    private fun maxHrOf(list: List<RideSummary>, today: String): Double? {
        val from = LocalDates.addDays(today, -365)
        return list.filter { it.day >= from && it.day <= today && it.maxHr != null && it.maxHr > 120.0 && it.maxHr <= 220.0 }
            .maxOfOrNull { it.maxHr!! }
    }

    fun effectiveVdot(s: RideSummary, hrMax: Double): Double? {
        val v = runSpeed(s) ?: return null
        val avgHr = s.avgHr ?: return null
        if (!(s.duration >= MIN_SECONDS) || !(avgHr > 0.0) || !(hrMax > 0.0)) return null
        val pct = avgHr / hrMax
        if (pct < 0.6 || pct > 1.0) return null
        val share = (pct - 0.2812) / 0.7085
        val out = vo2At(v * 60.0) / share
        return if (out in 20.0..90.0) out else null
    }

    fun effortVdot(s: RideSummary): EffortVdot? {
        if (!groundPace(s) || s.bestEfforts.isEmpty()) return null
        var best: EffortVdot? = null
        for ((m, t) in s.bestEfforts) {
            if (m < 1609 || !(t > 0.0)) continue
            val v = vdot(m.toDouble(), t) ?: continue
            if (best == null || v > best.vdot) best = EffortVdot(v, m, t)
        }
        return best
    }

    private fun correction(list: List<RideSummary>, today: String, hrMax: Double): Double {
        val from = LocalDates.addDays(today, -365)
        var factor: Double? = null
        for (s in list) {
            if (s.day < from || s.day > today) continue
            val e = effortVdot(s) ?: continue
            val eff = effectiveVdot(s, hrMax) ?: continue
            val dist = s.distance ?: continue
            if (!(dist > 0.0) || e.metres < 0.8 * dist) continue
            val f = e.vdot / eff
            if (factor == null || f > factor) factor = f
        }
        return if (factor == null) 1.0 else factor.coerceIn(0.85, 1.10)
    }

    fun vdotTrend(summaries: List<RideSummary>, today: String, weeks: Int = 12, hrMax: Double? = null): VdotTrendResult {
        val list = runs(summaries).filter { it.day <= today }
        val maxHr = if (hrMax != null && hrMax > 0.0) hrMax else maxHrOf(list, today)
        val factor = if (maxHr != null) correction(list, today, maxHr) else 1.0
        val points = weekStarts(today, weeks).map { week ->
            val end = minOf(LocalDates.addDays(week, 6), today)
            val from = LocalDates.addDays(end, -29)
            var sum = 0.0
            var w = 0.0
            for (s in list) {
                if (s.day < from || s.day > end) continue
                val v = if (maxHr != null) effectiveVdot(s, maxHr) else null
                if (v != null) {
                    sum += v * s.duration
                    w += s.duration
                }
            }
            val efFrom = LocalDates.addDays(end, -89)
            var best: EffortVdot? = null
            for (s in list) {
                if (s.day < efFrom || s.day > end) continue
                val e = effortVdot(s) ?: continue
                if (best == null || e.vdot > best.vdot) best = e.copy(day = s.day, name = s.name)
            }
            VdotTrendRow(
                week = week,
                vdot = if (w > 0.0) round((sum / w) * factor, 1) else null,
                effort = best?.copy(vdot = round(best.vdot, 1)),
            )
        }
        return VdotTrendResult(points, maxHr, round(factor, 3))
    }

    fun marathonShape(summaries: List<RideSummary>, today: String, v: Double): MarathonShapeResult? {
        if (!v.isFinite() || v <= 0.0) return null
        val list = runs(summaries).filter { it.day <= today }
        val weeklyTarget = v.pow(1.135)
        val longTarget = 12.0 * ln(v / 4.0) - 5.0
        val from = LocalDates.addDays(today, -26 * 7 + 1)
        val km = list.filter { it.day >= from }.sumOf { (it.distance ?: 0.0) / 1000.0 }
        val weeklyKm = km / 26.0
        var long = 0.0
        for (s in list) {
            val age = LocalDates.daysBetween(s.day, today)
            val d = (s.distance ?: 0.0) / 1000.0
            if (age < 0 || age >= 70 || d <= LONG_FROM_KM) continue
            long += ((d - LONG_FROM_KM) / max(1.0, longTarget - LONG_FROM_KM)).pow(2) * (1.0 - age / 70.0)
        }
        long = min(1.0, long)
        val shape = (2.0 / 3.0) * (weeklyKm / weeklyTarget) + (1.0 / 3.0) * long
        return MarathonShapeResult(
            shape = round(shape, 3),
            weeklyKm = round(weeklyKm, 1),
            weeklyTarget = jsRoundInt(weeklyTarget),
            longTarget = round(longTarget, 1),
            long = round(long, 2),
        )
    }

    fun predictions(v: Double, shape: Double? = null): List<PredictionRow> {
        if (!v.isFinite() || v <= 0.0) return emptyList()
        return RACES.map { (metres, label) ->
            val need = SHAPE_NEEDED.getValue(metres)
            val ready = when {
                shape == null -> null
                need == 0.0 -> 1.0
                else -> min(1.0, shape / need)
            }
            PredictionRow(metres, label, raceTime(v, metres.toDouble()), ready?.let { round(it, 2) })
        }
    }

    fun efficiencyTrend(summaries: List<RideSummary>): List<EfficiencyRow> {
        data class Item(val s: RideSummary, val v: Double)
        val list = runs(summaries).mapNotNull { s ->
            val v = runSpeed(s) ?: return@mapNotNull null
            if (s.duration >= MIN_SECONDS && (s.avgHr ?: 0.0) > 0.0) Item(s, v) else null
        }
        val base = list.mapIndexed { i, (s, v) ->
            val avgHr = s.avgHr!!
            val pace = if (s.ngp != null && s.ngp > 0.0 && groundPace(s)) s.ngp else v
            val from = LocalDates.addDays(s.day, -RECENT_DAYS)
            val prior = list.subList(0, i).filter { it.s.day >= from && it.s.day < s.day }
            var score: Double? = null
            if (prior.size >= 5) {
                val n = prior.size
                val mx = prior.sumOf { it.v } / n
                val my = prior.sumOf { it.s.avgHr!! } / n
                var sxx = 0.0
                var sxy = 0.0
                for (p in prior) {
                    sxx += (p.v - mx).pow(2)
                    sxy += (p.v - mx) * (p.s.avgHr!! - my)
                }
                val slope = if (sxx > 0.0) sxy / sxx else 0.0
                val expected = if (slope > 0.0) my + slope * (v - mx) else my * (v / mx).pow(0.5)
                if (expected > 0.0) score = round((expected / avgHr) * 100.0, 1)
            }
            EfficiencyRow(s.day, s.id, s.name, round((pace * 60.0) / avgHr, 3), score, v, avgHr, null, null)
        }
        val efRoll = rollingMean(base, { it.day }, { it.ef })
        val scored = base.filter { it.score != null }
        val scRoll = rollingMean(scored, { it.day }, { it.score!! })
        val scMap = scored.mapIndexed { idx, row -> row.id to scRoll[idx] }.toMap()
        return base.mapIndexed { i, row ->
            row.copy(
                efRolling = efRoll[i]?.let { round(it, 3) },
                scoreRolling = scMap[row.id]?.let { round(it, 1) },
            )
        }
    }

    fun decouplingTrend(summaries: List<RideSummary>): List<DecouplingRow> {
        val list = runs(summaries).filter {
            it.runDecoupling != null && (it.movingSeconds?.toDouble() ?: it.duration) >= DECOUPLING_RUN && groundPace(it)
        }
        val roll = rollingMean(list, { it.day }, { it.runDecoupling!! })
        return list.mapIndexed { i, s ->
            DecouplingRow(s.day, s.id, s.name, s.runDecoupling!!, roll[i]?.let { round(it, 1) })
        }
    }

    fun runLoad(summaries: List<RideSummary>, today: String, days: Int = 365): List<RunLoadRow> {
        val list = runs(summaries)
        val start = LocalDates.addDays(today, -(days - 1))
        val warm = LocalDates.addDays(start, -126)
        val byDay = HashMap<String, Double>()
        for (s in list) {
            if (s.day >= warm && s.day <= today && s.tss != null && s.tss.isFinite()) {
                byDay[s.day] = (byDay[s.day] ?: 0.0) + s.tss
            }
        }
        var ctl = 0.0
        var atl = 0.0
        val out = ArrayList<RunLoadRow>(days)
        var d = warm
        while (d <= today) {
            val tss = byDay[d] ?: 0.0
            ctl += (tss - ctl) / 42.0
            atl += (tss - atl) / 7.0
            if (d >= start) out.add(RunLoadRow(d, tss, round(ctl, 1), round(atl, 1)))
            d = LocalDates.addDays(d, 1)
        }
        return out
    }

    fun spikes(summaries: List<RideSummary>, today: String, days: Int = 90): SpikesResult {
        val list = runs(summaries).filter { (it.distance ?: 0.0) > 0.0 && it.day <= today }
        val from = LocalDates.addDays(today, -(days - 1))
        fun longestBefore(day: String, start: Long): Double {
            val lo = LocalDates.addDays(day, -30)
            var m = 0.0
            for (s in list) {
                if (s.day >= lo && (s.day < day || (s.day == day && s.start < start)) && s.distance!! > m) {
                    m = s.distance
                }
            }
            return m
        }
        val rows = list.filter { it.day >= from }.map { s ->
            val longest = longestBefore(s.day, s.start)
            val pct = if (longest > 0.0) (s.distance!! / longest - 1.0) * 100.0 else null
            SpikeRow(
                day = s.day,
                id = s.id,
                name = s.name,
                km = round(s.distance!! / 1000.0, 1),
                longest = round(longest / 1000.0, 1),
                pct = pct?.let { jsRoundInt(it) },
                spike = pct != null && pct > SPIKE,
            )
        }
        val lo = LocalDates.addDays(today, -29)
        val longest30 = list.filter { it.day >= lo }.maxOfOrNull { it.distance!! } ?: 0.0
        return SpikesResult(
            runs = rows,
            longest30 = round(longest30 / 1000.0, 1),
            cap = if (longest30 > 0.0) round(longest30 * (1.0 + SPIKE / 100.0) / 1000.0, 1) else null,
        )
    }

    fun consistency(summaries: List<RideSummary>, today: String, weeks: Int = 12): ConsistencyResult {
        val list = runs(summaries).filter { it.day <= today }
        val starts = weekStarts(today, weeks)
        val counts = starts.map { w ->
            val end = LocalDates.addDays(w, 6)
            list.count { it.day >= w && it.day <= end }
        }
        val from = LocalDates.addDays(today, -89)
        val days = list.filter { it.day >= from }.map { it.day }.distinct().sorted()
        var longestBreak = 0
        for (i in 1 until days.size) {
            longestBreak = max(longestBreak, LocalDates.daysBetween(days[i - 1], days[i]) - 1)
        }
        val last = list.lastOrNull()?.day
        var streak = 0
        for (i in counts.lastIndex downTo 0) {
            if (counts[i] > 0) streak++
            else if (i == counts.lastIndex) continue
            else break
        }
        return ConsistencyResult(
            weeks = weeks,
            weeksRun = counts.count { it > 0 },
            perWeek = round(counts.sum().toDouble() / weeks, 1),
            longestBreak = if (days.size > 1) longestBreak else null,
            sinceLast = last?.let { LocalDates.daysBetween(it, today) },
            streak = streak,
        )
    }

    fun formBand(metric: String, value: Double?): String? {
        val m = FORM_METRICS[metric] ?: return null
        val bands = m.bands ?: return null
        if (value == null || !value.isFinite()) return null
        val idx = bands.indexOfFirst { b -> if (m.up) value > b else value < b }
        return BANDS[if (idx == -1) 4 else idx]
    }

    fun formTrend(summaries: List<RideSummary>, metric: String, today: String, days: Int = 365): FormTrendResult {
        val from = LocalDates.addDays(today, -(days - 1))
        data class Item(val s: RideSummary, val v: Double, val speed: Double)
        val list = runs(summaries).mapNotNull { s ->
            if (!groundPace(s) || s.day < from || s.day > today) return@mapNotNull null
            val v = when (metric) {
                "cadence" -> s.dynamics?.cadence
                "stanceTime" -> s.dynamics?.stanceTime
                "verticalRatio" -> s.dynamics?.verticalRatio
                "stepLength" -> s.dynamics?.stepLength
                else -> null
            } ?: return@mapNotNull null
            if (!(v > 0.0)) return@mapNotNull null
            val sp = s.avgSpeed?.takeIf { it > 0.0 } ?: if ((s.distance ?: 0.0) > 0.0 && s.duration > 0.0) s.distance!! / s.duration else return@mapNotNull null
            if (sp <= 1.5 || sp >= 7.0) return@mapNotNull null
            Item(s, v, sp)
        }
        if (list.isEmpty()) return FormTrendResult(null, null, emptyList())
        val speeds = list.map { it.speed }.sorted()
        val ref = speeds[speeds.size / 2]
        var slope = 0.0
        if (list.size >= 8) {
            val n = list.size
            val mx = list.sumOf { it.speed } / n
            val my = list.sumOf { it.v } / n
            var sxx = 0.0
            var sxy = 0.0
            for (p in list) {
                sxx += (p.speed - mx).pow(2)
                sxy += (p.speed - mx) * (p.v - my)
            }
            slope = if (sxx > 0.0) sxy / sxx else 0.0
        }
        val d = FORM_METRICS[metric]?.digits ?: 1
        val base = list.map { p ->
            FormRunRow(
                day = p.s.day,
                id = p.s.id,
                name = p.s.name,
                value = round(p.v - slope * (p.speed - ref), d + 1),
                raw = p.v,
                speed = p.speed,
                rolling = null,
            )
        }
        val roll = rollingMean(base, { it.day }, { it.value })
        return FormTrendResult(
            pace = jsRoundInt(1000.0 / ref),
            slope = slope,
            runs = base.mapIndexed { i, r -> r.copy(rolling = roll[i]?.let { round(it, d + 1) }) },
        )
    }

    // --- run-threshold.js ---------------------------------------------------

    fun estimateThresholdPace(summaries: List<RideSummary>, lthr: Double?, today: String): ThresholdPaceResult? {
        if (lthr == null || !lthr.isFinite() || lthr <= 0.0) return null
        val from = LocalDates.addDays(today, -120)
        val pts = ArrayList<Pair<Double, Double>>()
        for (s in summaries) {
            if (!isRun(s) || !Sports.paceComparable(s) || s.day < from) continue
            val avgHr = s.avgHr ?: continue
            if (s.duration < MIN_SECONDS || avgHr <= 0.0) continue
            var speed = s.gapSpeed?.takeIf { it.isFinite() && it > 0.0 }
            if (speed == null && (s.distance ?: 0.0) > 0.0) {
                val gain = s.elevationGain
                if (gain != null && gain.isFinite() && gain / (s.distance!! / 1000.0) > FLAT) continue
                speed = s.distance!! / s.duration
            }
            if (speed == null || speed < 1.5 || speed > 7.0) continue
            pts.add(avgHr to speed)
        }
        if (pts.size < 5) return null
        val n = pts.size
        val mx = pts.sumOf { it.first } / n
        val my = pts.sumOf { it.second } / n
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for ((x, y) in pts) {
            sxx += (x - mx).pow(2)
            sxy += (x - mx) * (y - my)
            syy += (y - my).pow(2)
        }
        if (!(sxx > 0.0) || !(syy > 0.0)) return null
        val slope = sxy / sxx
        val r2 = (sxy * sxy) / (sxx * syy)
        if (slope <= 0.0 || r2 < 0.3) return null
        val maxHr = pts.maxOf { it.first }
        if (lthr > maxHr + 12.0) return null
        val speed = my + slope * (lthr - mx)
        if (speed < 2.0 || speed > 7.0) return null
        return ThresholdPaceResult(jsRoundInt(1000.0 / speed), round(speed, 3), n, round(r2, 2))
    }

    private val PACE_REGEX = Regex("""^(\d{1,2})[:.,'](\d{1,2})$""")

    fun parsePace(text: String?): Int? {
        val m = PACE_REGEX.matchEntire(text?.trim().orEmpty()) ?: return null
        val mins = m.groupValues[1].toIntOrNull() ?: return null
        val secs = m.groupValues[2].toIntOrNull() ?: return null
        if (secs >= 60) return null
        val total = mins * 60 + secs
        return if (total in 150..900) total else null
    }

    // --- running.js ---------------------------------------------------------

    fun weeklyRunning(summaries: List<RideSummary>, today: String, weeks: Int = 52): List<WeeklyRunningRow> {
        val starts = weekStarts(today, weeks)
        val km = DoubleArray(weeks)
        val hours = DoubleArray(weeks)
        val count = IntArray(weeks)
        val climb = DoubleArray(weeks)
        val indexByWeek = starts.withIndex().associate { (i, w) -> w to i }
        for (s in summaries) {
            if (!isRun(s) || s.day.isEmpty()) continue
            val i = indexByWeek[LocalDates.weekStart(s.day)] ?: continue
            km[i] += (s.distance ?: 0.0) / 1000.0
            hours[i] += s.duration / 3600.0
            climb[i] += s.elevationGain ?: 0.0
            count[i] += 1
        }
        return starts.mapIndexed { i, w ->
            WeeklyRunningRow(w, round(km[i], 1), round(hours[i], 2), count[i], jsRoundInt(climb[i]))
        }
    }

    fun bestRuns(summaries: List<RideSummary>, today: String, days: Int = 90): List<BestRunRow> {
        val from = LocalDates.addDays(today, -days)
        return BEST_DISTANCES.mapNotNull { (metres, label) ->
            var recent: BestRunRef? = null
            var ever: BestRunRef? = null
            for (s in summaries) {
                if (!isRun(s) || !Sports.paceComparable(s)) continue
                val t = s.bestEfforts[metres] ?: continue
                if (!(t > 0.0)) continue
                val entry = BestRunRef(t, s.day, s.id, s.name)
                if (ever == null || t < ever.seconds) ever = entry
                if (s.day >= from && (recent == null || t < recent.seconds)) recent = entry
            }
            ever?.let { BestRunRow(metres, label, recent, it) }
        }
    }
}
