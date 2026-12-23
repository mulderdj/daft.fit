package fit.daft.feature.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

/**
 * Settings > Devices & sync > Data sources (Capacitor `<data-sources>`): which connected sensor counts
 * for a measurement that more than one of them gives.
 */
@Composable
fun DataSourcesCard(state: DevicesUiState, onIntent: (DevicesIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val shared = listOf("power", "cadence", "speed", "heartRate").mapNotNull { m -> state.provided[m]?.takeIf { it.size >= 2 }?.let { m to it } }
    DaftCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
            DaftSectionHeader(daftString("sources.title"))
            if (shared.isEmpty()) Text(daftString("sources.none"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            for ((metric, by) in shared) {
                Text(daftString("sources.metric.$metric"), style = MaterialTheme.typography.labelMedium, color = colors.muted)
                Column(Modifier.selectableGroup()) {
                    for ((id, value) in by) {
                        val role = SensorRole.entries.firstOrNull { it.identifier == id } ?: continue
                        val on = state.sources[metric] == id
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(on, role = Role.RadioButton) { onIntent(DevicesIntent.ChooseSource(metric, id)) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                        ) {
                            Icon(if (on) DaftIcons.RadioButtonChecked else DaftIcons.RadioButtonUnchecked, contentDescription = null, tint = if (on) colors.accent else colors.muted)
                            Column(Modifier.weight(1f)) {
                                Text(roleDisplayName(role), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                                state.roles[role]?.deviceName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted) }
                            }
                            Text(valueText(metric, value, units), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                        }
                    }
                }
            }
        }
    }
}

private fun valueText(metric: String, v: Double, units: DaftUnits): String = when (metric) {
    "speed" -> ((units.ofMps(v) * 10).roundToInt() / 10.0).toString() + " ${units.speed}"
    "power" -> "${v.roundToInt()} W"
    "cadence" -> "${v.roundToInt()} rpm"
    else -> "${v.roundToInt()} bpm"
}
