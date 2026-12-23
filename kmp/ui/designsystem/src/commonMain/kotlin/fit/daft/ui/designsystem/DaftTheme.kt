package fit.daft.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.materialkolor.PaletteStyle
import com.materialkolor.rememberDynamicColorScheme
import fit.daft.ui.designsystem.generated.resources.Res
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_500
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_600
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_700
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_800
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_400
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_500
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_600
import fit.daft.ui.designsystem.generated.resources.lexend_deca_variable
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import org.jetbrains.compose.resources.Font

/** The Material roles of a palette's colours. */
private fun colorSchemeOf(t: DaftColorTokens): ColorScheme = (if (t.isDark) darkColorScheme() else lightColorScheme()).copy(
    primary = t.accent,
    onPrimary = t.onAccent,
    background = t.bg,
    onBackground = t.ink,
    surface = t.surface,
    onSurface = t.ink,
    inverseSurface = t.ink,
    inverseOnSurface = t.bg,
    surfaceVariant = t.surface2,
    onSurfaceVariant = t.muted,
    outline = t.borderControl,
    outlineVariant = t.line,
    error = t.danger,
    onError = t.onDanger,
    tertiary = t.warn,
    onTertiary = t.onWarn,
)

/** Default Material You seed hex from `src/theme-material.js`. */
val DaftDefaultMaterialSeed: Color = Color(0xFF006874)

@Composable
fun rememberBarlowCondensed(): FontFamily {
    val w500 = Font(Res.font.barlow_condensed_500, FontWeight.Medium)
    val w600 = Font(Res.font.barlow_condensed_600, FontWeight.SemiBold)
    val w700 = Font(Res.font.barlow_condensed_700, FontWeight.Bold)
    val w800 = Font(Res.font.barlow_condensed_800, FontWeight.ExtraBold)
    return remember(w500, w600, w700, w800) { FontFamily(w500, w600, w700, w800) }
}

@Composable
fun rememberJetBrainsMono(): FontFamily {
    val w400 = Font(Res.font.jetbrains_mono_400, FontWeight.Normal)
    val w500 = Font(Res.font.jetbrains_mono_500, FontWeight.Medium)
    val w600 = Font(Res.font.jetbrains_mono_600, FontWeight.SemiBold)
    return remember(w400, w500, w600) { FontFamily(w400, w500, w600) }
}

@Composable
fun rememberLexendDeca(): FontFamily {
    val w400 = Font(Res.font.lexend_deca_variable, FontWeight.Normal)
    val w500 = Font(Res.font.lexend_deca_variable, FontWeight.Medium)
    val w600 = Font(Res.font.lexend_deca_variable, FontWeight.SemiBold)
    val w700 = Font(Res.font.lexend_deca_variable, FontWeight.Bold)
    return remember(w400, w500, w600, w700) { FontFamily(w400, w500, w600, w700) }
}

/**
 * Maps a MaterialKolor dynamic [ColorScheme] onto DAFT.fit flat-shade tokens
 * mirroring `src/theme-material.js`.
 */
fun materialSchemeToDaftTokens(scheme: ColorScheme, isDark: Boolean): DaftColorTokens {
    val base = if (isDark) DaftDefaultPalettes.Dark else DaftDefaultPalettes.Light
    return base.copy(
        isDark = isDark,
        bg = scheme.background,
        surface = scheme.surfaceContainerLow,
        surface2 = scheme.surfaceContainer,
        recessed = scheme.background,
        line = scheme.outlineVariant,
        borderControl = scheme.outline,
        ink = scheme.onBackground,
        muted = scheme.onSurfaceVariant,
        accent = scheme.primary,
        onAccent = scheme.onPrimary,
        accentFill = scheme.primary,
        onAccentFill = scheme.onPrimary,
        link = scheme.primary,
        band = scheme.primary.copy(alpha = if (isDark) 0.16f else 0.12f),
    )
}

/**
 * Builds tabular-numeral display and mono text styles used for live telemetry.
 */
object DaftNumericStyles {
    fun hero(displayFont: FontFamily): TextStyle = TextStyle(
        fontFamily = displayFont,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 56.sp,
        lineHeight = 58.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    )

    fun tile(displayFont: FontFamily): TextStyle = TextStyle(
        fontFamily = displayFont,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.3).sp,
        fontFeatureSettings = "tnum",
    )

    fun monoValue(monoFont: FontFamily): TextStyle = TextStyle(
        fontFamily = monoFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    )

    fun microLabel(monoFont: FontFamily): TextStyle = TextStyle(
        fontFamily = monoFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.88.sp,
        fontFeatureSettings = "tnum",
    )
}

/**
 * Primary DAFT.fit theme supporting Dark, Light, System, Outdoor, and optional
 * Material You dynamic seed palettes via MaterialKolor 5.0.1.
 */
@Composable
fun DaftTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    DaftTheme(
        mode = if (darkTheme) DaftThemeMode.DARK else DaftThemeMode.LIGHT,
        seedColor = null,
        locale = LocalDaftLocale.current,
        content = content,
    )
}

