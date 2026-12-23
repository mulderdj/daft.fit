package fit.daft.feature.training.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.feature.training.TrainingConverters
import fit.daft.feature.training.feed.RidePreviewThumbnail
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.history.Plan
import fit.daft.training.history.RidePreview
import fit.daft.training.history.Season
import fit.daft.training.model.EventRoute
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt

private class Confirm(val titleKey: String, val messageKey: String, val confirmKey: String, val intent: PlanIntent)

/** A run, a ride or an activity: the word in keys such as `dd.deleteRun`. */
private fun kindOf(ride: RideSummary): String = when (ride.sport) {
    "running" -> "Run"
    "cycling" -> "Ride"
    else -> "Activity"
}

/**
 * The day window (web `day-dialog.js`): the day's goal events, activities and planned workouts, and,
 * for today or later, the Library to plan a workout from.
 */
@Composable
fun PlanDayDialog(
    day: String,
    state: PlanUiState,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onOpenActivity: (rideId: String) -> Unit,
    onPickFile: (onPicked: (name: String, bytes: ByteArray) -> Unit) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val close = { onIntent(PlanIntent.SelectDay(null)) }
    var adding by remember(day) { mutableStateOf(state.addingGoal) }
    var editing by remember(day) { mutableStateOf<GoalEvent?>(null) }
    var confirm by remember(day) { mutableStateOf<Confirm?>(null) }
    val goals = state.goalEvents.filter { it.day == day }
    val planned = state.dayEntries.filterNot(Season::isGoalEvent)
    // A planned workout that was done is one item: the activity, with its plan.
    val planOf = state.dayRides.filterNot { it.hidden }.mapNotNull { r -> planned.firstOrNull { it.rideId == r.id }?.let { r.id to it } }.toMap()
    val open = planned - planOf.values.toSet()

    DaftDialog(title = rememberDayNames().dayLong(day), onDismissRequest = close, dismissLabel = daftString("common.close")) {
        if (goals.isNotEmpty()) {
            DaftSectionHeader(title = daftString("dialog.goalEvents"))
            goals.forEach { goal ->
                GoalCard(goal, onEdit = { adding = false; editing = goal }, onRemove = { onIntent(PlanIntent.DeletePlanEntry(goal.id)); close() })
            }
        }
        if (adding || editing != null) {
            GoalEventForm(
                goal = editing,
                defaultDay = day,
                onPickFile = onPickFile,
                onSave = { goalDay, data -> onIntent(PlanIntent.SaveGoalEvent(goalDay, data, editing?.id)); close() },
                onCancel = { adding = false; editing = null },
            )
        } else {
            ActionButton(daftString("dd.addGoalBtn")) { adding = true }
        }

        if (state.dayRides.isNotEmpty()) {
            DaftSectionHeader(title = daftString("dialog.activities"))
            state.dayRides.forEach { ride ->
                ActivityCard(
                    ride = ride,
                    plan = planOf[ride.id],
                    ftp = state.ftp,
                    onAnalyse = { close(); onOpenActivity(ride.id) },
                    onHide = { onIntent(PlanIntent.SetRideHidden(ride.id, !ride.hidden)); close() },
                    onDelete = { confirm = Confirm("dd.delete${kindOf(ride)}", "dd.delete${kindOf(ride)}Msg", "common.delete", PlanIntent.DeleteRide(ride.id)) },
                    onRate = { onIntent(PlanIntent.RateRide(ride.id, it)) },
                )
            }
        }

        if (open.isNotEmpty()) {
            DaftSectionHeader(title = daftString("dialog.planned"))
            open.forEach { entry ->
                PlannedCard(
                    entry = entry,
                    today = state.today,
                    ftp = state.ftp,
                    onMove = { to -> if (to != entry.day) { onIntent(PlanIntent.RescheduleEntry(entry.id, to)); close() } },
                    onRide = { w -> close(); onStartWorkout(w) },
                    onRemove = { confirm = Confirm("dd.removeTitle", "dd.removeMsg", "common.remove", PlanIntent.DeletePlanEntry(entry.id)) },
                )
            }
        }

        // Workouts are planned today or later, not on a day that is over.
        if (day >= state.today) WorkoutPicker(state.allWorkouts) { onIntent(PlanIntent.ScheduleWorkout(day, it)); close() }
    }

    confirm?.let { c ->
        DaftDialog(
            title = daftString(c.titleKey),
            onDismissRequest = { confirm = null },
            confirmLabel = daftString(c.confirmKey),
            onConfirm = { confirm = null; onIntent(c.intent); close() },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) { Text(daftString(c.messageKey), style = MaterialTheme.typography.bodyMedium, color = colors.ink) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemCard(accent: Color, title: String, meta: String, body: @Composable ColumnScope.() -> Unit = {}, actions: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    DaftCard(accentStripeColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.ink)
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            body()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.Bottom) { actions() }
        }
    }
}

