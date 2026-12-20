package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.RideSummary
import fit.daft.training.model.TrainingStrings
import kotlin.math.abs

/**
 * Pure-Kotlin port of `src/training/rider-model.js`.
 * Upper convex hull in `(t, W = P * t)` over 2–20 min (`FIT_FROM = 120`, `FIT_TO = 1200`),
 * 5% envelope filter, power-space OLS `P = CP + W'/t`.
 */
object RiderModel {
    const val FIT_FROM: Int = 120
    const val FIT_TO: Int = 1200
    const val SHORT_MAX: Int = 300
    const val LONG_MIN: Int = 720
    const val WPRIME_MIN: Double = 5_000.0
    const val WPRIME_MAX: Double = 60_000.0
    const val OFFER_WPRIME: Double = 1_000.0
    const val OFFER_CP: Double = 0.03
    const val TREND_WEEKS: Int = 52

    data class MmpPoint(
        val watts: Double,
        val id: String,
        val day: String,
        val name: String? = null,
    )

    data class EffortPoint(
        val seconds: Int,
        val watts: Double,
        val id: String,
        val day: String,
        val name: String? = null,
    )

    data class CpFitResult(
        val ok: Boolean,
        val cp: Int? = null,
        val wprime: Int? = null,
        val r2: Double? = null,
        val points: List<EffortPoint> = emptyList(),
        val missing: String? = null,
        val whyKey: String? = null,
    )

    data class CpParams(val cp: Double, val wprime: Double)

    data class ModelSettings(
        val mode: String = "ask",
        val use: CpParams? = null,
        val table: String = "men",
    )

    data class CurrentModelResult(
        val fitted: CpFitResult,
        val effective: CpParams,
        val source: String,
        val offer: Boolean,
        val trend: List<CpTrendPoint>,
    )

    data class CpTrendPoint(
        val week: String,
        val cp: Int?,
        val wprime: Int?,
    )

    data class ProfileBar(
        val seconds: Int,
        val label: String,
        val watts: Double?,
        val wkg: Double?,
        val category: String?,
        val pct: Double?,
    )

    data class PowerProfileResult(
        val table: String,
        val bars: List<ProfileBar>,
        val note: String?,
    )

    val CATEGORIES: List<String> = listOf(
        "untrained", "fair", "moderate", "good", "veryGood", "excellent", "exceptional", "worldClass",
    )

    // Coggan W/kg reference thresholds: [5s, 60s, 300s, 1200s]
    val TABLES: Map<String, Map<Int, DoubleArray>> = mapOf(
        "men" to mapOf(
            5 to doubleArrayOf(10.0, 12.1, 14.3, 16.4, 18.6, 20.7, 22.9, 25.0),
            60 to doubleArrayOf(5.8, 6.7, 7.6, 8.5, 9.4, 10.3, 11.2, 12.1),
            300 to doubleArrayOf(2.5, 3.2, 3.9, 4.6, 5.3, 6.0, 6.7, 7.6),
            1200 to doubleArrayOf(2.1, 2.7, 3.3, 3.9, 4.5, 5.1, 5.7, 6.4),
        ),
        "women" to mapOf(
            5 to doubleArrayOf(8.0, 9.7, 11.4, 13.1, 14.8, 16.5, 18.2, 19.9),
            60 to doubleArrayOf(4.6, 5.3, 6.1, 6.8, 7.5, 8.2, 9.0, 9.7),
            300 to doubleArrayOf(2.0, 2.6, 3.2, 3.8, 4.4, 5.0, 5.6, 6.4),
            1200 to doubleArrayOf(1.7, 2.2, 2.7, 3.2, 3.7, 4.2, 4.7, 5.4),
        ),
    )

    fun meanMaximal(summaries: List<RideSummary>, today: String, days: Int = 90): Map<Int, MmpPoint?> {
        val from = if (days < 100_000) LocalDates.addDays(today, -(days - 1)) else ""
        val out = LinkedHashMap<Int, MmpPoint?>()
        for (d in Summary.DURATIONS) out[d] = null
        for (s in summaries) {
            if (s.day < from || s.day > today || !Merge.isCycling(s)) continue
            for (d in Summary.DURATIONS) {
                val w = s.best[d] ?: continue
                if (!w.isFinite() || w <= 0.0) continue
                val cur = out[d]
                if (cur == null || w > cur.watts || (w == cur.watts && s.day < cur.day)) {
                    out[d] = MmpPoint(w, s.id, s.day, s.name)
                }
            }
        }
        return out
    }

