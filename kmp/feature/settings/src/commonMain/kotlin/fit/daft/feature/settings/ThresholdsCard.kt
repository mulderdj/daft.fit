package fit.daft.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.i18n.daftString

/** What a rider types for heart rate and pace, and what is accepted (the web app's thresholds.js). */
object ThresholdInput {
    val HR_RANGE: IntRange = 80..230
    /** Seconds per km. */
    val PACE_RANGE: IntRange = 150..900
    private val PACE = Regex("""^(\d{1,2})[:.,'](\d{1,2})$""")

    /** "4:45" as seconds, or null. */
    fun parsePace(raw: String): Int? {
        val (m, s) = PACE.matchEntire(raw.trim())?.destructured ?: return null
        return if (s.toInt() < 60) m.toInt() * 60 + s.toInt() else null
    }

    fun formatPace(sec: Int?): String = if (sec == null) "" else "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

    fun hr(raw: String): Int? = raw.trim().toIntOrNull()?.takeIf { it in HR_RANGE }
}

/** You > Profile & thresholds: threshold heart rates and running pace. An empty field clears the rider's own value. */
@Composable
internal fun ThresholdsCard(profile: RiderProfileState, onSave: (RiderProfileState) -> Unit) {
    val colors = DaftThemeTokens.colors
    val sports = LocalSportsChoice.current
    var cycling by remember(profile.lthr) { mutableStateOf(profile.lthr?.toString().orEmpty()) }
    var running by remember(profile.lthrRunning) { mutableStateOf(profile.lthrRunning?.toString().orEmpty()) }
    var pace by remember(profile.runningThresholdPaceSec) { mutableStateOf(ThresholdInput.formatPace(profile.runningThresholdPaceSec)) }
    val cyclingOk = cycling.isBlank() || ThresholdInput.hr(cycling) != null
    val runningOk = running.isBlank() || ThresholdInput.hr(running) != null
    val paceOk = pace.isBlank() || ThresholdInput.parsePace(pace) in ThresholdInput.PACE_RANGE
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("rider.hrRunThresholds"))
            Text(daftString("settings.thresholdsHint"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            if (sports.cycling) {
                OutlinedTextField(
                    value = cycling, onValueChange = { cycling = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(daftString("settings.lthrCycling")) }, suffix = { Text("bpm") }, isError = !cyclingOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            if (sports.running) {
                OutlinedTextField(
                    value = running, onValueChange = { running = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(daftString("settings.lthrRunning")) }, suffix = { Text("bpm") }, isError = !runningOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = pace, onValueChange = { pace = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(daftString("settings.ltPaceRunning")) }, suffix = { Text("/km") }, placeholder = { Text("m:ss") }, isError = !paceOk,
                    supportingText = if (paceOk) null else { { Text(daftString("settings.ltPaceError")) } },
                )
            }
            Button(
                onClick = {
                    onSave(
                        profile.copy(
                            lthr = ThresholdInput.hr(cycling),
                            lthrRunning = ThresholdInput.hr(running),
                            runningThresholdPaceSec = ThresholdInput.parsePace(pace),
                        ),
                    )
                },
                enabled = cyclingOk && runningOk && paceOk,
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) { Text(daftString("settings.saveThresholds")) }
        }
    }
}
