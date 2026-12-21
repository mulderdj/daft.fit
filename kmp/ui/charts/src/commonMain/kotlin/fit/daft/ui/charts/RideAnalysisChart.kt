package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens

/** 1 Hz sample rendered in [RideAnalysisChart]. Null means missing sensor reading. */
data class RideAnalysisSample(
    val power: Double? = null,
    val targetPower: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speedMps: Double? = null,
    val elevationM: Double? = null,
    val wbalJ: Double? = null,
    val smo2Pct: Double? = null,
    val coreTempC: Double? = null,
    val gapSpeedMps: Double? = null,
)

data class RideSeriesToggles(
    val power: Boolean = true,
    val target: Boolean = true,
    val heartRate: Boolean = true,
    val cadence: Boolean = false,
    val speed: Boolean = false,
    val elevation: Boolean = true,
    val wbal: Boolean = false,
    val smo2: Boolean = false,
    val coreTemp: Boolean = false,
    val gap: Boolean = false,
)

data class IntervalHighlightBand(
    val startIndex: Int,
    val endIndex: Int,
    val label: String? = null,
)

/**
 * Full multi-series 1 Hz ride analysis chart replacing `uPlot`:
 * - 7-zone colored power fill + peak-preserving min-max decimation (14,400+ pts safe).
 * - Toggles for target, HR, cadence, speed, elevation, W'bal, SmO2, CoreTemp.
 * - Interval highlight bands.
 * - Pinch/drag zoom, horizontal pan, double-tap reset.
 * - Synchronized [ChartCursorState] shared with `ElevationProfile` and `RouteMap`.
 */
