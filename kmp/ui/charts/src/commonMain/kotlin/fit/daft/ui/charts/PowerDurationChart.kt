package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.i18n.daftString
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
    /** Legend name of the first curve (This ride, This run, Best). */
    primaryLabel: String? = null,
    /** Legend name of the last curve, when it isn't all time. */
    referenceLabel: String? = null,
    unit: String = "W",
    digits: Int = 0,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val measurer = rememberTextMeasurer()
    val names = listOf(
        Triple(primaryLabel ?: daftString("kmp.curve.thisRide"), colors.accentFill, rideCurve.isNotEmpty()),
        Triple(daftString("analysis.days90Before"), colors.warnFill, curve90Day.isNotEmpty()),
        Triple(referenceLabel ?: daftString("kmp.curve.allTime"), colors.muted, allTimeCurve.isNotEmpty()),
        Triple(daftString("kmp.curve.cpModel"), colors.goodFill, cpModel != null),
    ).filter { it.third }

    Column(modifier.fillMaxSize().background(colors.recessed, shape).border(1.dp, colors.line, shape).padding(bottom = 4.dp)) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) cursorState.setFromFraction(((offset.x - 34.dp.toPx()) / (size.width - 42.dp.toPx())).coerceIn(0f, 1f), 1000)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    if (size.width > 0) cursorState.setFromFraction(((change.position.x - 34.dp.toPx()) / (size.width - 42.dp.toPx())).coerceIn(0f, 1f), 1000)
                }
            },
    ) {
        val padL = 34.dp.toPx()
        val padR = 8.dp.toPx()
        val padT = 18.dp.toPx()
        val padB = 18.dp.toPx()
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)

        // Log-time vertical grid with duration labels along the foot
        val gridColor = colors.line.copy(alpha = 0.5f)
        val narrow = drawW < 420.dp.toPx()
        for (tick in LogTimeAxis.standardTicks) {
            if (tick < axis.minSec || tick > axis.maxSec) continue
            if (narrow && tick in setOf(15, 180, 1800)) continue
            val gx = padL + axis.timeToFraction(tick.toDouble()) * drawW
            drawLine(gridColor, Offset(gx, padT), Offset(gx, padT + drawH), strokeWidth = 1f)
            with(ChartFrame) { label(measurer, LogTimeAxis.formatDurationTick(tick), gx, padT + drawH + padB / 2f, colors.muted, 10f, align = 0) }
        }

        val allValues = (rideCurve + curve90Day + allTimeCurve).map { it.watts }.filter { it.isFinite() && it > 0.0 }
        val maxW = (allValues.maxOrNull() ?: (cpModel?.cpWatts?.times(2.5) ?: 500.0)) * 1.08
        if (maxW <= 0.0 || allValues.isEmpty() && cpModel == null) return@Canvas

        fun xOf(seconds: Double): Float = padL + axis.timeToFraction(seconds) * drawW
        fun yOf(watts: Double): Float = padT + (1f - (watts / maxW).toFloat().coerceIn(0f, 1f)) * drawH

        // watts along the left, with a grid
        for (t in ChartFrame.ticks(0.0, maxW, 4)) {
            val y = yOf(t)
            drawLine(gridColor, Offset(padL, y), Offset(padL + drawW, y), 1f)
            with(ChartFrame) { label(measurer, ChartFrame.format(t, if (maxW < 8) digits else 0), padL - 4.dp.toPx(), y, colors.muted, 10f, align = 1) }
        }
        with(ChartFrame) { label(measurer, unit, padL - 4.dp.toPx(), padT - 10.dp.toPx(), colors.muted, 10f, align = 1) }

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
                    width = width.dp.toPx() / 1.5f,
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
            var started = false
            for (i in 0..samples) {
                val frac = i.toFloat() / samples.toFloat()
                val t = axis.fractionToTime(frac)
                // the 2-parameter model holds for 2 to 20 minutes
                if (t !in 115.0..1260.0) continue
                val watts = cpModel.cpWatts + cpModel.wPrimeJoules / t
                val x = xOf(t)
                val y = yOf(watts)
                if (started) path.lineTo(x, y) else path.moveTo(x, y)
                started = true
            }
            drawPath(
                path = path,
                color = colors.goodFill.copy(alpha = 0.9f),
                style = Stroke(width = 1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))),
            )
        }

        // the read-out at the cursor: the duration, and each curve's best there
        cursorState.activeFraction?.let { frac ->
            val cx = padL + frac.coerceIn(0f, 1f) * drawW
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1f)
            val t = axis.fractionToTime(frac)
            fun at(pts: List<PowerDurationPoint>) = pts.filter { it.watts > 0 }.minByOrNull { kotlin.math.abs(kotlin.math.ln(it.seconds.toDouble() / t)) }
                ?.takeIf { kotlin.math.abs(kotlin.math.ln(it.seconds.toDouble() / t)) < 0.35 }?.watts
            val parts = buildList {
                add(ChartFrame.exactClock(t))
                at(rideCurve)?.let { add("${ChartFrame.format(it, digits)} $unit") }
                at(curve90Day)?.let { add("90d ${ChartFrame.format(it, digits)} $unit") }
            }
            with(ChartFrame) { label(measurer, parts.joinToString(" · "), (cx).coerceIn(padL + 60.dp.toPx(), padL + drawW - 60.dp.toPx()), padT - 9.dp.toPx(), colors.ink, 11f, align = 0) }
        }
    }
    // legend
    Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        names.forEach { (label, color, _) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(width = 10.dp, height = 2.dp).background(color))
                Text(label, fontSize = 10.sp, color = colors.muted, maxLines = 1)
            }
        }
    }
    }
}
