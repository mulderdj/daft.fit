package fit.daft.domain.coach

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.formatJsNumber
import fit.daft.domain.math.jsRound
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.model.Workout
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Deterministic plan validation engine ported from `src/coach/plan-check.js`
 * (including minimal pure training math helpers shared with `:core:training`).
 */
data class PlanCheckLimits(
    val minPct: Int = 30,
    val maxPct: Int = 200,
    val maxDayS: Int = 6 * 3600,
    val aheadDays: Int = 366,
    val rampPerWeek: Int = 8,
    val hardDayTss: Int = 90,
    val baseEasyShare: Double = 0.75,
    val easyPct: Int = 75,
    val recoveryEvery: Int = 4,
    val recoveryShare: Double = 0.75,
)

data class RideSummaryRef(
    val day: String,
    val tss: Double = 0.0,
    val sport: String = "cycling",
    val hidden: Boolean = false,
    val zoneSeconds: List<Double>? = null,
)

data class PlanEntryRef(
    val id: String,
    val day: String,
    val origin: String = "local",
    val rideId: String? = null,
    val deleted: Boolean = false,
    val kind: String? = null,
    val priority: String? = null, // "A" | "B" | "C" for goal events
    val workout: Workout? = null,
    val name: String? = null,
)

data class PlannedAdd(
    val day: String,
    val workout: Workout,
    val weekOf: String? = null,
    val focus: String? = null,
)

data class PlanCheckContext(
    val today: String,
    val ftp: Double,
    val ready: Boolean = true,
    val summaries: List<RideSummaryRef> = emptyList(),
    val entries: List<PlanEntryRef> = emptyList(),
)

data class PlanCheckChange(
    val add: List<PlannedAdd> = emptyList(),
    val move: Map<String, String> = emptyMap(),
)

data class PlanFinding(
    val rule: String,
    val message: String,
    val day: String? = null,
    val weekOf: String? = null,
)

data class PlanWeekRow(
    val weekOf: String,
    val phase: String?,
    val tss: Long,
    val fitnessStart: Double,
    val fitnessEnd: Double,
    val fitnessChange: Double,
)

data class PlanCheckResult(
    val passed: Boolean,
    val findings: List<PlanFinding>,
    val weeks: List<PlanWeekRow>,
)

data class PmcRow(
    val day: String,
    val tss: Double,
    val ctl: Double,
    val atl: Double,
    val tsb: Double,
)

object PlanCheck {
    const val RULES_VERSION: Int = 1
    val LIMITS: PlanCheckLimits = PlanCheckLimits()

    const val CTL_DAYS: Double = 42.0
    const val ATL_DAYS: Double = 7.0
    private const val FREE_RIDE: Double = 0.65
    private const val ALL_OUT: Double = 1.05
    private const val WATTS_FROM: Double = 10.0
    private const val EPS: Double = 1e-9
    private const val HARD_AT: Double = 0.88
    private const val HARD_MIN_S: Double = 10.0 * 60.0
    private const val HARD_ABOVE: Double = 1.05
    private const val HARD_ABOVE_S: Double = 3.0 * 60.0
    private const val MAX_CYCLE_WEEKS: Int = 52

    private data class StepInfo(val duration: Double, val target: Double?, val allOut: Boolean, val load: Double)

    private fun r0(x: Double): Long = jsRound(x)
    private fun r1(x: Double): Double = jsRoundDecimals(x, 1)

    private fun stepsOf(workout: Workout?, ftp: Double): List<StepInfo> {
        val out = ArrayList<StepInfo>()
        for (iv in workout?.intervals.orEmpty()) {
            val rawSteps = if (iv.steps.isNotEmpty()) iv.steps else null
            if (rawSteps != null) {
                for (s in rawSteps) {
                    val dur = s.duration?.takeIf { it.isFinite() } ?: if (rawSteps.size > 1) Double.NaN else (iv.duration ?: Double.NaN)
                    val p = s.power?.takeIf { it.isFinite() } ?: iv.power?.takeIf { it.isFinite() }
                    val slopeIsActive = s.slope != null && s.slope.isFinite() && !(p != null && p > 0.0)
                    val target = if (p != null && !slopeIsActive) {
                        if (p >= WATTS_FROM) p / ftp else p
                    } else {
                        null
                    }
                    val allOut = target == null && (s.effort != null || (s.slope ?: 0.0) > 0.0)
                    out.add(StepInfo(dur, target, allOut, target ?: if (allOut) ALL_OUT else FREE_RIDE))
                }
            } else {
                val dur = iv.duration ?: Double.NaN
                val p = iv.power?.takeIf { it.isFinite() }
                val slopeIsActive = iv.slope != null && iv.slope.isFinite() && !(p != null && p > 0.0)
                val target = if (p != null && !slopeIsActive) {
                    if (p >= WATTS_FROM) p / ftp else p
                } else {
                    null
                }
                val allOut = target == null && (iv.slope ?: 0.0) > 0.0
                out.add(StepInfo(dur, target, allOut, target ?: if (allOut) ALL_OUT else FREE_RIDE))
            }
        }
        return out
    }