@Composable
private fun ActionButton(label: String, danger: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val modifier = Modifier.heightIn(min = 48.dp)
    if (primary) {
        Button(onClick, modifier, shape = shape, colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill)) { Text(label) }
    } else {
        OutlinedButton(onClick, modifier, shape = shape, border = BorderStroke(1.dp, if (danger) colors.danger.copy(alpha = 0.6f) else colors.borderControl)) {
            Text(label, color = if (danger) colors.danger else colors.ink)
        }
    }
}

@Composable
private fun GoalCard(goal: GoalEvent, onEdit: () -> Unit, onRemove: () -> Unit) {
    ItemCard(
        accent = priorityColor(goal.priority),
        title = "${goal.priority} · ${goal.name}",
        meta = goalMeta(goal),
        body = {
            goal.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.ink) }
            goal.route?.let { GoalRoute(it) }
        },
    ) {
        ActionButton(daftString("dialog.edit"), onClick = onEdit)
        ActionButton(daftString("dialog.remove"), danger = true, onClick = onRemove)
    }
}

/** The event's route with its height profile over the foot, and its figures. */
@Composable
private fun GoalRoute(route: EventRoute) {
    val units = LocalDaftUnits.current
    val preview = remember(route) {
        val points = runCatching { EventRouteCodec.eventRoutePoints(route) }.getOrDefault(emptyList())
        RidePreview.RidePreviewData(
            power = emptyList(),
            heartRate = emptyList(),
            altitude = points.map { it.altitude },
            track = points.map { it.lat to it.lon },
            sampleCount = points.size,
        )
    }
    if (preview.track.size > 1) RidePreviewThumbnail(preview, Modifier.fillMaxWidth().height(140.dp))
    val figures = listOfNotNull(
        route.name.takeIf { it.isNotBlank() },
        route.distanceM.takeIf { it > 0 }?.let { distanceText(it.toDouble(), units) },
        route.climbM?.takeIf { it > 0 }?.let { climbText(it.toDouble(), units) },
    )
    Text(figures.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
}

@Composable
private fun ActivityCard(
    ride: RideSummary,
    plan: PlanEntry?,
    ftp: Double,
    onAnalyse: () -> Unit,
    onHide: () -> Unit,
    onDelete: () -> Unit,
    onRate: (Int?) -> Unit,
) {
    val plannedTss = plan?.workout?.let { daftString("dd.plannedTss", mapOf("n" to (Plan.plannedTss(it, ftp) ?: 0.0).roundToInt())) }.orEmpty()
    val meta = buildString {
        if (plan != null) append(daftString("dd.done")).append(" · ")
        append("${durationText(ride.duration)} · ${(ride.tss ?: 0.0).roundToInt()} TSS").append(plannedTss)
        if (ride.hidden) append(daftString("dd.hiddenTag"))
    }
    ItemCard(
        accent = if (ride.hidden) DaftThemeTokens.colors.muted else DaftThemeTokens.colors.good,
        title = ride.name ?: daftString("feed.workout"),
        meta = meta,
        body = { if (ride.loadSource == "rpe" || ride.loadSource == "estimate") Rating(ride, onRate) },
    ) {
        if (!ride.hidden) ActionButton(daftString("dialog.analyse"), primary = true, onClick = onAnalyse)
        ActionButton(daftString(if (ride.hidden) "dd.show" else "dd.hide${kindOf(ride)}"), onClick = onHide)
        ActionButton(daftString("common.delete"), danger = true, onClick = onDelete)
    }
}

/** "How hard was it?" 1 to 10, for a workout without power or heart rate; the same again takes it away. */
@Composable
private fun Rating(ride: RideSummary, onRate: (Int?) -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(daftString("dd.howHard"), style = MaterialTheme.typography.bodySmall, color = colors.ink)
        for (row in (1..10).chunked(5)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (n in row) {
                    val on = ride.rating == n
                    val label = daftString("dd.outOf10", mapOf("n" to n))
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(shape)
                            .background(if (on) colors.accentFill else colors.surface2)
                            .border(1.dp, colors.borderControl, shape)
                            .clickable { onRate(if (on) null else n) }
                            .semantics { contentDescription = label; selected = on },
                        contentAlignment = Alignment.Center,
                    ) { Text("$n", color = if (on) colors.onAccentFill else colors.ink) }
                }
            }
        }
        Text(daftString("dd.scale"), style = MaterialTheme.typography.labelSmall, color = colors.muted)
    }
}

