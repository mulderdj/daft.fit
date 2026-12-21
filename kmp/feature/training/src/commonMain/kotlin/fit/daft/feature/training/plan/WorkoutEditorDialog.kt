package fit.daft.feature.training.plan

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.feature.training.TrainingConverters
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import kotlin.math.roundToInt

private data class EditableStep(val durationSec: Int, val powerPct: Double)

/**
 * Custom workout builder/editor dialog with live [WorkoutProfileGraph] preview.
 */
@Composable
fun WorkoutEditorDialog(
    initialWorkout: Workout,
    ftp: Double,
    onSave: (Workout) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)

    var name by remember(initialWorkout) { mutableStateOf(initialWorkout.meta.name.ifBlank { "Custom Workout" }) }
    val steps = remember(initialWorkout) {
        val loaded = initialWorkout.intervals.flatMap { iv ->
            if (iv.steps.isNotEmpty()) {
                iv.steps.map { EditableStep((it.duration ?: 300.0).roundToInt(), it.power ?: 0.75) }
            } else {
                listOf(EditableStep((iv.duration ?: 300.0).roundToInt(), iv.power ?: 0.75))
            }
        }
        mutableStateListOf<EditableStep>().apply {
            addAll(loaded.ifEmpty { listOf(EditableStep(300, 0.6), EditableStep(600, 0.9), EditableStep(300, 0.5)) })
        }
    }

    val previewWorkout = Workout(
        id = initialWorkout.id,
        meta = WorkoutMeta(name = name, category = "Custom"),
        intervals = steps.map { s ->
            WorkoutInterval(
                duration = s.durationSec.toDouble(),
                steps = listOf(WorkoutStep(duration = s.durationSec.toDouble(), power = s.powerPct)),
            )
        },
    )

    DaftDialog(
        title = daftString("kmp.training.workoutEditor"),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("common.save"),
        onConfirm = { onSave(previewWorkout) },
        dismissLabel = daftString("common.cancel"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(daftString("kmp.training.workoutName")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WorkoutProfileGraph(
                blocks = TrainingConverters.buildProfileBlocks(previewWorkout, ftp),
                modifier = Modifier.fillMaxWidth().height(92.dp),
            )
            DaftSectionHeader(
                title = daftString("kmp.plan.stepsN", mapOf("n" to "${steps.size}")),
                trailing = {
                    OutlinedButton(
                        onClick = { steps.add(EditableStep(300, 0.85)) },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("+ Step", color = colors.ink)
                    }
                },
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                itemsIndexed(steps) { idx, step ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface2, shape)
                            .border(1.dp, colors.line, shape)
                            .padding(horizontal = spacing.s2, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${TrainingConverters.formatDuration(step.durationSec)} @ ${(step.powerPct * 100).roundToInt()}%",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(
                                onClick = { steps[idx] = step.copy(powerPct = (step.powerPct - 0.05).coerceAtLeast(0.3)) },
                                shape = shape,
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) { Text("-5%", color = colors.ink) }
                            OutlinedButton(
                                onClick = { steps[idx] = step.copy(powerPct = (step.powerPct + 0.05).coerceAtMost(2.0)) },
                                shape = shape,
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) { Text("+5%", color = colors.ink) }
                            if (steps.size > 1) {
                                OutlinedButton(
                                    onClick = { steps.removeAt(idx) },
                                    shape = shape,
                                    border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.6f)),
                                ) { Text("X", color = colors.danger) }
                            }
                        }
                    }
                }
            }
        }
    }
}