    private fun upperHullEdge(points: List<EffortPoint>): Pair<Double, Double>? {
        data class Pt(val t: Double, val w: Double)
        val sorted = points.sortedBy { it.seconds }.map { Pt(it.seconds.toDouble(), it.watts * it.seconds) }
        val hull = ArrayList<Pt>()
        for (p in sorted) {
            while (hull.size >= 2) {
                val a = hull[hull.size - 2]
                val b = hull[hull.size - 1]
                val cross = (b.t - a.t) * (p.w - a.w) - (b.w - a.w) * (p.t - a.t)
                if (cross >= 0.0) hull.removeAt(hull.lastIndex) else break
            }
            hull.add(p)
        }
        var bestCp = 0.0
        var bestWp = 0.0
        var bestSpans = false
        var bestSpan = -1.0
        var found = false
        for (i in 0 until hull.size - 1) {
            val a = hull[i]
            val b = hull[i + 1]
            val dt = b.t - a.t
            if (dt <= 0.0) continue
            val cp = (b.w - a.w) / dt
            val wp = a.w - cp * a.t
            if (!(cp > 0.0) || wp < WPRIME_MIN || wp > WPRIME_MAX) continue
            val spans = a.t <= SHORT_MAX && b.t >= LONG_MIN
            if (!found || (spans && !bestSpans) || (spans == bestSpans && dt > bestSpan)) {
                bestCp = cp
                bestWp = wp
                bestSpans = spans
                bestSpan = dt
                found = true
            }
        }
        return if (found) bestCp to bestWp else null
    }

