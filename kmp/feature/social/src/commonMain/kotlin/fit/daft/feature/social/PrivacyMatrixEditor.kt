package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.ShareSettings
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftFold
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val SWITCH_WIDTH = 60.dp

/** [SharingSettings] as a page of its own, with a way back (opened from the Ride page). */
@Composable
fun PrivacyMatrixEditor(
    controller: PrivacyMatrixController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .verticalScroll(rememberScrollState()).daftPageInsets()
            .padding(if (windowSizeClass == DaftWindowSizeClass.COMPACT) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(DaftIcons.ArrowBack, contentDescription = daftString("you.back"), tint = colors.ink)
                }
            }
            Text(daftString("settings.sharingPrivacy"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
        }
        SharingSettings(controller, Modifier.widthIn(max = DaftThemeTokens.sizes.formMax))
    }
}

/**
 * Settings, Sharing & privacy, as the web app's `sharing-settings.js`: what waits to be sent, whom new
 * rides suggest sharing with, what goes along per audience, the photo in circles, the route ends to
 * hide, privacy zones, and (folded under Advanced) the servers shared rides go to.
 */
@Composable
fun SharingSettings(controller: PrivacyMatrixController, modifier: Modifier = Modifier) {
    val settings by controller.settings.collectAsState()
    val note by controller.note.collectAsState()
    val waiting by controller.waiting.collectAsState()
    val photo by controller.photo.collectAsState()
    val servers by controller.servers.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(controller) { controller.refresh() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        note?.let {
            Text(
                it.literal ?: daftString(it.key, it.params),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = DaftThemeTokens.colors.ink,
            )
        }
        if (waiting.count > 0) {
            WaitingCard(waiting, onSend = { scope.launch { controller.sendNow() } }, onDrop = { id -> scope.launch { controller.dropWaiting(id) } })
        }
        AudienceCard(settings, controller::setDefaultAudience)
        SwitchTable(settings) { audience, cat, on -> controller.setSwitch(audience, cat, on) }
        DaftCard {
            DaftSwitchRow(daftString("share.avatar"), photo, controller::setPhoto, supportingText = daftString("share.avatarHint"))
        }
        TrimCard(settings.trimM, controller::saveTrim)
        ZonesCard(settings.zones, onAdd = { controller.addZone(it) }, onRemove = controller::removeZone)
        servers?.let { ServersCard(it, controller::saveServers) }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)

@Composable
private fun WaitingCard(waiting: PrivacyMatrixController.Waiting, onSend: () -> Unit, onDrop: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    DaftCard(borderColor = colors.warnFill) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(daftString("share.outbox", mapOf("n" to waiting.count)), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            TextButton(onClick = onSend) { Text(daftString("share.sendNow")) }
        }
        waiting.stuck.forEach { (id, reason) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(reason, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                TextButton(onClick = { onDrop(id) }) { Text(daftString("share.remove")) }
            }
        }
    }
}

@Composable
private fun AudienceCard(settings: ShareSettings, onPick: (String) -> Unit) {
    DaftCard {
        Hint(daftString("share.whatNote"))
        DaftSectionHeader(daftString("share.defaultAudience"))
        Column(Modifier.selectableGroup()) {
            ShareSwitchRules.AUDIENCES.forEach { a ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).daftFocusRing()
                        .selectable(selected = settings.defaultAudience == a, role = Role.RadioButton) { onPick(a) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RadioButton(selected = settings.defaultAudience == a, onClick = null)
                    Text(daftString("share.audience.$a"), style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink)
                }
            }
        }
    }
}

/** Every category against the three audiences: circles, riders who follow each other, everyone. */
@Composable
private fun SwitchTable(settings: ShareSettings, onSwitch: (audience: String, cat: String, on: Boolean) -> Unit) {
    val colors = DaftThemeTokens.colors
    val names = ShareSwitchRules.COLUMNS.associateWith { daftString(if (it == "mutual") "share.col.mutual" else "share.audience.$it") }

    @Composable
    fun Line(label: String, cell: @Composable (audience: String) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f).padding(end = 4.dp), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            ShareSwitchRules.COLUMNS.forEach { a -> Box(Modifier.size(SWITCH_WIDTH, 48.dp), contentAlignment = Alignment.Center) { cell(a) } }
        }
    }

    @Composable
    fun Cell(label: String, audience: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        val name = "$label, ${names.getValue(audience)}"
        Box(
            Modifier.fillMaxSize().daftFocusRing().toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) { Checkbox(checked = on, onCheckedChange = null, enabled = enabled) }
    }

    @Composable
    fun Category(cat: String, labelKey: String) {
        val label = daftString(labelKey)
        Line(label) { a ->
            if (ShareSwitchRules.isOffered(cat, a)) {
                val s = settings.categories[a]
                // Without the ride file a file-only field is not shared, whatever it was set to: show it off.
                val enabled = ShareSwitchRules.isEnabled(cat, s)
                Cell(label, a, s[cat] && enabled, enabled) { onSwitch(a, cat, it) }
            }
        }
    }

    DaftCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f))
            ShareSwitchRules.COLUMNS.forEach {
                Text(names.getValue(it), Modifier.width(SWITCH_WIDTH), style = MaterialTheme.typography.labelSmall, color = colors.muted, textAlign = TextAlign.Center)
            }
        }
        val summary = daftString("share.catSummary")
        Line(summary) { Cell(summary, it, on = true, enabled = false) {} }
        Category("file", "share.catFile")
        ShareSwitchRules.GROUPS.forEach { g ->
            Text(daftString(g.labelKey), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = colors.ink)
            g.cats.forEach { (cat, label) -> Category(cat, label) }
        }
    }
}

