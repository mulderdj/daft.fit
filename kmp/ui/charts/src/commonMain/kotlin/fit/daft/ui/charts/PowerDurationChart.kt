package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens

/** One duration -> watts point on a power-duration curve. */
data class PowerDurationPoint(
    val seconds: Int,
    val watts: Double,
)

/** Optional Critical Power / W' hyperbolic model overlay: `P(t) = cpWatts + wPrimeJoules / t`. */
data class CpModelOverlay(
    val cpWatts: Double,
    val wPrimeJoules: Double,
)

/**
 * Log-time power-duration chart (`5 s` to `60 min`) comparing ride vs. 90-day vs. all-time
 * curves with an optional CP/W' hyperbolic model overlay and synced [ChartCursorState].
 */
@Composable
fun PowerDurationChart(
    rideCurve: List<PowerDurationPoint>,
    curve90Day: List<PowerDurationPoint> = emptyList(),
    allTimeCurve: List<PowerDurationPoint> = emptyList(),
    cpModel: CpModelOverlay? = null,
    axis: LogTimeAxis = LogTimeAxis(minSec = 5.0, maxSec = 3600.0),
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colors.recessed, shape)
            .border(1.dp, colors.line, shape)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        cursorState.setFromFraction(offset.x / size.width.toFloat(), 100)
                    }
                }
            },
    ) {
        val padL = 10f
        val padR = 10f
        val padT = 12f
        val padB = 12f
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)

        // Log-time vertical grid ticks (5s .. 60m)
        val gridColor = colors.line.copy(alpha = 0.35f)
        for (tick in LogTimeAxis.standardTicks) {
            val gx = padL + axis.timeToFraction(tick.toDouble()) * drawW
            drawLine(gridColor, Offset(gx, padT), Offset(gx, padT + drawH), strokeWidth = 1f)
        }

        val allValues = (rideCurve + curve90Day + allTimeCurve).map { it.watts }.filter { it.isFinite() && it > 0.0 }
        val maxW = (allValues.maxOrNull() ?: (cpModel?.cpWatts?.times(2.5) ?: 500.0)) * 1.08
        if (maxW <= 0.0 || allValues.isEmpty() && cpModel == null) return@Canvas

        fun xOf(seconds: Double): Float = padL + axis.timeToFraction(seconds) * drawW
        fun yOf(watts: Double): Float = padT + (1f - (watts / maxW).toFloat().coerceIn(0f, 1f)) * drawH

        fun drawCurve(pts: List<PowerDurationPoint>, color: Color, width: Float, dashed: Boolean = false) {
            val valid = pts.filter { it.seconds > 0 && it.watts.isFinite() && it.watts > 0.0 }.sortedBy { it.seconds }
            if (valid.isEmpty()) return
            if (valid.size == 1) {
                val p = valid.first()
                drawCircle(color, radius = 4f, center = Offset(xOf(p.seconds.toDouble()), yOf(p.watts)))
                return
            }
            val path = Path()
            valid.forEachIndexed { idx, p ->
                val x = xOf(p.seconds.toDouble())
                val y = yOf(p.watts)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = width,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 5f)) else null,
                ),
            )
        }

        // All-time (muted), 90-day (warn), ride (accent)
        drawCurve(allTimeCurve, colors.muted, 1.8f, dashed = true)
        drawCurve(curve90Day, colors.warnFill, 2.0f)
        drawCurve(rideCurve, colors.accentFill, 2.6f)

        // CP/W' hyperbolic model overlay (only for durations >= 120s where 2-param model holds)
        if (cpModel != null && cpModel.cpWatts > 0.0 && cpModel.wPrimeJoules >= 0.0) {
            val path = Path()
            val samples = 48
            for (i in 0..samples) {
                val frac = i.toFloat() / samples.toFloat()
                val t = axis.fractionToTime(frac).coerceAtLeast(120.0)
                val watts = cpModel.cpWatts + cpModel.wPrimeJoules / t
                val x = xOf(t)
                val y = yOf(watts)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = colors.goodFill.copy(alpha = 0.9f),
                style = Stroke(width = 1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))),
            )
        }

        cursorState.activeFraction?.let { frac ->
            val cx = padL + frac.coerceIn(0f, 1f) * drawW
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1.5f)
        }
    }
}
