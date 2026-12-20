package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens

/** One day of Performance Management Chart data (CTL, ATL, TSB). */
data class PmcPoint(
    val day: String,
    val ctl: Double,
    val atl: Double,
    val tsb: Double,
    val isForecast: Boolean = false,
)

/** One day of Health / Wellness trend data aligned with [PmcPoint] days. */
data class HealthTrendPoint(
    val day: String,
    val hrv: Double? = null,
    val hrvNormalLow: Double? = null,
    val hrvNormalHigh: Double? = null,
    val restingHr: Double? = null,
    val sleepHours: Double? = null,
    val readiness: Double? = null,
)

/**
 * Paired PMC (CTL/ATL/TSB + 4-week dashed forecast) and Health/Wellness trend charts
 * sharing a single locked [ChartCursorState].
 */
@Composable
fun PmcAndHealthCharts(
    pmcPoints: List<PmcPoint>,
    healthPoints: List<HealthTrendPoint>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        PmcChart(
            points = pmcPoints,
            cursorState = cursorState,
            modifier = Modifier.fillMaxWidth().height(180.dp),
        )
        HealthTrendChart(
            points = healthPoints,
            cursorState = cursorState,
            modifier = Modifier.fillMaxWidth().height(150.dp),
        )
    }
}

@Composable
fun PmcChart(
    points: List<PmcPoint>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Canvas(
        modifier = modifier
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape)
            .pointerInput(points.size) {
                detectTapGestures { offset ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(offset.x / size.width.toFloat(), points.size)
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
        if (points.isEmpty()) return@Canvas

        val allVals = points.flatMap { listOf(it.ctl, it.atl, it.tsb) }
        val minV = minOf(allVals.minOrNull() ?: 0.0, -10.0)
        val maxV = maxOf(allVals.maxOrNull() ?: 10.0, 20.0)
        val span = (maxV - minV).coerceAtLeast(1.0)

        fun xOf(i: Int): Float = if (points.size <= 1) padL + drawW * 0.5f else padL + (i.toFloat() / (points.size - 1)) * drawW
        fun yOf(v: Double): Float = padT + (1f - ((v - minV) / span).toFloat().coerceIn(0f, 1f)) * drawH

        // Zero TSB line
        val zeroY = yOf(0.0)
        drawLine(colors.line, Offset(padL, zeroY), Offset(padL + drawW, zeroY), strokeWidth = 1f)

        val dash = PathEffect.dashPathEffect(floatArrayOf(7f, 5f))

        fun drawSeries(selector: (PmcPoint) -> Double, color: androidx.compose.ui.graphics.Color, width: Float) {
            val solid = Path()
            val forecast = Path()
            var solidStarted = false
            var fcStarted = false
            points.forEachIndexed { idx, p ->
                val x = xOf(idx)
                val y = yOf(selector(p))
                if (!p.isForecast) {
                    if (!solidStarted) { solid.moveTo(x, y); solidStarted = true } else solid.lineTo(x, y)
                } else {
                    if (!fcStarted) {
                        if (idx > 0) {
                            forecast.moveTo(xOf(idx - 1), yOf(selector(points[idx - 1])))
                            forecast.lineTo(x, y)
                        } else {
                            forecast.moveTo(x, y)
                        }
                        fcStarted = true
                    } else {
                        forecast.lineTo(x, y)
                    }
                }
            }
            if (points.size == 1) {
                drawCircle(color, radius = 4f, center = Offset(xOf(0), yOf(selector(points[0]))))
            } else {
                if (solidStarted) drawPath(solid, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                if (fcStarted) drawPath(forecast, color.copy(alpha = 0.85f), style = Stroke(width, pathEffect = dash))
            }
        }

        // TSB form bars
        val barW = (drawW / points.size.coerceAtLeast(1).toFloat() * 0.55f).coerceIn(1f, 8f)
        points.forEachIndexed { idx, p ->
            val x = xOf(idx)
            val y = yOf(p.tsb)
            val top = minOf(y, zeroY)
            val h = kotlin.math.abs(y - zeroY).coerceAtLeast(1f)
            val c = if (p.tsb >= 0.0) colors.goodFill else colors.warnFill
            drawRect(c.copy(alpha = if (p.isForecast) 0.25f else 0.45f), Offset(x - barW * 0.5f, top), Size(barW, h))
        }

        drawSeries({ it.ctl }, colors.accentFill, 2.4f)
        drawSeries({ it.atl }, colors.dangerFill, 2.0f)

        // Shared cursor
        cursorState.activeFraction?.let { frac ->
            val cx = padL + frac.coerceIn(0f, 1f) * drawW
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1.5f)
        }
    }
}

@Composable
fun HealthTrendChart(
    points: List<HealthTrendPoint>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Canvas(
        modifier = modifier
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape)
            .pointerInput(points.size) {
                detectTapGestures { offset ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(offset.x / size.width.toFloat(), points.size)
                    }
                }
            },
    ) {
        val padL = 8f
        val padR = 8f
        val padT = 10f
        val padB = 10f
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)
        if (points.isEmpty()) return@Canvas

        fun xOf(i: Int): Float = if (points.size <= 1) padL + drawW * 0.5f else padL + (i.toFloat() / (points.size - 1)) * drawW

        // HRV normal range band + line
        val hrvVals = points.flatMap { listOfNotNull(it.hrv, it.hrvNormalLow, it.hrvNormalHigh) }
        if (hrvVals.isNotEmpty()) {
            val minH = (hrvVals.minOrNull() ?: 20.0) - 5.0
            val maxH = (hrvVals.maxOrNull() ?: 100.0) + 5.0
            val spanH = (maxH - minH).coerceAtLeast(1.0)
            fun yH(v: Double): Float = padT + (1f - ((v - minH) / spanH).toFloat().coerceIn(0f, 1f)) * drawH

            val bandTop = Path()
            val bandIndices = points.mapIndexedNotNull { idx, p ->
                val lo = p.hrvNormalLow
                val hi = p.hrvNormalHigh
                if (lo != null && hi != null) Triple(idx, lo, hi) else null
            }
            if (bandIndices.size >= 2) {
                bandIndices.forEachIndexed { k, (idx, _, hi) ->
                    val x = xOf(idx)
                    val y = yH(hi)
                    if (k == 0) bandTop.moveTo(x, y) else bandTop.lineTo(x, y)
                }
                for (k in bandIndices.indices.reversed()) {
                    val (idx, lo, _) = bandIndices[k]
                    bandTop.lineTo(xOf(idx), yH(lo))
                }
                bandTop.close()
                drawPath(bandTop, color = colors.goodFill.copy(alpha = 0.16f))
            }

            val hrvPath = Path()
            var started = false
            var count = 0
            points.forEachIndexed { idx, p ->
                val v = p.hrv ?: return@forEachIndexed
                val x = xOf(idx)
                val y = yH(v)
                if (!started) { hrvPath.moveTo(x, y); started = true } else hrvPath.lineTo(x, y)
                count += 1
            }
            if (count == 1) {
                val idx = points.indexOfFirst { it.hrv != null }
                drawCircle(colors.goodFill, radius = 4f, center = Offset(xOf(idx), yH(points[idx].hrv!!)))
            } else if (count >= 2) {
                drawPath(hrvPath, colors.goodFill, style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        // Resting HR secondary trend
        val rhrVals = points.mapNotNull { it.restingHr }
        if (rhrVals.isNotEmpty()) {
            val minR = rhrVals.minOrNull()!! - 2.0
            val maxR = rhrVals.maxOrNull()!! + 2.0
            val spanR = (maxR - minR).coerceAtLeast(1.0)
            fun yR(v: Double): Float = padT + (1f - ((v - minR) / spanR).toFloat().coerceIn(0f, 1f)) * drawH
            val p = Path()
            var started = false
            var count = 0
            points.forEachIndexed { idx, pt ->
                val v = pt.restingHr ?: return@forEachIndexed
                if (!started) { p.moveTo(xOf(idx), yR(v)); started = true } else p.lineTo(xOf(idx), yR(v))
                count += 1
            }
            if (count >= 2) {
                drawPath(p, colors.chartHr, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        cursorState.activeFraction?.let { frac ->
            val cx = padL + frac.coerceIn(0f, 1f) * drawW
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1.5f)
        }
    }
}
