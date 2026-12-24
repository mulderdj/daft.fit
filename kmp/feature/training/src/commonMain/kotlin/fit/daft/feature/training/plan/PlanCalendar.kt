package fit.daft.feature.training.plan

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.daftGroupShape
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.DaftGroupGap
import fit.daft.ui.designsystem.DaftDateBadge
import androidx.compose.ui.graphics.Shape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.date.LocalDates
import fit.daft.training.history.Plan
import fit.daft.training.history.Season
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** A day's TSS as a shade 0..4 of the year heatmap; any activity is at least 1. */
internal fun dayLevel(activities: Int, tss: Double): Int =
    if (activities == 0) 0 else 1 + listOf(50.0, 100.0, 150.0).count { tss >= it }

private val LEVEL_TITLES = listOf("0", "1–49", "50–99", "100–149", "150+")
private const val WEEKS_BEFORE_DATA = 8
private const val WEEKS_AFTER_DATA = 26

@Composable
private fun levelColor(level: Int): Color {
    val colors = DaftThemeTokens.colors
    return if (level == 0) colors.surface2 else colors.accent.copy(alpha = listOf(0f, 0.25f, 0.45f, 0.7f, 1f)[level])
}

/** The Mondays the week list can scroll through: from before the first activity to well after the last plan. */
internal fun calendarWeeks(state: PlanUiState): List<String> {
    val days = state.planByDay.keys + state.ridesByDay.keys + state.today + state.anchor
    val first = LocalDates.addDays(LocalDates.weekStart(days.min()), -7 * WEEKS_BEFORE_DATA)
    val last = LocalDates.addDays(LocalDates.weekStart(days.max()), 7 * WEEKS_AFTER_DATA)
    return generateSequence(first) { LocalDates.addDays(it, 7) }.takeWhile { it <= last }.toList()
}

/** The day to go to for ‹ and ›: a week in the week list, else a month, else a year. */
internal fun stepDay(anchor: String, dir: Int, mode: CalendarMode, weekList: Boolean): String = when {
    mode == CalendarMode.YEAR -> LocalDate.parse(LocalDates.monthStart(anchor)).plus(dir, DateTimeUnit.YEAR).toString()
    weekList -> LocalDates.addDays(LocalDates.weekStart(anchor), 7 * dir)
    else -> LocalDate.parse(LocalDates.monthStart(anchor)).plus(dir, DateTimeUnit.MONTH).toString()
}

/** Calendar: a continuous week list on a phone, a month grid on wider screens, or a year as a heatmap. */
@Composable
internal fun CalendarTabContent(state: PlanUiState, windowSizeClass: DaftWindowSizeClass, onIntent: (PlanIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val names = rememberDayNames()
    val weekList = windowSizeClass == DaftWindowSizeClass.COMPACT
    val yearMode = state.calendarMode == CalendarMode.YEAR
    var picking by remember { mutableStateOf(false) }
    val title = when {
        yearMode -> state.anchor.take(4)
        weekList -> names.week(LocalDates.weekStart(state.anchor))
        else -> names.monthYear(state.anchor)
    }
    val stepKeys = when {
        yearMode -> "calendar.prevYear" to "calendar.nextYear"
        weekList -> "calendar.prevWeek" to "calendar.nextWeek"
        else -> "calendar.prevMonth" to "calendar.nextMonth"
    }

    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), modifier = Modifier.fillMaxSize()) {
        // Capacitor order: title (tap to jump) · Days | Year, then + Goal · ‹ Today ›.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            val jumpLabel = daftString("calendar.jump")
            Box(Modifier.weight(1f)) {
                TextButton(
                    onClick = { picking = true },
                    modifier = Modifier.heightIn(min = 48.dp).daftFocusRing().semantics { contentDescription = "$jumpLabel: $title" },
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
                }
            }
            val yearLabel = daftString("calendar.year")
            val daysLabel = daftString(if (weekList) "calendar.week" else "calendar.month")
            DaftSegmentedControl(
                options = CalendarMode.entries,
                selected = state.calendarMode,
                onSelect = { onIntent(PlanIntent.SetCalendarMode(it)) },
                labelOf = { if (it == CalendarMode.YEAR) yearLabel else daysLabel },
                modifier = Modifier.width(160.dp),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { onIntent(PlanIntent.SelectDay(maxOf(state.anchor, state.today), addGoal = true)) }) {
                Text(daftString("calendar.addGoal"), color = colors.ink)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onIntent(PlanIntent.JumpToDay(stepDay(state.anchor, -1, state.calendarMode, weekList))) }) {
                    Icon(DaftIcons.ChevronLeft, contentDescription = daftString(stepKeys.first), tint = colors.ink, modifier = Modifier.size(24.dp))
                }
                FilledTonalButton(onClick = { onIntent(PlanIntent.JumpToDay(state.today)) }) { Text(daftString("calendar.today"), color = colors.ink) }
                IconButton(onClick = { onIntent(PlanIntent.JumpToDay(stepDay(state.anchor, 1, state.calendarMode, weekList))) }) {
                    Icon(DaftIcons.ChevronRight, contentDescription = daftString(stepKeys.second), tint = colors.ink, modifier = Modifier.size(24.dp))
                }
            }
        }
        when {
            yearMode -> YearHeatmap(state, names, weeksAsRows = weekList, onIntent, Modifier.weight(1f))
            weekList -> WeekList(state, names, onIntent, Modifier.weight(1f))
            else -> MonthGrid(state, names, onIntent, Modifier.weight(1f))
        }
    }

    if (picking) {
        MonthPicker(
            state = state,
            names = names,
            onPick = { month ->
                picking = false
                onIntent(if (yearMode) PlanIntent.JumpToDay(month) else PlanIntent.OpenMonth(month))
            },
            onDismiss = { picking = false },
        )
    }
}

