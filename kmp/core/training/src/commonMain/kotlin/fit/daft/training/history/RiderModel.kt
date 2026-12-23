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
        val whyParams: Map<String, Any?> = emptyMap(),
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

    /** The profile's last row is the FTP, not a best over a duration. */
    const val PROFILE_FTP: Int = 0

    // Lower bounds of each category, W/kg: the CTS classification chart, based on Allen & Coggan's power profile.
    val TABLES: Map<String, Map<Int, DoubleArray>> = mapOf(
        "men" to mapOf(
            5 to doubleArrayOf(0.0, 11.0, 12.5, 14.5, 16.5, 18.3, 20.5, 22.0),
            60 to doubleArrayOf(0.0, 5.3, 6.0, 7.0, 8.1, 9.0, 10.0, 10.9),
            300 to doubleArrayOf(0.0, 3.0, 3.5, 4.1, 4.7, 5.4, 6.3, 7.1),
            PROFILE_FTP to doubleArrayOf(0.0, 2.5, 3.0, 3.5, 4.0, 4.5, 5.3, 6.0),
        ),
        "women" to mapOf(
            5 to doubleArrayOf(0.0, 8.6, 10.1, 11.7, 13.1, 14.9, 16.6, 18.5),
            60 to doubleArrayOf(0.0, 4.0, 4.6, 5.4, 6.1, 6.9, 7.9, 8.8),
            300 to doubleArrayOf(0.0, 2.5, 2.9, 3.4, 3.9, 4.5, 5.1, 5.7),
            PROFILE_FTP to doubleArrayOf(0.0, 2.3, 2.6, 3.1, 3.5, 3.9, 4.7, 5.3),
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
        val use = if (filtered.size >= 2) filtered else pts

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
                whyParams = mapOf("wp" to wpStr),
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

    data class CpChange(val cp: Int, val wprime: Int, val dCp: Int, val dWprime: Int)

    /** How CP and W′ moved over the last [weeks] weeks; null when either end has no fit. */
    fun cpChange(trend: List<CpTrendPoint>, weeks: Int = 6): CpChange? {
        val last = trend.lastOrNull() ?: return null
        val base = trend.getOrNull(trend.lastIndex - weeks) ?: return null
        return CpChange(last.cp ?: return null, last.wprime ?: return null, last.cp - (base.cp ?: return null), last.wprime - (base.wprime ?: return null))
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

    /** Where a value sits on a table: the category's index plus how far into it (0-1). */
    private fun place(wkg: Double, bounds: DoubleArray): Pair<Int, Double> {
        var i = bounds.lastIndex
        while (i > 0 && wkg < bounds[i]) i--
        val frac = if (i < bounds.lastIndex) (wkg - bounds[i]) / (bounds[i + 1] - bounds[i]) else 0.5
        return i to i + frac.coerceIn(0.0, 1.0)
    }

    fun powerProfile(
        summaries: List<RideSummary>,
        today: String,
        weight: Double? = null,
        table: String = "men",
        days: Int = 90,
        ftp: Double? = null,
    ): PowerProfileResult {
        val ref = TABLES[table] ?: TABLES.getValue("men")
        val mmp = meanMaximal(summaries, today, days)
        val bars = listOf(5 to "5 s", 60 to "1 min", 300 to "5 min", PROFILE_FTP to "FTP").map { (sec, label) ->
            val watts = if (sec == PROFILE_FTP) ftp?.takeIf { it.isFinite() && it > 0.0 } else mmp[sec]?.watts
            val wkg = if (watts != null && weight != null && weight > 0.0) watts / weight else null
            val at = wkg?.let { place(it, ref.getValue(sec)) }
            ProfileBar(
                seconds = sec,
                label = label,
                watts = watts,
                wkg = wkg?.let { jsRoundDecimals(it, 2) },
                category = at?.let { CATEGORIES[it.first] },
                pct = at?.let { jsRoundDecimals(it.second / CATEGORIES.size * 100.0, 1) },
            )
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
