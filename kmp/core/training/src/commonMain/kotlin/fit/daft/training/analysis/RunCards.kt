package fit.daft.training.analysis

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary

/**
 * A run's extra cards on the activity page, as the web app's `analysis/run-insights.js`:
 * the run's best grade-adjusted speed against the 90 days before it, running dynamics by
 * gradient (first half against second) and the first third against the last.
 */
object RunCards {
    /** A gradient band: key (steep-down, down, flat, up, steep-up) and its test on the grade (decimal). */
    val GRADES: List<Pair<String, (Double) -> Boolean>> = listOf(
        "steep-down" to { g -> g < -0.06 },
        "down" to { g -> g >= -0.06 && g < -0.02 },
        "flat" to { g -> g >= -0.02 && g <= 0.02 },
        "up" to { g -> g > 0.02 && g <= 0.06 },
        "steep-up" to { g -> g > 0.06 },
    )

    /** A dynamics metric in the units runners read: unit, digits, and its value from one sample. */
    data class Metric(val unit: String, val digits: Int, val of: (RideSample) -> Double?)

    val METRICS: Map<String, Metric> = linkedMapOf(
        "cadence" to Metric("spm", 0) { s -> s.cadence?.takeIf { it.isFinite() && it > 0.0 }?.let { it * 2.0 } },
        "stepLength" to Metric("m", 2) { s -> s.stepLength?.takeIf { it.isFinite() && it > 0.0 }?.let { it / 1000.0 } },
        "stanceTime" to Metric("ms", 0) { s -> s.stanceTime?.takeIf { it.isFinite() && it > 0.0 } },
        "verticalRatio" to Metric("%", 1) { s -> s.verticalRatio?.takeIf { it.isFinite() && it > 0.0 } },
    )

    /** A gradient band needs half a minute of running to count. */
    private const val MIN_SECONDS = 30

    data class Before(val speed: Double, val day: String, val name: String?)

    /** [run] and [before] per [durations] (m/s); a longer best counts for every shorter time too. */
    data class PaceCurve(val durations: List<Int>, val run: List<Double?>, val before: List<Before?>)

    data class GradeBand(val key: String, val seconds: Int, val values: Map<String, Pair<Double?, Double?>>)

    data class GradeResult(val bands: List<GradeBand>, val has: Map<String, Boolean>)

    /** key: gap (m/s), hr, ef (m/min per bpm) or a [METRICS] key; better: "up" or "down"; change in %. */
    data class ThirdsRow(val key: String, val better: String, val first: Double, val last: Double, val change: Double)

    /** A run's intervals with their pace from the distance covered (s/km), as the web app's withPace. */
    fun withPace(result: RideAnalysis.RideAnalysisResult, samples: List<RideSample>): RideAnalysis.RideAnalysisResult {
        fun at(i: Int): Double? {
            for (k in i downTo 0) samples.getOrNull(k)?.distance?.takeIf { it.isFinite() }?.let { return it }
            return null
        }
        return result.copy(
            intervals = result.intervals.map { ai ->
                val st = ai.stats ?: return@map ai
                val start = ai.interval.start ?: return@map ai
                val end = ai.interval.end ?: return@map ai
                val d0 = at(start)
                val d1 = at(minOf(samples.size - 1, end - 1))
                if (d0 != null && d1 != null && d1 > d0 && st.duration > 0) ai.copy(stats = st.copy(pace = st.duration / (d1 - d0) * 1000.0)) else ai
            },
        )
    }

    private fun inPause(t: Int, pauses: List<PauseRange>) = pauses.any { t >= it.start && t < it.end }

    private fun mean(xs: List<Double>): Double? = if (xs.isEmpty()) null else xs.sum() / xs.size

    /** Moving samples: not paused, with a speed a runner moves at. */
    private fun movingIndex(samples: List<RideSample>, run: RunAnalysis.RunAnalysisResult, pauses: List<PauseRange>): List<Int> {
        val gap = run.series.gap
        return samples.indices.filter { i -> !inPause(i, pauses) && (gap.getOrNull(i) ?: -1.0).let { it.isFinite() && it >= 0.5 } }
    }

