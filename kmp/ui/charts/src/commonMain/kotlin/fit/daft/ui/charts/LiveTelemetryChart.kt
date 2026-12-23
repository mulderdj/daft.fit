package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens

/** 1 Hz sample rendered in [LiveTelemetryChart]. */
data class LiveTelemetryPoint(
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val targetPower: Double? = null,
)

/** Active or upcoming workout step backdrop segment rendered behind live traces. */
data class LiveStepBackdrop(
    val startIndex: Int,
    val endIndex: Int,
    val targetPower: Double,
)

/**
 * Rolling/growing 1 Hz live ride chart showing power, target line, heart rate,
 * cadence, and optional active workout step backdrop.
 */
@Composable
fun LiveTelemetryChart(
    samples: List<LiveTelemetryPoint>,
    ftp: Double,
    modifier: Modifier = Modifier,
    showHeartRate: Boolean = true,
    showCadence: Boolean = true,
    showTarget: Boolean = true,
    stepBackdrops: List<LiveStepBackdrop> = emptyList(),
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val measurer = rememberTextMeasurer()

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape),
    ) {
        val padL = 28.dp.toPx()
        val padR = 6.dp.toPx()
        val padT = 8.dp.toPx()
        val padB = 14.dp.toPx()
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)
        val gridColor = colors.line.copy(alpha = 0.5f)

        if (samples.isEmpty()) return@Canvas

        val safeFtp = ftp.takeIf { it.isFinite() && it > 0.0 } ?: 250.0
        val maxPowerRaw = maxOf(
            safeFtp * 1.25,
            samples.maxOfOrNull { maxOf(it.power ?: 0.0, it.targetPower ?: 0.0) } ?: 0.0,
            stepBackdrops.maxOfOrNull { it.targetPower } ?: 0.0,
        )
        val maxPower = (maxPowerRaw * 1.08).coerceAtLeast(100.0)

        fun xOf(index: Int): Float = if (samples.size <= 1) {
            padL + drawW * 0.5f
        } else {
            padL + (index.toFloat() / (samples.size - 1).toFloat()) * drawW
        }

        fun yPower(w: Double): Float = padT + (1f - (w / maxPower).toFloat().coerceIn(0f, 1f)) * drawH

        // watts on the left with a grid; elapsed time along the foot
        for (t in ChartFrame.ticks(0.0, maxPower, 4)) {
            val y = yPower(t)
            drawLine(gridColor, Offset(padL, y), Offset(padL + drawW, y), strokeWidth = 1f)
            with(ChartFrame) { label(measurer, ChartFrame.format(t), padL - 3.dp.toPx(), y, colors.muted, 10f, align = 1) }
        }
        val timeTicks = ChartFrame.timeTicks(0.0, (samples.size - 1).coerceAtLeast(1).toDouble(), 4)
        val withSec = timeTicks.size >= 2 && timeTicks[1] - timeTicks[0] < 60
        for (t in timeTicks) {
            with(ChartFrame) { label(measurer, ChartFrame.clock(t, withSec), xOf(t.toInt()), padT + drawH + padB / 2f, colors.muted, 10f, align = 0) }
        }

        // Workout step backdrop blocks
        for (step in stepBackdrops) {
            val x0 = xOf(step.startIndex.coerceIn(0, samples.lastIndex))
            val x1 = xOf(step.endIndex.coerceIn(0, samples.lastIndex))
            val yTop = yPower(step.targetPower)
            val z = ChartMath.powerZoneFor(step.targetPower, safeFtp)
            drawRect(
                color = zones.fillColor(z).copy(alpha = 0.14f),
                topLeft = Offset(minOf(x0, x1), yTop),
                size = Size((kotlin.math.abs(x1 - x0)).coerceAtLeast(2f), (padT + drawH - yTop).coerceAtLeast(1f)),
            )
        }

        val maxBuckets = drawW.toInt().coerceIn(16, 480)

        // Target power dashed line
        if (showTarget) {
            val targetBuckets = ChartMath.minMaxDecimate(samples.map { it.targetPower }, maxBuckets)
            if (targetBuckets.isNotEmpty()) {
                val path = Path()
                targetBuckets.forEachIndexed { idx, b ->
                    val x = xOf(b.maxIndex)
                    val y = yPower(b.maxValue)
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = colors.ink.copy(alpha = 0.7f),
                    style = Stroke(
                        width = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                    ),
                )
            }
        }

        // Power trace (peak-preserving)
        val powerBuckets = ChartMath.minMaxDecimate(samples.map { it.power }, maxBuckets)
        if (powerBuckets.isNotEmpty()) {
            val linePath = Path()
            val fillPath = Path()
            var started = false
            var lastX = padL
            for (b in powerBuckets) {
                val firstIdx = if (b.minIndex <= b.maxIndex) b.minIndex else b.maxIndex
                val firstVal = if (b.minIndex <= b.maxIndex) b.minValue else b.maxValue
                val secondIdx = if (b.minIndex <= b.maxIndex) b.maxIndex else b.minIndex
                val secondVal = if (b.minIndex <= b.maxIndex) b.maxValue else b.minValue
                val x1 = xOf(firstIdx)
                val y1 = yPower(firstVal)
                if (!started) {
                    linePath.moveTo(x1, y1)
                    fillPath.moveTo(x1, padT + drawH)
                    fillPath.lineTo(x1, y1)
                    started = true
                } else {
                    linePath.lineTo(x1, y1)
                    fillPath.lineTo(x1, y1)
                }
                lastX = x1
                if (secondIdx != firstIdx) {
                    val x2 = xOf(secondIdx)
                    val y2 = yPower(secondVal)
                    linePath.lineTo(x2, y2)
                    fillPath.lineTo(x2, y2)
                    lastX = x2
                }
            }
            fillPath.lineTo(lastX, padT + drawH)
            fillPath.close()
            drawPath(path = fillPath, color = colors.accentFill.copy(alpha = 0.18f))
            if (samples.size == 1) {
                drawCircle(colors.accentFill, radius = 4f, center = Offset(xOf(0), yPower(samples[0].power ?: 0.0)))
            } else {
                drawPath(
                    path = linePath,
                    color = colors.accentFill,
                    style = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }

        // Heart rate overlay (secondary scale 40..210 bpm)
        if (showHeartRate) {
            drawSecondarySeries(
                values = samples.map { it.heartRate },
                maxBuckets = maxBuckets,
                minVal = 40.0,
                maxVal = 210.0,
                color = colors.chartHr,
                xOf = ::xOf,
                padT = padT,
                drawH = drawH,
            )
        }

        // Cadence overlay (secondary scale 0..140 rpm)
        if (showCadence) {
            drawSecondarySeries(
                values = samples.map { it.cadence },
                maxBuckets = maxBuckets,
                minVal = 0.0,
                maxVal = 140.0,
                color = colors.chartCadence.copy(alpha = 0.85f),
                xOf = ::xOf,
                padT = padT,
                drawH = drawH,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSecondarySeries(
    values: List<Double?>,
    maxBuckets: Int,
    minVal: Double,
    maxVal: Double,
    color: Color,
    xOf: (Int) -> Float,
    padT: Float,
    drawH: Float,
) {
    val buckets = ChartMath.minMaxDecimate(values, maxBuckets)
    if (buckets.isEmpty()) return
    val span = (maxVal - minVal).coerceAtLeast(1.0)
    val path = Path()
    buckets.forEachIndexed { idx, b ->
        val x = xOf(b.maxIndex)
        val y = padT + (1f - ((b.maxValue - minVal) / span).toFloat().coerceIn(0f, 1f)) * drawH
        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (buckets.size == 1) {
        val b = buckets.first()
        val y = padT + (1f - ((b.maxValue - minVal) / span).toFloat().coerceIn(0f, 1f)) * drawH
        drawCircle(color, radius = 3.5f, center = Offset(xOf(b.maxIndex), y))
    } else {
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
