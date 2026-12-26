package fit.daft.sync.social

import fit.daft.domain.date.LocalDates
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Progress
import fit.daft.training.history.Season
import fit.daft.training.history.Totals
import fit.daft.training.history.Wellness
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Works out a rider's own [RiderCard], every part of it; [CardParts.cut] decides what leaves the device. */
object RiderFigures {
    const val WEEKS: Int = 12
    val POWER_SECONDS: List<Int> = listOf(5, 60, 300, 1200)
    private const val POWER_DAYS = 90
    private const val EARLIER_DAYS = 42

    /** @param merged the rider's activities as Progress counts them, with their load in `tss` */
    fun of(
        merged: List<RideSummary>,
        plan: List<PlanEntry>,
        wellness: List<WellnessDay>,
        today: String,
        ftp: Double,
        /** Whether [ftp] was set by the rider, or is only the app's first guess. */
        ftpSet: Boolean,
        thresholdPace: Double?,
    ): RiderCard? {
        val rides = merged.filter { !it.hidden && it.day <= today }
        if (rides.isEmpty()) return null
        val overall = Totals.of(rides, today, Totals.Period.OVERALL)
        return RiderCard(
            day = today,
            totals = CardTotals(overall.year, sum(Totals.of(rides, today, Totals.Period.THIS_YEAR).sum), sum(overall.sum), overall.since),
            weeks = Progress.weeklyVolume(rides, today, WEEKS).let { w -> CardWeeks(w.first().week, w.map { tenth(it.totals.hours) }) },
            form = form(rides, today),
            plan = week(rides, plan, today, ftp),
            power = power(rides, today, ftp.takeIf { ftpSet }, thresholdPace),
            health = health(wellness, today),
        )
    }

    private fun sum(s: Totals.Sum) = CardSum(s.count, s.meters.roundToLong(), s.seconds.roundToLong(), s.climb.roundToLong())
    private fun tenth(v: Double) = round(v * 10) / 10

    private fun form(rides: List<RideSummary>, today: String): CardForm? {
        val byDay = rides.filter { (it.tss ?: 0.0) > 0 }.groupBy { it.day }.mapValues { (_, l) -> l.sumOf { it.tss ?: 0.0 } }
        val rows = Load.pmc(byDay, byDay.keys.minOrNull() ?: return null, today)
        val last = rows.lastOrNull() ?: return null
        val trend = (WEEKS downTo 0).mapNotNull { rows.getOrNull(rows.lastIndex - it * 7) }
        return CardForm(tenth(last.ctl), tenth(last.atl), tenth(last.tsb), trend.map { CardFormPoint(it.day, tenth(it.ctl), tenth(it.atl)) })
    }

    private fun week(rides: List<RideSummary>, plan: List<PlanEntry>, today: String, ftp: Double): List<CardPlanDay> {
        // An entry may be linked to a copy that was merged into another activity.
        val byId = HashMap<String, RideSummary>()
        for (s in rides) { for (id in s.mergedIds) byId[id] = s; byId[s.id] = s }
        val monday = LocalDates.weekStart(today)
        return plan.filter { !it.deleted && it.workout != null && !Season.isGoalEvent(it) && it.day in monday..LocalDates.addDays(monday, 6) }
            .sortedBy { it.day }
            .map { e ->
                CardPlanDay(
                    day = e.day,
                    name = e.workout?.meta?.name.orEmpty(),
                    status = Plan.planStatus(e, today),
                    tss = Plan.plannedTss(e.workout, ftp)?.takeIf { it > 0 }?.roundToInt(),
                    doneTss = e.rideId?.let { byId[it] }?.tss?.roundToInt(),
                )
            }
    }

    private fun power(rides: List<RideSummary>, today: String, ftp: Double?, pace: Double?): CardPower? {
        val cycling = rides.filter { Merge.isCycling(it) }
        val now = Progress.powerCurve(cycling, today, POWER_DAYS)
        val before = Progress.powerCurve(cycling, LocalDates.addDays(today, -EARLIER_DAYS), POWER_DAYS)
        val best = POWER_SECONDS.mapNotNull { sec ->
            val i = now.windows.indexOf(sec)
            now.recent.watts.getOrNull(i)?.let { CardBest(sec, it.roundToInt(), before.recent.watts.getOrNull(i)?.roundToInt()) }
        }
        val card = CardPower(ftp?.roundToInt(), pace?.takeIf { it > 0 }?.roundToInt(), best)
        return card.takeIf { it.ftp != null || it.pace != null || it.best.isNotEmpty() }
    }

    private fun health(days: List<WellnessDay>, today: String): CardHealth? {
        val n = Wellness.latestNight(days, today) ?: return null
        // An old night says nothing about now.
        if (LocalDates.daysBetween(n.day, today) > 7) return null
        fun pos(v: Double?) = v?.takeIf { it.isFinite() && it > 0 }?.roundToInt()
        return CardHealth(n.day, pos(n.hrv), pos(n.rhr) ?: pos(n.restingHR), pos(n.sleepSeconds) ?: pos(n.sleep))
    }
}
