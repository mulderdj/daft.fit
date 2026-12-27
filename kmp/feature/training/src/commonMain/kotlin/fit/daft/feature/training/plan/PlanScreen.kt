package fit.daft.feature.training.plan

import androidx.compose.foundation.layout.FlowRow
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.charts.CourseProfileGraph
import fit.daft.domain.workouts.ZwoWriter
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutMeta
import fit.daft.feature.training.TrainingConverters
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.i18n.daftString

/**
 * Adaptive Plan screen: Calendar (weeks, months, a year, goal events) and Library (workouts and routes).
 */
@Composable
fun PlanScreen(
    state: PlanUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onImportWorkoutRequest: () -> Unit,
    onOpenActivity: (rideId: String) -> Unit = {},
    onPickFile: (onPicked: (name: String, bytes: ByteArray) -> Unit) -> Unit = {},
    /** Saves a text file (a workout as .zwo) where the rider picks. */
    onExportFile: (name: String, text: String) -> Unit = { _, _ -> },
    /** Slot before the page title: the app shell puts the photo pill (opens You) here. */
    headerLeading: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val onExport: (Workout) -> Unit = { onExportFile("${fileNameOf(it.meta.name)}.zwo", ZwoWriter.write(it)) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .daftPageInsets()
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        val tabLabels = PlanTab.entries.associateWith { it.text() }
        if (windowSizeClass == DaftWindowSizeClass.COMPACT) {
            // Phone: the title, then Calendar / Library full width underneath.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerLeading?.invoke()
                Text(text = daftString("nav.plan"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            DaftSegmentedControl(
                options = PlanTab.entries,
                selected = state.activeTab,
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
                    options = PlanTab.entries,
                    selected = state.activeTab,
                    onSelect = { onIntent(PlanIntent.SelectTab(it)) },
                    labelOf = { tabLabels.getValue(it) },
                    modifier = Modifier.width(300.dp),
                )
            }
        }

        val notice = state.notice
        val banner = state.errorMessage ?: notice?.let { n ->
            val names = rememberDayNames()
            daftString(n.key, n.params + listOfNotNull(n.day?.let { "day" to names.day(it) }))
        }
        if (banner != null) {
            val isErr = state.errorMessage != null
            DaftCard(accentStripeColor = if (isErr) colors.danger else colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(banner, style = MaterialTheme.typography.bodySmall, color = if (isErr) colors.danger else colors.ink, modifier = Modifier.weight(1f))
                    notice?.undo?.takeIf { !isErr }?.let { undo ->
                        TextButton(onClick = { onIntent(PlanIntent.DismissMessage); onIntent(undo) }) { Text(daftString("dd.undo"), color = colors.accent) }
                    }
                    IconButton(onClick = { onIntent(PlanIntent.DismissMessage) }) {
                        Icon(DaftIcons.Close, contentDescription = daftString("kmp.common.dismiss"), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.activeTab) {
                PlanTab.CALENDAR -> CalendarTabContent(state, windowSizeClass, onIntent)
                PlanTab.LIBRARY -> LibraryTabContent(state, onIntent, onStartWorkout, onImportWorkoutRequest, onExport)
            }
        }
    }

    state.selectedDay?.let { day ->
        PlanDayDialog(day, state, onIntent, onStartWorkout, onOpenActivity, onPickFile)
    }

    state.editingWorkout?.let { editing ->
        WorkoutEditorDialog(
            initialWorkout = editing,
            ftp = state.ftp,
            thresholdPace = state.thresholdPace,
            onSave = { onIntent(PlanIntent.SaveCustomWorkout(it)) },
            onExport = onExport,
            onDismiss = { onIntent(PlanIntent.OpenWorkoutEditor(null)) },
        )
    }
}

private fun fileNameOf(name: String): String = name.trim().replace(Regex("[^\\p{L}\\p{N}._-]+"), "-").trim('-').ifEmpty { "workout" }

@Composable
private fun LibraryTabContent(
    state: PlanUiState,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onImportWorkoutRequest: () -> Unit,
    onExport: (Workout) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val routes = state.libraryKind == LibraryKind.ROUTES

    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2), modifier = Modifier.fillMaxSize()) {
        val kindLabels = mapOf(LibraryKind.WORKOUTS to daftString("workouts.workouts"), LibraryKind.ROUTES to daftString("workouts.routes"))
        DaftSegmentedControl(
            options = LibraryKind.entries,
            selected = state.libraryKind,
            onSelect = { onIntent(PlanIntent.SetLibraryKind(it)) },
            labelOf = kindLabels::getValue,
            modifier = Modifier.width(240.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.libraryQuery,
                onValueChange = { onIntent(PlanIntent.SetLibraryQuery(it)) },
                placeholder = { Text(daftString("workouts.searchPlaceholder"), color = colors.muted) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = onImportWorkoutRequest,
            ) {
                Icon(DaftIcons.UploadFile, contentDescription = daftString("workouts.importTooltip"), tint = colors.ink, modifier = Modifier.size(16.dp))
            }
            if (!routes) {
                val run = state.librarySport == LibrarySport.RUNS || !LocalSportsChoice.current.cycling
                val newWorkout = WorkoutMeta(name = daftString("ed.newName"), author = "DAFT.fit", category = "Custom", sportType = if (run) "run" else "bike")
                Button(
                    onClick = { onIntent(PlanIntent.OpenWorkoutEditor(Workout(meta = newWorkout))) },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Icon(DaftIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(daftString("kmp.plan.new"))
                }
            }
        }

        val allCategories = daftString("workouts.allCategories")
        val categoryLabels = state.categories.associateWith { categoryText(it) }
        val durationLabels = mapOf(
            DurationBand.ANY to daftString("workouts.anyDuration"),
            DurationBand.SHORT to daftString("workouts.durShort"),
            DurationBand.MEDIUM to daftString("workouts.durMedium"),
            DurationBand.LONG to daftString("workouts.durLong"),
        )
        val sports = LocalSportsChoice.current
        // With one sport chosen in Settings, its workouts only.
        val offered = state.libraryWorkouts.filter { it.isRoute || if (it.isRun) sports.running else sports.cycling }
        val sportLabels = mapOf(LibrarySport.ALL to daftString("kmp.plan.ridesAndRuns"), LibrarySport.RIDES to daftString("kmp.plan.rides"), LibrarySport.RUNS to daftString("training.runs"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
            if (!routes && sports == SportsChoice.BOTH) {
                DaftChipSelect(
                    options = LibrarySport.entries,
                    selected = state.librarySport,
                    onSelect = { onIntent(PlanIntent.SetLibrarySport(it)) },
                    labelOf = sportLabels::getValue,
                    contentDescription = daftString("kmp.plan.filterSport"),
                )
            }
            DaftChipSelect(
                options = listOf<String?>(null) + state.categories,
                selected = state.selectedCategory,
                onSelect = { onIntent(PlanIntent.SetLibraryCategory(it)) },
                labelOf = { categoryLabels[it] ?: it ?: allCategories },
                contentDescription = daftString("workouts.filterCategoryAria"),
            )
            if (!routes) {
                DaftChipSelect(
                    options = DurationBand.entries,
                    selected = state.durationBand,
                    onSelect = { onIntent(PlanIntent.SetDurationBand(it)) },
                    labelOf = durationLabels::getValue,
                    contentDescription = daftString("workouts.filterDurationAria"),
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            if (offered.isEmpty() && !state.loading) {
                item("empty") {
                    Text(daftString(if (routes && !state.hasRoutes) "workouts.noRoutes" else "wl.noMatch"), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
                }
            }
            items(offered, key = { it.id }) { item -> LibraryCard(item, state.today, onIntent, onStartWorkout, onExport) }
        }
    }
}

@Composable
private fun LibraryCard(
    item: LibraryWorkoutItem,
    today: String,
    onIntent: (PlanIntent) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onExport: (Workout) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val figures = if (item.isRoute) {
        val climb = item.route.zipWithNext { a, b -> (b.altitudeM - a.altitudeM).coerceAtLeast(0.0) }.sum()
        listOf(categoryText(item.category), distanceText(item.workout.meta.distance ?: item.route.last().distanceM, units), climbText(climb, units))
    } else {
        listOfNotNull(categoryText(item.category), TrainingConverters.formatDuration(item.durationSec), item.runMeters?.let { distanceText(it, units) }, item.estimatedTss?.let { "${it.roundToInt()} TSS" })
    }
    DaftCard(accentStripeColor = if (item.isBuiltIn) null else colors.accent) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.workout.meta.name, style = MaterialTheme.typography.titleSmall, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(figures.joinToString(" · "), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.muted)
            }
            val confirmDelete = DaftConfirm(
                title = daftString("wl.deleteTitle"),
                message = daftString("wl.deleteMessage"),
                confirmLabel = daftString("common.delete"),
                dismissLabel = daftString("common.cancel"),
            )
            val menu = buildList {
                if (!item.isRoute) {
                    add(DaftMenuItem(daftString("kmp.training.scheduleToday"), DaftIcons.CalendarMonth) { onIntent(PlanIntent.ScheduleWorkout(today, item.workout)) })
                    if (!item.isBuiltIn) add(DaftMenuItem(daftString("dialog.edit"), DaftIcons.Edit) { onIntent(PlanIntent.OpenWorkoutEditor(item.workout)) })
                    add(DaftMenuItem(daftString("workouts.downloadWorkout"), DaftIcons.Download) { onExport(item.workout) })
                }
                if (!item.isBuiltIn) {
                    add(DaftMenuItem(daftString("common.delete"), DaftIcons.Delete, destructive = true, confirm = confirmDelete) { onIntent(PlanIntent.DeleteCustomWorkout(item.id)) })
                }
            }
            Button(
                onClick = { onStartWorkout(item.workout) },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) { Text(daftString(if (item.isRun) "ride.screenName.run" else "nav.ride")) }
            DaftOverflowMenu(items = menu, contentDescription = daftString("workouts.optionsFor", mapOf("name" to item.workout.meta.name)))
        }
        Spacer(Modifier.height(DaftThemeTokens.spacing.s2))
        val graph = Modifier.fillMaxWidth().height(56.dp)
        if (item.isRoute) CourseProfileGraph(item.route, graph) else WorkoutProfileGraph(blocks = item.blocks, modifier = graph)
    }
}

@Composable
private fun PlanTab.text(): String = daftString(if (this == PlanTab.LIBRARY) "workouts.library" else "workouts.calendar")
