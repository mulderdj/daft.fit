package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.training.model.RideSummary

/**
 * What the rider did in a year, or altogether: sums, months or years, the race against last year
 * and the records. Counts the same activities and loads as Progress, up to today.
 */
object Totals {
    enum class Period { THIS_YEAR, LAST_YEAR, OVERALL }

    data class Sum(
        val count: Int = 0,
        val meters: Double = 0.0,
        val seconds: Double = 0.0,
        val climb: Double = 0.0,
        val load: Double = 0.0,
    )

    /** One month (`2026-03`) or year (`2026`): its sum and the metres of each sport group. */
    data class Bar(val key: String, val sum: Sum, val meters: Map<String, Double>)

    /** Metres so far at the end of each week of the year, as `MM-dd`; null after today. */
    data class Race(val days: List<String>, val now: List<Double?>, val before: List<Double?>)

    data class Records(
        val longestRide: RideSummary? = null,
        val longestRun: RideSummary? = null,
        val mostClimbing: RideSummary? = null,
        /** The Monday it started on, and what was done in it. */
        val biggestWeek: Pair<String, Sum>? = null,
    ) {
        val isEmpty: Boolean get() = longestRide == null && longestRun == null && mostClimbing == null && biggestWeek == null
    }

    data class View(
        val period: Period,
        val year: Int,
        val sum: Sum,
        /** This year: the metres up to the same day last year. */
        val before: Double?,
        val bars: List<Bar>,
        val race: Race?,
        val records: Records,
        /** The day of the first activity that counts. */
        val since: String?,
    )

    fun sum(list: List<RideSummary>): Sum = Sum(
        count = list.size,
        meters = list.sumOf { ok(it.distance) },
        seconds = list.sumOf { ok(it.duration) },
        climb = list.sumOf { ok(it.elevationGain) },
        load = list.sumOf { ok(it.tss) },
    )

    /** @param sport a group of [Progress.SPORT_GROUPS], or null for all */
    fun of(all: List<RideSummary>, today: String, period: Period, sport: String? = null): View {
        val rides = all.filter { !it.hidden && it.day.length >= 10 && it.day <= today && (sport == null || Progress.sportGroup(it) == sport) }
        val thisYear = today.take(4).toInt()
        val year = if (period == Period.LAST_YEAR) thisYear - 1 else thisYear
        val byYear = rides.groupBy { it.day.take(4) }
        fun inYear(y: Int) = byYear[y.toString().padStart(4, '0')].orEmpty()
        val here = if (period == Period.OVERALL) rides else inYear(year)
        val before = if (period == Period.THIS_YEAR) inYear(year - 1) else emptyList()
        val since = rides.minOfOrNull { it.day }
        val bars = if (period == Period.OVERALL) {
            val first = since?.take(4)?.toInt() ?: thisYear
            (first..thisYear).map { y -> bar("$y", inYear(y)) }
        } else {
            val byMonth = here.groupBy { it.day.take(7) }
            (1..12).map { m -> "$year-${m.toString().padStart(2, '0')}".let { bar(it, byMonth[it].orEmpty()) } }
        }
        return View(
            period = period,
            year = year,
            sum = sum(here),
            before = before.takeIf { it.isNotEmpty() }?.let { l -> sum(l.filter { it.day.drop(5) <= today.drop(5) }).meters },
            bars = bars,
            race = if (period == Period.THIS_YEAR && inYear(year - 1).isNotEmpty()) race(here, inYear(year - 1), today) else null,
            records = records(here),
            since = since,
        )
    }

    private fun bar(key: String, list: List<RideSummary>) =
        Bar(key, sum(list), Progress.SPORT_GROUPS.associateWith { g -> list.filter { Progress.sportGroup(it) == g }.sumOf { ok(it.distance) } })

    private fun race(now: List<RideSummary>, before: List<RideSummary>, today: String): Race {
        // Any year does: only the days in it count.
        val days = (0..51).map { LocalDates.addDays("2001-01-01", it * 7 + 6).drop(5) } + "12-31"
        val upTo = today.drop(5)
        fun until(list: List<RideSummary>, day: String) = list.filter { it.day.drop(5) <= day }.sumOf { ok(it.distance) }
        return Race(
            days = days,
            // The running week ends today.
            now = days.mapIndexed { i, d -> if (i > 0 && days[i - 1] >= upTo) null else until(now, d) },
            before = days.map { until(before, it) },
        )
    }

    private fun records(list: List<RideSummary>): Records {
        fun longest(group: String) = list.filter { Progress.sportGroup(it) == group && ok(it.distance) > 0 }.maxByOrNull { ok(it.distance) }
        return Records(
            longestRide = longest("cycling"),
            longestRun = longest("running"),
            mostClimbing = list.filter { ok(it.elevationGain) > 0 }.maxByOrNull { ok(it.elevationGain) },
            biggestWeek = list.groupBy { LocalDates.weekStart(it.day) }.mapValues { sum(it.value) }.filterValues { it.meters > 0 }.maxByOrNull { it.value.meters }?.toPair(),
        )
    }

    private fun ok(v: Double?): Double = v?.takeIf { it.isFinite() && it > 0 } ?: 0.0
}
