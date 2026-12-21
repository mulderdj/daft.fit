package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.ShareSettings
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftSwitchGroup
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftTargetStepper
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Who sees what: the default audience for new rides, then per audience column (circle, mutual,
 * public) the always-on summary, the ride file and the 14 grouped categories in three cards
 * (Measured, Training, More), the route trim and the privacy zones. Same rules as the Capacitor
 * Sharing settings (`src/views/sharing-settings.js` + `share-switches.js`): public has no switch
 * for circle-only categories, file-only categories need the ride file, the workout step is Live Beacon only.
 */
@Composable
fun PrivacyMatrixEditor(
    controller: PrivacyMatrixController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val settings by controller.settings.collectAsState()
    val column by controller.column.collectAsState()
    PrivacyMatrixContent(
        settings = settings,
        column = column,
        windowSizeClass = windowSizeClass,
        onBack = onBack,
        onSelectColumn = controller::selectColumn,
        onDefaultAudience = controller::setDefaultAudience,
        onSwitch = { cat, on -> controller.setSwitch(column, cat, on) },
        onStepTrim = controller::stepTrim,
        onSetTrim = controller::setTrim,
        onAddZone = { controller.addZone(it) },
        onRemoveZone = controller::removeZone,
        modifier = modifier,
    )
}

@Composable
fun PrivacyMatrixContent(
    settings: ShareSettings,
    column: String,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onBack: (() -> Unit)? = null,
    onSelectColumn: (String) -> Unit = {},
    onDefaultAudience: (String) -> Unit = {},
    onSwitch: (cat: String, on: Boolean) -> Unit = { _, _ -> },
    onStepTrim: (Int) -> Unit = {},
    onSetTrim: (Int) -> Unit = {},
    onAddZone: (PrivacyZone) -> Unit = {},
    onRemoveZone: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val isCompact = windowSizeClass == DaftWindowSizeClass.COMPACT
    val switches = settings.categories[column]
    val audienceLabels = mapOf(
        "private" to daftString("share.audience.private"),
        "mutual" to daftString("share.col.mutual"),
        "circle" to daftString("kmp.privacy.aud.circle"),
        "public" to daftString("share.audience.public"),
    )
    val needsFile = daftString("kmp.privacy.needsFile")
    val liveOnly = daftString("kmp.privacy.liveOnly")
    val hints = ShareSwitchRules.HINTS.mapValues { daftString(it.value) }
    val catLabels = ShareSwitchRules.ALL.associate { it.first to daftString(it.second) }

    @Composable
    fun CategoryRow(cat: String) {
        if (!ShareSwitchRules.isOffered(cat, column)) return
        val enabled = ShareSwitchRules.isEnabled(cat, switches)
        val support = listOfNotNull(
            if (cat in ShareSwitchRules.LIVE_ONLY) liveOnly else null,
            if (!enabled) needsFile else hints[cat],
        ).joinToString(" · ").ifBlank { null }
        DaftSwitchRow(
            label = catLabels.getValue(cat),
            // Without the ride file a file-only field is not shared, whatever it was set to: show it off.
            checked = switches[cat] && enabled,
            onCheckedChange = { onSwitch(cat, it) },
            supportingText = support,
            enabled = enabled,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .verticalScroll(rememberScrollState())
            .padding(if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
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
        Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            DaftCard {
                Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                    DaftSectionHeader(daftString("share.defaultAudience"))
                    DaftSegmentedControl(
                        options = ShareSwitchRules.AUDIENCES,
                        selected = settings.defaultAudience,
                        onSelect = onDefaultAudience,
                        labelOf = { audienceLabels.getValue(it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Text(daftString("kmp.privacy.columnLead"), style = MaterialTheme.typography.labelLarge, color = colors.ink)
            DaftSegmentedControl(
                options = ShareSwitchRules.COLUMNS,
                selected = column,
                onSelect = onSelectColumn,
                labelOf = { audienceLabels.getValue(it) },
                modifier = Modifier.fillMaxWidth(),
            )

            ShareSwitchRules.GROUPS.forEachIndexed { gi, group ->
                DaftSwitchGroup(title = daftString(group.labelKey)) {
                    if (gi == 0) {
                        DaftSwitchRow(
                            label = daftString("share.catSummary"),
                            checked = true,
                            onCheckedChange = {},
                            supportingText = daftString("kmp.privacy.alwaysOn"),
                            enabled = false,
                        )
                        CategoryRow("file")
                    }
                    group.cats.forEach { (cat, _) -> CategoryRow(cat) }
                    if (column == "public" && group.cats.any { it.first in ShareSwitchRules.CIRCLE_ONLY }) {
                        Text(
                            daftString("kmp.privacy.circleOnlyNote"),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                }
            }

            DaftCard {
                Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                    DaftSectionHeader(daftString("share.trimLabel"))
                    DaftTargetStepper(
                        value = settings.trimM.toDouble(),
                        unit = "m",
                        stepLabel = "${PrivacyMatrixController.TRIM_STEP_M} m",
                        onStep = onStepTrim,
                        onSet = { onSetTrim(it.toInt()) },
                        label = daftString("kmp.privacy.trim"),
                    )
                }
            }

            PrivacyZonesCard(settings.zones, onAddZone, onRemoveZone)
        }
    }
}

@Composable
private fun PrivacyZonesCard(
    zones: List<PrivacyZone>,
    onAddZone: (PrivacyZone) -> Unit,
    onRemoveZone: (Int) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var radius by remember { mutableStateOf("500") }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.privacy.zonesCount", mapOf("n" to zones.size)))
            Text(daftString("share.zonesNote"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            zones.forEachIndexed { idx, z ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${z.lat}, ${z.lon} (${z.radiusM.toInt()} m)", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
                    IconButton(onClick = { onRemoveZone(idx) }) {
                        Icon(DaftIcons.Delete, contentDescription = daftString("kmp.privacy.removeZone"), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
                if (idx < zones.lastIndex) HorizontalDivider(color = colors.line)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = lat, onValueChange = { lat = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Lat") })
                OutlinedTextField(value = lon, onValueChange = { lon = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Lon") })
                OutlinedTextField(value = radius, onValueChange = { radius = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("m") })
            }
            Button(
                onClick = {
                    val la = lat.toDoubleOrNull()
                    val lo = lon.toDoubleOrNull()
                    if (la != null && lo != null) {
                        onAddZone(PrivacyZone(la, lo, radius.toDoubleOrNull() ?: 500.0))
                        lat = ""
                        lon = ""
                    }
                },
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text(daftString("kmp.privacy.addZone"))
            }
        }
    }
}
