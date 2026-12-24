package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.TrainingStrings

/**
 * Pure-Kotlin port of `src/training/season.js`.
 */
object Season {
    val PRIORITIES: List<String> = listOf("A", "B", "C")
    const val MAX_CYCLE_WEEKS: Int = 52
    private const val B_TAPER_DAYS: Int = 5
    private val PRIORITY_RANK: Map<String, Int> = mapOf("A" to 0, "B" to 1, "C" to 2)
    private val DAY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

    val EVENT_TYPES: List<Pair<String, String>> = listOf(
        "road-race" to "Road race",
        "gran-fondo" to "Gran fondo",
        "tt" to "Time trial",
        "crit" to "Criterium",
        "sportive" to "Sportive",
        "gravel" to "Gravel",
        "mtb" to "MTB",
        "stage-race" to "Stage race",
        "group-ride" to "Group ride",
        "other" to "Event",
    )
    private val EVENT_TYPE_LABELS: Map<String, String> = EVENT_TYPES.toMap()

    val PHASE_LABELS: Map<String, String> = mapOf(
        "base" to "Base",
        "build" to "Build",
        "peak" to "Peak",
        "taper" to "Taper",
    )

    data class WeekPhase(
        val week: String,
        val phase: String?,
        val label: String?,
        val targetGoal: GoalEvent?,
        val weeksToGoal: Int?,
        val miniTaper: Boolean,
        val goals: List<GoalEvent>,
    )

    fun isGoalEvent(entry: PlanEntry?): Boolean =
        entry != null && !entry.deleted && (entry.kind == "event" || entry.event != null)

    fun eventTypeLabel(eventType: String?): String {
        if (eventType.isNullOrBlank()) return ""
        val key = eventType.trim().lowercase()
        if (EVENT_TYPE_LABELS.containsKey(key)) {
            return TrainingStrings.get("season.type.$key")
        }
        return key.replaceFirstChar { it.uppercase() }.replace(Regex("[-_]+"), " ")
    }

    fun normalizeGoalEvent(raw: GoalEventData): GoalEventData {
        val name = raw.name.trim().take(120)
        if (name.isEmpty()) throw IllegalArgumentException("Goal event needs a name.")
        val priority = raw.priority.trim().uppercase()
        if (!PRIORITIES.contains(priority)) {
            throw IllegalArgumentException("Goal event priority must be 'A', 'B' or 'C'.")
        }
        val eventType = raw.eventType?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
        val dur = raw.targetDurationS
        if (dur != null && (dur <= 0 || dur > 7 * 86_400)) {
            throw IllegalArgumentException("Target duration must be a positive number of seconds.")
        }
        val tss = raw.targetTss
        if (tss != null && (tss <= 0 || tss > 2000)) {
            throw IllegalArgumentException("Target TSS must be between 1 and 2000.")
        }
        val notes = raw.notes?.trim()?.take(500)?.takeIf { it.isNotEmpty() }
        val route = EventRouteCodec.readEventRoute(raw.route)
        return GoalEventData(
            name = name,
            priority = priority,
            eventType = eventType,
            targetDurationS = dur,
            targetTss = tss,
            notes = notes,
            route = route,
        )
    }

    fun goalEventsFromPlan(items: List<PlanEntry>): List<GoalEvent> {
        val out = ArrayList<GoalEvent>()
        for (item in items) {
            if (item.deleted || !DAY_REGEX.matches(item.day)) continue
            val ev = item.event ?: continue
            try {
                val norm = normalizeGoalEvent(ev)
                out.add(
                    GoalEvent(
                        id = item.id.ifEmpty { "${item.day}-${norm.name}" },
                        day = item.day,
                        origin = item.origin.ifEmpty { "auuki" },
                        name = norm.name,
                        priority = norm.priority,
                        eventType = norm.eventType,
                        targetDurationS = norm.targetDurationS,
                        targetTss = norm.targetTss,
                        notes = norm.notes,
                        route = norm.route,
                        groupRide = item.groupRide,
                    ),
                )
            } catch (_: IllegalArgumentException) {
                // ignore malformed records
            }
        }
        return out.sortedWith(
            compareBy<GoalEvent> { it.day }
                .thenBy { PRIORITY_RANK[it.priority] ?: 99 }
                .thenBy { it.name },
        )
    }

    fun eventLoadTss(event: GoalEventData?): Int {
        if (event == null) return 0
        if (event.targetTss != null && event.targetTss > 0) return event.targetTss
        if (event.targetDurationS != null && event.targetDurationS > 0) {
            val hours = event.targetDurationS / 3600.0
            val perHour = if (event.priority == "C") 55.0 else 70.0
            return jsRoundInt(hours * perHour)
        }
        return 0
    }

    fun eventLoadTss(event: GoalEvent?): Int {
        if (event == null) return 0
        return eventLoadTss(
            GoalEventData(
                name = event.name,
                priority = event.priority,
                eventType = event.eventType,
                targetDurationS = event.targetDurationS,
                targetTss = event.targetTss,
                notes = event.notes,
                route = event.route,
            ),
        )
    }

    fun phaseFromWeeksOut(weeksOut: Int): String? = when {
        weeksOut < 0 || weeksOut > MAX_CYCLE_WEEKS -> null
        weeksOut <= 1 -> "taper"
        weeksOut <= 3 -> "peak"
        weeksOut <= 8 -> "build"
        else -> "base"
    }

    fun phaseForWeek(goals: List<GoalEvent>, dayOrWeek: String): WeekPhase {
        val monday = LocalDates.weekStart(dayOrWeek)
        val sunday = LocalDates.addDays(monday, 6)
        val aGoals = goals.filter { it.priority == "A" }
        val weekGoals = goals.filter { it.day >= monday && it.day <= sunday }

        val targetGoal = aGoals.firstOrNull { LocalDates.weekStart(it.day) >= monday }
        val weeksToGoal = targetGoal?.let {
            jsRoundInt(LocalDates.daysBetween(monday, LocalDates.weekStart(it.day)) / 7.0)
        }
        val phase = weeksToGoal?.let { phaseFromWeeksOut(it) }
        val label = phase?.let { PHASE_LABELS[it] }
        val inBTaper = goals.any { g ->
            g.priority == "B" &&
                LocalDates.addDays(g.day, -B_TAPER_DAYS) <= sunday &&
                LocalDates.addDays(g.day, -1) >= monday
        }
        val miniTaper = inBTaper && phase != "taper"

        return WeekPhase(
            week = monday,
            phase = phase,
            label = label,
            targetGoal = if (phase != null) targetGoal else null,
            weeksToGoal = if (phase != null) weeksToGoal else null,
            miniTaper = miniTaper,
            goals = weekGoals,
        )
    }

    fun phaseForWeekFromPlan(plan: List<PlanEntry>, dayOrWeek: String): WeekPhase =
        phaseForWeek(goalEventsFromPlan(plan), dayOrWeek)

    fun weeklyPhases(goals: List<GoalEvent>, fromDay: String, toDay: String): List<WeekPhase> {
        if (fromDay.isEmpty() || toDay.isEmpty() || fromDay > toDay) return emptyList()
        val start = LocalDates.weekStart(fromDay)
        val end = LocalDates.weekStart(toDay)
        val count = (LocalDates.daysBetween(start, end) / 7) + 1
        return (0 until count).map { i ->
            phaseForWeek(goals, LocalDates.addDays(start, i * 7))
        }
    }

    fun weeklyPhasesFromPlan(plan: List<PlanEntry>, fromDay: String, toDay: String): List<WeekPhase> =
        weeklyPhases(goalEventsFromPlan(plan), fromDay, toDay)
}