@Composable
private fun PlannedCard(entry: PlanEntry, today: String, ftp: Double, onMove: (String) -> Unit, onRide: (Workout) -> Unit, onRemove: () -> Unit) {
    val status = Plan.planStatus(entry, today)
    val workout = remember(entry) { entry.workout?.let(TrainingConverters::fromSimpleWorkout) }
    val load = if (workout == null) daftString("dd.unreadable") else "${(Plan.plannedTss(entry.workout, ftp) ?: 0.0).roundToInt()} TSS"
    ItemCard(
        accent = statusColor(status),
        title = entryName(entry),
        meta = listOfNotNull(daftString("calendar.status.$status"), load, originName(entry.origin)).joinToString(" · "),
        body = {
            if (workout != null && workout.intervals.isNotEmpty()) {
                val label = daftString("dd.profile", mapOf("d" to durationText(TrainingConverters.workoutDurationSec(workout).toDouble())))
                WorkoutProfileGraph(TrainingConverters.buildProfileBlocks(workout, ftp), Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = label })
            }
        },
    ) {
        DateField(daftString("dd.moveTo"), entry.day, onMove)
        if (workout != null && entry.rideId == null) ActionButton(daftString("dialog.rideThisWorkout"), primary = true) { onRide(workout) }
        ActionButton(daftString("dialog.remove"), danger = true, onClick = onRemove)
    }
}

private const val MAX_PICKS = 50

@Composable
private fun WorkoutPicker(workouts: List<LibraryWorkoutItem>, onPick: (Workout) -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    var query by remember { mutableStateOf("") }
    val found = remember(workouts, query) {
        val q = query.trim().lowercase()
        workouts.filter { q in "${it.workout.meta.name} ${it.category}".lowercase() }.take(MAX_PICKS)
    }
    DaftSectionHeader(title = daftString("dialog.planWorkout"))
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(daftString("dialog.searchWorkouts"), color = colors.muted) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        if (found.isEmpty()) Text(daftString("dd.noMatch"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        found.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(colors.surface2)
                    .border(1.dp, colors.line, shape)
                    .clickable { onPick(item.workout) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(item.workout.meta.name, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
                Text(TrainingConverters.formatDuration(item.durationSec), style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
            }
        }
    }
}
