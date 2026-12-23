package fit.daft.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import fit.daft.ui.designsystem.DaftChipSelect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftDateField
import fit.daft.ui.designsystem.DaftFold
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.ceil
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** One connection, as the web app's `connectors-settings.js`: its state, how to connect, and the key. */
@Composable
internal fun GarminCard(status: ConnectorUiStatus, onIntent: (SettingsIntent) -> Unit) {
    var key by remember { mutableStateOf("") }
    var expiry by remember(status.expiresOn) { mutableStateOf(status.expiresOn) }
    val save = { thenSync: Boolean ->
        onIntent(SettingsIntent.SaveGarminCredentials(key, expiry, thenSync))
        key = ""
    }
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    val meta = buildList {
        status.expiresOn?.let { on ->
            val days = status.daysRemaining
            add(if (days != null && days <= 7) daftString("connectors.expiresInDays", mapOf("date" to on, "days" to days)) else daftString("connectors.expiresOnDate", mapOf("date" to on)))
        }
        addAll(syncLines(status))
    }
    val days = status.daysRemaining ?: 0
    val warning = when {
        status.state != "expiring-soon" -> null
        days <= 0 -> daftString("connectors.garminExpiredWarning", mapOf("date" to status.expiresOn))
        else -> daftString("connectors.garminExpiringWarning", mapOf("date" to status.expiresOn, "days" to days))
    }
    ConnectorCard("garmin", status, meta, warning, notice = daftString("connectors.garminPersonalUseNotice")) {
        KeyField(daftString("connectors.garminKeyLabel"), daftString("connectors.garminKeyPlaceholder"), key, status) { key = it }
        Row(verticalAlignment = Alignment.Bottom) {
            DaftDateField(
                label = daftString("connectors.garminExpiryLabel"),
                shown = expiry ?: "—",
                epochDay = (expiry?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today).toEpochDays().toLong(),
                onPick = { expiry = LocalDate.fromEpochDays(it.toInt()).toString() },
            )
            if (expiry != null) {
                IconButton(onClick = { expiry = null }) {
                    Icon(DaftIcons.Close, contentDescription = daftString("common.remove"), tint = DaftThemeTokens.colors.muted, modifier = Modifier.size(16.dp))
                }
            }
        }
        ConnectorActions(
            status = status,
            serviceName = "Garmin",
            canSave = key.isNotBlank(),
            canSync = status.connected || key.isNotBlank(),
            onSave = { save(false) },
            // A key still in the box is kept first, so Sync now never runs without it.
            onSyncNow = { if (key.isNotBlank()) save(true) else onIntent(SettingsIntent.SyncGarminNow) },
            onClear = { onIntent(SettingsIntent.ClearGarminCredentials) },
        )
        if (status.connected) GarminHistoryBlock(status, onIntent)
    }
}

@Composable
internal fun IntervalsCard(status: ConnectorUiStatus, onIntent: (SettingsIntent) -> Unit) {
    var key by remember { mutableStateOf("") }
    var athlete by remember(status.athleteId) { mutableStateOf(status.athleteId.ifBlank { "0" }) }
    val save = { thenSync: Boolean ->
        onIntent(SettingsIntent.SaveIntervalsCredentials(key, athlete, thenSync))
        key = ""
    }
    val meta = buildList {
        if (status.connected || status.athleteId !in listOf("", "0")) add("${daftString("connectors.athleteId")}: ${status.athleteId}")
        addAll(syncLines(status))
    }
    ConnectorCard("intervals", status, meta) {
        Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            KeyField(daftString("connectors.intervalsKeyLabel"), daftString("connectors.intervalsKeyPlaceholder"), key, status, Modifier.weight(2f)) { key = it }
            SettingField(daftString("connectors.athleteId"), athlete, { athlete = it }, Modifier.weight(1f))
        }
        DaftSwitchRow(
            label = daftString("kmp.settings.twoWayPlanSync"),
            checked = status.twoWayPlanSync,
            onCheckedChange = { onIntent(SettingsIntent.ToggleIntervalsTwoWayPlanSync(it)) },
        )
        ConnectorActions(
            status = status,
            serviceName = "intervals.icu",
            canSave = key.isNotBlank(),
            canSync = status.connected || key.isNotBlank(),
            onSave = { save(false) },
            onSyncNow = { if (key.isNotBlank()) save(true) else onIntent(SettingsIntent.SyncIntervalsNow) },
            onClear = { onIntent(SettingsIntent.ClearIntervalsCredentials) },
        )
    }
}

@Composable
private fun KeyField(label: String, placeholder: String, value: String, status: ConnectorUiStatus, modifier: Modifier = Modifier.fillMaxWidth(), onChange: (String) -> Unit) =
    SettingField(label, value, onChange, modifier, if (status.connected) daftString("connectors.keyStoredPlaceholder") else placeholder, secret = true)

