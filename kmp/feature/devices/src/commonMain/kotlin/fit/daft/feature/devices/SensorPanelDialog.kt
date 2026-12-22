package fit.daft.feature.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString

/**
 * One sensor's panel, opened from its pill in the Ride header (Capacitor `sensor-panel.js`): status,
 * device, battery and Connect / Disconnect; for the trainer also its [trainerControls] (mode, lock
 * and target, passed in by the app layer). "All sensors" opens the full sensor tray.
 */
@Composable
fun SensorPanelDialog(
    role: SensorRole,
    state: DevicesUiState,
    onIntent: (DevicesIntent) -> Unit,
    onAllSensors: () -> Unit,
    onDismiss: () -> Unit,
    trainerControls: @Composable () -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val sensor = state.roles[role] ?: SensorRoleUiState(role = role)
    val connected = sensor.status == ConnectionStatus.CONNECTED
    val connecting = sensor.status == ConnectionStatus.CONNECTING
    DaftDialog(
        title = roleDisplayName(role),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("ride.done"),
        onConfirm = onDismiss,
        leadingAction = {
            TextButton(onClick = onAllSensors) { Text(daftString("ride.allSensors"), color = colors.ink) }
        },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Icon(
                    imageVector = roleIcon(role),
                    contentDescription = null,
                    tint = when {
                        connected -> colors.good
                        connecting -> colors.warn
                        else -> colors.muted
                    },
                    modifier = Modifier.size(20.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = daftString(if (connected) "sensor.on" else if (connecting) "sensor.loading" else "sensor.off"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                    (sensor.deviceName ?: sensor.savedDeviceName)?.let { name ->
                        PanelLine(daftString(if (connected) "sensor.device" else "sensor.lastUsed"), name)
                    }
                    if (connected) sensor.batteryPercent?.let { PanelLine(daftString("sensor.battery"), "$it%") }
                }
                TextButton(
                    onClick = {
                        val saved = sensor.savedDeviceId
                        when {
                            connected || connecting -> onIntent(DevicesIntent.DisconnectRole(role))
                            saved != null -> onIntent(DevicesIntent.ConnectDevice(role, saved, sensor.savedDeviceName))
                            else -> {
                                // Nothing paired yet: look for one in the tray, where the results show.
                                onIntent(DevicesIntent.StartScan(role))
                                onAllSensors()
                            }
                        }
                    },
                ) {
                    Text(
                        text = when {
                            connected -> daftString("sensor.disconnect")
                            connecting -> daftString("common.cancel")
                            sensor.savedDeviceId != null -> daftString("sensor.connect")
                            else -> daftString("kmp.devices.scan")
                        },
                        color = colors.accent,
                    )
                }
            }
            if (role == SensorRole.CONTROLLABLE) {
                Spacer(Modifier.size(spacing.s1))
                trainerControls()
            }
        }
    }
}

@Composable
private fun PanelLine(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
}
