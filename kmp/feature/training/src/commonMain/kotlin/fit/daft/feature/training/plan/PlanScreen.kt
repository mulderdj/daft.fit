package fit.daft.feature.training.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutMeta
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.model.GoalEventData
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.dismissOnEscape
import fit.daft.ui.designsystem.i18n.daftString

/**
 * Adaptive Plan screen with Calendar, Workout Library, and Season tabs.
 */
@Composable
fun PlanScreen(
    state: PlanUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onImportWorkoutRequest: () -> Unit,
    ftp: Double = 250.0,
    /** Slot before the page title: the app shell puts the photo pill (opens You) here. */
    headerLeading: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        val tabLabels = PlanTab.entries.associateWith { it.text() }
        // Capacitor layout: the header switch is Calendar | Library; goal events open from "+ Goal".
        val switchTabs = listOf(PlanTab.CALENDAR, PlanTab.LIBRARY)
        val switchSelected = if (state.activeTab == PlanTab.LIBRARY) PlanTab.LIBRARY else PlanTab.CALENDAR
        if (windowSizeClass == DaftWindowSizeClass.COMPACT) {
            // Phone: the title, then Calendar / Library full width underneath.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerLeading?.invoke()
                Text(text = daftString("nav.plan"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            DaftSegmentedControl(
                options = switchTabs,
                selected = switchSelected,
                onSelect = { onIntent(PlanIntent.SelectTab(it)) },
                labelOf = { tabLabels.getValue(it) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    headerLeading?.invoke()
                    Text(
                        text = daftString("nav.plan"),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.ink,
                    )
                }
                DaftSegmentedControl(
                    options = switchTabs,
                    selected = switchSelected,
                    onSelect = { onIntent(PlanIntent.SelectTab(it)) },
                    labelOf = { tabLabels.getValue(it) },
                    modifier = Modifier.width(300.dp),
                )
            }
        }

        val banner = state.statusMessage ?: state.errorMessage
        if (banner != null) {
            val isErr = state.errorMessage != null
            DaftCard(accentStripeColor = if (isErr) colors.danger else colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(banner, style = MaterialTheme.typography.bodySmall, color = if (isErr) colors.danger else colors.ink, modifier = Modifier.weight(1f))
                    Text(
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        modifier = Modifier.clickable { onIntent(PlanIntent.DismissMessage) }.padding(4.dp),
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.activeTab) {
                PlanTab.CALENDAR -> CalendarTabContent(state, onIntent)
                PlanTab.LIBRARY -> LibraryTabContent(state, onIntent, onStartWorkout, onImportWorkoutRequest)
                PlanTab.SEASON -> SeasonTabContent(state, onIntent, onBack = { onIntent(PlanIntent.SelectTab(PlanTab.CALENDAR)) })
            }
        }
    }

    val selDay = state.selectedDay
    if (selDay != null) {
        PlanDayDialog(
            day = selDay,
            today = state.today,
            entries = state.dayEntries,
            rides = state.dayRides,
            libraryWorkouts = state.libraryWorkouts,
            onStartWorkout = onStartWorkout,
            onScheduleWorkout = { day, workout -> onIntent(PlanIntent.ScheduleWorkout(day, workout)) },
            onRescheduleEntry = { id, newDay -> onIntent(PlanIntent.RescheduleEntry(id, newDay)) },
            onMarkDone = { id -> onIntent(PlanIntent.MarkEntryDone(id)) },
            onDeleteEntry = { id -> onIntent(PlanIntent.DeletePlanEntry(id)) },
            onDismiss = { onIntent(PlanIntent.SelectDay(null)) },
        )
    }

    state.editingWorkout?.let { editing ->
        WorkoutEditorDialog(
            initialWorkout = editing,
            ftp = ftp,
            onSave = { onIntent(PlanIntent.SaveCustomWorkout(it)) },
            onDismiss = { onIntent(PlanIntent.OpenWorkoutEditor(null)) },
        )
    }
}

@Composable
private fun CalendarTabContent(
    state: PlanUiState,
    onIntent: (PlanIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val dayNames = (1..7).map { daftString("kmp.wd.$it") }
    val yearMode = state.calendarMode == CalendarMode.YEAR
    val anchorYear = state.visibleMonthAnchor.take(4)
    val anchorMonth = state.visibleMonthAnchor.drop(5).take(2).toIntOrNull() ?: 1
    val monthNames = (1..12).map { daftString("kmp.month.$it") }
    val title = if (yearMode) anchorYear
    else daftString("kmp.plan.monthYear", mapOf("month" to monthNames[anchorMonth - 1], "year" to anchorYear))
    val step = if (yearMode) 12 else 1

    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2), modifier = Modifier.fillMaxSize()) {
        // Capacitor order: title (tap to jump) · Days | Year, then + Goal · ‹ Today ›.
        val daysLabel = daftString("kmp.plan.modeDays")
        val yearLabel = daftString("calendar.year")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                MonthJumpMenu(
                    title = title,
                    year = anchorYear,
                    monthNames = monthNames,
                    today = state.today,
                    onJump = { onIntent(PlanIntent.JumpToMonth(it)) },
                )
            }
            DaftSegmentedControl(
                options = CalendarMode.entries,
                selected = state.calendarMode,
                onSelect = { onIntent(PlanIntent.SetCalendarMode(it)) },
                labelOf = { if (it == CalendarMode.YEAR) yearLabel else daysLabel },
                modifier = Modifier.width(160.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { onIntent(PlanIntent.SelectTab(PlanTab.SEASON)) }) {
                Text(daftString("calendar.addGoal"), color = colors.ink)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onIntent(PlanIntent.NavigateMonth(-step)) }) {
                    Icon(
                        DaftIcons.ChevronLeft,
                        contentDescription = daftString(if (yearMode) "calendar.prevYear" else "calendar.prevMonth"),
                        tint = colors.ink,
                        modifier = Modifier.size(16.dp),
                    )
                }
                TextButton(onClick = { onIntent(PlanIntent.JumpToMonth(state.today.take(8) + "01")) }) {
                    Text(daftString("calendar.today"), color = colors.ink)
                }
                IconButton(onClick = { onIntent(PlanIntent.NavigateMonth(step)) }) {
                    Icon(
                        DaftIcons.ChevronRight,
                        contentDescription = daftString(if (yearMode) "calendar.nextYear" else "calendar.nextMonth"),
                        tint = colors.ink,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (yearMode) {
            YearGrid(state.yearMonths, monthNames, onJump = { onIntent(PlanIntent.JumpToMonth(it)) }, modifier = Modifier.weight(1f))
            return@Column
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (d in dayNames) {
                Text(
                    text = d.uppercase(),
                    style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                    color = colors.muted,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
            }
        }

        val weeks = state.calendarCells.chunked(7)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Short windows (phone landscape): rows keep a 48dp target and the month scrolls instead.
            val fits = weeks.isEmpty() || (maxHeight - 4.dp * (weeks.size - 1)) / weeks.size >= 48.dp
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = if (fits) Modifier.fillMaxSize() else Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                for (week in weeks) {
                    Row(
                        modifier = Modifier.fillMaxWidth().then(if (fits) Modifier.weight(1f) else Modifier.height(48.dp)),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (cell in week) {
                            val borderCol = when {
                                cell.isToday -> colors.accent
                                cell.status == "done" -> colors.good
                                cell.status == "missed" -> colors.danger
                                else -> colors.line
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(shape)
                                    .background(if (cell.inMonth) colors.surface else colors.recessed)
                                    .border(if (cell.isToday) 2.dp else 1.dp, borderCol, shape)
                                    .clickable { onIntent(PlanIntent.SelectDay(cell.day)) }
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = cell.day.takeLast(2),
                                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                        color = if (cell.inMonth) colors.ink else colors.muted.copy(alpha = 0.5f),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        if (cell.hasGoalEvent) {
                                            Icon(DaftIcons.StarFill, contentDescription = daftString("kmp.plan.goal"), tint = colors.warn, modifier = Modifier.size(10.dp))
                                        }
                                        if (cell.hasIntervalsOrigin) {
                                            Icon(DaftIcons.Intervals, contentDescription = daftString("analysis.intervals"), tint = colors.brandIntervals, modifier = Modifier.size(10.dp))
                                        }
                                    }
                                }
                                if (cell.totalTss > 0.0) {
                                    Text(
                                        text = "${cell.totalTss.roundToInt()}",
                                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                        color = when (cell.status) {
                                            "done" -> colors.good
                                            "missed" -> colors.danger
                                            else -> colors.accent
                                        },
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The month title: opens a menu of this year's months plus Today. */
@Composable
private fun MonthJumpMenu(
    title: String,
    year: String,
    monthNames: List<String>,
    today: String,
    onJump: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(false) }
    val jumpLabel = daftString("calendar.jump")
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.heightIn(min = 48.dp).daftFocusRing().semantics { contentDescription = "$jumpLabel: $title" },
        ) {
            Text(title, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont), color = colors.ink, maxLines = 1)
            Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.dismissOnEscape { open = false },
        ) {
            DropdownMenuItem(
                text = { Text(daftString("calendar.today"), color = colors.accent) },
                onClick = { open = false; onJump(today.take(8) + "01") },
            )
            monthNames.forEachIndexed { i, name ->
                val mm = (i + 1).toString().padStart(2, '0')
                DropdownMenuItem(
                    text = { Text(name, color = colors.ink) },
                    onClick = { open = false; onJump("$year-$mm-01") },
                )
            }
        }
    }
}

/** Year view: one card per month with its done/planned count and load; tap opens the month. */
@Composable
private fun YearGrid(
    months: List<YearMonthCell>,
    monthNames: List<String>,
    onJump: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in months.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (m in row) {
                    val month = m.monthStart.drop(5).take(2).toIntOrNull() ?: 1
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 72.dp)
                            .clip(shape)
                            .background(colors.surface)
                            .border(if (m.isCurrent) 2.dp else 1.dp, if (m.isCurrent) colors.accent else colors.line, shape)
                            .daftFocusRing(shape)
                            .clickable { onJump(m.monthStart) }
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(monthNames[month - 1], style = MaterialTheme.typography.titleSmall, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            daftString("kmp.plan.yearCell", mapOf("done" to "${m.done}", "planned" to "${m.planned}", "rides" to "${m.rides}")),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.muted,
                            maxLines = 2,
                        )
                        if (m.tss > 0.0) {
                            Text(
                                daftString("kmp.plan.tss", mapOf("tss" to "${m.tss.roundToInt()}")),
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.accent,
                            )
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun LibraryTabContent(
    state: PlanUiState,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onImportWorkoutRequest: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2), modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.libraryQuery,
                onValueChange = { onIntent(PlanIntent.SetLibraryQuery(it)) },
                placeholder = { Text(daftString("kmp.plan.searchWorkouts"), color = colors.muted) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onImportWorkoutRequest,
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Icon(DaftIcons.UploadFile, contentDescription = daftString("kmp.plan.importWorkout"), tint = colors.ink, modifier = Modifier.size(16.dp))
            }
            Button(
                onClick = { onIntent(PlanIntent.OpenWorkoutEditor(Workout(meta = WorkoutMeta(name = "New Workout", category = "Custom")))) },
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Icon(DaftIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(daftString("kmp.plan.new"))
            }
        }

        // Few categories: one scrollable row of filter chips. Many: a dropdown.
        if (state.categories.size > 5) {
            DaftChipSelect(
                options = state.categories,
                selected = state.selectedCategory,
                onSelect = { onIntent(PlanIntent.SetLibraryCategory(it)) },
                labelOf = { it },
                contentDescription = daftString("analysis.category"),
            )
        } else {
            DaftFilterChips(
                options = state.categories,
                isSelected = { state.selectedCategory == it },
                onToggle = { onIntent(PlanIntent.SetLibraryCategory(it)) },
                labelOf = { it },
                multiSelect = false,
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            items(state.libraryWorkouts, key = { it.id }) { item ->
                DaftCard(accentStripeColor = if (item.isBuiltIn) null else colors.accent) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.workout.meta.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${item.category} · ${TrainingConverters.formatDuration(item.durationSec)}" +
                                    (item.estimatedTss?.let { " · ${it.roundToInt()} TSS" } ?: ""),
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        Button(
                            onClick = { onStartWorkout(item.workout) },
                            shape = shape,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                        ) {
                            Text(daftString("nav.ride"))
                        }
                    }
                    Spacer(Modifier.height(spacing.s2))
                    WorkoutProfileGraph(
                        blocks = item.blocks,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = spacing.s1),
                        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    ) {
                        Text(
                            text = daftString("kmp.training.scheduleToday"),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            modifier = Modifier.clickable { onIntent(PlanIntent.ScheduleWorkout(state.today, item.workout)) }.padding(4.dp),
                        )
                        if (!item.isBuiltIn) {
                            Text(
                                text = daftString("dialog.edit"),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.ink,
                                modifier = Modifier.clickable { onIntent(PlanIntent.OpenWorkoutEditor(item.workout)) }.padding(4.dp),
                            )
                            Text(
                                text = daftString("common.delete"),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.danger,
                                modifier = Modifier.clickable { onIntent(PlanIntent.DeleteCustomWorkout(item.id)) }.padding(4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeasonTabContent(
    state: PlanUiState,
    onIntent: (PlanIntent) -> Unit,
    onBack: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        item("goals-back") {
            TextButton(onClick = onBack) {
                Icon(DaftIcons.ChevronLeft, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                Text(daftString("workouts.calendar"), color = colors.accent)
            }
        }
        item("goals-header") {
            DaftSectionHeader(
                title = daftString("kmp.plan.goalEventsN", mapOf("n" to "${state.goalEvents.size}")),
                trailing = {
                    OutlinedButton(
                        onClick = {
                            onIntent(
                                PlanIntent.SaveGoalEvent(
                                    day = state.today,
                                    data = GoalEventData(name = "Target Event", priority = "A", eventType = "race"),
                                ),
                            )
                        },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("+ Goal", color = colors.ink)
                    }
                },
            )
        }
        items(state.goalEvents, key = { it.id }) { goal ->
            DaftCard(accentStripeColor = when (goal.priority) {
                "A" -> colors.danger
                "B" -> colors.warn
                else -> colors.accent
            }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${goal.priority} · ${goal.name}", style = MaterialTheme.typography.titleSmall, color = colors.ink)
                        Text(goal.day, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                    }
                    Text(
                        text = daftString("common.remove"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger,
                        modifier = Modifier.clickable { onIntent(PlanIntent.DeleteGoalEvent(goal.id)) }.padding(4.dp),
                    )
                }
            }
        }

        item("weeks-header") {
            DaftSectionHeader(title = daftString("kmp.training.weeklyPhasesLoad"))
        }
        val maxTss = state.seasonWeeks.maxOfOrNull { maxOf(it.plannedTss, it.actualTss) }?.coerceAtLeast(100.0) ?: 100.0
        items(state.seasonWeeks, key = { it.weekStart }) { week ->
            DaftCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(week.weekStart, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
                    Text(
                        text = week.phase.phase?.uppercase() ?: "GENERAL",
                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                        color = colors.accent,
                    )
                    Text(
                        text = "${week.actualTss.roundToInt()} / ${week.plannedTss.roundToInt()} TSS",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.muted,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(modifier = Modifier.fillMaxWidth().height(8.dp).background(colors.surface2, RoundedCornerShape(2.dp))) {
                    val actualFrac = (week.actualTss / maxTss).toFloat().coerceIn(0f, 1f)
                    Box(modifier = Modifier.fillMaxWidth(actualFrac).height(8.dp).background(colors.accent, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

@Composable
private fun PlanTab.text(): String = daftString(
    when (this) {
        PlanTab.CALENDAR -> "workouts.calendar"
        PlanTab.LIBRARY -> "workouts.library"
        PlanTab.SEASON -> "kmp.plan.tab.season"
    },
)