@Composable
private fun TrimCard(trimM: Int, onSave: (Int) -> Unit) {
    var text by remember(trimM) { mutableStateOf("$trimM") }
    DaftCard {
        Field(text, { text = it }, daftString("share.trimLabel"), keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
        Button(onClick = { text.trim().toDoubleOrNull()?.let { onSave(it.roundToInt()) } }) { Text(daftString("share.save")) }
    }
}

@Composable
private fun ZonesCard(zones: List<PrivacyZone>, onAdd: (PrivacyZone) -> Boolean, onRemove: (Int) -> Unit) {
    val colors = DaftThemeTokens.colors
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var radius by remember { mutableStateOf("500") }
    val number = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    fun num(s: String) = s.trim().replace(',', '.').toDoubleOrNull()
    DaftCard {
        Hint(daftString("share.zonesNote"))
        zones.forEachIndexed { i, z ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${round4(z.lat)}, ${round4(z.lon)} · ${z.radiusM.roundToInt()} m", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                TextButton(onClick = { onRemove(i) }) { Text(daftString("share.remove")) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(lat, { lat = it }, daftString("share.lat"), Modifier.weight(1f), keyboard = number)
            Field(lon, { lon = it }, daftString("share.lon"), Modifier.weight(1f), keyboard = number)
        }
        Field(radius, { radius = it }, daftString("share.radius"), keyboard = number)
        Button(
            enabled = num(lat) != null && num(lon) != null,
            onClick = {
                if (onAdd(PrivacyZone(num(lat) ?: return@Button, num(lon) ?: return@Button, num(radius)?.takeIf { it > 0 } ?: 500.0))) {
                    lat = ""
                    lon = ""
                }
            },
        ) { Text(daftString("share.addZone")) }
    }
}

private fun round4(v: Double) = (v * 10_000).roundToInt() / 10_000.0

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServersCard(servers: ShareEndpoints, onSave: (relays: String, blossom: String, onlyMyHosts: Boolean, peerRelays: Boolean) -> Unit) {
    var relays by remember(servers) { mutableStateOf(servers.relays.joinToString("\n")) }
    var blossom by remember(servers) { mutableStateOf(servers.blossom.joinToString("\n")) }
    var only by remember(servers) { mutableStateOf(servers.onlyMyHosts) }
    var peers by remember(servers) { mutableStateOf(servers.peerRelays) }
    var suggested by remember(servers) { mutableStateOf(false) }
    DaftCard {
        DaftFold("${daftString("settings.advanced")}: ${daftString("rider.relaysBlossom")}") {
            Hint(daftString("share.serversLead"))
            Field(relays, { relays = it }, daftString("rider.nostrRelaysLabel"), placeholder = "wss://relay.example", singleLine = false)
            Field(blossom, { blossom = it }, daftString("rider.blossomServersLabel"), placeholder = "https://blossom.example", singleLine = false)
            DaftSwitchRow(daftString("rider.onlyMyHosts"), only, { only = it })
            DaftSwitchRow(daftString("rider.peerRelays"), peers, { peers = it })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    relays = PrivacyMatrixController.withSuggested(relays, ShareEndpointRules.SUGGESTED_RELAYS)
                    blossom = PrivacyMatrixController.withSuggested(blossom, ShareEndpointRules.SUGGESTED_BLOSSOM)
                    suggested = true
                }) { Text(daftString("share.suggestServers")) }
                Button(onClick = { onSave(relays, blossom, only, peers) }) { Text(daftString("rider.saveEndpoints")) }
            }
            if (suggested) Hint(daftString("share.suggestedFilled"))
        }
    }
}