    fun durationOf(workout: Workout?, ftp: Double = 250.0): Double =
        stepsOf(workout, ftp).sumOf { if (it.duration > 0.0) it.duration else 0.0 }

    fun loadOf(workout: Workout?, ftp: Double): Double =
        stepsOf(workout, ftp).sumOf { s ->
            val d = if (s.duration > 0.0) s.duration else 0.0
            d * s.load * s.load / 36.0
        }

    fun isHard(workout: Workout?, ftp: Double = 250.0): Boolean {
        var at = 0.0
        var above = 0.0
        var hasAllOut = false
        for (s in stepsOf(workout, ftp)) {
            if (s.allOut) hasAllOut = true
            val f = s.target ?: continue
            if (f <= 0.0) continue
            if (f >= HARD_AT) at += s.duration
            if (f > HARD_ABOVE) above += s.duration
        }
        return hasAllOut || at >= HARD_MIN_S || above >= HARD_ABOVE_S
    }

    fun workoutProblems(workout: Workout?, ftp: Double): List<String> {
        val steps = stepsOf(workout, ftp)
        val out = ArrayList<String>()
        if (steps.isEmpty()) out.add("it has no steps")
        if (steps.any { !(it.duration > 0.0) }) out.add("a step has no duration")
        if (steps.any { it.target != null && it.target * 100.0 < LIMITS.minPct - EPS }) {
            out.add("a step is under ${LIMITS.minPct} % FTP (use free_ride for coasting)")
        }
        if (steps.any { it.target != null && it.target * 100.0 > LIMITS.maxPct + EPS }) {
            out.add("a step is over ${LIMITS.maxPct} % FTP")
        }
        return out
    }

    fun planStatus(entry: PlanEntryRef, today: String): String =
        when {
            entry.rideId != null -> "done"
            entry.day < today -> "missed"
            else -> "planned"
        }

    fun isGoalEvent(entry: PlanEntryRef): Boolean = !entry.deleted && entry.kind == "event"

    fun isCycling(summary: RideSummaryRef): Boolean = summary.sport.isEmpty() || summary.sport == "cycling"

    fun countable(summaries: List<RideSummaryRef>): List<RideSummaryRef> = summaries.filter { !it.hidden }

    fun dailyTss(summaries: List<RideSummaryRef>): Map<String, Double> {
        val map = HashMap<String, Double>()
        for (s in summaries) {
            if (s.day.isEmpty()) continue
            val t = if (s.tss.isFinite()) s.tss else 0.0
            map[s.day] = (map[s.day] ?: 0.0) + t
        }
        return map
    }

    private fun pmcStep(prevCtl: Double, prevAtl: Double, tss: Double, day: String): PmcRow {
        val ctl = prevCtl + (tss - prevCtl) / CTL_DAYS
        val atl = prevAtl + (tss - prevAtl) / ATL_DAYS
        return PmcRow(day = day, tss = tss, ctl = ctl, atl = atl, tsb = prevCtl - prevAtl)
    }

    fun pmc(tssByDay: Map<String, Double>, fromDay: String, toDay: String): List<PmcRow> {
        val rows = ArrayList<PmcRow>()
        var ctl = 0.0
        var atl = 0.0
        val n = LocalDates.daysBetween(fromDay, toDay)
        for (i in 0..n) {
            val day = LocalDates.addDays(fromDay, i)
            val row = pmcStep(ctl, atl, tssByDay[day] ?: 0.0, day)
            ctl = row.ctl
            atl = row.atl
            rows.add(row)
        }
        return rows
    }

    fun forecast(lastCtl: Double, lastAtl: Double, plannedByDay: Map<String, Double>, fromDay: String, days: Int = 28): List<PmcRow> {
        val rows = ArrayList<PmcRow>()
        var ctl = lastCtl
        var atl = lastAtl
        for (i in 1..days) {
            val day = LocalDates.addDays(fromDay, i)
            val row = pmcStep(ctl, atl, plannedByDay[day] ?: 0.0, day)
            ctl = row.ctl
            atl = row.atl
            rows.add(row)
        }
        return rows
    }

