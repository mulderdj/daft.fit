package fit.daft.feature.training.plan

import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.domain.workouts.timedFor
import fit.daft.domain.workouts.runMeters
import fit.daft.domain.workouts.EASY_RUN_SHARE
import fit.daft.domain.model.SportsChoice
import fit.daft.domain.model.ActivityKind
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.history.Plan
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt

private const val MAX_REPEAT = 20

private class RowState(val id: Int, row: EditorRow) {
    var row by mutableStateOf(row)
    var selected by mutableStateOf(false)
}

/** The workout editor of the web app: a row per interval with ramps, slope and cadence, and a live profile. */
@Composable
fun WorkoutEditorDialog(
    initialWorkout: Workout,
    ftp: Double,
    thresholdPace: Double?,
    onSave: (Workout) -> Unit,
    onExport: (Workout) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing

    var meta by remember(initialWorkout) { mutableStateOf(initialWorkout.meta) }
    var nextId by remember(initialWorkout) { mutableIntStateOf(0) }
    val rows = remember(initialWorkout) {
        mutableStateListOf<RowState>().apply { EditorRow.fromWorkout(initialWorkout).forEach { add(RowState(nextId++, it)) } }
    }
    var errors by remember(initialWorkout) { mutableStateOf<List<String>>(emptyList()) }

    val kept = rows.filter { it.row.durationSec > 0 }
    val run = ActivityKind.isRunSport(meta.sportType)
    val units = LocalDaftUnits.current
    val workout = initialWorkout.copy(meta = meta.copy(name = meta.name.trim()), intervals = kept.map { it.row.toInterval() }).timedFor(thresholdPace)
    val needName = daftString("ed.needName")
    val needInterval = daftString("ed.needInterval")
    val checked: ((Workout) -> Unit) -> Unit = { then ->
        errors = listOfNotNull(needName.takeIf { workout.meta.name.isEmpty() }, needInterval.takeIf { kept.isEmpty() })
        if (errors.isEmpty()) then(workout)
    }

    DaftDialog(
        title = daftString("workouts.editor"),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("common.save"),
        onConfirm = { checked(onSave) },
        dismissLabel = daftString("common.cancel"),
    ) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Column(
            Modifier.fillMaxWidth()
                .onPreviewKeyEvent { e ->
                    val save = e.key == Key.S && (e.isCtrlPressed || e.isMetaPressed) && !e.isAltPressed
                    if (save && e.type == KeyEventType.KeyDown) checked(onSave)
                    save
                }
                .focusRequester(focus)
                .focusTarget(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            MetaField("workouts.name", meta.name) { meta = meta.copy(name = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                MetaField("workouts.category", meta.category, Modifier.weight(1f)) { meta = meta.copy(category = it) }
                MetaField("workouts.author", meta.author, Modifier.weight(1f)) { meta = meta.copy(author = it) }
            }
            MetaField("workouts.description", meta.description, singleLine = false) { meta = meta.copy(description = it) }
            if (LocalSportsChoice.current == SportsChoice.BOTH) {
                val labels = mapOf(false to daftString("nav.ride"), true to daftString("ride.screenName.run"))
                DaftSegmentedControl(
                    options = listOf(false, true),
                    selected = run,
                    onSelect = { toRun ->
                        if (toRun != run) {
                            meta = meta.copy(sportType = if (toRun) "run" else "bike")
                            // A ride goes by time only.
                            if (!toRun) rows.forEach { it.row = it.row.copy(distance = null, source = null) }
                        }
                    },
                    labelOf = labels::getValue,
                    modifier = Modifier.width(240.dp),
                )
            }

            val seconds = TrainingConverters.workoutDurationSec(workout)
            val tss = Plan.plannedTss(TrainingConverters.toSimpleWorkout(workout), ftp) ?: 0.0
            DaftSectionHeader(
                title = daftString("workouts.preview"),
                trailing = {
                    Text(
                        listOfNotNull(
                            TrainingConverters.formatDuration(seconds),
                            if (run) distanceText(workout.runMeters(thresholdPace), units) else null,
                            "${tss.roundToInt()} TSS",
                        ).joinToString(" · "),
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.muted,
                    )
                },
            )
            WorkoutProfileGraph(
                blocks = TrainingConverters.buildProfileBlocks(workout, ftp),
                modifier = Modifier.fillMaxWidth().height(92.dp),
            )

            DaftSectionHeader(title = daftString("workouts.intervals"))
            if (run) {
                val threshold = "${EditorRow.paceText(1.0, thresholdPace, units)} ${units.pace}"
                Text(
                    daftString("kmp.ed.lengthHint") + " " + daftString(if (thresholdPace == null) "kmp.ed.noThreshold" else "kmp.ed.threshold", mapOf("pace" to threshold)),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(48.dp))
                val headers = if (run) {
                    listOf(daftString("kmp.ed.length"), daftString("ride.pace"), "%", daftString("kmp.ed.paceTo"), daftString("kmp.ed.incline"))
                } else {
                    listOf("workouts.duration", "workouts.power", "workouts.ramp", "workouts.slope", "workouts.cadence").map { daftString(it) }
                }
                for (header in headers) {
                    Text(
                        header,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.muted,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            for (state in rows) key(state.id) { EditorRowFields(state, run, thresholdPace, units) }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                FilledTonalButton(
                    onClick = {
                        // Copies of the selected rows, else a new one.
                        val copies = rows.filter { it.selected }.map { it.row }.ifEmpty { listOf(if (run) EditorRow(power = EASY_RUN_SHARE) else EditorRow()) }
                        rows.forEach { it.selected = false }
                        copies.forEach { rows.add(RowState(nextId++, it)) }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(DaftIcons.Add, contentDescription = daftString("workouts.addInterval"), tint = colors.ink, modifier = Modifier.size(18.dp))
                }
                FilledTonalButton(
                    onClick = { rows.removeAt(rows.lastIndex) },
                    enabled = rows.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(DaftIcons.Remove, contentDescription = daftString("workouts.removeLastInterval"), tint = colors.ink, modifier = Modifier.size(18.dp))
                }
                if (rows.any { it.selected }) {
                    // The selected rows, this many times one after the other.
                    val repeat = daftString("kmp.ed.repeat")
                    DaftChipSelect(
                        options = (1..MAX_REPEAT).toList(),
                        selected = 1,
                        onSelect = { times ->
                            val block = rows.filter { it.selected }.map { it.row }
                            var at = rows.indexOfLast { it.selected } + 1
                            repeat(times - 1) { block.forEach { rows.add(at++, RowState(nextId++, it)) } }
                            if (times > 1) rows.forEach { it.selected = false }
                        },
                        labelOf = { if (it == 1) repeat else "$repeat × $it" },
                        contentDescription = repeat,
                    )
                }
            }
            errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.danger) }
            TextButton(onClick = { checked(onExport) }) { Text(daftString("workouts.downloadWorkout"), color = colors.accent) }
        }
    }
}

@Composable
private fun MetaField(labelKey: String, value: String, modifier: Modifier = Modifier, singleLine: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(daftString(labelKey)) },
        singleLine = singleLine,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun EditorRowFields(state: RowState, run: Boolean, thresholdPace: Double?, units: DaftUnits) {
    val colors = DaftThemeTokens.colors
    val row = state.row
    val select = daftString("ed.select")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        IconToggleButton(
            checked = state.selected,
            onCheckedChange = { state.selected = it },
            modifier = Modifier.size(48.dp).semantics { contentDescription = select },
        ) {
            Icon(
                if (state.selected) DaftIcons.RadioButtonChecked else DaftIcons.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (state.selected) colors.accent else colors.muted,
                modifier = Modifier.size(18.dp),
            )
        }
        val percent: (Double?) -> String = { v -> v?.let { "${(it * 100).roundToInt()}%" } ?: "-" }
        val cell = Modifier.weight(1f)
        if (run) {
            fun change(next: EditorRow) { state.row = next.timed(thresholdPace) }
            val length = row.distance?.let { EditorRow.distanceText(it, units) } ?: EditorRow.durationText(row.durationSec)
            CellField(length, daftString("kmp.ed.length"), cell, text = true) { typed ->
                val meters = EditorRow.parseDistance(typed)
                if (meters != null) change(row.copy(distance = meters)) else EditorRow.parseDuration(typed)?.let { change(row.copy(durationSec = it, distance = null)) }
            }
            CellField(EditorRow.paceText(row.power, thresholdPace, units), daftString("ride.pace"), cell, text = true) { typed ->
                if (typed.isBlank()) change(row.copy(power = 0.0)) else EditorRow.parsePace(typed, thresholdPace, units)?.let { change(row.copy(power = it)) }
            }
            CellField(percent(row.power), daftString("kmp.ed.percent"), cell) { change(row.copy(power = number(it)?.div(100))) }
            CellField(EditorRow.paceText(row.ramp, thresholdPace, units), daftString("kmp.ed.paceTo"), cell, text = true) { typed ->
                if (typed.isBlank()) change(row.copy(ramp = null)) else EditorRow.parsePace(typed, thresholdPace, units)?.let { change(row.copy(ramp = it)) }
            }
            CellField(row.slope?.let { "${TrainingConverters.formatOneDec(it)}%" } ?: "-", daftString("kmp.ed.incline"), cell) { change(row.copy(slope = number(it, signed = true))) }
            return@Row
        }
        CellField(EditorRow.durationText(row.durationSec), daftString("ed.duration"), cell) { text ->
            EditorRow.parseDuration(text)?.let { state.row = row.copy(durationSec = it) }
        }
        CellField(percent(row.power), daftString("ed.power"), cell) { state.row = row.copy(power = number(it)?.div(100)) }
        CellField(percent(row.ramp), daftString("ed.ramp"), cell) { state.row = row.copy(ramp = number(it)?.div(100)) }
        CellField(row.slope?.let { "${TrainingConverters.formatOneDec(it)}%" } ?: "-", daftString("ed.slope"), cell) { state.row = row.copy(slope = number(it, signed = true)) }
        CellField(row.cadence?.let { "${it.roundToInt()}" } ?: "-", daftString("ed.cadence"), cell) { state.row = row.copy(cadence = number(it)) }
    }
}

private fun number(text: String, signed: Boolean = false): Double? =
    text.replace(',', '.').filter { it.isDigit() || it == '.' || (signed && it == '-') }.toDoubleOrNull()

/** A small field that shows [value] and takes what was typed when it is left, or as it is typed. */
@Composable
private fun CellField(value: String, label: String, modifier: Modifier, text: Boolean = false, onInput: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    var typing by remember { mutableStateOf<String?>(null) }
    BasicTextField(
        value = typing ?: value,
        onValueChange = {
            typing = it
            onInput(it)
        },
        singleLine = true,
        textStyle = DaftNumericStyles.value(DaftThemeTokens.labelFont).copy(color = colors.ink, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (text || ':' in value) KeyboardType.Text else KeyboardType.Decimal),
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = label }
            .onFocusChanged { if (it.isFocused) typing = value.trimEnd('%').takeIf { v -> v != "-" }.orEmpty() else typing = null },
        decorationBox = { inner ->
            Box(
                Modifier.padding(vertical = 4.dp).fillMaxWidth().height(40.dp).background(colors.surface2, shape).padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) { inner() }
        },
    )
}
