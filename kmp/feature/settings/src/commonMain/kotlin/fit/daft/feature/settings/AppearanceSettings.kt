package fit.daft.feature.settings

import fit.daft.ui.designsystem.DaftSwitchRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch

/** The palette, and for Material You the colour everything is made from: a preset, any hue, or one out of a picture. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteSettings(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit, onColourFromPicture: (suspend () -> Long?)?, wallpaperColour: Long?) {
    val scope = rememberCoroutineScope()
    SettingRow(daftString("settings.palette")) {
        DaftChipSelect(DaftPalette.entries, state.palette, { onIntent(SettingsIntent.SelectPalette(it)) }, { it.label }, daftString("settings.palette"))
    }
    if (state.palette != DaftPalette.MATERIAL) return
    val setSeed: (Long) -> Unit = { onIntent(SettingsIntent.SelectSeedColor(it)) }
    if (wallpaperColour != null) {
        val follows = state.seedColorArgb == SettingsController.SEED_FROM_WALLPAPER
        DaftSwitchRow(
            label = daftString("kmp.settings.wallpaperColour"),
            supportingText = daftString("kmp.settings.wallpaperColourHint"),
            checked = follows,
            onCheckedChange = { setSeed(if (it) SettingsController.SEED_FROM_WALLPAPER else wallpaperColour) },
        )
        if (follows) return
    }
    Text(daftString("dv.seed"), style = MaterialTheme.typography.labelLarge, color = DaftThemeTokens.colors.ink)
    FlowRow(Modifier.selectableGroup()) {
        SettingsController.SEED_COLOR_PRESETS.forEach { (key, argb) -> Swatch(daftString(key), argb, state.seedColorArgb == argb) { setSeed(argb) } }
    }
    val hueLabel = daftString("dv.pickSeed")
    var hue by remember(state.seedColorArgb) { mutableStateOf(hueOf(state.seedColorArgb)) }
    val shown = Color.hsv(hue, SEED_SATURATION, SEED_VALUE)
    Slider(
        value = hue,
        onValueChange = { hue = it },
        onValueChangeFinished = { setSeed(shown.toArgb().toLong() and 0xFFFFFFFFL) },
        valueRange = 0f..359f,
        colors = SliderDefaults.colors(thumbColor = shown, activeTrackColor = shown),
        modifier = Modifier.semantics { contentDescription = hueLabel },
    )
    if (onColourFromPicture != null) {
        SecondaryAction(daftString("kmp.settings.colourFromPicture")) { scope.launch { onColourFromPicture()?.let(setSeed) } }
    }
}

@Composable
private fun Swatch(label: String, argb: Long, selected: Boolean, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Box(
        Modifier.size(48.dp).daftFocusRing(CircleShape).clip(CircleShape).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(30.dp).clip(CircleShape).background(Color(argb)).border(if (selected) 2.dp else 1.dp, if (selected) colors.ink else colors.borderControl, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (selected) Icon(DaftIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp)) }
    }
}

private const val SEED_SATURATION = 0.8f
private const val SEED_VALUE = 0.6f

/** The hue of a colour, 0 to 359. */
internal fun hueOf(argb: Long): Float {
    val c = Color(argb)
    val max = maxOf(c.red, c.green, c.blue)
    val d = max - minOf(c.red, c.green, c.blue)
    if (d == 0f) return 0f
    val h = when (max) {
        c.red -> ((c.green - c.blue) / d).mod(6f)
        c.green -> (c.blue - c.red) / d + 2f
        else -> (c.red - c.green) / d + 4f
    }
    return (h * 60f).coerceIn(0f, 359f)
}
