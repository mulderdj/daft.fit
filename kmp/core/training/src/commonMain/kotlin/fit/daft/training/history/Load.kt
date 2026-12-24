package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.TrainingStrings
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/training/load.js`.
 * PMC uses `CTL_DAYS = 42`, `ATL_DAYS = 7`, and `tsb = prev.ctl - prev.atl`
 * (yesterday's fitness minus yesterday's fatigue).
 */
object Load {
    const val CTL_DAYS: Double = 42.0
    const val ATL_DAYS: Double = 7.0
    const val GOAL_HORIZON_DAYS: Int = 90

    data class PmcRow(
        val day: String,
        val tss: Double,
        val ctl: Double,
        val atl: Double,
        val tsb: Double,
    )

    data class ForecastRow(
        val day: String,
        val tss: Double,
        val ctl: Double,
        val atl: Double,
        val tsb: Double,
    )

    /** A sentence as a string key with its values, so the screen can say it in the rider's language. */
    data class Guidance(val key: String, val tsb: Double? = null, val windowKey: String? = null, val liftTsb: Double? = null)

    data class TaperAdvice(val status: String, val level: String, val guidance: Guidance)

    /** The form on a goal's day: as planned, without a taper and with an ideal one. */
    data class GoalProjection(
        val goal: GoalEvent,
        val daysToGoal: Int,
        val projected: ForecastRow,
        val withoutTaper: ForecastRow,
        val withIdealTaper: ForecastRow,
        val taperGain: Int,
        val assumedUnplanned: Boolean,
        val forecastByDay: Map<String, Double>,
        val advice: TaperAdvice,
    )

    data class RaceForecastResult(
        val primary: GoalProjection,
        val tuneUp: GoalProjection?,
    )

    data class RampStatus(val level: String, val key: String, val rate: String)

    fun dailyTss(summaries: List<RideSummary>): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (s in summaries) {
            if (s.hidden) continue
            val tss = s.tss ?: continue
            if (!tss.isFinite() || tss <= 0.0) continue
            out[s.day] = (out[s.day] ?: 0.0) + tss
        }
        return out
    }

    fun pmc(tssByDay: Map<String, Double>, from: String, to: String): List<PmcRow> {
        if (from > to) return emptyList()
        var ctl = 0.0
        var atl = 0.0
        val out = ArrayList<PmcRow>()
        var d = from
        while (d <= to) {
            val tsb = ctl - atl
            val tss = tssByDay[d] ?: 0.0
            ctl += (tss - ctl) / CTL_DAYS
            atl += (tss - atl) / ATL_DAYS
            out.add(PmcRow(d, tss, ctl, atl, tsb))
            d = LocalDates.addDays(d, 1)
        }
        return out
    }

    fun forecast(
        last: PmcRow,
        plannedByDay: Map<String, Double>,
        fromDay: String,
        days: Int = 28,
    ): List<ForecastRow> {
        var ctl = last.ctl
        var atl = last.atl
        val out = ArrayList<ForecastRow>(days)
        for (i in 1..days) {
            val d = LocalDates.addDays(fromDay, i)
            val tsb = ctl - atl
            val tss = plannedByDay[d] ?: 0.0
            ctl += (tss - ctl) / CTL_DAYS
            atl += (tss - atl) / ATL_DAYS
            out.add(ForecastRow(d, tss, ctl, atl, tsb))
        }
        return out
    }

    fun formLabelKey(tsb: Double): String = when {
        tsb > 25.0 -> "form.veryFresh"
        tsb >= 5.0 -> "form.fresh"
        tsb >= -10.0 -> "form.neutral"
        tsb >= -30.0 -> "form.building"
        else -> "form.overreaching"
    }

    fun formLabel(tsb: Double): String = TrainingStrings.get(formLabelKey(tsb))

    /** 7-day CTL change; null when fewer than 8 days exist. */
    fun rampRate(rows: List<PmcRow>): Double? {
        if (rows.size < 8) return null
        return rows.last().ctl - rows[rows.size - 8].ctl
    }

    fun rampStatus(rate: Double?): RampStatus? {
        if (rate == null || !rate.isFinite()) return null
        val tenths = jsRoundInt(abs(rate) * 10.0)
        val r = "${if (rate < 0.0) "-" else ""}${tenths / 10}.${tenths % 10}"
        return when {
            rate > 8.0 -> RampStatus("danger", "form.rampRapid", r)
            rate > 5.0 -> RampStatus("warn", "form.rampFast", r)
            rate < -5.0 -> RampStatus("muted", "form.ramp", r)
            else -> RampStatus("ok", "form.ramp", if (rate >= 0.0) "+$r" else r)
        }
    }

    /** Daily load multiplier before a goal: 2 weeks' taper for an A goal, 5 days' for a B goal. */
    fun taperFactor(daysBeforeGoal: Int, priority: String = "A"): Double = when {
        daysBeforeGoal <= 0 -> 0.0
        priority == "B" -> when {
            daysBeforeGoal == 1 -> 0.35
            daysBeforeGoal <= 5 -> 0.6
            else -> 1.0
        }
        daysBeforeGoal == 1 -> 0.3
        daysBeforeGoal <= 7 -> 0.45
        daysBeforeGoal <= 14 -> 0.7
        else -> 1.0
    }

    fun signed(x: Double): String = jsRoundInt(x).let { if (it > 0) "+$it" else "$it" }

    fun taperGuidance(tsb: Double, priority: String = "A", withIdealTaper: Double? = null, daysToGoal: Int = 0): TaperAdvice = when {
        tsb < -5.0 -> TaperAdvice(
            "fatigued", "warn",
            if (daysToGoal <= 1) Guidance("form.residual", tsb)
            else Guidance(
                "form.fatigued", tsb,
                windowKey = if (priority == "A") "form.windowA" else "form.windowB",
                liftTsb = withIdealTaper?.takeIf { it > tsb + 2.0 },
            ),
        )
        tsb > 25.0 -> TaperAdvice("flat", "warn", Guidance("form.flat", tsb))
        tsb >= 5.0 -> TaperAdvice("ready", "good", Guidance("form.onTrack"))
        else -> TaperAdvice("ready", "ok", if (daysToGoal <= 2) Guidance("form.balanced", tsb) else Guidance("form.close"))
    }

    /** [guidance] as a sentence, with [say] looking up a key. */
    fun guidanceText(guidance: Guidance, say: (String, Map<String, Any?>) -> String): String {
        val params = LinkedHashMap<String, Any?>()
        guidance.tsb?.let { params["tsb"] = signed(it) }
        guidance.windowKey?.let { params["window"] = say(it, emptyMap()) }
        if (guidance.key == "form.fatigued") {
            params["lift"] = guidance.liftTsb?.let { say("form.lift", mapOf("tsb" to signed(it))) } ?: ""
        }
        return say(guidance.key, params)
    }

    /**
     * Form on an upcoming goal's day. Weeks with planned workouts count as planned;
     * later weeks assume today's fitness as the daily load, easing into the goal.
     */
    fun projectGoalForm(
        today: String,
        now: PmcRow,
        plannedByDay: Map<String, Double>,
        eventLoads: Map<String, Double> = emptyMap(),
        goal: GoalEvent,
    ): GoalProjection {
        val daysToGoal = LocalDates.daysBetween(today, goal.day)
        if (daysToGoal <= 0) {
            val cur = ForecastRow(today, 0.0, now.ctl, now.atl, now.tsb)
            return GoalProjection(goal, 0, cur, cur, cur, 0, false, emptyMap(), taperGuidance(cur.tsb, goal.priority))
        }
        val coveredThroughWeek = plannedByDay.filter { (d, v) -> d > today && v > 0.0 }.keys.maxOrNull()?.let(LocalDates::weekStart)
        val baseline = if (now.ctl.isFinite() && now.ctl >= 5.0) now.ctl else 0.0

        var assumedUnplanned = false
        val loads = LinkedHashMap<String, Double>()
        for (i in 1..daysToGoal) {
            val d = LocalDates.addDays(today, i)
            val event = if (d < goal.day) eventLoads[d] ?: 0.0 else 0.0
            loads[d] = when {
                coveredThroughWeek != null && LocalDates.weekStart(d) <= coveredThroughWeek ->
                    plannedByDay[d]?.takeIf { it > 0.0 } ?: event
                baseline > 0.0 -> {
                    assumedUnplanned = true
                    if (event > 0.0) event else baseline * taperFactor(daysToGoal - i, goal.priority)
                }
                else -> event
            }
        }
        val projected = forecast(now, loads, today, daysToGoal).last()

        // The steady load before the taper starts, or today's fitness.
        val taperWindow = if (goal.priority == "B") 5 else 14
        val before = (1 until daysToGoal).filter { daysToGoal - it > taperWindow }.map { loads[LocalDates.addDays(today, it)] ?: 0.0 }
        val holdLoad = max(baseline, if (before.isNotEmpty()) before.sum() / before.size else 0.0)

        val noTaper = LinkedHashMap(loads)
        val idealTaper = LinkedHashMap(loads)
        for (i in 1 until daysToGoal) {
            val daysBefore = daysToGoal - i
            if (daysBefore > taperWindow) continue
            val d = LocalDates.addDays(today, i)
            if (holdLoad > 0.0) noTaper[d] = holdLoad
            val load = loads[d] ?: 0.0
            // Scaled once from the steady load, not on top of a plan that already eases; rest days stay rest.
            idealTaper[d] = if (load > 0.0) (if (holdLoad > 0.0) holdLoad else load) * taperFactor(daysBefore, goal.priority) else 0.0
        }
        val withoutTaper = forecast(now, noTaper, today, daysToGoal).last()
        val withIdealTaper = forecast(now, idealTaper, today, daysToGoal).last()
        return GoalProjection(
            goal = goal,
            daysToGoal = daysToGoal,
            projected = projected,
            withoutTaper = withoutTaper,
            withIdealTaper = withIdealTaper,
            taperGain = jsRoundInt(projected.tsb - withoutTaper.tsb),
            assumedUnplanned = assumedUnplanned,
            forecastByDay = loads,
            advice = taperGuidance(projected.tsb, goal.priority, withIdealTaper.tsb, daysToGoal),
        )
    }

    /** The next A goal (else B) within [horizonDays], and a B goal before that A goal as its tune-up. */
    fun raceForecast(
        today: String,
        now: PmcRow,
        plannedByDay: Map<String, Double>,
        plan: List<PlanEntry>,
        horizonDays: Int = GOAL_HORIZON_DAYS,
    ): RaceForecastResult? {
        val latest = LocalDates.addDays(today, horizonDays)
        val all = Season.goalEventsFromPlan(plan)
        val goals = all.filter { (it.priority == "A" || it.priority == "B") && it.day >= today && it.day <= latest }
        if (goals.isEmpty()) return null
        val eventLoads = LinkedHashMap<String, Double>()
        for (g in all) {
            val tss = Season.eventLoadTss(g).toDouble()
            if (g.day > today && tss > 0.0) eventLoads[g.day] = max(eventLoads[g.day] ?: 0.0, tss)
        }
        val nextA = goals.firstOrNull { it.priority == "A" }
        val earlierB = nextA?.let { a -> goals.firstOrNull { it.priority == "B" && it.day < a.day } }
        return RaceForecastResult(
            primary = projectGoalForm(today, now, plannedByDay, eventLoads, nextA ?: goals.first()),
            tuneUp = earlierB?.let { projectGoalForm(today, now, plannedByDay, eventLoads, it) },
        )
    }
}