// ---- the week list ----

@Composable
private fun WeekList(state: PlanUiState, names: DayNames, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val weeks = remember(state.planByDay, state.ridesByDay, state.today) { calendarWeeks(state) }
    val anchorWeek = LocalDates.weekStart(state.anchor)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = weeks.indexOf(anchorWeek).coerceAtLeast(0))
    val weeksNow by rememberUpdatedState(weeks)
    val anchorNow by rememberUpdatedState(anchorWeek)
    LaunchedEffect(state.anchorJumps) {
        val target = weeksNow.indexOf(anchorNow)
        if (target < 0 || target == list.firstVisibleItemIndex && list.firstVisibleItemScrollOffset == 0) return@LaunchedEffect
        if (kotlin.math.abs(target - list.firstVisibleItemIndex) <= 4) list.animateScrollToItem(target) else list.scrollToItem(target)
    }
    // The title follows the week at the top.
    LaunchedEffect(list) {
        snapshotFlow { if (list.isScrollInProgress) weeksNow.getOrNull(list.firstVisibleItemIndex) else null }
            .distinctUntilChanged()
            .drop(1)
            .collect { week -> if (week != null && week != anchorNow) onIntent(PlanIntent.ScrolledTo(week)) }
    }
    LazyColumn(state = list, modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(weeks, key = { it }) { monday ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PhaseRow(state.goalEvents, monday)
                for (i in 0..6) {
                    val day = LocalDates.addDays(monday, i)
                    val today = day == state.today
                    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(shape)
                            .daftFocusRing(shape)
                            .clickable(onClickLabel = names.day(day)) { onIntent(PlanIntent.SelectDay(day)) },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val (weekday, number) = names.leaf(day)
                        DaftDateBadge(weekday, number, today = today, tone = if (today) null else DaftTone(Color.Transparent, DaftThemeTokens.colors.ink))
                        Column(Modifier.weight(1f).heightIn(min = 52.dp), verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
                            DayItems(state, day, list = true)
                        }
                    }
                }
            }
        }
    }
}

