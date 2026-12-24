package fit.daft.ui.charts

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * Shared scrubber/cursor state locked across multiple charts (e.g., `RideAnalysisChart`,
 * `ElevationProfile`, `RouteMap`, or paired `PmcAndHealthCharts`).
 */
@Stable
class ChartCursorState {
    var activeFraction: Float? by mutableStateOf(null)
        private set

    var activeIndex: Int? by mutableStateOf(null)
        private set

    /** Whether the values at the cursor are shown: from a touch of the chart until one elsewhere. */
    var readOut: Boolean by mutableStateOf(true)
        private set

    fun hideReadOut() { readOut = false }

    fun setFromFraction(fraction: Float, sampleCount: Int) {
        readOut = true
        val clamped = fraction.coerceIn(0f, 1f)
        activeFraction = clamped
        activeIndex = if (sampleCount <= 0) {
            null
        } else if (sampleCount == 1) {
            0
        } else {
            (clamped * (sampleCount - 1)).roundToInt().coerceIn(0, sampleCount - 1)
        }
    }

    fun setFromIndex(index: Int, sampleCount: Int) {
        if (sampleCount <= 0) {
            clear()
            return
        }
        val clamped = index.coerceIn(0, sampleCount - 1)
        readOut = true
        activeIndex = clamped
        activeFraction = if (sampleCount == 1) 0f else clamped.toFloat() / (sampleCount - 1).toFloat()
    }

    fun clear() {
        activeFraction = null
        activeIndex = null
    }
}

@Composable
fun rememberChartCursorState(): ChartCursorState = remember { ChartCursorState() }

/** Any touch in here puts the read-out away; one on the chart brings it back. */
fun Modifier.hidesReadOut(cursor: ChartCursorState): Modifier = pointerInput(cursor) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        cursor.hideReadOut()
    }
}

/**
 * Pinch-zoom and horizontal pan state with strict clamping to `[0f, 1f - 1f/zoom]`.
 */
@Stable
class ChartViewportState(
    val minZoom: Float = 1f,
    val maxZoom: Float = 64f,
) {
    var zoom: Float by mutableFloatStateOf(1f)
        private set

    /** Normalized start of the visible window in `[0f, 1f - visibleSpan]`. */
    var panOffset: Float by mutableFloatStateOf(0f)
        private set

    val visibleSpan: Float get() = (1f / zoom).coerceIn(1f / maxZoom, 1f)

    fun zoomAt(factor: Float, focusFractionInView: Float = 0.5f) {
        if (!factor.isFinite() || factor <= 0f) return
        val focus = focusFractionInView.coerceIn(0f, 1f)
        val anchorData = panOffset + focus * visibleSpan
        val nextZoom = (zoom * factor).coerceIn(minZoom, maxZoom)
        val nextSpan = 1f / nextZoom
        zoom = nextZoom
        panOffset = (anchorData - focus * nextSpan).coerceIn(0f, (1f - nextSpan).coerceAtLeast(0f))
    }

    fun panBy(deltaDataFraction: Float) {
        if (!deltaDataFraction.isFinite()) return
        val maxPan = (1f - visibleSpan).coerceAtLeast(0f)
        panOffset = (panOffset + deltaDataFraction).coerceIn(0f, maxPan)
    }

    fun reset() {
        zoom = minZoom.coerceAtLeast(1f)
        panOffset = 0f
    }

    /**
     * Zooms and pans the viewport to frame `[startIndex, endIndex)` inside `[0, sampleCount)`.
     * Indices are safely clamped and zoom stays within `[minZoom, maxZoom]`.
     */
    fun focusRange(startIndex: Int, endIndex: Int, sampleCount: Int) {
        if (sampleCount <= 1) {
            reset()
            return
        }
        val s = startIndex.coerceIn(0, sampleCount - 1)
        val e = endIndex.coerceIn(s + 1, sampleCount)
        if (s == 0 && e >= sampleCount) {
            reset()
            return
        }
        val lastIdx = (sampleCount - 1).toFloat()
        val startFrac = s.toFloat() / lastIdx
        val endFrac = (e - 1).toFloat() / lastIdx
        val span = (endFrac - startFrac).coerceAtLeast(1f / maxZoom)
        val targetZoom = (1f / span).coerceIn(minZoom, maxZoom)
        val targetSpan = 1f / targetZoom
        zoom = targetZoom
        panOffset = startFrac.coerceIn(0f, (1f - targetSpan).coerceAtLeast(0f))
    }

    /** Zooms to show the data fractions [start, end] (a dragged selection, or an x range on a non-uniform axis). */
    fun focusFractions(start: Float, end: Float) {
        val s = start.coerceIn(0f, 1f); val e = end.coerceIn(0f, 1f)
        if (e - s >= 0.999f) { reset(); return }
        val targetZoom = (1f / (e - s).coerceAtLeast(1f / maxZoom)).coerceIn(minZoom, maxZoom)
        zoom = targetZoom
        panOffset = s.coerceIn(0f, (1f - 1f / targetZoom).coerceAtLeast(0f))
    }

    /** Returns half-open sample index range `[start, end)` visible inside this viewport. */
    fun visibleRange(sampleCount: Int): IntRange {
        if (sampleCount <= 0) return 0 until 0
        if (sampleCount == 1 || zoom <= 1.0001f) return 0 until sampleCount
        val start = (panOffset * (sampleCount - 1)).toInt().coerceIn(0, sampleCount - 1)
        val end = (((panOffset + visibleSpan) * (sampleCount - 1)).toInt() + 1).coerceIn(start + 1, sampleCount)
        return start until end
    }

    /** Converts a fraction `[0, 1]` inside the current viewport to a global data fraction `[0, 1]`. */
    fun viewFractionToDataFraction(viewFraction: Float): Float =
        (panOffset + viewFraction.coerceIn(0f, 1f) * visibleSpan).coerceIn(0f, 1f)

    /** Converts a global data fraction `[0, 1]` to a viewport fraction (may lie outside `[0, 1]`). */
    fun dataFractionToViewFraction(dataFraction: Float): Float =
        (dataFraction - panOffset) / visibleSpan
}

@Composable
fun rememberChartViewportState(
    minZoom: Float = 1f,
    maxZoom: Float = 64f,
): ChartViewportState = remember(minZoom, maxZoom) { ChartViewportState(minZoom, maxZoom) }