    fun fitCp(mmp: Map<Int, MmpPoint?>): CpFitResult {
        val pts = Summary.DURATIONS
            .filter { it in FIT_FROM..FIT_TO }
            .mapNotNull { d -> mmp[d]?.let { EffortPoint(d, it.watts, it.id, it.day, it.name) } }
        if (pts.isEmpty()) {
            return CpFitResult(false, missing = TrainingStrings.get("rm.noPower"), whyKey = "rm.noPower")
        }
        if (pts.none { it.seconds <= SHORT_MAX }) {
            return CpFitResult(false, points = pts, missing = TrainingStrings.get("rm.needShort"), whyKey = "rm.needShort")
        }
        if (pts.none { it.seconds >= LONG_MIN }) {
            return CpFitResult(false, points = pts, missing = TrainingStrings.get("rm.needLong"), whyKey = "rm.needLong")
        }
        if (pts.size < 3) {
            return CpFitResult(false, points = pts, missing = TrainingStrings.get("rm.needMore"), whyKey = "rm.needMore")
        }

        val env = upperHullEdge(pts)
        val filtered = if (env != null) {
            pts.filter { it.watts >= (env.first + env.second / it.seconds) * 0.95 }
        } else {
            pts
        }
        val use = if (filtered.size >= 3) filtered else pts

        val xs = use.map { 1.0 / it.seconds }
        val ys = use.map { it.watts }
        val n = xs.size
        val mx = xs.sum() / n
        val my = ys.sum() / n
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - mx
            val dy = ys[i] - my
            sxx += dx * dx
            sxy += dx * dy
            syy += dy * dy
        }
        if (!(sxx > 0.0)) {
            return CpFitResult(false, points = use, missing = TrainingStrings.get("rm.needMore"), whyKey = "rm.needMore")
        }
        val wp = sxy / sxx
        val cp = my - wp * mx
        if (!(cp > 0.0) || wp < WPRIME_MIN || wp > WPRIME_MAX) {
            val wpStr = jsRoundDecimals(wp / 1000.0, 1).toString()
            return CpFitResult(
                false,
                points = use,
                missing = TrainingStrings.get("rm.noFit", mapOf("wp" to wpStr)),
                whyKey = "rm.noFit",
            )
        }
        val r2 = if (syy > 0.0) jsRoundDecimals((sxy * sxy) / (sxx * syy), 3) else 1.0
        return CpFitResult(
            ok = true,
            cp = jsRoundInt(cp),
            wprime = jsRoundInt(wp),
            r2 = r2,
            points = use,
        )
    }

    fun cpTrend(summaries: List<RideSummary>, today: String, weeks: Int = TREND_WEEKS): List<CpTrendPoint> {
        val current = LocalDates.weekStart(today)
        return (0 until weeks).map { i ->
            val week = LocalDates.addDays(current, -7 * (weeks - 1 - i))
            val end = minOf(LocalDates.addDays(week, 6), today)
            val fit = fitCp(meanMaximal(summaries, end, days = 90))
            CpTrendPoint(week, fit.cp, fit.wprime)
        }
    }

    fun cpChange(trend: List<CpTrendPoint>): Double? {
        val valid = trend.mapNotNull { it.cp }
        if (valid.size < 2) return null
        return (valid.last() - valid.first()).toDouble()
    }

    fun effective(
        fitted: CpFitResult,
        ftp: Double,
        typedWprime: Double = 20_000.0,
        settings: ModelSettings = ModelSettings(),
    ): CpParams {
        val baseWp = if (typedWprime.isFinite() && typedWprime > 0.0) typedWprime else 20_000.0
        if (settings.mode == "auto" && fitted.ok && fitted.cp != null && fitted.wprime != null) {
            return CpParams(fitted.cp.toDouble(), fitted.wprime.toDouble())
        }
        if (settings.use != null && settings.use.cp > 0.0 && settings.use.wprime > 0.0) {
            return settings.use
        }
        return CpParams(ftp, baseWp)
    }

    fun offer(fitted: CpParams, current: CpParams): Boolean {
        if (!(fitted.cp > 0.0) || !(fitted.wprime > 0.0)) return false
        val cpDiff = if (current.cp > 0.0) abs(fitted.cp - current.cp) / current.cp else 1.0
        val wpDiff = abs(fitted.wprime - current.wprime)
        return cpDiff > OFFER_CP || wpDiff > OFFER_WPRIME
    }

    fun powerProfile(
        summaries: List<RideSummary>,
        today: String,
        weight: Double? = null,
        table: String = "men",
        days: Int = 90,
    ): PowerProfileResult {
        val ref = TABLES[table] ?: TABLES.getValue("men")
        val mmp = meanMaximal(summaries, today, days)
        val labels = mapOf(5 to "5 s", 60 to "1 min", 300 to "5 min", 1200 to "20 min")
        val bars = listOf(5, 60, 300, 1200).map { sec ->
            val watts = mmp[sec]?.watts
            val wkg = if (watts != null && weight != null && weight > 0.0) jsRoundDecimals(watts / weight, 2) else null
            val thresholds = ref.getValue(sec)
            val catIdx = if (wkg != null) thresholds.indexOfLast { wkg >= it }.coerceAtLeast(0) else null
            val cat = catIdx?.let { CATEGORIES[it] }
            val pct = if (wkg != null) jsRoundDecimals((wkg / thresholds.last()) * 100.0, 1) else null
            ProfileBar(sec, labels.getValue(sec), watts, wkg, cat, pct)
        }
        return PowerProfileResult(if (table == "women") "women" else "men", bars, null)
    }

    fun currentModel(
        summaries: List<RideSummary>,
        today: String,
        ftp: Double,
        typedWprime: Double = 20_000.0,
        settings: ModelSettings = ModelSettings(),
    ): CurrentModelResult {
        val fitted = fitCp(meanMaximal(summaries, today))
        val eff = effective(fitted, ftp, typedWprime, settings)
        val source = when {
            settings.mode == "auto" && fitted.ok -> "auto"
            settings.use != null -> "accepted"
            else -> "manual"
        }
        val shouldOffer = settings.mode == "ask" && fitted.ok && fitted.cp != null && fitted.wprime != null &&
            offer(CpParams(fitted.cp.toDouble(), fitted.wprime.toDouble()), eff)
        return CurrentModelResult(
            fitted = fitted,
            effective = eff,
            source = source,
            offer = shouldOffer,
            trend = emptyList(),
        )
    }
}
