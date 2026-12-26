package fit.daft.ui.designsystem.tiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens
import kotlin.math.sqrt

/** A chart in a card, as it was last measured. */
internal class FitChart(var usual: Int = 0, var height: Int = 0, var least: Int = 0)

/** How the content of one card fills the height of its tile. */
internal class CardFit {
    val charts = mutableStateListOf<FitChart>()

    /** What each chart gets on top of its usual height, in pixels. */
    var extra by mutableIntStateOf(0)

    /** A card without charts gets larger text in a higher tile. */
    var grow by mutableFloatStateOf(1f)

    private var plain = 0
    private var tried: Any? = null
    private var most = MAX_GROW

    /** [height] is what the content took in a tile [tile] high; gives its height at the usual size. */
    fun measured(height: Int, tile: Int, width: Int): Int {
        if (charts.isNotEmpty()) {
            grow = 1f
            // From the heights the charts really had: a new [extra] only reaches them in the next frame.
            val natural = height - charts.sumOf { it.height - it.usual }
            extra = (tile - natural) / charts.size
            return natural
        }
        extra = 0
        if (tried != tile to width) {
            tried = tile to width
            most = MAX_GROW
        }
        if (grow == 1f) plain = height
        // Text that wraps grows faster than its size: a step back until it fits.
        else if (height > tile) most = (grow * 0.94f).coerceAtLeast(1f)
        val next = if (plain == 0) 1f else (tile.toFloat() / plain).coerceIn(1f, most)
        // The last bit of a row is no reason for other text. Written once: a value in between would measure the card again, without end.
        grow = if (next < 1.15f) 1f else next
        return plain
    }

    private companion object { const val MAX_GROW = 1.6f }
}

private val LocalCardFit = staticCompositionLocalOf<CardFit?> { null }

/** The least height of a chart in a card. */
private val LEAST_CHART = 100.dp

/** The height of a chart: [base], and in a card on a tile more or less, so that the card fills the tile. */
@Composable
fun Modifier.daftChartHeight(base: Dp): Modifier {
    val fit = LocalCardFit.current ?: return height(base)
    val chart = remember { FitChart() }
    DisposableEffect(fit) {
        fit.charts += chart
        onDispose { fit.charts -= chart }
    }
    return layout { m, c ->
        chart.usual = base.roundToPx()
        chart.least = minOf(chart.usual, LEAST_CHART.roundToPx())
        chart.height = (chart.usual + fit.extra).coerceAtLeast(chart.least)
        val p = m.measure(c.copy(minHeight = chart.height, maxHeight = chart.height))
        layout(p.width, chart.height) { p.place(0, 0) }
    }
}

/**
 * A card that fills the tile it stands on: its charts take the height that is left, and its text is
 * larger in a wide tile. [onHeight] gets the height it needs at its usual size and at its lowest.
 */
@Composable
fun TileCard(modifier: Modifier = Modifier, onHeight: ((usual: Dp, least: Dp) -> Unit)? = null, content: @Composable () -> Unit) {
    val fit = remember { CardFit() }
    BoxWithConstraints(modifier.clip(RoundedCornerShape(DaftThemeTokens.radii.card)).background(DaftThemeTokens.colors.surface)) {
        val wide = sqrt(maxWidth / 420.dp).coerceIn(1f, 1.35f)
        CompositionLocalProvider(LocalDensity provides largerText(wide * fit.grow), LocalCardFit provides fit) {
            Layout(content, Modifier.fillMaxSize()) { measurables, c ->
                val p = measurables.map { it.measure(Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)) }
                val usual = fit.measured(p.maxOfOrNull { it.height } ?: 0, c.maxHeight, c.maxWidth)
                if (usual > 0) onHeight?.invoke(usual.toDp(), (usual - fit.charts.sumOf { it.usual - it.least }).toDp())
                layout(c.maxWidth, c.maxHeight) { p.forEach { it.place(0, 0) } }
            }
        }
    }
}

/**
 * Text that grows with its tile: as it is on a tile of [width] by [height], larger on a larger one.
 * Only the text; margins and corners stay.
 */
@Composable
fun TileText(width: Dp, height: Dp, modifier: Modifier = Modifier, max: Float = 3f, content: @Composable (scale: Float) -> Unit) {
    BoxWithConstraints(modifier) {
        val device = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val scale = minOf(maxWidth / (width * device), maxHeight / (height * device)).coerceIn(1f, max)
        CompositionLocalProvider(LocalDensity provides largerText(scale)) { content(scale) }
    }
}

@Composable
private fun largerText(by: Float): Density {
    val now = LocalDensity.current
    return if (by == 1f) now else remember(now, by) { Density(now.density, now.fontScale * by) }
}
