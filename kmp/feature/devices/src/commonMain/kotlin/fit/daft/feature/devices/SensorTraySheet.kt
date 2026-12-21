package fit.daft.feature.devices

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftDialog

/**
 * Modal sensor tray overlay wrapping [DevicesScreen] so the app layer can present
 * sensor pairing and spin-down directly from the Ride screen without coupling modules.
 */
@Composable
fun SensorTraySheet(
    state: DevicesUiState,
    onIntent: (DevicesIntent) -> Unit,
    onDismiss: () -> Unit,
) {
    DaftDialog(
        title = daftString("kmp.devices.sensorTray"),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("ride.done"),
        onConfirm = onDismiss,
    ) {
        DevicesScreen(
            state = state,
            onIntent = onIntent,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp),
        )
    }
}