@Composable
fun DaftTheme(
    mode: DaftThemeMode = DaftThemeMode.DARK,
    /** Colours made from this one, in place of the [palette]'s. */
    seedColor: Color? = null,
    locale: DaftLocale = DaftLocale.EN,
    palette: DaftPalette = DaftPalette.DEFAULT,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isOutdoor = mode == DaftThemeMode.OUTDOOR
    val isDark = when (mode) {
        DaftThemeMode.DARK -> true
        DaftThemeMode.LIGHT, DaftThemeMode.OUTDOOR -> false
        DaftThemeMode.SYSTEM -> systemDark
    }

    val dynamicScheme = if (seedColor != null && !isOutdoor) {
        rememberDynamicColorScheme(
            seedColor = seedColor,
            isDark = isDark,
            style = PaletteStyle.TonalSpot,
        )
    } else {
        null
    }

    val daftTokens = remember(dynamicScheme, isDark, isOutdoor, palette) {
        dynamicScheme?.let { materialSchemeToDaftTokens(it, isDark) } ?: palette.tokens(isDark, isOutdoor)
    }
    val colorScheme = remember(dynamicScheme, daftTokens) { dynamicScheme ?: colorSchemeOf(daftTokens) }

    val zonePalette = if (isDark) DaftDefaultPalettes.DarkZones else DaftDefaultPalettes.LightZones

    val displayFont = rememberBarlowCondensed()
    val bodyFont = rememberLexendDeca()
    val monoFont = rememberJetBrainsMono()

    val typography = remember(displayFont, bodyFont, monoFont) {
        Typography(
            displayLarge = TextStyle(
                fontFamily = displayFont,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 48.sp,
                lineHeight = 52.sp,
                letterSpacing = (-0.48).sp,
                fontFeatureSettings = "tnum",
            ),
            displayMedium = TextStyle(
                fontFamily = displayFont,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 40.sp,
                lineHeight = 44.sp,
                letterSpacing = (-0.4).sp,
                fontFeatureSettings = "tnum",
            ),
            headlineLarge = TextStyle(
                fontFamily = displayFont,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                letterSpacing = (-0.32).sp,
                fontFeatureSettings = "tnum",
            ),
            headlineMedium = TextStyle(
                fontFamily = displayFont,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                lineHeight = 28.sp,
                fontFeatureSettings = "tnum",
            ),
            titleLarge = TextStyle(
                fontFamily = bodyFont,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
            ),
            titleMedium = TextStyle(
                fontFamily = bodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                lineHeight = 22.sp,
            ),
            bodyLarge = TextStyle(
                fontFamily = bodyFont,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            ),
            bodyMedium = TextStyle(
                fontFamily = bodyFont,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
            bodySmall = TextStyle(
                fontFamily = bodyFont,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            ),
            labelLarge = TextStyle(
                fontFamily = monoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.6.sp,
                fontFeatureSettings = "tnum",
            ),
            labelMedium = TextStyle(
                fontFamily = monoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.4.sp,
                fontFeatureSettings = "tnum",
            ),
            labelSmall = TextStyle(
                fontFamily = monoFont,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                letterSpacing = 0.88.sp,
                fontFeatureSettings = "tnum",
            ),
        )
    }

    CompositionLocalProvider(
        LocalDaftColors provides daftTokens,
        LocalDaftZones provides zonePalette,
        LocalDaftSpacing provides DaftSpacingTokens(),
        LocalDaftRadii provides DaftRadiiTokens(),
        LocalDaftSizes provides DaftSizeTokens(),
        LocalDaftDisplayFont provides displayFont,
        LocalDaftMonoFont provides monoFont,
        LocalDaftLocale provides locale,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}

/** Shared status row displayed by Slice 0 Android & Desktop smoke shells. */
data class SmokeCheckItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

@Composable
fun SmokeCheckScreen(
    platformLabel: String,
    items: List<SmokeCheckItem>,
    modifier: Modifier = Modifier,
) {
    val allPassed = items.isNotEmpty() && items.all { it.passed }
    val colors = DaftThemeTokens.colors
    val statusColor = if (allPassed) colors.good else colors.danger
    val mono = rememberJetBrainsMono()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = colors.bg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "DAFT.FIT KMP",
                style = MaterialTheme.typography.displayLarge,
                color = colors.ink,
            )
            Text(
                text = "SLICE 0 SMOKE CHECK // ${platformLabel.uppercase()}",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface, RoundedCornerShape(DaftThemeTokens.radii.medium))
                    .border(1.dp, statusColor, RoundedCornerShape(DaftThemeTokens.radii.medium))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (allPassed) "ALL CHECKS PASSED" else if (items.isEmpty()) "RUNNING..." else "CHECK FAILED",
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )
                Text(
                    text = "${items.count { it.passed }}/${items.size}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = mono),
                    color = colors.ink,
                )
            }
            items.forEach { item ->
                val accent = if (item.passed) colors.good else colors.danger
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface, RoundedCornerShape(DaftThemeTokens.radii.medium))
                        .border(1.dp, colors.line, RoundedCornerShape(DaftThemeTokens.radii.medium))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink,
                        )
                        Text(
                            text = if (item.passed) "PASS" else "FAIL",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                        )
                    }
                    Text(
                        text = item.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.muted,
                    )
                }
            }
        }
    }
}
