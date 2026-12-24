package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Sports

/**
 * Pure-Kotlin port of `src/training/progress.js`.
 * Volume counts all sports; kJ, power curve, FTP estimates, and power zones use cycling only.
 */
object Progress {
    val WINDOWS: IntArray = Summary.DURATIONS
    const val RECENT_DAYS: Int = 42
    val SPORT_GROUPS: List<String> = listOf("cycling", "running", "other")

    data class PartTotals(
        val count: Int,
        val hours: Double,
        val tss: Double,
    )

    data class VolumeTotals(
        val rides: Int,
        val hours: Double,
        val tss: Double,
        val kj: Double,
        val sports: Map<String, PartTotals>,
    )

    data class WeekVolume(
        val week: String,
        val totals: VolumeTotals,
    )

    data class WeekCompare(
        val current: VolumeTotals,
        val previous: VolumeTotals,
    )

    data class BestRef(val id: String, val day: String, val name: String?)

    data class CurveSet(
        val watts: List<Double?>,
        val wkg: List<Double?>,
        val from: List<BestRef?>,
    )

    data class PowerCurveResult(
        val windows: IntArray,
        val recent: CurveSet,
        val allTime: CurveSet,
        val priorSeason: CurveSet? = null,
    )

    data class FtpEffort(
        val seconds: Int,
        val watts: Double,
        val id: String,
        val day: String,
        val name: String?,
    )

    data class FtpEstimateRow(
        val week: String,
        val ftp: Double?,
        val factor: Double?,
        val from: FtpEffort?,
    )

    data class ZoneTotalRow(
        val period: String,
        val seconds: DoubleArray,
    )

    private fun finiteOrZero(x: Double?): Double = if (x != null && x.isFinite()) x else 0.0

    fun sportGroup(s: RideSummary): String = when {
        Merge.isCycling(s) -> "cycling"
        s.sport.lowercase().contains("run") -> "running"
        else -> "other"
    }

    private fun part(list: List<RideSummary>): PartTotals = PartTotals(
        count = list.size,
        hours = list.sumOf { finiteOrZero(it.duration) } / 3600.0,
        tss = list.sumOf { finiteOrZero(it.tss) },
    )

    private fun totals(list: List<RideSummary>): VolumeTotals {
        val all = part(list)
        val sports = SPORT_GROUPS.associateWith { g -> part(list.filter { sportGroup(it) == g }) }
        val kj = list.filter { Merge.isCycling(it) }.sumOf { finiteOrZero(it.kj) }
        return VolumeTotals(all.count, all.hours, all.tss, kj, sports)
    }

    private fun between(list: List<RideSummary>, from: String, to: String): List<RideSummary> =
        list.filter { it.day >= from && it.day <= to }

    private fun weekStarts(today: String, weeks: Int): List<String> {
        val current = LocalDates.weekStart(today)
        return List(weeks) { i -> LocalDates.addDays(current, -7 * (weeks - 1 - i)) }
    }

    fun weeklyVolume(summaries: List<RideSummary>, today: String, weeks: Int = 12): List<WeekVolume> =
        weekStarts(today, weeks).map { week ->
            WeekVolume(week, totals(between(summaries, week, LocalDates.addDays(week, 6))))
        }

    fun weekCompare(summaries: List<RideSummary>, today: String): WeekCompare {
        val monday = LocalDates.weekStart(today)
        val upTo = LocalDates.daysBetween(monday, today)
        val lastMonday = LocalDates.addDays(monday, -7)
        return WeekCompare(
            current = totals(between(summaries, monday, today)),
            previous = totals(between(summaries, lastMonday, LocalDates.addDays(lastMonday, upTo))),
        )
    }

    private fun bests(list: List<RideSummary>, weight: Double? = null): CurveSet {
        val watts = MutableList<Double?>(WINDOWS.size) { null }
        val wkg = MutableList<Double?>(WINDOWS.size) { null }
        val from = MutableList<BestRef?>(WINDOWS.size) { null }
        for (s in list) {
            WINDOWS.forEachIndexed { i, w ->
                val b = s.best[w]
                if (b != null && b.isFinite() && b > 0.0 && (watts[i] == null || b > watts[i]!!)) {
                    watts[i] = b
                    from[i] = BestRef(s.id, s.day, s.name)
                }
                val kg = when {
                    s.weight != null && s.weight > 0.0 -> s.weight
                    weight != null && weight > 0.0 -> weight
                    else -> null
                }
                if (b != null && b.isFinite() && b > 0.0 && kg != null) {
                    val ratio = b / kg
                    if (wkg[i] == null || ratio > wkg[i]!!) wkg[i] = ratio
                }
            }
        }
        return envelope(watts, wkg, from)
    }

