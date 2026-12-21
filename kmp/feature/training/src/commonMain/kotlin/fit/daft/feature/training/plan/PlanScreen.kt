package fit.daft.feature.training.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
        if (windowSizeClass == DaftWindowSizeClass.COMPACT) {
            // Phone: the title, then Calendar / Library / Season full width underneath.
            Text(text = "Plan", style = MaterialTheme.typography.titleLarge, color = colors.ink)
            DaftSegmentedControl(
                options = PlanTab.entries,
                selected = state.activeTab,
                onSelect = { onIntent(PlanIntent.SelectTab(it)) },
                labelOf = { it.label },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Plan",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
                DaftSegmentedControl(
                    options = PlanTab.entries,
                    selected = state.activeTab,
                    onSelect = { onIntent(PlanIntent.SelectTab(it)) },
                    labelOf = { it.label },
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
                        text = "Dismiss",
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
                PlanTab.SEASON -> SeasonTabContent(state, onIntent)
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
    val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2), modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { onIntent(PlanIntent.NavigateMonth(-1)) },
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Icon(DaftIcons.ChevronLeft, contentDescription = "Previous month", tint = colors.ink, modifier = Modifier.size(16.dp))
            }
            Text(
                text = state.visibleMonthAnchor.take(7),
                style = DaftNumericStyles.tile(DaftThemeTokens.displayFont),
                color = colors.ink,
            )
            OutlinedButton(
                onClick = { onIntent(PlanIntent.NavigateMonth(1)) },
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Icon(DaftIcons.ChevronRight, contentDescription = "Next month", tint = colors.ink, modifier = Modifier.size(16.dp))
            }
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
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            for (week in weeks) {
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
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
                                        Icon(DaftIcons.StarFill, contentDescription = "Goal", tint = colors.warn, modifier = Modifier.size(10.dp))
                                    }
                                    if (cell.hasIntervalsOrigin) {
                                        Icon(DaftIcons.Intervals, contentDescription = "Intervals", tint = colors.brandIntervals, modifier = Modifier.size(10.dp))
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
                placeholder = { Text("Search workouts...", color = colors.muted) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onImportWorkoutRequest,
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Icon(DaftIcons.UploadFile, contentDescription = "Import workout", tint = colors.ink, modifier = Modifier.size(16.dp))
            }
            Button(
                onClick = { onIntent(PlanIntent.OpenWorkoutEditor(Workout(meta = WorkoutMeta(name = "New Workout", category = "Custom")))) },
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Icon(DaftIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("New")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (cat in state.categories) {
                DaftPillToggle(
                    label = cat,
                    selected = state.selectedCategory == cat,
                    onClick = { onIntent(PlanIntent.SetLibraryCategory(cat)) },
                )
            }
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
                            Text("Ride")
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
                            text = "Schedule Today",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            modifier = Modifier.clickable { onIntent(PlanIntent.ScheduleWorkout(state.today, item.workout)) }.padding(4.dp),
                        )
                        if (!item.isBuiltIn) {
                            Text(
                                text = "Edit",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.ink,
                                modifier = Modifier.clickable { onIntent(PlanIntent.OpenWorkoutEditor(item.workout)) }.padding(4.dp),
                            )
                            Text(
                                text = "Delete",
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
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        item("goals-header") {
            DaftSectionHeader(
                title = "Goal Events (${state.goalEvents.size})",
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
                        text = "Remove",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger,
                        modifier = Modifier.clickable { onIntent(PlanIntent.DeleteGoalEvent(goal.id)) }.padding(4.dp),
                    )
                }
            }
        }

        item("weeks-header") {
            DaftSectionHeader(title = "Weekly Phases & Load")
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
