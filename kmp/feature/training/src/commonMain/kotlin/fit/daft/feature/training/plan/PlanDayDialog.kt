package fit.daft.feature.training.plan

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import fit.daft.domain.date.LocalDates
import fit.daft.domain.model.Workout
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.history.Plan
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

/**
 * Day inspection dialog allowing users to launch, reschedule, mark done, remove,
 * or schedule a new workout on a local `YYYY-MM-DD` date.
 */
@Composable
fun PlanDayDialog(
    day: String,
    today: String,
    entries: List<PlanEntry>,
    rides: List<RideSummary>,
    libraryWorkouts: List<LibraryWorkoutItem>,
    onStartWorkout: (Workout) -> Unit,
    onScheduleWorkout: (day: String, workout: Workout) -> Unit,
    onRescheduleEntry: (entryId: String, newDay: String) -> Unit,
    onMarkDone: (entryId: String) -> Unit,
    onDeleteEntry: (entryId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    DaftDialog(
        title = day,
        onDismissRequest = onDismiss,
        confirmLabel = daftString("common.close"),
        onConfirm = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            if (entries.isNotEmpty()) {
                DaftSectionHeader(title = daftString("kmp.plan.plannedN", mapOf("n" to "${entries.size}")))
                for (entry in entries) {
                    val status = if (entry.workout != null) Plan.planStatus(entry, today) else "event"
                    val isIntervals = entry.origin == "intervals"
                    DaftCard(accentStripeColor = when (status) {
                        "done" -> colors.good
                        "missed" -> colors.danger
                        "event" -> colors.warn
                        else -> colors.accent
                    }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.workout?.meta?.name ?: entry.event?.name ?: "Entry",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.ink,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = status.uppercase(),
                                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                        color = colors.muted,
                                    )
                                    if (isIntervals) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Icon(DaftIcons.Intervals, contentDescription = "intervals.icu", tint = colors.brandIntervals, modifier = Modifier.size(12.dp))
                                            Text(daftString("analysis.intervals").uppercase(), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.brandIntervals)
                                        }
                                    }
                                }
                            }
                            entry.workout?.let { sw ->
                                Button(
                                    onClick = { onStartWorkout(TrainingConverters.fromSimpleWorkout(sw)) },
                                    shape = shape,
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                                ) {
                                    Icon(DaftIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(daftString("kmp.common.start"))
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = spacing.s2),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onRescheduleEntry(entry.id, LocalDates.addDays(day, 1)) },
                                shape = shape,
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) {
                                Text("+1 Day", color = colors.ink)
                            }
                            if (entry.workout != null && entry.rideId == null) {
                                OutlinedButton(
                                    onClick = { onMarkDone(entry.id) },
                                    shape = shape,
                                    border = BorderStroke(1.dp, colors.good),
                                ) {
                                    Text(daftString("kmp.training.markDone"), color = colors.good)
                                }
                            }
                            OutlinedButton(
                                onClick = { onDeleteEntry(entry.id) },
                                shape = shape,
                                border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.6f)),
                            ) {
                                Text(daftString("common.remove"), color = colors.danger)
                            }
                        }
                    }
                }
            }

            if (rides.isNotEmpty()) {
                DaftSectionHeader(title = daftString("kmp.plan.completedN", mapOf("n" to "${rides.size}")))
                for (r in rides) {
                    val rowShape = RoundedCornerShape(DaftThemeTokens.radii.small)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface2, rowShape)
                            .border(1.dp, colors.line, rowShape)
                            .padding(spacing.s2),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(r.name ?: r.sport, style = MaterialTheme.typography.bodySmall, color = colors.ink)
                        Text(
                            text = "${(r.tss ?: 0.0).roundToInt()} TSS",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                }
            }

            DaftSectionHeader(title = daftString("kmp.training.scheduleWorkout"))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                items(libraryWorkouts.take(20), key = { it.id }) { item ->
                    val rowShape = RoundedCornerShape(DaftThemeTokens.radii.small)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(colors.surface2, rowShape)
                            .border(1.dp, colors.line, rowShape)
                            .clickable { onScheduleWorkout(day, item.workout) }
                            .padding(horizontal = spacing.s2, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(item.workout.meta.name, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
                        Box(modifier = Modifier.padding(start = 6.dp)) {
                            Text(
                                text = TrainingConverters.formatDuration(item.durationSec),
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                    }
                }
            }
        }
    }
}
