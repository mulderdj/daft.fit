package fit.daft.feature.training.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.history.Season
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.GoalEventData
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString

/** Adds a goal event, or changes [goal] (web `day-dialog.js` `goalFormHtml`). */
@Composable
internal fun GoalEventForm(
    goal: GoalEvent?,
    defaultDay: String,
    onPickFile: (onPicked: (name: String, bytes: ByteArray) -> Unit) -> Unit,
    onSave: (day: String, data: GoalEventData) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var name by remember(goal) { mutableStateOf(goal?.name.orEmpty()) }
    var priority by remember(goal) { mutableStateOf(goal?.priority ?: "A") }
    var day by remember(goal) { mutableStateOf(goal?.day ?: defaultDay) }
    var type by remember(goal) { mutableStateOf(goal?.eventType?.takeIf { t -> Season.EVENT_TYPES.any { it.first == t } }) }
    var minutes by remember(goal) { mutableStateOf(goal?.targetDurationS?.let { "${it / 60}" }.orEmpty()) }
    var tss by remember(goal) { mutableStateOf(goal?.targetTss?.toString().orEmpty()) }
    var notes by remember(goal) { mutableStateOf(goal?.notes.orEmpty()) }
    var route by remember(goal) { mutableStateOf(goal?.route) }
    var routeError by remember(goal) { mutableStateOf<String?>(null) }

    val prioLabels = mapOf("A" to daftString("dd.prioA"), "B" to daftString("dd.prioB"), "C" to daftString("dd.prioC"))
    val typeLabels = Season.EVENT_TYPES.associate { (key, _) -> key to daftString("season.type.$key") }
    val optional = daftString("dd.optional")

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
        DaftSectionHeader(title = daftString(if (goal != null) "dd.editGoal" else "dd.addGoal"))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(120) },
            label = { Text(daftString("dd.eventName")) },
            placeholder = { Text(daftString("dd.eventNameHint"), color = colors.muted) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Labelled(daftString("dd.priority")) {
            DaftChipSelect(Season.PRIORITIES, priority, { priority = it }, { prioLabels.getValue(it) }, daftString("dd.priority"))
        }
        Labelled(daftString("dd.eventType")) {
            DaftChipSelect(listOf<String?>(null) + Season.EVENT_TYPES.map { it.first }, type, { type = it }, { it?.let(typeLabels::getValue) ?: optional }, daftString("dd.eventType"))
        }
        DateField(daftString("dd.date"), day, { day = it })
        NumberField(minutes, daftString("dd.targetDuration"), daftString("dd.eg", mapOf("n" to 180))) { minutes = it }
        NumberField(tss, daftString("dd.targetTss"), daftString("dd.eg", mapOf("n" to 200))) { tss = it }
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it.take(500) },
            label = { Text(daftString("dd.notes")) },
            placeholder = { Text(daftString("dd.notesHint"), color = colors.muted) },
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = {
            onPickFile { fileName, bytes ->
                runCatching { EventRouteCodec.routeFromFile(bytes, fileName) }
                    .onSuccess { route = it; routeError = null }
                    .onFailure { routeError = it.message ?: fileName }
            }
        }) { Text(daftString(if (route != null) "dd.routeReplace" else "dd.route"), color = colors.accent) }
        route?.let { r ->
            TextButton(onClick = { route = null }) {
                Text(daftString("dd.routeRemove", mapOf("name" to r.name.ifBlank { daftString("dd.routeUnnamed") })), color = colors.danger)
            }
        }
        routeError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.danger) }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
            Button(
                onClick = {
                    onSave(
                        day,
                        GoalEventData(
                            name = name.trim(),
                            priority = priority,
                            eventType = type,
                            targetDurationS = minutes.toIntOrNull()?.takeIf { it in 1..10_080 }?.times(60),
                            targetTss = tss.toIntOrNull()?.takeIf { it in 1..2_000 },
                            notes = notes.trim().takeIf { it.isNotEmpty() },
                            route = route,
                        ),
                    )
                },
                enabled = name.isNotBlank(),
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(daftString(if (goal != null) "dd.saveGoal" else "dd.addGoalSubmit")) }
            OutlinedButton(onClick = onCancel, shape = shape, border = BorderStroke(1.dp, colors.borderControl), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(daftString("common.cancel"), color = colors.ink)
            }
        }
    }
}

@Composable
private fun Labelled(label: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink)
        content()
    }
}

@Composable
private fun NumberField(value: String, label: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(5)) },
        label = { Text(label) },
        placeholder = { Text(hint, color = DaftThemeTokens.colors.muted) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