    fun phaseFromWeeksOut(weeksOut: Int): String? = when {
        weeksOut < 0 || weeksOut > MAX_CYCLE_WEEKS -> null
        weeksOut <= 1 -> "taper"
        weeksOut <= 3 -> "peak"
        weeksOut <= 8 -> "build"
        else -> "base"
    }

    fun phaseForWeek(entries: List<PlanEntryRef>, dayOrWeek: String): String? {
        val monday = LocalDates.weekStart(dayOrWeek)
        val aGoals = entries
            .filter { isGoalEvent(it) && it.priority == "A" }
            .sortedBy { it.day }
        val target = aGoals.firstOrNull { LocalDates.weekStart(it.day) >= monday } ?: return null
        val weeksOut = jsRound(LocalDates.daysBetween(monday, LocalDates.weekStart(target.day)) / 7.0).toInt()
        return phaseFromWeeksOut(weeksOut)
    }

    private data class CalendarState(
        val rides: List<RideSummaryRef>,
        val ridden: Set<String>,
        val past: Map<String, Double>,
        val planned: Map<String, Double>,
        val workouts: Map<String, List<Workout>>,
        val training: Set<String>,
        val today: String,
    ) {
        fun tss(day: String): Double {
            val isPast = day < today || (day == today && day in ridden)
            return if (isPast) (past[day] ?: 0.0) else (planned[day] ?: 0.0)
        }

        fun weekTss(weekOf: String): Double {
            var sum = 0.0
            for (i in 0 until 7) sum += tss(LocalDates.addDays(weekOf, i))
            return sum
        }
    }

    private fun buildCalendar(ctx: PlanCheckContext, entries: List<PlanEntryRef>, add: List<PlannedAdd>): CalendarState {
        val rides = countable(ctx.summaries).filter { it.day <= ctx.today }
        val ridden = rides.map { it.day }.toSet()
        val past = dailyTss(rides)
        val planned = HashMap<String, Double>()
        val workouts = HashMap<String, MutableList<Workout>>()
        val training = ridden.toMutableSet()

        fun put(day: String, w: Workout?) {
            if (day < ctx.today || (day == ctx.today && ctx.today in ridden)) return
            training.add(day)
            if (w == null) return
            planned[day] = (planned[day] ?: 0.0) + loadOf(w, ctx.ftp)
            workouts.getOrPut(day) { mutableListOf() }.add(w)
        }

        for (e in entries) {
            if (isGoalEvent(e)) put(e.day, null)
            else if (planStatus(e, ctx.today) == "planned") put(e.day, e.workout)
        }
        for (a in add) put(a.day, a.workout)
        return CalendarState(rides, ridden, past, planned, workouts, training, ctx.today)
    }

    private fun fitnessFn(ctx: PlanCheckContext, cal: CalendarState, until: String): (String) -> Double {
        val yesterday = LocalDates.addDays(ctx.today, -1)
        val first = cal.rides.minOfOrNull { it.day }?.takeIf { it < ctx.today } ?: ctx.today
        val rows = if (first <= yesterday) pmc(cal.past, first, yesterday) else emptyList()
        val last = rows.lastOrNull()
        val ahead = cal.planned.toMutableMap()
        if (ctx.today in cal.ridden) ahead[ctx.today] = cal.past[ctx.today] ?: 0.0
        val next = forecast(last?.ctl ?: 0.0, last?.atl ?: 0.0, ahead, yesterday, max(1, LocalDates.daysBetween(yesterday, until)))
        val ctlMap = HashMap<String, Double>(rows.size + next.size)
        for (r in rows) ctlMap[r.day] = r.ctl
        for (r in next) ctlMap[r.day] = r.ctl
        return { day -> ctlMap[day] ?: 0.0 }
    }

    private data class RawFinding(val finding: PlanFinding, val worse: Double)

