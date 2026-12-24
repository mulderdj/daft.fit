package fit.daft.feature.training.progress

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens

/**
 * Manual wellness entry dialog writing metrics at `manual (3)` precedence
 * (`manual > garmin > intervals`) while preserving untouched fields on the same day.
 */
@Composable
fun ManualWellnessDialog(
    defaultDay: String,
    onSave: (ManualWellnessInput) -> Unit,
    onDismiss: () -> Unit,
) {
    var day by remember(defaultDay) { mutableStateOf(defaultDay) }
    var hrv by remember { mutableStateOf("") }
    var rhr by remember { mutableStateOf("") }
    var sleepHours by remember { mutableStateOf("") }
    var weightKg by remember { mutableStateOf("") }
    var readiness by remember { mutableStateOf("") }

    DaftDialog(
        title = daftString("kmp.training.logWellness"),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("common.save"),
        onConfirm = {
            onSave(
                ManualWellnessInput(
                    day = day.trim().ifBlank { defaultDay },
                    hrv = hrv.trim().toDoubleOrNull(),
                    rhr = rhr.trim().toDoubleOrNull(),
                    sleepHours = sleepHours.trim().toDoubleOrNull(),
                    weightKg = weightKg.trim().toDoubleOrNull(),
                    readiness = readiness.trim().toDoubleOrNull(),
                ),
            )
        },
        dismissLabel = daftString("common.cancel"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            OutlinedTextField(
                value = day,
                onValueChange = { day = it },
                label = { Text(daftString("kmp.training.dateYyyyMmDd")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = hrv,
                onValueChange = { hrv = it },
                label = { Text(daftString("kmp.training.hrvMs")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = rhr,
                onValueChange = { rhr = it },
                label = { Text(daftString("kmp.training.restingHrBpm")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = sleepHours,
                onValueChange = { sleepHours = it },
                label = { Text(daftString("kmp.training.sleepHours")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = weightKg,
                onValueChange = { weightKg = it },
                label = { Text(daftString("ic.weightKg")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = readiness,
                onValueChange = { readiness = it },
                label = { Text(daftString("kmp.training.readiness0100")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