    private fun envelope(
        watts: MutableList<Double?>,
        wkg: MutableList<Double?>,
        from: MutableList<BestRef?>,
    ): CurveSet {
        var w: Double? = null
        var k: Double? = null
        var ref: BestRef? = null
        for (i in WINDOWS.lastIndex downTo 0) {
            val wi = watts[i]
            if (wi != null) {
                if (w != null && wi < w) {
                    watts[i] = w
                    from[i] = ref
                } else {
                    w = wi
                    ref = from[i]
                }
            }
            val ki = wkg[i]
            if (ki != null) {
                if (k != null && ki < k) {
                    wkg[i] = k
                } else {
                    k = ki
                }
            }
        }
        return CurveSet(watts, wkg, from)
    }

    fun powerCurve(
        all: List<RideSummary>,
        today: String,
        recentDays: Int = RECENT_DAYS,
        compare: String = "all",
        weight: Double? = null,
        where: String = "all",
    ): PowerCurveResult {
        val summaries = all.filter { Merge.isCycling(it) && Sports.isWhere(it, where) }
        val seasonStart = "${today.take(4)}-01-01"
        val recent = bests(between(summaries, LocalDates.addDays(today, -(recentDays - 1)), today), weight)
        val allTime = bests(summaries.filter { it.day <= today }, weight)
        val prior = if (compare == "prior") bests(summaries.filter { it.day < seasonStart }, weight) else null
        return PowerCurveResult(WINDOWS, recent, allTime, prior)
    }

    private fun ftpEstimateDetail(list: List<RideSummary>, week: String): FtpEstimateRow {
        val b = bests(list)
        val i20 = WINDOWS.indexOf(1200)
        val i60 = WINDOWS.indexOf(3600)
        val b20 = b.watts[i20]
        val b60 = b.watts[i60]
        if (b20 == null && b60 == null) return FtpEstimateRow(week, null, null, null)
        val by20 = if (b20 == null) 0.0 else 0.95 * b20
        val use60 = b60 != null && b60 >= by20
        val sec = if (use60) 3600 else 1200
        val idx = if (use60) i60 else i20
        val factor = if (use60) 1.0 else 0.95
        val ref = b.from[idx]
        return FtpEstimateRow(
            week = week,
            ftp = if (use60) b60 else by20,
            factor = factor,
            from = ref?.let { FtpEffort(sec, b.watts[idx]!!, it.id, it.day, it.name) },
        )
    }

    fun ftpEstimates(all: List<RideSummary>, today: String, weeks: Int = 12): List<FtpEstimateRow> {
        val summaries = all.filter { Merge.isCycling(it) }
        return weekStarts(today, weeks).map { week ->
            val end = minOf(LocalDates.addDays(week, 6), today)
            ftpEstimateDetail(between(summaries, LocalDates.addDays(end, -(RECENT_DAYS - 1)), end), week)
        }
    }

    private fun sumZones(list: List<RideSummary>): DoubleArray {
        val seconds = DoubleArray(7)
        for (s in list) {
            s.zoneSeconds.forEachIndexed { i, x ->
                if (i < 7 && x.isFinite()) seconds[i] += x
            }
        }
        return seconds
    }

    fun zoneTotals(all: List<RideSummary>, today: String, by: String = "week", count: Int = 12): List<ZoneTotalRow> {
        val summaries = all.filter { Merge.isCycling(it) }
        if (by == "month") {
            val months = mutableListOf(LocalDates.monthStart(today))
            while (months.size < count) {
                months.add(0, LocalDates.monthStart(LocalDates.addDays(months.first(), -1)))
            }
            return months.mapIndexed { i, period ->
                val next = months.getOrNull(i + 1) ?: LocalDates.monthStart(LocalDates.addDays(period, 31))
                ZoneTotalRow(period, sumZones(summaries.filter { it.day >= period && it.day < next && it.day <= today }))
            }
        }
        return weekStarts(today, count).map { period ->
            ZoneTotalRow(period, sumZones(between(summaries, period, LocalDates.addDays(period, 6))))
        }
    }
}