@Composable
private fun syncLines(status: ConnectorUiStatus): List<String> = listOfNotNull(
    status.lastSyncAt?.takeIf { it > 0 }?.let { daftString("connectors.lastSynced", mapOf("time" to localTime(it))) },
    status.retryAt?.let { at ->
        val left = ceil((at - Clock.System.now().toEpochMilliseconds()) / 1000.0).toInt()
        daftString("connectors.retryInSeconds", mapOf("seconds" to left.coerceAtLeast(1)))
    },
)

@Composable
private fun ConnectorCard(
    id: String,
    status: ConnectorUiStatus,
    meta: List<String>,
    warning: String? = null,
    notice: String? = null,
    form: @Composable () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val stateKey = when (status.state) {
        "active" -> "connectors.statusActive"
        "expiring-soon" -> "connectors.statusExpiringSoon"
        "revoked" -> "connectors.statusRevoked"
        "rate-limited" -> "connectors.statusRateLimited"
        else -> "connectors.statusDisconnected"
    }
    val stateColor = when (status.state) {
        "active" -> colors.good
        "expiring-soon", "rate-limited" -> colors.warn
        "revoked" -> colors.danger
        else -> colors.muted
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Column(Modifier.weight(1f)) {
                    Text(daftString("connectors.${id}Title"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.ink)
                    SettingHint(daftString("connectors.${id}Subtitle"))
                }
                Text(daftString(stateKey), style = MaterialTheme.typography.labelMedium, color = stateColor)
            }
            notice?.let { SettingHint(it) }
            // Open while there is nothing connected yet.
            DaftFold(daftString("connectors.guide"), startOpen = status.state == "disconnected") {
                (1..4).forEach { SettingHint("$it. " + daftString("connectors.${id}Guide$it")) }
            }
            if (meta.isNotEmpty()) SettingHint(meta.joinToString(" · "))
            warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.warn) }
            form()
        }
    }
}

/** Save key and Sync now, as the web app; Disconnect sits behind the menu, with a confirm. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectorActions(
    status: ConnectorUiStatus,
    serviceName: String,
    canSave: Boolean,
    canSync: Boolean,
    onSave: () -> Unit,
    onSyncNow: () -> Unit,
    onClear: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            SecondaryAction(daftString(if (status.connected) "connectors.updateKey" else "connectors.connect"), enabled = canSave && !status.syncing, onClick = onSave)
            PrimaryAction(daftString(if (status.syncing) "connectors.syncing" else "connectors.syncNow"), enabled = canSync && !status.syncing, onClick = onSyncNow)
        }
        if (status.connected || status.state == "revoked") {
            DaftOverflowMenu(
                contentDescription = daftString("kmp.settings.connectorMore", mapOf("service" to serviceName)),
                items = listOf(
                    DaftMenuItem(
                        label = daftString("connectors.disconnectWipe"),
                        destructive = true,
                        confirm = DaftConfirm(
                            title = daftString("kmp.settings.clearSignInTitle", mapOf("service" to serviceName)),
                            message = daftString("kmp.settings.clearSignInMessage"),
                            confirmLabel = daftString("connectors.disconnectWipe"),
                            dismissLabel = daftString("common.cancel"),
                        ),
                        onClick = onClear,
                    ),
                ),
            )
        }
    }
    // The result shows right under the buttons, not only in the banner at the top of the section.
    val line = if (status.syncing) null else status.lastError ?: status.lastResult
    if (line != null) SettingHint(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, warn = status.lastError != null)
}

/** Older Garmin history (Capacitor layout): how far back, Get history, and how far it got. */
@Composable
private fun GarminHistoryBlock(status: ConnectorUiStatus, onIntent: (SettingsIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val h = status.history
    var range by remember(h.range) { mutableStateOf(h.range) }
    val ranges = listOf("3m", "6m", "1y", "2y", "all")
    val labels = ranges.associateWith { daftString("connectors.history.$it") }
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        Text(daftString("connectors.historyHint"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
            DaftChipSelect(
                options = ranges,
                selected = range,
                onSelect = { range = it },
                labelOf = { labels.getValue(it) },
                contentDescription = daftString("connectors.historyLabel"),
            )
            OutlinedButton(
                onClick = { onIntent(SettingsIntent.GetGarminHistory(range)) },
                enabled = !status.syncing,
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                border = BorderStroke(1.dp, colors.borderControl),
            ) { Text(daftString("connectors.historyGet"), color = colors.ink) }
        }
        val health = h.healthOldest
        val activities = h.activitiesOldest
        if (health != null && activities != null) {
            val line = when {
                h.from != null && h.done -> daftString("connectors.historyDone", mapOf("health" to health, "activities" to activities))
                h.from != null -> daftString("connectors.historyBusy", mapOf("health" to health, "from" to h.from))
                else -> daftString("connectors.historyNow", mapOf("health" to health, "activities" to activities))
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}