package fit.daft.feature.devices

import fit.daft.ui.designsystem.i18n.daftString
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
        SpinDownPhase.IDLE -> daftString("kmp.devices.warmUpTheTrainer")
        SpinDownPhase.REQUESTING -> daftString("kmp.devices.requestingSpinDownControl")
        SpinDownPhase.PEDAL_UP -> daftString("kmp.devices.pedalUpToTarget")
        SpinDownPhase.COASTING -> daftString("kmp.devices.stopPedalingAndCoast")
        SpinDownPhase.SUCCESS -> daftString("kmp.devices.calibrationSucceeded")
        SpinDownPhase.ERROR -> daftString("kmp.devices.calibrationFailed")
    }

    DaftDialog(
        title = daftString("kmp.devices.trainerSpinDown"),
        onDismissRequest = onDismiss,
        confirmLabel = if (inProgress) null else if (state.phase == SpinDownPhase.SUCCESS) daftString("ride.done") else daftString("kmp.devices.calibrate"),
        onConfirm = if (inProgress) null else if (state.phase == SpinDownPhase.SUCCESS) onDismiss else onStart,
        dismissLabel = if (inProgress) null else daftString("common.close"),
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
                    label = daftString("kmp.devices.targetSpeed"),
                    value = "${formatOneDec(low)}–${formatOneDec(high)}",
                    unit = "km/h",
                    accentColor = colors.accent,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.currentSpeedKmh?.let { spd ->
                DaftMetricTile(
                    label = daftString("kmp.devices.currentSpeed"),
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
                    Text(daftString("kmp.devices.cancelCalibration"), color = colors.danger)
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
