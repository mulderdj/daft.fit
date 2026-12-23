package fit.daft.feature.settings

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import fit.daft.domain.fuelling.Fuelling
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftFold
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftTargetStepper
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** Settings, Ride behaviour: sound, fuelling, virtual partner, starting and pausing by itself, and under Advanced where power and speed come from. */
@Composable
internal fun RideBehaviourCard(behaviour: RideBehaviourState, save: (RideBehaviourState) -> Unit, onOpenDevices: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val off = daftString("common.off")
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.rideBehaviour"))
            SettingRow(daftString("settings.sound")) {
                val set = { v: Int -> save(behaviour.copy(soundVolume = v.coerceIn(0, 100))) }
                VolumeButton(DaftIcons.VolumeOff, "settings.muteSound", behaviour.soundVolume > 0) { set(0) }
                VolumeButton(DaftIcons.VolumeDown, "settings.decreaseVolume", behaviour.soundVolume > 0) { set(behaviour.soundVolume - 10) }
                Text("${behaviour.soundVolume}%", Modifier.widthIn(min = 40.dp), style = MaterialTheme.typography.labelLarge, color = colors.ink)
                VolumeButton(DaftIcons.VolumeUp, "settings.increaseVolume", behaviour.soundVolume < 100) { set(behaviour.soundVolume + 10) }
            }
            SettingRow(daftString("settings.fuellingReminder")) {
                DaftChipSelect(Fuelling.REMINDER_INTERVALS, behaviour.fuelReminderMin, { save(behaviour.copy(fuelReminderMin = it)) }, { if (it == 0) off else "$it min" }, daftString("settings.fuellingReminder"))
            }
            val partnerLabels = mapOf(
                "best" to daftString("settings.partnerYourBest"),
                "steady" to daftString("settings.partnerSteady"),
                "off" to off,
            )
            SettingRow(daftString("settings.virtualPartner")) {
                DaftChipSelect(partnerLabels.keys.toList(), behaviour.partnerMode, { save(behaviour.copy(partnerMode = it)) }, partnerLabels::getValue, daftString("settings.virtualPartner"))
            }
            if (behaviour.partnerMode == "steady") {
                SpeedStepper(behaviour.partnerSpeedKmh, daftString("settings.partnerSpeedAria")) { save(behaviour.copy(partnerSpeedKmh = it)) }
            }
            SettingHint(daftString("settings.virtualPartnerHint"))
            DaftSwitchRow(daftString("settings.autoStart"), behaviour.autoStart, { save(behaviour.copy(autoStart = it)) })
            DaftSwitchRow(daftString("settings.autoPause"), behaviour.autoPauseMode != "off", { save(behaviour.copy(autoPauseMode = if (it) "auto" else "off")) })
            if (behaviour.autoPauseMode != "off") {
                val modes = SettingsController.AUTO_PAUSE_MODES.filter { it != "off" }.associateWith { daftString("settings.autoPauseBy.$it") }
                SettingRow(daftString("settings.autoPauseBy")) {
                    DaftChipSelect(modes.keys.toList(), behaviour.autoPauseMode, { save(behaviour.copy(autoPauseMode = it)) }, { modes[it].orEmpty() }, daftString("settings.autoPauseBy"))
                }
                if (behaviour.autoPauseMode == "auto" || behaviour.autoPauseMode == "speed") {
                    SettingRow(daftString("settings.autoPauseBelow")) {
                        SpeedStepper(behaviour.autoPauseKmh, daftString("settings.autoPauseBelow")) { save(behaviour.copy(autoPauseKmh = it)) }
                    }
                }
                SettingHint(daftString("settings.autoPauseHint.${behaviour.autoPauseMode}"))
            }
            DaftFold(daftString("settings.advanced")) {
                // Power Match has a single switch, in Devices; Settings only links to it.
                SettingRow(daftString("settings.powerMatch")) {
                    TextButton(onClick = onOpenDevices, modifier = Modifier.heightIn(min = 48.dp)) { Text(daftString("kmp.settings.openDevices"), color = colors.accent) }
                }
                SettingHint(daftString("kmp.settings.powerMatchInDevices"))
                val from = mapOf("power" to daftString("kmp.settings.speedFromPower"), "speed" to daftString("kmp.settings.speedFromSensor"))
                SettingRow(daftString("settings.simulation")) {
                    DaftChipSelect(from.keys.toList(), behaviour.speedFrom, { save(behaviour.copy(speedFrom = it)) }, from::getValue, daftString("settings.simulation"))
                }
                SettingHint(daftString("kmp.settings.speedFromHint"))
            }
        }
    }
}

@Composable
private fun VolumeButton(icon: ImageVector, key: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = daftString(key), tint = if (enabled) colors.ink else colors.muted, modifier = Modifier.size(22.dp))
    }
}

/** A speed kept in km/h, stepped and typed in the rider's units. */
@Composable
private fun SpeedStepper(kmh: Double, label: String, onChange: (Double) -> Unit) {
    val units = LocalDaftUnits.current
    val speed = units.ofKm(kmh)
    DaftTargetStepper(
        value = speed,
        unit = units.speed,
        stepLabel = "1 ${units.speed}",
        onStep = { onChange(units.toKm(speed + it)) },
        onSet = { onChange(units.toKm(it)) },
        modifier = Modifier.widthIn(max = 260.dp),
        label = label,
    )
}
