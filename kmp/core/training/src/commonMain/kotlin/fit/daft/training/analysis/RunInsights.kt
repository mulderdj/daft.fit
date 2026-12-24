package fit.daft.training.analysis

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import kotlin.math.abs

/**
 * Pure-Kotlin port of `src/analysis/run-insights.js`.
 */
object RunInsights {
    val GRADES: List<Triple<String, Double, Double>> = listOf(
        Triple("downhill", Double.NEGATIVE_INFINITY, -0.02),
        Triple("flat", -0.02, 0.02),
        Triple("uphill", 0.02, Double.POSITIVE_INFINITY),
    )

    val METRICS: List<String> = listOf("cadence", "stanceTime", "verticalRatio", "stepLength")
    val CURVE: IntArray = intArrayOf(15, 30, 60, 120, 180, 300, 600, 1200, 1800, 3600)

    data class PaceCurvePoint(
        val seconds: Int,
        val speed: Double,
        val pace: Double?,
        val bestEver: Double?,
        val isRecord: Boolean,
    )

    data class GradeDynamicsBucket(
        val key: String,
        val seconds: Int,
        val cadence: Double?,
        val stanceTime: Double?,
        val verticalRatio: Double?,
        val stepLength: Double?,
        val gapSpeed: Double?,
        val avgHr: Double?,
    )

    data class ThirdSummary(
        val index: Int,
        val seconds: Int,
        val gapSpeed: Double?,
        val pace: Double?,
        val avgHr: Double?,
        val cadence: Double?,
        val stanceTime: Double?,
        val verticalRatio: Double?,
        val stepLength: Double?,
    )

    private fun isPaused(t: Int, pauses: List<PauseRange>): Boolean =
        pauses.any { t >= it.start && t < it.end }

    fun runPaceCurve(
        run: RunAnalysis.RunAnalysisResult,
        summaries: List<RideSummary> = emptyList(),
        day: String? = null,
        id: String? = null,
    ): List<PaceCurvePoint> {
        val others = summaries.filter { !it.hidden && it.id != id && (day == null || it.day <= day) }
        return CURVE.toList().mapNotNull { sec ->
            val sp = run.bestGap[sec] ?: return@mapNotNull null
            if (!(sp > 0.0)) return@mapNotNull null
            var bestEver: Double? = null
            for (s in others) {
                val v = s.bestGap[sec]
                if (v != null && v > 0.0 && (bestEver == null || v > bestEver)) bestEver = v
            }
            PaceCurvePoint(
                seconds = sec,
                speed = sp,
                pace = RunAnalysis.paceOf(sp),
                bestEver = bestEver,
                isRecord = bestEver != null && sp > bestEver,
            )
        }
    }

    fun dynamicsByGrade(
        samples: List<RideSample>,
        run: RunAnalysis.RunAnalysisResult,
        pauses: List<PauseRange> = emptyList(),
    ): List<GradeDynamicsBucket> {
        val grade = run.series.grade
        val gap = run.series.gap
        return GRADES.map { (key, lo, hi) ->
            var sec = 0
            val cad = ArrayList<Double>()
            val gct = ArrayList<Double>()
            val vr = ArrayList<Double>()
            val sl = ArrayList<Double>()
            val gp = ArrayList<Double>()
            val hr = ArrayList<Double>()
            for (i in samples.indices) {
                if (isPaused(i, pauses)) continue
                val g = grade.getOrNull(i) ?: continue
                if (g < lo || g >= hi) continue
                val s = samples[i]
                sec++
                s.cadence?.takeIf { it > 0.0 }?.let { cad.add(it) }
                s.stanceTime?.takeIf { it > 0.0 }?.let { gct.add(it) }
                s.verticalRatio?.takeIf { it > 0.0 }?.let { vr.add(it) }
                s.stepLength?.takeIf { it > 0.0 }?.let { sl.add(it) }
                gap.getOrNull(i)?.takeIf { it >= RunAnalysis.MOVING }?.let { gp.add(it) }
                s.heartRate?.takeIf { it > 0.0 }?.let { hr.add(it) }
            }
            GradeDynamicsBucket(
                key = key,
                seconds = sec,
                cadence = cad.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                stanceTime = gct.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                verticalRatio = vr.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                stepLength = sl.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 2) },
                gapSpeed = gp.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 3) },
                avgHr = hr.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
            )
        }
    }

    fun thirds(
        samples: List<RideSample>,
        run: RunAnalysis.RunAnalysisResult,
        pauses: List<PauseRange> = emptyList(),
    ): List<ThirdSummary> {
        val active = samples.indices.filter { !isPaused(it, pauses) }
        if (active.size < 3) return emptyList()
        val gap = run.series.gap
        val size = active.size / 3
        return (0..2).map { idx ->
            val from = idx * size
            val to = if (idx == 2) active.size else (idx + 1) * size
            val slice = active.subList(from, to)
            val gp = slice.mapNotNull { gap.getOrNull(it)?.takeIf { v -> v >= RunAnalysis.MOVING } }
            val hr = slice.mapNotNull { samples[it].heartRate?.takeIf { v -> v > 0.0 } }
            val cad = slice.mapNotNull { samples[it].cadence?.takeIf { v -> v > 0.0 } }
            val gct = slice.mapNotNull { samples[it].stanceTime?.takeIf { v -> v > 0.0 } }
            val vr = slice.mapNotNull { samples[it].verticalRatio?.takeIf { v -> v > 0.0 } }
            val sl = slice.mapNotNull { samples[it].stepLength?.takeIf { v -> v > 0.0 } }
            val avgGap = gp.takeIf { it.isNotEmpty() }?.average()
            ThirdSummary(
                index = idx + 1,
                seconds = slice.size,
                gapSpeed = avgGap?.let { jsRoundDecimals(it, 3) },
                pace = avgGap?.let { RunAnalysis.paceOf(it)?.let { p -> jsRoundDecimals(p, 1) } },
                avgHr = hr.takeIf { it.isNotEmpty() }?.let { jsRoundInt(it.average()).toDouble() },
                cadence = cad.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                stanceTime = gct.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                verticalRatio = vr.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 1) },
                stepLength = sl.takeIf { it.isNotEmpty() }?.let { jsRoundDecimals(it.average(), 2) },
            )
        }
    }
}