@Composable
fun RideAnalysisChart(
    samples: List<RideAnalysisSample>,
    ftp: Double,
    modifier: Modifier = Modifier,
    toggles: RideSeriesToggles = RideSeriesToggles(),
    intervalBands: List<IntervalHighlightBand> = emptyList(),
    viewportState: ChartViewportState = rememberChartViewportState(),
    cursorState: ChartCursorState = rememberChartCursorState(),
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val safeFtp = ftp.takeIf { it.isFinite() && it > 0.0 } ?: 250.0

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape)
            .pointerInput(samples.size, viewportState) {
                detectTapGestures(
                    onDoubleTap = { viewportState.reset() },
                    onTap = { offset ->
                        if (samples.isNotEmpty() && size.width > 0) {
                            val viewFrac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            cursorState.setFromFraction(viewportState.viewFractionToDataFraction(viewFrac), samples.size)
                        }
                    },
                )
            }
            .pointerInput(samples.size, viewportState) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (size.width <= 0) return@detectTransformGestures
                    if (zoom != 1f) {
                        val focus = (centroid.x / size.width.toFloat()).coerceIn(0f, 1f)
                        viewportState.zoomAt(zoom, focus)
                    }
                    if (pan.x != 0f && viewportState.zoom > 1f) {
                        val deltaData = (-pan.x / size.width.toFloat()) * viewportState.visibleSpan
                        viewportState.panBy(deltaData)
                    } else if (samples.isNotEmpty() && zoom == 1f) {
                        val viewFrac = (centroid.x / size.width.toFloat()).coerceIn(0f, 1f)
                        cursorState.setFromFraction(viewportState.viewFractionToDataFraction(viewFrac), samples.size)
                    }
                }
            },
    ) {
        val padL = 8f
        val padR = 8f
        val padT = 12f
        val padB = 12f
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)

        // Horizontal grid lines
        val gridColor = colors.line.copy(alpha = 0.35f)
        for (i in 1..3) {
            val gy = padT + drawH * (i / 4f)
            drawLine(gridColor, Offset(padL, gy), Offset(padL + drawW, gy), strokeWidth = 1f)
        }

        if (samples.isEmpty()) return@Canvas

        val visRange = viewportState.visibleRange(samples.size)
        val visStart = visRange.first
        val visEndExclusive = (visRange.last + 1).coerceAtMost(samples.size)
        val visSpan = (visEndExclusive - visStart - 1).coerceAtLeast(1).toFloat()

        fun xOf(index: Int): Float = if (samples.size <= 1) {
            padL + drawW * 0.5f
        } else {
            padL + ((index - visStart).toFloat() / visSpan) * drawW
        }

        // Interval highlight bands
        for (band in intervalBands) {
            if (band.endIndex < visStart || band.startIndex >= visEndExclusive) continue
            val x0 = xOf(band.startIndex.coerceIn(visStart, visEndExclusive - 1))
            val x1 = xOf(band.endIndex.coerceIn(visStart, visEndExclusive - 1))
            drawRect(
                color = colors.band,
                topLeft = Offset(minOf(x0, x1), padT),
                size = Size(kotlin.math.abs(x1 - x0).coerceAtLeast(2f), drawH),
            )
        }

        val maxBuckets = drawW.toInt().coerceIn(24, 600)

        // Elevation shaded backdrop
        if (toggles.elevation) {
            val elevBuckets = ChartMath.minMaxDecimate(samples.map { it.elevationM }, maxBuckets, visStart, visEndExclusive)
            if (elevBuckets.isNotEmpty()) {
                val minE = elevBuckets.minOf { it.minValue }
                val maxE = elevBuckets.maxOf { it.maxValue }
                val spanE = (maxE - minE).coerceAtLeast(10.0)
                val fill = Path()
                elevBuckets.forEachIndexed { idx, b ->
                    val x = xOf(b.maxIndex)
                    val y = padT + (1f - ((b.maxValue - minE) / spanE).toFloat() * 0.45f) * drawH
                    if (idx == 0) {
                        fill.moveTo(x, padT + drawH)
                        fill.lineTo(x, y)
                    } else {
                        fill.lineTo(x, y)
                    }
                }
                fill.lineTo(xOf(elevBuckets.last().maxIndex), padT + drawH)
                fill.close()
                drawPath(fill, color = colors.muted.copy(alpha = 0.22f))
            }
        }

        // Power 7-zone colored vertical peak bars / area + line
        if (toggles.power) {
            val powerBuckets = ChartMath.minMaxDecimate(samples.map { it.power }, maxBuckets, visStart, visEndExclusive)
            if (powerBuckets.isNotEmpty()) {
                val maxP = (maxOf(safeFtp * 1.3, powerBuckets.maxOf { it.maxValue }) * 1.05).coerceAtLeast(100.0)
                fun yP(w: Double): Float = padT + (1f - (w / maxP).toFloat().coerceIn(0f, 1f)) * drawH
                val bucketW = (drawW / powerBuckets.size.coerceAtLeast(1).toFloat()).coerceAtLeast(1.2f)
                val baseY = padT + drawH

                for (b in powerBuckets) {
                    val x = xOf(b.maxIndex)
                    val topY = yP(b.maxValue)
                    val zone = ChartMath.powerZoneFor(b.maxValue, safeFtp)
                    drawRect(
                        color = zones.fillColor(zone).copy(alpha = 0.42f),
                        topLeft = Offset(x - bucketW * 0.5f, topY),
                        size = Size(bucketW + 0.5f, (baseY - topY).coerceAtLeast(1f)),
                    )
                }

                // Target line overlay
                if (toggles.target) {
                    val targetBuckets = ChartMath.minMaxDecimate(samples.map { it.targetPower }, maxBuckets, visStart, visEndExclusive)
                    if (targetBuckets.size >= 2) {
                        val tp = Path()
                        targetBuckets.forEachIndexed { idx, b ->
                            val x = xOf(b.maxIndex)
                            val y = yP(b.maxValue)
                            if (idx == 0) tp.moveTo(x, y) else tp.lineTo(x, y)
                        }
                        drawPath(
                            path = tp,
                            color = colors.ink.copy(alpha = 0.72f),
                            style = Stroke(width = 1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))),
                        )
                    }
                }
            }
        }

        // Secondary overlays
        if (toggles.heartRate) {
            drawNormalizedLine(samples.map { it.heartRate }, visStart, visEndExclusive, maxBuckets, colors.chartHr, ::xOf, padT, drawH)
        }
        if (toggles.cadence) {
            drawNormalizedLine(samples.map { it.cadence }, visStart, visEndExclusive, maxBuckets, colors.chartCadence, ::xOf, padT, drawH)
        }
        if (toggles.speed) {
            drawNormalizedLine(samples.map { it.speedMps }, visStart, visEndExclusive, maxBuckets, colors.accent, ::xOf, padT, drawH)
        }
        if (toggles.wbal) {
            drawNormalizedLine(samples.map { it.wbalJ }, visStart, visEndExclusive, maxBuckets, colors.chartWbal, ::xOf, padT, drawH)
        }
        if (toggles.smo2) {
            drawNormalizedLine(samples.map { it.smo2Pct }, visStart, visEndExclusive, maxBuckets, colors.goodFill, ::xOf, padT, drawH)
        }
        if (toggles.coreTemp) {
            drawNormalizedLine(samples.map { it.coreTempC }, visStart, visEndExclusive, maxBuckets, colors.warnFill, ::xOf, padT, drawH)
        }
        if (toggles.gap) {
            drawNormalizedLine(samples.map { it.gapSpeedMps }, visStart, visEndExclusive, maxBuckets, colors.goodFill, ::xOf, padT, drawH)
        }

        // Synchronized cursor crosshair
        val cursorIdx = cursorState.activeIndex
        val cursorFrac = cursorState.activeFraction
        val cx = when {
            cursorIdx != null && cursorIdx in visStart until visEndExclusive -> xOf(cursorIdx)
            cursorFrac != null -> {
                val vf = viewportState.dataFractionToViewFraction(cursorFrac)
                if (vf in 0f..1f) padL + vf * drawW else null
            }
            else -> null
        }
        if (cx != null) {
            drawLine(
                color = colors.ink,
                start = Offset(cx, padT),
                end = Offset(cx, padT + drawH),
                strokeWidth = 1.5f,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNormalizedLine(
    values: List<Double?>,
    visStart: Int,
    visEndExclusive: Int,
    maxBuckets: Int,
    color: Color,
    xOf: (Int) -> Float,
    padT: Float,
    drawH: Float,
) {
    val buckets = ChartMath.minMaxDecimate(values, maxBuckets, visStart, visEndExclusive)
    if (buckets.isEmpty()) return
    val minV = buckets.minOf { it.minValue }
    val maxV = buckets.maxOf { it.maxValue }
    val span = (maxV - minV).coerceAtLeast(1e-6)
    val path = Path()
    buckets.forEachIndexed { idx, b ->
        val x = xOf(b.maxIndex)
        val y = padT + (1f - ((b.maxValue - minV) / span).toFloat().coerceIn(0f, 1f)) * drawH
        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (buckets.size == 1) {
        val b = buckets.first()
        val y = padT + (1f - ((b.maxValue - minV) / span).toFloat().coerceIn(0f, 1f)) * drawH
        drawCircle(color, radius = 3.5f, center = Offset(xOf(b.maxIndex), y))
    } else {
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