    private fun weekFindings(
        ctx: PlanCheckContext,
        cal: CalendarState,
        weeks: List<String>,
        focusOf: (String) -> String,
    ): Pair<List<RawFinding>, List<PlanWeekRow>> {
        val out = ArrayList<RawFinding>()
        val rows = ArrayList<PlanWeekRow>()
        val ctl = fitnessFn(ctx, cal, LocalDates.addDays(weeks.last(), 6))

        fun easier(w: String): Boolean {
            val maxPrev = (1..3).maxOf { k -> cal.weekTss(LocalDates.addDays(w, -7 * k)) }
            return cal.weekTss(w) <= LIMITS.recoveryShare * maxPrev + EPS
        }

        var run = 0
        var lookback = LocalDates.addDays(weeks.first(), -7)
        for (k in 0 until 60) {
            if (easier(lookback)) break
            run++
            lookback = LocalDates.addDays(lookback, -7)
        }

        val baseWord = Regex("""\bbase\b""", RegexOption.IGNORE_CASE)
        for (w in weeks) {
            val days = (0 until 7).map { LocalDates.addDays(w, it) }
            val start = ctl(LocalDates.addDays(w, -1))
            val end = ctl(days[6])
            val gain = end - start
            val phase = phaseForWeek(ctx.entries, w)
            rows.add(PlanWeekRow(w, phase, r0(cal.weekTss(w)), r1(start), r1(end), r1(gain)))

            if (gain > LIMITS.rampPerWeek + EPS) {
                val reduce = ceil((gain - LIMITS.rampPerWeek) * 42.0).toLong()
                out.add(RawFinding(PlanFinding("ramp", "Week of $w: fitness +${r1(gain)}, more than ${LIMITS.rampPerWeek} a week; lower that week's TSS by about $reduce.", weekOf = w), gain))
            }
            if (days.all { it in cal.training }) {
                out.add(RawFinding(PlanFinding("rest", "Week of $w has no day without training; make one a rest day.", weekOf = w), 0.0))
            }

            run = if (easier(w)) 0 else run + 1
            if (run >= LIMITS.recoveryEvery) {
                out.add(
                    RawFinding(
                        PlanFinding(
                            "recovery",
                            "Week of $w would be week $run in a row without an easier one; at least every ${LIMITS.recoveryEvery}th week is a recovery week, at most ${r0(LIMITS.recoveryShare * 100)} % of the TSS of the hardest of the 3 weeks before it.",
                            weekOf = w,
                        ),
                        cal.weekTss(w),
                    ),
                )
                run = 0
            }

            if (phase == "base" || baseWord.containsMatchIn(focusOf(w))) {
                var easy = 0.0
                var all = 0.0
                for (d in days) {
                    for (x in cal.workouts[d].orEmpty()) {
                        for (s in stepsOf(x, ctx.ftp)) {
                            if (!(s.duration > 0.0)) continue
                            all += s.duration
                            if (s.load * 100.0 <= LIMITS.easyPct + EPS) easy += s.duration
                        }
                    }
                }
                for (s in cal.rides) {
                    if (s.day < w || s.day > days[6] || !isCycling(s) || s.zoneSeconds == null) continue
                    all += s.zoneSeconds.sum()
                    easy += (s.zoneSeconds.getOrNull(0) ?: 0.0) + (s.zoneSeconds.getOrNull(1) ?: 0.0)
                }
                if (all > 0.0 && easy / all < LIMITS.baseEasyShare - EPS) {
                    out.add(
                        RawFinding(
                            PlanFinding(
                                "base",
                                "Week of $w is a base week but only ${floor(easy / all * 100.0).toInt()} % of its riding is in Z1–Z2 (up to ${LIMITS.easyPct} % FTP); at least ${r0(LIMITS.baseEasyShare * 100)} %. Plan the easy rides first, or make this one easier.",
                                weekOf = w,
                            ),
                            1.0 - easy / all,
                        ),
                    )
                }
            }
        }
        return out to rows
    }

    fun replacedBy(ctx: PlanCheckContext, add: List<PlannedAdd>): List<PlanEntryRef> =
        ctx.entries.filter { e ->
            !isGoalEvent(e) && e.origin != "intervals" &&
                planStatus(e, ctx.today) == "planned" &&
                add.any { it.day == e.day }
        }

