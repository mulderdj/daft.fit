package fit.daft.feature.analysis

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

/**
 * Interactive FIT cropper dialog with start/end trim sliders, live duration & distance
 * preview, explicit minimum-duration (`>= 60 s`) validation, and a confirmation.
 */
@Composable
fun CropRideDialog(
    crop: CropPreviewState,
    onUpdateBounds: (startSec: Int, endSec: Int) -> Unit,
    onRequestConfirm: () -> Unit,
    onCancelConfirm: () -> Unit,
    onConfirmApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        CropRideDialogContent(
            crop = crop,
            onUpdateBounds = onUpdateBounds,
            onRequestConfirm = onRequestConfirm,
            onCancelConfirm = onCancelConfirm,
            onConfirmApply = onConfirmApply,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Stateless dialog card extracted so headless smoke tests can render every cropper state
 * directly inside `ImageComposeScene`.
 */
@Composable
fun CropRideDialogContent(
    crop: CropPreviewState,
    onUpdateBounds: (startSec: Int, endSec: Int) -> Unit,
    onRequestConfirm: () -> Unit,
    onCancelConfirm: () -> Unit,
    onConfirmApply: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val totalFloat = crop.totalDurationSec.coerceAtLeast(1).toFloat()

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(
                    imageVector = DaftIcons.Edit,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (crop.confirmingOverwrite) daftString("kmp.analysis.confirmOverwrite") else daftString("kmp.analysis.cropActivity"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }

            if (crop.confirmingOverwrite) {
                Text(
                    text = daftString(
                        "rcrop.keeps",
                        mapOf(
                            "time" to AnalysisFormatters.formatDuration(crop.previewDurationSec),
                            "from" to AnalysisFormatters.formatDuration(crop.startSec),
                            "to" to AnalysisFormatters.formatDuration(crop.endSec),
                        ),
                    ) + ". " + daftString("kmp.analysis.cropUndoLater"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.recessed, shape)
                        .border(1.dp, colors.line, shape)
                        .padding(DaftThemeTokens.spacing.s3),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PreviewStat(daftString("kmp.analysis.keptDuration"), AnalysisFormatters.formatDuration(crop.previewDurationSec))
                    PreviewStat(daftString("kmp.analysis.keptDistance"), AnalysisFormatters.formatKm(crop.previewDistanceM))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onCancelConfirm,
                        enabled = !crop.isApplying,
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text(daftString("analysis.back"), color = colors.ink)
                    }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = onConfirmApply,
                        enabled = !crop.isApplying && crop.isValid,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentFill,
                            contentColor = colors.onAccentFill,
                        ),
                    ) {
                        Text(if (crop.isApplying) daftString("kmp.analysis.applying") else daftString("rcrop.save"))
                    }
                }
            } else {
                Text(
                    text = daftString("kmp.analysis.trimTheStartAnd") +
                        "At least ${crop.minDurationSec} s must remain.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )

                // Live preview metrics
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.recessed, shape)
                        .border(1.dp, colors.line, shape)
                        .padding(DaftThemeTokens.spacing.s3),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PreviewStat("Start", AnalysisFormatters.formatDuration(crop.startSec))
                    PreviewStat("End", AnalysisFormatters.formatDuration(crop.endSec))
                    PreviewStat("Kept", AnalysisFormatters.formatDuration(crop.previewDurationSec))
                    PreviewStat("Distance", AnalysisFormatters.formatKm(crop.previewDistanceM))
                }

                // Start slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = daftString("kmp.analysis.startTrim"),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                        Text(
                            text = AnalysisFormatters.formatDuration(crop.startSec),
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                    }
                    Slider(
                        value = crop.startSec.toFloat().coerceIn(0f, totalFloat),
                        onValueChange = { v -> onUpdateBounds(v.roundToInt(), crop.endSec) },
                        valueRange = 0f..totalFloat,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.line,
                        ),
                    )
                }

                // End slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = daftString("kmp.analysis.endTrim"),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                        Text(
                            text = AnalysisFormatters.formatDuration(crop.endSec),
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                    }
                    Slider(
                        value = crop.endSec.toFloat().coerceIn(0f, totalFloat),
                        onValueChange = { v -> onUpdateBounds(crop.startSec, v.roundToInt()) },
                        valueRange = 0f..totalFloat,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.line,
                        ),
                    )
                }

                if (crop.validationError != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.recessed, shape)
                            .border(1.dp, colors.danger, shape)
                            .padding(DaftThemeTokens.spacing.s2),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                    ) {
                        Icon(
                            imageVector = DaftIcons.Close,
                            contentDescription = null,
                            tint = colors.danger,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = crop.validationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.danger,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text(daftString("common.cancel"), color = colors.ink)
                    }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = onRequestConfirm,
                        enabled = crop.isValid,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentFill,
                            contentColor = colors.onAccentFill,
                        ),
                    ) {
                        Text(daftString("kmp.analysis.reviewApply"))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewStat(label: String, value: String) {
    val colors = DaftThemeTokens.colors
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label.uppercase(),
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = colors.muted,
        )
        Text(
            text = value,
            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
            color = colors.ink,
        )
    }
}
