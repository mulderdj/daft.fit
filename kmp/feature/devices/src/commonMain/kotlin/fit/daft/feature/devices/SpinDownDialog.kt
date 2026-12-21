package fit.daft.feature.devices

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftThemeTokens
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * FTMS Spin-Down calibration dialog displaying phase instructions,
 * target speed range, live speed readout, and Start/Cancel/Close actions.
 */
@Composable
fun SpinDownDialog(
    state: SpinDownUiState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val inProgress = state.phase in setOf(SpinDownPhase.REQUESTING, SpinDownPhase.PEDAL_UP, SpinDownPhase.COASTING)

    val headline = when (state.phase) {
        SpinDownPhase.IDLE -> "Warm up the trainer for 10 minutes before calibrating."
        SpinDownPhase.REQUESTING -> "Requesting spin-down control..."
        SpinDownPhase.PEDAL_UP -> "Pedal up to target speed"
        SpinDownPhase.COASTING -> "Stop pedaling and coast to zero"
        SpinDownPhase.SUCCESS -> "Calibration succeeded"
        SpinDownPhase.ERROR -> "Calibration failed"
    }

    DaftDialog(
        title = "Trainer Spin-Down",
        onDismissRequest = onDismiss,
        confirmLabel = if (inProgress) null else if (state.phase == SpinDownPhase.SUCCESS) "Done" else "Start",
        onConfirm = if (inProgress) null else if (state.phase == SpinDownPhase.SUCCESS) onDismiss else onStart,
        dismissLabel = if (inProgress) null else "Close",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            Text(
                text = state.message ?: headline,
                style = MaterialTheme.typography.bodyMedium,
                color = when (state.phase) {
                    SpinDownPhase.SUCCESS -> colors.good
                    SpinDownPhase.ERROR -> colors.danger
                    else -> colors.ink
                },
            )
            val low = state.targetSpeedLowKmh
            val high = state.targetSpeedHighKmh
            if (low != null && high != null) {
                DaftMetricTile(
                    label = "Target Speed",
                    value = "${formatOneDec(low)}–${formatOneDec(high)}",
                    unit = "km/h",
                    accentColor = colors.accent,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.currentSpeedKmh?.let { spd ->
                DaftMetricTile(
                    label = "Current Speed",
                    value = formatOneDec(spd),
                    unit = "km/h",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (inProgress) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    border = BorderStroke(1.dp, colors.danger),
                ) {
                    Text("Cancel Calibration", color = colors.danger)
                }
            }
        }
    }
}

private fun formatOneDec(v: Double): String {
    val scaled = (v * 10.0).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val a = abs(scaled)
    return "$sign${a / 10}.${a % 10}"
}
