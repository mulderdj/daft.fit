package fit.daft.app.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString

/** The app was opened with a file: an activity the rider did, or a workout (or route) to ride? */
@Composable
internal fun OpenFileDialog(name: String, onAnswer: (asActivity: Boolean?) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(null) },
        containerColor = DaftThemeTokens.colors.surface,
        title = { Text(daftString("open.title")) },
        text = { Text(daftString("open.message", mapOf("name" to name))) },
        dismissButton = { TextButton(onClick = { onAnswer(null) }) { Text(daftString("common.cancel")) } },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onAnswer(false) }) { Text(daftString("open.workout")) }
                Button(onClick = { onAnswer(true) }) { Text(daftString("open.activity")) }
            }
        },
    )
}
