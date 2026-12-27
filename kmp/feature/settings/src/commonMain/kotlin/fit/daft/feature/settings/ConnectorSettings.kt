package fit.daft.feature.settings

import fit.daft.ui.designsystem.DaftChipSelect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import fit.daft.connectors.Brand
import fit.daft.connectors.HealthReadings
import fit.daft.connectors.LoopbackSignIn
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
private fun StateLabel(state: String) {
    val colors = DaftThemeTokens.colors
    val stateKey = when (state) {
        "active" -> "connectors.statusActive"
        "expiring-soon" -> "connectors.statusExpiringSoon"
        "revoked" -> "connectors.statusRevoked"
        "rate-limited" -> "connectors.statusRateLimited"
        else -> "connectors.statusDisconnected"
    }
    val stateColor = when (state) {
        "active" -> colors.good
        "expiring-soon", "rate-limited" -> colors.warn
        "revoked" -> colors.danger
        else -> colors.muted
    }
    Text(daftString(stateKey), style = MaterialTheme.typography.labelMedium, color = stateColor)
}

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
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Column(Modifier.weight(1f)) {
                    Text(daftString("connectors.${id}Title"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.ink)
                    SettingHint(daftString("connectors.${id}Subtitle"))
                }
                StateLabel(status.state)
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
        DisconnectMenu(status, serviceName, onClear)
    }
    ResultLine(status)
}

@Composable
private fun DisconnectMenu(status: ConnectorUiStatus, serviceName: String, onClear: () -> Unit) {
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

@Composable
private fun ResultLine(status: ConnectorUiStatus) {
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
            FilledTonalButton(
                onClick = { onIntent(SettingsIntent.GetGarminHistory(range)) },
                enabled = !status.syncing,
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

private const val HEALTH = HealthReadings.SERVICE

/** Where the rider makes their own client, for the brands that ask for one. */
private val DEVELOPER_SITES = mapOf(
    Brand.POLAR to "admin.polaraccesslink.com",
    Brand.WAHOO to "developers.wahooligan.com",
    Brand.HAMMERHEAD to "dashboard.hammerhead.io",
)

/** The brands the rider signs in to in the browser, Health Connect, and the way in for those without a connection. */
@Composable
internal fun BrandsCard(brands: Map<String, ConnectorUiStatus>, onIntent: (SettingsIntent) -> Unit) {
    if (brands.isEmpty()) return
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
            Text(daftString("kmp.brands.title"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = DaftThemeTokens.colors.ink)
            SettingHint(daftString("kmp.brands.subtitle"))
            brands.forEach { (service, status) -> BrandBlock(service, status, onIntent) }
            DaftFold(daftString("kmp.brands.othersTitle")) {
                SettingHint(daftString("kmp.brands.others.suunto"))
                SettingHint(daftString("kmp.brands.others.bryton"))
                SettingHint(daftString(if (HEALTH in brands) "kmp.brands.others.withingsPhone" else "kmp.brands.others.withingsDesktop"))
                SettingHint(daftString("kmp.brands.others.file"))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrandBlock(service: String, status: ConnectorUiStatus, onIntent: (SettingsIntent) -> Unit) {
    val brand = Brand.of(service)
    val title = brand?.title ?: "Health Connect"
    val busy = status.syncing || status.connecting
    var clientId by remember { mutableStateOf("") }
    var clientSecret by remember { mutableStateOf("") }
    DaftFold(title) {
        (1..3).forEach { SettingHint("$it. " + daftString("kmp.brands.$service.$it")) }
        DEVELOPER_SITES[brand]?.let { ClientSetup(it) }
        if (brand?.needsClientId == true) {
            SettingField(daftString("kmp.brands.clientId"), clientId, { clientId = it }, Modifier.fillMaxWidth(), if (status.connected) daftString("connectors.keyStoredPlaceholder") else "")
        }
        if (brand?.needsSecret == true) {
            SettingField(daftString("kmp.brands.clientSecret"), clientSecret, { clientSecret = it }, Modifier.fillMaxWidth(), if (status.connected) daftString("connectors.keyStoredPlaceholder") else "", secret = true)
        }
        val filled = (brand?.needsClientId != true || clientId.isNotBlank()) && (brand?.needsSecret != true || clientSecret.isNotBlank())
        val connect = {
            onIntent(SettingsIntent.ConnectBrand(service, clientId, clientSecret))
            clientSecret = ""
        }
        FlowRow(
        Modifier.padding(vertical = DaftThemeTokens.spacing.s1),
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
    ) {
            when {
                status.connecting -> SecondaryAction(daftString("common.cancel")) { onIntent(SettingsIntent.CancelConnectBrand) }
                status.connected || status.state == "revoked" -> SecondaryAction(daftString("kmp.brands.again"), enabled = filled && !busy, onClick = connect)
                else -> PrimaryAction(daftString("kmp.brands.connect"), enabled = filled && !busy, onClick = connect)
            }
        }
    }
    // Shown with the brand closed too: how it is doing, and the one thing to do with it.
    if (status.connecting && brand != null) SettingHint(daftString("kmp.brands.waiting"), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (status.connected || status.state == "revoked") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                StateLabel(status.state)
                syncLines(status).forEach { SettingHint(it) }
            }
            PrimaryAction(daftString(if (status.syncing) "connectors.syncing" else "connectors.syncNow"), enabled = status.connected && !busy) {
                onIntent(SettingsIntent.SyncBrand(service))
            }
            DisconnectMenu(status, title) { onIntent(SettingsIntent.DisconnectBrand(service)) }
        }
    }
    if (!status.connecting) ResultLine(status)
}

/** The page where the rider makes their client, and the address that page asks for. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClientSetup(site: String) {
    val browser = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    SettingHint(daftString("kmp.brands.address", mapOf("url" to LoopbackSignIn.REDIRECT)))
    FlowRow(
        Modifier.padding(vertical = DaftThemeTokens.spacing.s1),
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
    ) {
        SecondaryAction(daftString("kmp.brands.openSite", mapOf("site" to site))) { browser.openUri("https://$site") }
        SecondaryAction(daftString("kmp.brands.copy")) {
            clipboard.setText(AnnotatedString(LoopbackSignIn.REDIRECT))
            copied = true
        }
    }
    if (copied) SettingHint(daftString("kmp.brands.copied"), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