    fun checkPlan(
        ctx: PlanCheckContext,
        change: PlanCheckChange,
        allowBackToBack: Boolean = false,
        replacePlanned: Boolean = false,
    ): PlanCheckResult {
        val findings = ArrayList<PlanFinding>()
        val gone = if (replacePlanned) replacedBy(ctx, change.add).map { it.id }.toSet() else emptySet()
        val after = ctx.entries
            .filter { it.id !in gone }
            .map { e -> change.move[e.id]?.let { newDay -> e.copy(day = newDay) } ?: e }
        val touched = (change.add.map { it.day } + change.move.values).distinct().sorted()
        if (touched.isEmpty()) return PlanCheckResult(true, findings, emptyList())

        val cal = buildCalendar(ctx, after, change.add)
        fun nameOf(e: PlanEntryRef): String = e.workout?.meta?.name ?: e.name ?: "a workout"

        for (a in change.add) {
            for (p in workoutProblems(a.workout, ctx.ftp)) {
                findings.add(PlanFinding("steps", "${a.day} (${a.workout.meta.name}): $p.", day = a.day))
            }
        }
        for (day in touched) {
            if (day < ctx.today) {
                findings.add(PlanFinding("day", "$day is in the past.", day = day))
                continue
            }
            if (LocalDates.daysBetween(ctx.today, day) > LIMITS.aheadDays) {
                findings.add(PlanFinding("day", "$day is more than a year ahead.", day = day))
                continue
            }
            if (day in cal.ridden) {
                findings.add(PlanFinding("day", "$day already has a ride; plan another day.", day = day))
            }
            val here = after.filter { e ->
                e.day == day && !isGoalEvent(e) && !change.move.containsKey(e.id) && planStatus(e, ctx.today) == "planned"
            }
            val icu = here.filter { it.origin == "intervals" }
            val other = here.filter { it.origin != "intervals" }
            if (icu.isNotEmpty()) {
                findings.add(PlanFinding("day", "$day has \"${nameOf(icu.first())}\" planned on intervals.icu, which DAFT.fit doesn't overwrite; plan another day, or the rider changes it on intervals.icu.", day = day))
            }
            if (other.isNotEmpty()) {
                val joined = other.joinToString(", ") { "\"${nameOf(it)}\" (${it.id})" }
                findings.add(PlanFinding("day", "$day already has $joined planned; choose another day, or remove it first.", day = day))
            }
            if (change.add.count { it.day == day } + change.move.values.count { it == day } > 1) {
                findings.add(PlanFinding("day", "$day gets more than one workout; plan at most one a day.", day = day))
            }
            val seconds = cal.workouts[day].orEmpty().sumOf { durationOf(it, ctx.ftp) }
            if (seconds > LIMITS.maxDayS) {
                findings.add(PlanFinding("steps", "$day has ${formatJsNumber(r1(seconds / 3600.0))} h planned; at most ${LIMITS.maxDayS / 3600} h a day.", day = day))
            }
        }

        if (findings.any { it.rule == "steps" || it.message.contains("past") || it.message.contains("year ahead") }) {
            return PlanCheckResult(false, findings, emptyList())
        }

        if (ctx.today in touched && !ctx.ready && cal.workouts[ctx.today].orEmpty().any { isHard(it, ctx.ftp) }) {
            findings.add(PlanFinding("readiness", "Today's readiness doesn't allow a hard workout: plan it on another day, or ride something easy.", day = ctx.today))
        }

        if (!allowBackToBack) {
            val pairs = touched.flatMap { listOf(LocalDates.addDays(it, -1), it) }.distinct().sorted()
            for (a in pairs) {
                val b = LocalDates.addDays(a, 1)
                if (cal.tss(a) > LIMITS.hardDayTss && cal.tss(b) > LIMITS.hardDayTss) {
                    findings.add(PlanFinding("hard-days", "$a (${r0(cal.tss(a))} TSS) and $b (${r0(cal.tss(b))} TSS) are both above ${LIMITS.hardDayTss} TSS; put an easier day between them, or ask the rider whether back-to-back hard days are fine.", day = b))
                }
            }
        }

        val lastDay = (touched + cal.planned.keys).maxOrNull()!!
        val weeks = ArrayList<String>()
        var w = LocalDates.weekStart(touched.first())
        while (w <= lastDay) {
            weeks.add(w)
            w = LocalDates.addDays(w, 7)
        }
        val focusOf: (String) -> String = { week ->
            change.add.firstOrNull { LocalDates.weekStart(it.day) == week && it.focus != null }?.focus ?: ""
        }
        val (nowFindings, nowRows) = weekFindings(ctx, cal, weeks, focusOf)
        val wasMap = weekFindings(ctx, buildCalendar(ctx, after, emptyList()), weeks) { "" }
            .first.associate { "${it.finding.rule}|${it.finding.weekOf}" to it.worse }
        val addedWeeks = change.add.map { LocalDates.weekStart(it.day) }.toSet()
        for (rf in nowFindings) {
            val old = wasMap["${rf.finding.rule}|${rf.finding.weekOf}"]
            if (rf.finding.weekOf in addedWeeks || old == null || rf.worse > old + 0.05) {
                findings.add(rf.finding)
            }
        }
        val changedWeeks = touched.map { LocalDates.weekStart(it) }.toSet()
        return PlanCheckResult(findings.isEmpty(), findings, nowRows.filter { it.weekOf in changedWeeks })
    }
}
