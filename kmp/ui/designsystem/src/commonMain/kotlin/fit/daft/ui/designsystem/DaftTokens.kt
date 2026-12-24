package fit.daft.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Theme mode matching `packages/ui/css/tokens.css`. */
enum class DaftThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
    OUTDOOR,
}

/** Flat-shade semantic color roles ported from `packages/ui/css/tokens.css` & `tokens-sport.css`. */
@Immutable
data class DaftColorTokens(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val recessed: Color,
    val line: Color,
    val borderControl: Color,
    val ink: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
    val accentFill: Color,
    val onAccentFill: Color,
    val link: Color,
    val band: Color,
    val good: Color,
    val goodFill: Color,
    val warn: Color,
    val onWarn: Color,
    val warnFill: Color,
    val danger: Color,
    val onDanger: Color,
    val dangerFill: Color,
    val overlay: Color,
    val hr: Color,
    val cadence: Color,
    val wbal: Color,
    val chartHr: Color,
    val chartCadence: Color,
    val chartWbal: Color,
    val brandStrava: Color = Color(0xFFC83A00),
    val brandIntervals: Color = Color(0xFF3A7BD5),
    val brandGarmin: Color = Color(0xFF4A4A4A),
    val onBrand: Color = Color(0xFFFFFFFF),
) {
    /** Keyboard focus ring colour (see `Modifier.daftFocusRing`). */
    val focusRing: Color get() = link

    /** One step above [surface2]: round controls and tracks that sit on a card. */
    val surface3: Color get() = androidx.compose.ui.graphics.lerp(surface2, ink, 0.1f)
}

/** 7-power-zone palette (Z1 Recovery .. Z7 Anaerobic) with separate text and chart-fill tokens. */
@Immutable
data class DaftZonePalette(
    val zone1: Color,
    val zone2: Color,
    val zone3: Color,
    val zone4: Color,
    val zone5: Color,
    val zone6: Color,
    val zone7: Color,
    val chartZone1: Color,
    val chartZone2: Color,
    val chartZone3: Color,
    val chartZone4: Color,
    val chartZone5: Color,
    val chartZone6: Color,
    val chartZone7: Color,
    val onZone: Color,
) {
    /** Returns text-contrast color for power zone [zone] (clamped to 1..7). */
    fun textColor(zone: Int): Color = when (zone.coerceIn(1, 7)) {
        1 -> zone1
        2 -> zone2
        3 -> zone3
        4 -> zone4
        5 -> zone5
        6 -> zone6
        else -> zone7
    }

    /** Returns chart-fill color for power zone [zone] (clamped to 1..7). */
    fun fillColor(zone: Int): Color = when (zone.coerceIn(1, 7)) {
        1 -> chartZone1
        2 -> chartZone2
        3 -> chartZone3
        4 -> chartZone4
        5 -> chartZone5
        6 -> chartZone6
        else -> chartZone7
    }

    fun allFillColors(): List<Color> = listOf(
        chartZone1, chartZone2, chartZone3, chartZone4, chartZone5, chartZone6, chartZone7,
    )
}

@Immutable
data class DaftSpacingTokens(
    val half: Dp = 2.dp,
    val s1: Dp = 4.dp,
    val s2: Dp = 8.dp,
    val s3: Dp = 12.dp,
    val s4: Dp = 16.dp,
    val s5: Dp = 24.dp,
    val s6: Dp = 32.dp,
    val s7: Dp = 48.dp,
)

@Immutable
data class DaftRadiiTokens(
    /** Parts inside a card, and the inner corners of a grouped list. */
    val small: Dp = 8.dp,
    /** Dense tiles: metrics, charts, calendar days. */
    val medium: Dp = 12.dp,
    /** Cards. */
    val card: Dp = 16.dp,
    /** Dialogs and the Ride power tile. */
    val large: Dp = 28.dp,
    /** Filter chips and small badges. */
    val pill: Dp = 8.dp,
    /** Buttons: fully round at every height used. */
    val button: Dp = 28.dp,
)

