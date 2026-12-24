package fit.daft.app.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import fit.daft.sync.identity.VaultStatus
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch

/** Above whatever needs the account key, when this device could not open it. [onRecover] goes to Account & backup. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VaultBanner(rider: RiderScope, onRecover: (() -> Unit)?) {
    val vault by rider.accountKey.collectAsState()
    if (vault != VaultStatus.LOCKED && vault != VaultStatus.NO_SEALER) return
    val ui = rememberCoroutineScope()
    val colors = DaftThemeTokens.colors
    DaftCard(borderColor = colors.warnFill) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(daftString("rider.vaultLockedTitle"), style = MaterialTheme.typography.titleMedium, color = colors.ink)
            Text(
                daftString(if (vault == VaultStatus.LOCKED) "rider.vaultLocked" else "kmp.vault.unavailable"),
                style = MaterialTheme.typography.bodySmall, color = colors.muted,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ui.launch { rider.unlockAccount() } }) { Text(daftString("rider.vaultRetry")) }
                onRecover?.let { TextButton(onClick = it) { Text(daftString("rider.recoverAccount")) } }
            }
        }
    }
}
