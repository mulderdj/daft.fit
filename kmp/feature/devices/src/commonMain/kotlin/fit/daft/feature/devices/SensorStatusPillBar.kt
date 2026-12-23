package fit.daft.feature.devices

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Compact horizontal sensor status pill bar designed to embed inside `RideScreen`'s
 * `sensorHeaderSlot` from the app layer (keeping zero dependency between features).
 */
@Composable
fun SensorStatusPillBar(
    state: DevicesUiState,
    onOpenSensor: (SensorRole) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)

    val orderedRoles = listOf(
        SensorRole.CONTROLLABLE,
        SensorRole.POWER_METER,
        SensorRole.HEART_RATE_MONITOR,
        SensorRole.SPEED_CADENCE_SENSOR,
        SensorRole.SMO2,
        SensorRole.CORE_TEMP,
        SensorRole.OPEN_BIKE_CONTROL,
        SensorRole.FOOT_POD,
    )
    val visible = orderedRoles.mapNotNull { state.roles[it] }.filter {
        it.status != ConnectionStatus.DISCONNECTED || it.isDroppedOut || it.savedDeviceId != null
    }.ifEmpty {
        listOf(
            state.roles.getValue(SensorRole.CONTROLLABLE),
            state.roles.getValue(SensorRole.HEART_RATE_MONITOR),
        )
    }

    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (roleState in visible) {
            val borderColor = when {
                roleState.isDroppedOut -> colors.danger
                roleState.status == ConnectionStatus.CONNECTED -> colors.good
                roleState.status == ConnectionStatus.CONNECTING -> colors.warn
                else -> colors.line
            }
            val iconTint = when {
                roleState.isDroppedOut -> colors.danger
                roleState.status == ConnectionStatus.CONNECTED -> colors.good
                roleState.status == ConnectionStatus.CONNECTING -> colors.warn
                else -> colors.muted
            }
            val text = buildString {
                append(roleShortLabel(roleState.role))
                roleState.batteryPercent?.let { append(" $it%") }
            }
            // Each pill opens its sensor's own panel; the 48dp touch target reaches past the slim pill.
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(role = Role.Button) { onOpenSensor(roleState.role) },
                contentAlignment = Alignment.Center,
            ) {
            Row(
                modifier = Modifier
                    .clip(shape)
                    .background(colors.surface2, shape)
                    .border(1.dp, borderColor, shape)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = roleIcon(roleState.role),
                    contentDescription = roleDisplayName(roleState.role),
                    tint = iconTint,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = text,
                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                    color = if (roleState.isDroppedOut) colors.danger else colors.ink,
                    maxLines = 1,
                )
            }
            }
        }
    }
}

internal fun roleIcon(role: SensorRole): ImageVector = when (role) {
    SensorRole.CONTROLLABLE -> DaftIcons.Trainer
    SensorRole.POWER_METER -> DaftIcons.Bolt
    SensorRole.SPEED_CADENCE_SENSOR -> DaftIcons.Speed
    SensorRole.HEART_RATE_MONITOR -> DaftIcons.EcgHeart
    SensorRole.SMO2 -> DaftIcons.Spo2
    SensorRole.CORE_TEMP -> DaftIcons.DeviceThermostat
    SensorRole.OPEN_BIKE_CONTROL -> DaftIcons.SportsEsports
    SensorRole.FOOT_POD -> DaftIcons.DirectionsRun
}

internal fun roleShortLabel(role: SensorRole): String = when (role) {
    SensorRole.CONTROLLABLE -> "TRN"
    SensorRole.POWER_METER -> "PWR"
    SensorRole.SPEED_CADENCE_SENSOR -> "S/C"
    SensorRole.HEART_RATE_MONITOR -> "HR"
    SensorRole.SMO2 -> "O2"
    SensorRole.CORE_TEMP -> "TMP"
    SensorRole.OPEN_BIKE_CONTROL -> "BTN"
    SensorRole.FOOT_POD -> "POD"
}

@Composable
internal fun roleDisplayName(role: SensorRole): String = when (role) {
    SensorRole.CONTROLLABLE -> daftString("kmp.devices.smartTrainer")
    SensorRole.POWER_METER -> daftString("kmp.devices.powerMeter")
    SensorRole.SPEED_CADENCE_SENSOR -> daftString("kmp.devices.speedCadence")
    SensorRole.HEART_RATE_MONITOR -> daftString("kmp.devices.heartRateMonitor")
    SensorRole.SMO2 -> "Muscle O2 (SmO2)"
    SensorRole.CORE_TEMP -> daftString("kmp.devices.coreBodyTemp")
    SensorRole.OPEN_BIKE_CONTROL -> daftString("kmp.devices.bikeControls")
    SensorRole.FOOT_POD -> daftString("kmp.devices.footPod")
}