    fun paceCurve(
        samples: List<RideSample>,
        run: RunAnalysis.RunAnalysisResult,
        summaries: List<RideSummary> = emptyList(),
        day: String? = null,
        id: String? = null,
        pauses: List<PauseRange> = emptyList(),
    ): PaceCurve {
        val gap = run.series.gap
        val idx = movingIndex(samples, run, pauses)
        val curve = RunAnalysis.RUN_DURATIONS
        val best = RunAnalysis.bestMeans(idx.map { gap[it] }, curve)
        val from = day?.let { LocalDates.addDays(it, -90) }
        val before = curve.map { d ->
            var top: Before? = null
            for (s in summaries) {
                if (s.id == id || s.hidden || !Regex("run").containsMatchIn(s.sport ?: "") || day == null || s.day >= day || s.day < from!!) continue
                val v = s.bestGap[d] ?: continue
                if (v.isFinite() && (top == null || v > top.speed)) top = Before(v, s.day, s.name)
            }
            top
        }.toMutableList()
        val mine = curve.map { best[it] }.toMutableList()
        for (i in curve.size - 2 downTo 0) {
            val next = mine[i + 1]
            if (next != null && (mine[i] == null || next > mine[i]!!)) mine[i] = next
            val nb = before[i + 1]
            if (nb != null && (before[i] == null || nb.speed > before[i]!!.speed)) before[i] = nb
        }
        return PaceCurve(curve.toList(), mine, before)
    }

    /** Per gradient band, each metric's mean in the first and the second half (null under 30 s), and the seconds there. */
    fun dynamicsByGrade(samples: List<RideSample>, run: RunAnalysis.RunAnalysisResult, pauses: List<PauseRange> = emptyList()): GradeResult {
        val grade = run.series.grade
        val idx = movingIndex(samples, run, pauses)
        val half = idx.getOrNull(idx.size / 2) ?: 0
        val has = METRICS.mapValues { (_, m) -> idx.any { m.of(samples[it]) != null } }
        val bands = GRADES.map { (key, test) ->
            val inBand = idx.filter { i -> grade.getOrNull(i)?.let { it.isFinite() && test(it) } == true }
            val parts = listOf(inBand.filter { it < half }, inBand.filter { it >= half })
            val values = METRICS.mapValues { (_, m) ->
                val v = parts.map { p ->
                    val xs = p.mapNotNull { m.of(samples[it]) }
                    if (xs.size >= MIN_SECONDS) mean(xs)?.let { jsRoundDecimals(it, m.digits + 1) } else null
                }
                v[0] to v[1]
            }
            GradeBand(key, inBand.size, values)
        }
        return GradeResult(bands, has)
    }

    /** The first and the last third of the moving time (15 min or more); rows where both have a value. */
    fun thirds(samples: List<RideSample>, run: RunAnalysis.RunAnalysisResult, pauses: List<PauseRange> = emptyList()): List<ThirdsRow> {
        val gap = run.series.gap
        val idx = movingIndex(samples, run, pauses)
        if (idx.size < 15 * 60) return emptyList()
        val n = idx.size / 3
        val parts = listOf(idx.subList(0, n), idx.subList(idx.size - n, idx.size))
        fun of(part: List<Int>, f: (Int) -> Double?): Double? {
            val xs = part.mapNotNull { f(it)?.takeIf { v -> v.isFinite() } }
            return if (xs.size >= n * 0.5) mean(xs) else null
        }
        val rows = ArrayList<Triple<String, String, List<Double?>>>()
        val g = parts.map { p -> of(p) { gap[it] } }
        val h = parts.map { p -> of(p) { i -> samples[i].heartRate?.takeIf { it > 0.0 } } }
        rows += Triple("gap", "up", g)
        rows += Triple("hr", "down", h)
        rows += Triple("ef", "up", g.indices.map { k -> if (g[k] != null && h[k] != null) g[k]!! * 60.0 / h[k]!! else null })
        for ((key, m) in METRICS) {
            rows += Triple(key, if (key == "stanceTime" || key == "verticalRatio") "down" else "up", parts.map { p -> of(p) { m.of(samples[it]) } })
        }
        return rows.filter { (_, _, v) -> v.all { it != null } }.map { (key, better, v) ->
            ThirdsRow(key, better, v[0]!!, v[1]!!, jsRoundDecimals((v[1]!! - v[0]!!) / v[0]!! * 100.0, 1))
        }
    }
}