@Immutable
data class DaftSizeTokens(
    val tap: Dp = 48.dp,
    val icon: Dp = 24.dp,
    val line: Dp = 1.dp,
    val focus: Dp = 2.dp,
    val stripe: Dp = 3.dp,
    val contentMax: Dp = 1280.dp,
    /** Max width of a single-column form or button stack on wide screens. */
    val formMax: Dp = 720.dp,
)

object DaftDefaultPalettes {
    val Dark = DaftColorTokens(
        isDark = true,
        bg = Color(0xFF0C1114),
        surface = Color(0xFF1B2429),
        surface2 = Color(0xFF26323A),
        recessed = Color(0xFF0C1114),
        line = Color(0xFF3A4A54),
        borderControl = Color(0xFF7F919C),
        ink = Color(0xFFF1F5F7),
        muted = Color(0xFFAEBBC3),
        accent = Color(0xFF6FD0F7),
        onAccent = Color(0xFF00344A),
        accentFill = Color(0xFF6FD0F7),
        onAccentFill = Color(0xFF00344A),
        link = Color(0xFF6FD0F7),
        band = Color(0x296FD0F7),
        good = Color(0xFF4FE0B5),
        goodFill = Color(0xFF4FE0B5),
        warn = Color(0xFFFFB454),
        onWarn = Color(0xFF2B1900),
        warnFill = Color(0xFFFFB454),
        danger = Color(0xFFFF8080),
        onDanger = Color(0xFF3A0508),
        dangerFill = Color(0xFFFF6B6B),
        overlay = Color(0xBD040405),
        hr = Color(0xFFFF8398),
        cadence = Color(0xFFCDB5FF),
        wbal = Color(0xFF39D0E8),
        chartHr = Color(0xFFFF8398),
        chartCadence = Color(0xFFCDB5FF),
        chartWbal = Color(0xFF39D0E8),
    )

    val Light = DaftColorTokens(
        isDark = false,
        bg = Color(0xFFF4F5F6),
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFECEEF0),
        recessed = Color(0xFFF4F5F6),
        line = Color(0xFFC9CDD2),
        borderControl = Color(0xFF6E737A),
        ink = Color(0xFF111213),
        muted = Color(0xFF5A5F66),
        accent = Color(0xFF0A6F97),
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFF1597C9),
        onAccentFill = Color(0xFF000000),
        link = Color(0xFF0A6F97),
        band = Color(0x1F1597C9),
        good = Color(0xFF0D7557),
        goodFill = Color(0xFF1C9F78),
        warn = Color(0xFF9E5304),
        onWarn = Color(0xFFFFFFFF),
        warnFill = Color(0xFFDE7A12),
        danger = Color(0xFFB42015),
        onDanger = Color(0xFFFFFFFF),
        dangerFill = Color(0xFFD3382B),
        overlay = Color(0x99101112),
        hr = Color(0xFFC81E42),
        cadence = Color(0xFF6C3FD6),
        wbal = Color(0xFF0B7D92),
        chartHr = Color(0xFFE3264E),
        chartCadence = Color(0xFF8B4DF5),
        chartWbal = Color(0xFF0A9DB5),
    )

    val Outdoor = DaftColorTokens(
        isDark = false,
        bg = Color(0xFFFFFFFF),
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFF4F5F6),
        recessed = Color(0xFFFFFFFF),
        line = Color(0xFF8A8F96),
        borderControl = Color(0xFF4A4F55),
        ink = Color(0xFF000000),
        muted = Color(0xFF3D4146),
        accent = Color(0xFF085D80),
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFF085D80),
        onAccentFill = Color(0xFFFFFFFF),
        link = Color(0xFF085D80),
        band = Color(0x240C87B8),
        good = Color(0xFF0A604A),
        goodFill = Color(0xFF128F69),
        warn = Color(0xFF7E4303),
        onWarn = Color(0xFFFFFFFF),
        warnFill = Color(0xFFD67509),
        danger = Color(0xFFA01C12),
        onDanger = Color(0xFFFFFFFF),
        dangerFill = Color(0xFFC92C20),
        overlay = Color(0x99000000),
        hr = Color(0xFFC81E42),
        cadence = Color(0xFF6C3FD6),
        wbal = Color(0xFF0B7D92),
        chartHr = Color(0xFFE3264E),
        chartCadence = Color(0xFF8B4DF5),
        chartWbal = Color(0xFF0A9DB5),
    )

    val DarkZones = DaftZonePalette(
        zone1 = Color(0xFF939496),
        zone2 = Color(0xFF6285FE),
        zone3 = Color(0xFF2ED8E8),
        zone4 = Color(0xFF9FDF9F),
        zone5 = Color(0xFFFDF382),
        zone6 = Color(0xFFF9910A),
        zone7 = Color(0xFFF8524B),
        chartZone1 = Color(0xFF939496),
        chartZone2 = Color(0xFF6285FE),
        chartZone3 = Color(0xFF2ED8E8),
        chartZone4 = Color(0xFF9FDF9F),
        chartZone5 = Color(0xFFFDF382),
        chartZone6 = Color(0xFFF9910A),
        chartZone7 = Color(0xFFF8524B),
        onZone = Color(0xFF0B1220),
    )

    val LightZones = DaftZonePalette(
        zone1 = Color(0xFF2D3139),
        zone2 = Color(0xFF0239AC),
        zone3 = Color(0xFF0473A3),
        zone4 = Color(0xFF115536),
        zone5 = Color(0xFF886717),
        zone6 = Color(0xFF603506),
        zone7 = Color(0xFFC8286D),
        chartZone1 = Color(0xFF7B818C),
        chartZone2 = Color(0xFF4371EF),
        chartZone3 = Color(0xFF0097D3),
        chartZone4 = Color(0xFF1E8758),
        chartZone5 = Color(0xFFBA8400),
        chartZone6 = Color(0xFFB06419),
        chartZone7 = Color(0xFFFB205D),
        onZone = Color(0xFFFFFFFF),
    )
}

