package fit.daft.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.maps.MapKeys
import fit.daft.ui.maps.MapStyleId
import fit.daft.ui.maps.MapTone

/**
 * Settings > Appearance > Maps, as in the Capacitor app: Map style (10 styles), Map colours, and
 * the provider's key (or the tile URL for Custom) under the style that needs it.
 */
@Composable
internal fun MapSettingsCard(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val map = state.mapBasemap
    val styleLabel = daftString("settings.mapStyle")
    val toneLabel = daftString("settings.mapTone")
    val styleNames = MapStyleId.entries.associateWith { s ->
        when (s) {
            MapStyleId.STANDARD -> daftString("rmap.standard")
            MapStyleId.VECTOR -> daftString("rmap.vector")
            MapStyleId.TERRAIN -> daftString("rmap.terrain")
            MapStyleId.SATELLITE -> daftString("rmap.satellite")
            MapStyleId.CUSTOM -> daftString("rmap.custom")
            else -> s.label
        }
    }
    val toneNames = MapTone.entries.associateWith { daftString("settings.mapTone.${it.id}") }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.map.section"))
            SettingRow(styleLabel) {
                DaftChipSelect(
                    options = MapStyleId.entries,
                    selected = map.style,
                    onSelect = { onIntent(SettingsIntent.UpdateMapBasemap(map.copy(style = it))) },
                    labelOf = { styleNames.getValue(it) },
                    contentDescription = styleLabel,
                )
            }
            SettingRow(toneLabel) {
                DaftChipSelect(
                    options = MapTone.entries,
                    selected = map.tone,
                    onSelect = { onIntent(SettingsIntent.UpdateMapBasemap(map.copy(tone = it))) },
                    labelOf = { toneNames.getValue(it) },
                    contentDescription = toneLabel,
                )
            }
            if (map.style == MapStyleId.CUSTOM) {
                var url by remember(map.customUrl) { mutableStateOf(map.customUrl) }
                MapField(
                    label = daftString("kmp.map.url"),
                    value = url,
                    placeholder = "https://tile.example.com/{z}/{x}/{y}.png?apikey={key}",
                    onChange = { url = it; onIntent(SettingsIntent.UpdateMapBasemap(map.copy(customUrl = it))) },
                )
            }
            if (map.style.keyed) {
                val stored = MapKeys.keyFor(map.keys, map.style)
                var key by remember(map.style, stored) { mutableStateOf(stored) }
                MapField(
                    label = daftString("kmp.map.key"),
                    value = key,
                    placeholder = daftString("kmp.map.keyHint"),
                    onChange = { key = it; onIntent(SettingsIntent.UpdateMapBasemap(map.copy(keys = MapKeys.withKey(map.keys, map.style, it)))) },
                )
                if (stored.isBlank() && map.style != MapStyleId.CUSTOM) {
                    Text(daftString("kmp.map.needsKey"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
            }
            Text(daftString("kmp.map.offline"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}

@Composable
private fun MapField(label: String, value: String, placeholder: String, onChange: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            singleLine = true,
            placeholder = { Text(placeholder, color = colors.muted) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.ink,
                unfocusedTextColor = colors.ink,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.borderControl,
            ),
        )
    }
}
