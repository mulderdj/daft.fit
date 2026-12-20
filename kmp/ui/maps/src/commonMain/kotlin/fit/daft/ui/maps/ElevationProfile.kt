package fit.daft.ui.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartMath
import fit.daft.ui.charts.rememberChartCursorState
import fit.daft.ui.designsystem.DaftThemeTokens

/**
 * Synchronized elevation profile sharing [ChartCursorState] with [RouteMap] and
 * `RideAnalysisChart`, reusing `:ui:charts`'s peak-preserving [ChartMath.minMaxDecimate].
 */
@Composable
fun ElevationProfile(
    elevationsMeters: List<Double?>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
    segmentHandles: SegmentHandleState? = null,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape)
            .pointerInput(elevationsMeters.size) {
                detectTapGestures { offset ->
                    if (elevationsMeters.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(offset.x / size.width.toFloat(), elevationsMeters.size)
                    }
                }
            },
    ) {
        val padL = 8f
        val padR = 8f
        val padT = 10f
        val padB = 8f
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)

        val gridColor = colors.line.copy(alpha = 0.35f)
        for (i in 1..2) {
            val gy = padT + drawH * (i / 3f)
            drawLine(gridColor, Offset(padL, gy), Offset(padL + drawW, gy), strokeWidth = 1f)
        }

        if (elevationsMeters.isEmpty()) return@Canvas

        val buckets = ChartMath.minMaxDecimate(elevationsMeters, drawW.toInt().coerceIn(24, 480))
        if (buckets.isEmpty()) return@Canvas

        val minE = buckets.minOf { it.minValue }
        val maxE = buckets.maxOf { it.maxValue }
        val spanE = (maxE - minE).coerceAtLeast(10.0)
        val lastIdx = (elevationsMeters.size - 1).coerceAtLeast(1).toFloat()

        fun xOf(index: Int): Float = if (elevationsMeters.size <= 1) padL + drawW * 0.5f else padL + (index / lastIdx) * drawW
        fun yOf(e: Double): Float = padT + (1f - ((e - minE) / spanE).toFloat().coerceIn(0f, 1f)) * drawH

        // Segment highlight band
        val clamped = segmentHandles?.let { MapProjection.clampSegmentHandles(it.startIndex, it.endIndex, elevationsMeters.size) }
        if (clamped != null) {
            val sx = xOf(clamped.startIndex)
            val ex = xOf(clamped.endIndex)
            drawRect(
                color = colors.warnFill.copy(alpha = 0.16f),
                topLeft = Offset(minOf(sx, ex), padT),
                size = Size(kotlin.math.abs(ex - sx).coerceAtLeast(2f), drawH),
            )
        }

        val line = Path()
        val fill = Path()
        buckets.forEachIndexed { idx, b ->
            val x = xOf(b.maxIndex)
            val y = yOf(b.maxValue)
            if (idx == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, padT + drawH)
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(xOf(buckets.last().maxIndex), padT + drawH)
        fill.close()

        drawPath(fill, color = colors.muted.copy(alpha = 0.28f))
        if (buckets.size == 1) {
            drawCircle(colors.ink, radius = 4f, center = Offset(xOf(buckets[0].maxIndex), yOf(buckets[0].maxValue)))
        } else {
            drawPath(line, color = colors.accentFill, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }

        // Synced cursor crosshair
        cursorState.activeFraction?.let { frac ->
            val cx = padL + frac.coerceIn(0f, 1f) * drawW
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1.5f)
        }
    }
}