/** The season phase of the week and how far away its goal is; nothing without a goal ahead. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhaseRow(goals: List<GoalEvent>, monday: String) {
    val phase = remember(goals, monday) { Season.phaseForWeek(goals, monday) }
    if (phase.phase == null && !phase.miniTaper) return
    val colors = DaftThemeTokens.colors
    val target = phase.targetGoal
    val meta = when {
        target != null && phase.weeksToGoal == 0 -> daftString("calendar.raceWeek", mapOf("name" to target.name))
        target != null -> daftString("calendar.weeksTo", mapOf("n" to phase.weeksToGoal, "name" to target.name))
        else -> phase.goals.firstOrNull { it.priority == "B" }?.let { daftString("calendar.tuneUp", mapOf("name" to it.name)) }
    }
    val tone = colors.tone(phase.phase?.let { phaseColor(it) } ?: colors.good)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 8.dp).fillMaxWidth()
            .background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.medium)).padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        phase.phase?.let { Text(daftString("season.phase.$it"), style = MaterialTheme.typography.titleSmall, color = tone.content) }
        if (phase.miniTaper) Text(daftString("calendar.miniTaper"), style = MaterialTheme.typography.titleSmall, color = tone.content)
        meta?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tone.content, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun phaseColor(phase: String): Color = with(DaftThemeTokens.colors) {
    when (phase) {
        "base" -> accent
        "build" -> warn
        "peak" -> danger
        else -> good
    }
}

@Composable
internal fun priorityColor(priority: String): Color = with(DaftThemeTokens.colors) {
    when (priority) {
        "A" -> danger
        "B" -> warn
        else -> accent
    }
}

/** A small filled word: a status, a sport, where something came from. */
@Composable
internal fun Tag(text: String, color: Color = DaftThemeTokens.colors.muted) {
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val colors = DaftThemeTokens.colors
    val tone = if (color == colors.muted) DaftTone(colors.surface2, colors.muted) else colors.tone(color)
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = tone.content,
        maxLines = 1,
        modifier = Modifier.background(tone.container, shape).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** A day's goals, planned workouts (with the activity that did them) and other activities. */
@Composable
private fun DayItems(state: PlanUiState, day: String, list: Boolean = false) {
    val colors = DaftThemeTokens.colors
    val entries = state.planByDay[day].orEmpty().filterNot(Season::isGoalEvent)
    val rides = state.ridesByDay[day].orEmpty()
    val goals = state.goalEvents.filter { it.day == day }
    val done = entries.mapNotNullTo(HashSet()) { it.rideId }
    val others = rides.filter { it.id !in done }
    val count = goals.size + entries.size + others.size
    var at = 0
    if (list && count == 0) Box(Modifier.fillMaxWidth().height(52.dp).background(colors.surface.copy(alpha = 0.5f), RoundedCornerShape(DaftThemeTokens.radii.medium)))
    // In the list each item is a filled row of the day's group; in a month cell only a mark and its text.
    val shapes = if (list) List(count) { daftGroupShape(it, count) } else emptyList()
    for (goal in goals) {
        DayItem(name = "${goal.priority} · ${goal.name}", accent = priorityColor(goal.priority), meta = goalMeta(goal).ifEmpty { daftString("calendar.goalEvent") }, shape = shapes.getOrNull(at++), filled = true)
    }
    for (entry in entries) {
        val status = Plan.planStatus(entry, state.today)
        val planned = (Plan.plannedTss(entry.workout, state.ftp) ?: 0.0).roundToInt()
        val ride = entry.rideId?.let { id -> rides.firstOrNull { it.id == id } }
        val load = when {
            entry.workout == null -> daftString("calendar.notReadable")
            ride != null -> daftString("calendar.plannedActual", mapOf("p" to planned, "a" to (ride.tss ?: 0.0).roundToInt()))
            else -> "$planned TSS"
        }
        DayItem(
            name = entryName(entry),
            accent = statusColor(status),
            meta = listOfNotNull(daftString("calendar.status.$status"), load, originName(entry.origin)).joinToString(" · "),
            shape = shapes.getOrNull(at++),
            filled = status != "planned" && status != "upcoming",
        )
    }
    for (ride in others) {
        DayItem(
            name = ride.name ?: daftString("feed.workout"),
            accent = colors.good,
            meta = "${durationText(ride.duration)} · ${(ride.tss ?: 0.0).roundToInt()} TSS",
            shape = shapes.getOrNull(at++),
            filled = true,
        )
    }
}

@Composable
internal fun entryName(entry: PlanEntry): String = entry.workout?.meta?.name ?: daftString("feed.workout")

internal fun originName(origin: String): String? = when (origin) {
    "intervals" -> "intervals.icu"
    "ai" -> "AI"
    else -> null
}

@Composable
internal fun statusColor(status: String): Color = with(DaftThemeTokens.colors) {
    when (status) {
        "done" -> good
        "missed" -> danger
        else -> accent
    }
}

@Composable
internal fun goalMeta(goal: GoalEvent): String = listOfNotNull(
    goal.eventType?.takeIf { type -> Season.EVENT_TYPES.any { it.first == type } }?.let { daftString("season.type.$it") },
    goal.targetDurationS?.let { durationText(it.toDouble()) },
    goal.targetTss?.let { "$it TSS" },
    originName(goal.origin),
).joinToString(" · ")

@Composable
private fun DayItem(name: String, accent: Color, meta: String, shape: Shape?, filled: Boolean) {
    val colors = DaftThemeTokens.colors
    if (shape != null) {
        // Done, missed and goal days take their colour; what is still planned stays quiet.
        val tone = if (filled) colors.tone(accent) else DaftTone(colors.surface, colors.ink)
        Column(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(tone.container, shape).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = tone.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = if (filled) tone.content else colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent, RoundedCornerShape(2.dp)))
        Column {
            Text(name, style = MaterialTheme.typography.bodySmall, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.labelSmall, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---- the month grid ----

@Composable
private fun MonthGrid(state: PlanUiState, names: DayNames, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val month = state.anchor.take(7)
    val first = LocalDates.weekStart(LocalDates.monthStart(state.anchor))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (name in names.short) {
                Text(name, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, modifier = Modifier.weight(1f).padding(start = 4.dp))
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (week in 0..5) {
                val monday = LocalDates.addDays(first, 7 * week)
                // A sixth row only when the month reaches it.
                if (week == 5 && monday.take(7) != month) break
                PhaseRow(state.goalEvents, monday)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0..6) MonthCell(state, names, LocalDates.addDays(monday, i), month, onIntent, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MonthCell(state: PlanUiState, names: DayNames, day: String, month: String, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val today = day == state.today
    val inMonth = day.startsWith(month)
    val label = names.dayLong(day)
    Column(
        modifier = modifier
            .fillMaxHeight()
            .heightIn(min = 84.dp)
            .clip(shape)
            .background(if (inMonth) colors.surface else colors.recessed)
            .then(if (today) Modifier.border(2.dp, colors.accent, shape) else Modifier)
            .daftFocusRing(shape)
            .clickable(onClickLabel = label) { onIntent(PlanIntent.SelectDay(day)) }
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("${DayNames.dayOfMonth(day)}", style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = if (inMonth) colors.ink else colors.muted)
        DayItems(state, day)
    }
}

// ---- the year ----

private class YearDay(val day: String, val week: Int, val weekday: Int, val activities: Int, val tss: Double, val planned: Boolean)

private fun yearDays(year: String, plan: Map<String, List<PlanEntry>>, rides: Map<String, List<RideSummary>>): List<YearDay> {
    val first = LocalDates.weekStart("$year-01-01")
    return generateSequence(0) { it + 1 }.map { it to LocalDates.addDays(first, it) }.takeWhile { it.second <= "$year-12-31" }
        .filter { it.second.startsWith(year) }
        .map { (i, day) ->
            val list = rides[day].orEmpty()
            YearDay(day, i / 7, i % 7, list.size, list.sumOf { it.tss ?: 0.0 }, day in plan)
        }.toList()
}

@Composable
private fun YearHeatmap(state: PlanUiState, names: DayNames, weeksAsRows: Boolean, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val year = state.anchor.take(4)
    val days = remember(year, state.planByDay, state.ridesByDay) { yearDays(year, state.planByDay, state.ridesByDay) }
    val weeks = remember(days) { days.groupBy { it.week }.toList() }
    val rides = remember(year, state.ridesByDay) { state.ridesByDay.filterKeys { it.startsWith(year) }.values.flatten() }
    val hours = (rides.sumOf { it.duration } / 360.0).roundToInt() / 10.0

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            daftString("calendar.yearTotals", mapOf("acts" to activitiesText(rides.size), "hours" to hours, "tss" to rides.sumOf { it.tss ?: 0.0 }.roundToInt())),
            style = MaterialTheme.typography.bodySmall,
            color = colors.muted,
        )
        if (weeksAsRows) {
            // A row per week, Monday to Sunday across, the months down the side.
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.width(MONTH_LABEL))
                names.initials.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f).padding(start = 6.dp)) }
            }
            val list = rememberLazyListState()
            LaunchedEffect(state.anchorJumps, year) {
                val at = weeks.indexOfFirst { (_, w) -> w.any { it.day.take(7) == state.anchor.take(7) } }
                if (at >= 0) list.scrollToItem(at)
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f)) {
                items(weeks, key = { it.first }) { (_, week) ->
                    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        MonthLabel(week, names, onIntent, Modifier.width(MONTH_LABEL))
                        for (weekday in 0..6) {
                            val day = week.firstOrNull { it.weekday == weekday }
                            if (day == null) Spacer(Modifier.weight(1f)) else YearCell(day, state.today, names, onIntent, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for ((_, week) in weeks) {
                    Column(Modifier.width(YEAR_CELL)) {
                        Box(Modifier.height(24.dp).width(YEAR_CELL)) { MonthLabel(week, names, onIntent, Modifier) }
                        for (weekday in 0..6) {
                            val day = week.firstOrNull { it.weekday == weekday }
                            if (day == null) Spacer(Modifier.size(YEAR_CELL)) else YearCell(day, state.today, names, onIntent, Modifier.size(YEAR_CELL))
                        }
                    }
                }
            }
        }
        YearLegend()
        if (!weeksAsRows) Spacer(Modifier.weight(1f))
    }
}

private val MONTH_LABEL = 44.dp
private val YEAR_CELL = 22.dp

/** The month's name beside its first week; tap for its days. */
@Composable
private fun MonthLabel(week: List<YearDay>, names: DayNames, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val first = week.firstOrNull { it.day.endsWith("-01") }
    if (first == null) {
        Spacer(modifier)
        return
    }
    Text(
        names.monthShort(first.day),
        style = MaterialTheme.typography.labelSmall,
        color = DaftThemeTokens.colors.ink,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible,
        modifier = modifier.clickable { onIntent(PlanIntent.OpenMonth(first.day)) }.padding(vertical = 4.dp),
    )
}

@Composable
private fun YearCell(day: YearDay, today: String, names: DayNames, onIntent: (PlanIntent) -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(3.dp)
    val name = names.day(day.day)
    val stats = if (day.activities == 0) name
    else daftString("calendar.stats", mapOf("label" to name, "acts" to activitiesText(day.activities), "tss" to day.tss.roundToInt()))
    val label = if (day.planned) "$stats · ${daftString("calendar.hasPlan")}" else stats
    Box(modifier.clickable { onIntent(PlanIntent.SelectDay(day.day)) }.semantics { contentDescription = label }.padding(1.5.dp)) {
        Box(
            Modifier.fillMaxSize().background(levelColor(dayLevel(day.activities, day.tss)), shape)
                .then(if (day.day == today) Modifier.border(2.dp, colors.ink, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) { if (day.planned) PlanDot() }
    }
}

/** The mark of a planned day. */
@Composable
private fun PlanDot() = Box(Modifier.size(5.dp).background(DaftThemeTokens.colors.warn, RoundedCornerShape(3.dp)))

@Composable
private fun YearLegend() {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(3.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = MaterialTheme.typography.labelSmall
        Text(daftString("calendar.less"), style = style, color = colors.muted)
        LEVEL_TITLES.forEachIndexed { level, title ->
            Box(Modifier.size(14.dp).background(levelColor(level), shape).semantics { contentDescription = "$title TSS" })
        }
        Text(daftString("calendar.more"), style = style, color = colors.muted)
        Spacer(Modifier.width(6.dp))
        Box(Modifier.size(14.dp).background(colors.surface2, shape), contentAlignment = Alignment.Center) { PlanDot() }
        Text(daftString("calendar.hasPlan"), style = style, color = colors.muted)
    }
}

@Composable
private fun activitiesText(n: Int): String = daftString(if (n == 1) "calendar.activity" else "calendar.activities", mapOf("n" to n))

/** Every year that has something, month by month, shaded by its load; tap to go there. */
@Composable
private fun MonthPicker(state: PlanUiState, names: DayNames, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val byMonth = remember(state.ridesByDay) { state.ridesByDay.entries.groupBy({ it.key.take(7) }, { it.value }).mapValues { it.value.flatten() } }
    val years = remember(state.ridesByDay, state.planByDay) {
        (state.ridesByDay.keys + state.planByDay.keys + state.today).map { it.take(4) }.distinct().sortedDescending()
    }
    val most = byMonth.values.maxOfOrNull { m -> m.sumOf { it.tss ?: 0.0 } }?.coerceAtLeast(1.0) ?: 1.0
    DaftDialog(title = daftString("calendar.jump"), onDismissRequest = onDismiss, dismissLabel = daftString("common.close")) {
        for (year in years) {
            Text(year, style = MaterialTheme.typography.titleSmall, color = colors.ink)
            for (row in (1..12).chunked(3)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in row) {
                        val month = "$year-${m.toString().padStart(2, '0')}"
                        val rides = byMonth[month].orEmpty()
                        val tss = rides.sumOf { it.tss ?: 0.0 }
                        val level = if (rides.isEmpty()) 0 else ceil(4 * tss / most).toInt().coerceIn(1, 4)
                        val current = state.anchor.startsWith(month)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 56.dp)
                                .clip(shape)
                                .background(colors.surface2)
                                .then(if (current) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                                .daftFocusRing(shape)
                                .clickable { onPick("$month-01") }
                                .padding(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(names.monthShort("$month-01"), style = MaterialTheme.typography.labelMedium, color = colors.ink)
                            Text(if (rides.isEmpty()) "–" else activitiesText(rides.size), style = MaterialTheme.typography.labelSmall, color = colors.muted)
                            if (rides.isNotEmpty()) Text("${tss.roundToInt()} TSS", style = MaterialTheme.typography.labelSmall, color = colors.muted)
                            Spacer(Modifier.weight(1f))
                            Box(Modifier.fillMaxWidth().height(4.dp).background(levelColor(level), shape))
                        }
                    }
                }
            }
        }
    }
}
