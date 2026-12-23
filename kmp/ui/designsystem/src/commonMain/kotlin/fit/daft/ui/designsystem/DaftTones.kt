package fit.daft.ui.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

/** A filled surface and a text colour that reads on it. */
@Immutable
data class DaftTone(val container: Color, val content: Color)

/** WCAG contrast between two opaque colours, 1 to 21. */
fun contrastBetween(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
}

/** [color], moved toward black or white just far enough to read at [ratio] on every one of [on]. */
fun readableOn(color: Color, on: List<Color>, ratio: Float = TEXT_CONTRAST): Color {
    fun reads(c: Color) = on.all { contrastBetween(c, it) >= ratio }
    if (reads(color)) return color
    val target = if (on.minOf { it.luminance() } > 0.18f) Color.Black else Color.White
    for (i in 1..20) lerp(color, target, i / 20f).let { if (reads(it)) return it }
    return target
}

fun readableOn(color: Color, on: Color): Color = readableOn(color, listOf(on))

/**
 * The tile fill made from a signal colour (heart rate, cadence, a warning) in this theme: a deep tone
 * in the dark, a pale one in the light, with its own text colour.
 */
fun DaftColorTokens.tone(base: Color): DaftTone {
    val (h, s) = hueAndSaturation(base)
    // Deep reds and purples glow at a strength where blue, green and amber still look dull.
    val strength = if (isDark && h !in 25f..215f) 0.6f else 0.85f
    val container = Color.hsl(h, s * strength, if (isDark) 0.20f else 0.87f)
    val content = Color.hsl(h, min(1f, s), if (isDark) 0.90f else 0.15f)
    return DaftTone(container, readableOn(content, container))
}

/** Black or white text on a solid signal colour, whichever reads better. */
fun onSolid(fill: Color): Color =
    if (contrastBetween(fill, Color.Black) >= contrastBetween(fill, Color.White)) Color(0xFF14130A) else Color.White

/**
 * Cards are told apart from the page by their fill, not by an outline, so the steps between page,
 * card and control must be visible and text must read on the strongest of them.
 */
internal fun DaftColorTokens.forTonalSurfaces(outdoor: Boolean): DaftColorTokens {
    val page: Color
    val card: Color
    val control: Color
    when {
        outdoor -> {
            page = Color.White
            card = lerp(Color.White, accent, 0.08f)
            control = lerp(Color.White, accent, 0.15f)
        }
        !isDark -> {
            page = if (contrastBetween(bg, surface) < 1.1f) lerp(bg, ink, 0.03f) else bg
            card = surface
            // Buttons sit on the page as well as on cards, so they must stand out from both.
            control = (0..15).map { lerp(surface2, lerp(ink, accent, 0.6f), it * 0.02f) }.first { contrastBetween(it, page) >= 1.15f && contrastBetween(it, surface) >= 1.15f || it.luminance() < 0.6f }
        }
        else -> {
            page = bg
            card = surface
            control = if (contrastBetween(surface2, surface) < 1.15f) lerp(surface2, ink, 0.05f) else surface2
        }
    }
    val next = copy(bg = page, recessed = page, surface = card, surface2 = control)
    fun reads(c: Color) = readableOn(c, listOf(page, card, control))
    return next.copy(
        muted = readableOn(muted, listOf(page, card, control, next.surface3)),
        accent = reads(accent),
        link = reads(link),
        good = reads(good),
        warn = reads(warn),
        danger = reads(danger),
        hr = reads(hr),
        cadence = reads(cadence),
        wbal = reads(wbal),
    ).let {
        it.copy(
            onAccent = readableOn(onAccent, it.accent),
            onAccentFill = readableOn(onAccentFill, accentFill),
            onWarn = readableOn(onWarn, it.warn),
            onDanger = onSolid(dangerFill),
        )
    }
}

private fun hueAndSaturation(c: Color): Pair<Float, Float> {
    val hi = max(c.red, max(c.green, c.blue))
    val lo = min(c.red, min(c.green, c.blue))
    val d = hi - lo
    if (d < 0.0001f) return 0f to 0f
    val l = (hi + lo) / 2f
    val s = d / (1f - kotlin.math.abs(2f * l - 1f))
    val h = when (hi) {
        c.red -> 60f * (((c.green - c.blue) / d) % 6f)
        c.green -> 60f * ((c.blue - c.red) / d + 2f)
        else -> 60f * ((c.red - c.green) / d + 4f)
    }
    return (if (h < 0) h + 360f else h) to s.coerceIn(0f, 1f)
}

private const val TEXT_CONTRAST = 4.5f