val LocalDaftColors = staticCompositionLocalOf { DaftDefaultPalettes.Dark }
val LocalDaftZones = staticCompositionLocalOf { DaftDefaultPalettes.DarkZones }
val LocalDaftSpacing = staticCompositionLocalOf { DaftSpacingTokens() }
val LocalDaftRadii = staticCompositionLocalOf { DaftRadiiTokens() }
val LocalDaftSizes = staticCompositionLocalOf { DaftSizeTokens() }
val LocalDaftDisplayFont = staticCompositionLocalOf<FontFamily> { FontFamily.Default }
val LocalDaftBodyFont = staticCompositionLocalOf<FontFamily> { FontFamily.Default }
val LocalDaftMonoFont = staticCompositionLocalOf<FontFamily> { FontFamily.Monospace }

/** Convenience accessor matching MaterialTheme ergonomics. */
object DaftThemeTokens {
    val colors: DaftColorTokens
        @Composable @ReadOnlyComposable get() = LocalDaftColors.current

    val zones: DaftZonePalette
        @Composable @ReadOnlyComposable get() = LocalDaftZones.current

    val spacing: DaftSpacingTokens
        @Composable @ReadOnlyComposable get() = LocalDaftSpacing.current

    val radii: DaftRadiiTokens
        @Composable @ReadOnlyComposable get() = LocalDaftRadii.current

    val sizes: DaftSizeTokens
        @Composable @ReadOnlyComposable get() = LocalDaftSizes.current

    val displayFont: FontFamily
        @Composable @ReadOnlyComposable get() = LocalDaftDisplayFont.current

    /** Labels, units and small text. */
    val labelFont: FontFamily
        @Composable @ReadOnlyComposable get() = LocalDaftBodyFont.current

    /** Keys, codes and logs only. */
    val monoFont: FontFamily
        @Composable @ReadOnlyComposable get() = LocalDaftMonoFont.current
}
