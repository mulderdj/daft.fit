package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.TrainingStrings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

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

    data class GoalProjection(
        val goal: GoalEvent,
        val daysToGoal: Int,
        val projectedCtl: Double,
        val projectedAtl: Double,
        val projectedTsb: Double,
        val taperTsb: Double?,
        val guidance: String,
    )

    data class RaceForecastResult(
        val primary: GoalProjection?,
        val tuneUp: GoalProjection?,
    )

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

    fun formLabel(tsb: Double): String = when {
        tsb > 25.0 -> TrainingStrings.get("form.veryFresh")
        tsb >= 5.0 -> TrainingStrings.get("form.fresh")
        tsb >= -10.0 -> TrainingStrings.get("form.neutral")
        tsb >= -30.0 -> TrainingStrings.get("form.building")
        else -> TrainingStrings.get("form.overreaching")
    }

    fun rampRate(rows: List<PmcRow>): Double? {
        if (rows.size < 2) return null
        val last = rows.last()
        val prev = rows.getOrNull(max(0, rows.size - 8)) ?: return null
        val span = max(1, LocalDates.daysBetween(prev.day, last.day))
        return jsRoundDecimals((last.ctl - prev.ctl) * (7.0 / span), 1)
    }

    fun rampStatus(rate: Double?): String? {
        if (rate == null || !rate.isFinite()) return null
        val r = if (rate > 0.0) "+$rate" else "$rate"
        return when {
            rate > 8.0 -> TrainingStrings.get("form.rampRapid", mapOf("r" to rate))
            rate > 5.0 -> TrainingStrings.get("form.rampFast", mapOf("r" to rate))
            else -> TrainingStrings.get("form.ramp", mapOf("r" to r))
        }
    }

    fun taperFactor(daysBeforeGoal: Int, priority: String = "A"): Double {
        if (daysBeforeGoal <= 0) return 1.0
        return when (priority.uppercase()) {
            "A" -> when {
                daysBeforeGoal <= 3 -> 0.35
                daysBeforeGoal <= 7 -> 0.55
                daysBeforeGoal <= 14 -> 0.75
                else -> 1.0
            }
            "B" -> when {
                daysBeforeGoal <= 2 -> 0.5
                daysBeforeGoal <= 5 -> 0.7
                else -> 1.0
            }
            else -> 1.0
        }
    }

    fun taperGuidance(
        tsb: Double,
        priority: String = "A",
        withIdealTaper: Double? = null,
        daysToGoal: Int = 0,
    ): String {
        val rounded = jsRoundInt(tsb)
        val tsbStr = if (rounded > 0) "+$rounded" else "$rounded"
        if (daysToGoal <= 2 && tsb < -5.0) {
            return TrainingStrings.get("form.residual", mapOf("tsb" to tsbStr))
        }
        if (tsb < -5.0) {
            val window = TrainingStrings.get(if (priority == "B") "form.windowB" else "form.windowA")
            val lift = if (withIdealTaper != null && withIdealTaper > tsb + 2.0) {
                val lt = jsRoundInt(withIdealTaper)
                TrainingStrings.get("form.lift", mapOf("tsb" to (if (lt > 0) "+$lt" else "$lt")))
            } else {
                ""
            }
            return TrainingStrings.get("form.fatigued", mapOf("tsb" to tsbStr, "window" to window, "lift" to lift))
        }
        if (tsb > 25.0) {
            return TrainingStrings.get("form.flat", mapOf("tsb" to tsbStr))
        }
        if (tsb >= 5.0) {
            return TrainingStrings.get("form.onTrack")
        }
        if (priority == "B") {
            return TrainingStrings.get("form.balanced", mapOf("tsb" to tsbStr))
        }
        return TrainingStrings.get("form.close")
    }

    fun projectGoalForm(
        today: String,
        now: PmcRow,
        plannedByDay: Map<String, Double>,
        eventLoads: Map<String, Double> = emptyMap(),
        goal: GoalEvent,
    ): GoalProjection {
        val daysToGoal = max(0, LocalDates.daysBetween(today, goal.day))
        var ctl = now.ctl
        var atl = now.atl
        var taperCtl = now.ctl
        var taperAtl = now.atl
        for (i in 1..daysToGoal) {
            val d = LocalDates.addDays(today, i)
            val baseTss = plannedByDay[d] ?: eventLoads[d] ?: 0.0
            ctl += (baseTss - ctl) / CTL_DAYS
            atl += (baseTss - atl) / ATL_DAYS
            val remaining = daysToGoal - i + 1
            val tf = taperFactor(remaining, goal.priority)
            val tTss = baseTss * tf
            taperCtl += (tTss - taperCtl) / CTL_DAYS
            taperAtl += (tTss - taperAtl) / ATL_DAYS
        }
        val tsb = ctl - atl
        val taperTsb = taperCtl - taperAtl
        return GoalProjection(
            goal = goal,
            daysToGoal = daysToGoal,
            projectedCtl = jsRoundDecimals(ctl, 1),
            projectedAtl = jsRoundDecimals(atl, 1),
            projectedTsb = jsRoundDecimals(tsb, 1),
            taperTsb = if (daysToGoal >= 3) jsRoundDecimals(taperTsb, 1) else null,
            guidance = taperGuidance(tsb, goal.priority, if (daysToGoal >= 3) taperTsb else null, daysToGoal),
        )
    }

    fun raceForecast(
        today: String,
        now: PmcRow,
        plannedByDay: Map<String, Double>,
        plan: List<PlanEntry>,
        horizonDays: Int = GOAL_HORIZON_DAYS,
    ): RaceForecastResult {
        val limit = LocalDates.addDays(today, horizonDays)
        val goals = Season.goalEventsFromPlan(plan).filter { it.day >= today && it.day <= limit }
        val eventLoads = goals.associate { it.day to Season.eventLoadTss(it).toDouble() }
        val nextA = goals.firstOrNull { it.priority == "A" }
        val anchor = nextA ?: goals.firstOrNull { it.priority == "B" }
        val primary = anchor?.let { projectGoalForm(today, now, plannedByDay, eventLoads, it) }
        val earlierB = nextA?.let { a -> goals.firstOrNull { it.priority == "B" && it.day < a.day } }
        val tuneUp = earlierB?.let { projectGoalForm(today, now, plannedByDay, eventLoads, it) }
        return RaceForecastResult(primary, tuneUp)
    }
}
