package fit.daft.ui.charts

import fit.daft.ui.designsystem.tiles.daftChartHeight
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.text.rememberTextMeasurer
import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.DaftThemeTokens
import kotlin.math.roundToInt

/** One day of Performance Management Chart data (CTL, ATL, TSB). */
data class PmcPoint(
    val day: String,
    val ctl: Double,
    val atl: Double,
    val tsb: Double,
    val isForecast: Boolean = false,
)

/** One day of Health / Wellness trend data. */
data class HealthTrendPoint(
    val day: String,
    val hrv: Double? = null,
    val hrvNormalLow: Double? = null,
    val hrvNormalHigh: Double? = null,
    val restingHr: Double? = null,
    val sleepHours: Double? = null,
    val readiness: Double? = null,
    /** Trailing average up to this day, which the lines follow when `smoothDays` is over 1; the read-out keeps the night. */
    val hrvSmooth: Double? = null,
    val restingHrSmooth: Double? = null,
)

/** The health trend with its legend: which line is which, and over how many days the lines average. */
@Composable
fun HealthTrendPanel(
    points: List<HealthTrendPoint>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
    smoothDays: Int = 1,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        HealthTrendChart(
            points = points,
            cursorState = cursorState,
            smoothDays = smoothDays,
            modifier = Modifier.fillMaxWidth().daftChartHeight(180.dp),
        )
        if (points.any { it.hrv != null || it.restingHr != null }) {
            val colors = DaftThemeTokens.colors
            val smooth = if (smoothDays > 1) daftString("hc.avgDays", mapOf("n" to smoothDays)) else daftString("hc.daily")
            ChartLegend(
                listOf(
                    colors.goodFill to "${daftString("training.hrv")} (ms)",
                    colors.chartHr to daftString("hc.restingBpm"),
                    colors.goodFill.copy(alpha = 0.3f) to daftString("hc.normalRange"),
                ),
            )
            Text(smooth, fontSize = 12.sp, color = colors.muted)
        }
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
    val measurer = rememberTextMeasurer(LABELS_KEPT)
    val fitnessL = daftString("training.fitness")
    val fatigueL = daftString("training.fatigue")
    val formL = daftString("training.form")

    Canvas(
        modifier = modifier
            .background(colors.recessed, shape)
            .pointerInput(points.size) {
                detectTapGestures { offset ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(((offset.x - AXIS_L.toPx()) / (size.width - AXIS_L.toPx() - 8.dp.toPx())).coerceIn(0f, 1f), points.size)
                    }
                }
            }
            .pointerInput(points.size) {
                detectHorizontalDragGestures { change, _ ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(((change.position.x - AXIS_L.toPx()) / (size.width - AXIS_L.toPx() - 8.dp.toPx())).coerceIn(0f, 1f), points.size)
                    }
                }
            },
    ) {
        val padL = AXIS_L.toPx()
        val padR = 8.dp.toPx()
        val padT = 18.dp.toPx()
        val padB = 16.dp.toPx()
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)
        if (points.isEmpty()) return@Canvas

        val allVals = points.flatMap { listOf(it.ctl, it.atl, it.tsb) }
        val minV = minOf(allVals.minOrNull() ?: 0.0, -10.0)
        val maxV = maxOf(allVals.maxOrNull() ?: 10.0, 20.0)
        val span = (maxV - minV).coerceAtLeast(1.0)

        fun xOf(i: Int): Float = if (points.size <= 1) padL + drawW * 0.5f else padL + (i.toFloat() / (points.size - 1)) * drawW
        fun yOf(v: Double): Float = padT + (1f - ((v - minV) / span).toFloat().coerceIn(0f, 1f)) * drawH

        // value axis and grid; days along the foot
        val grid = colors.line.copy(alpha = 0.5f)
        for (t in ChartFrame.ticks(minV, maxV, 4)) {
            val y = yOf(t)
            drawLine(grid, Offset(padL, y), Offset(padL + drawW, y), 1f)
            with(ChartFrame) { label(measurer, ChartFrame.format(t), padL - 4.dp.toPx(), y, colors.muted, 10f, align = 1) }
        }
        drawDayAxis(measurer, points.map { it.day }, ::xOf, padT + drawH + padB / 2f, colors.muted)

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

        // Shared cursor, with the day's numbers on top
        cursorState.activeIndex?.takeIf { it in points.indices }?.let { i ->
            val cx = xOf(i)
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1f)
            val p = points[i]
            val text = "${shortDay(p.day)} · $fitnessL ${ChartFrame.format(p.ctl)} · $fatigueL ${ChartFrame.format(p.atl)} · $formL ${ChartFrame.format(p.tsb)}"
            with(ChartFrame) { label(measurer, text, padL, padT / 2f, colors.ink, 11f, align = -1) }
        }
    }
}

@Composable
fun HealthTrendChart(
    points: List<HealthTrendPoint>,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState = rememberChartCursorState(),
    smoothDays: Int = 1,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val measurer = rememberTextMeasurer(LABELS_KEPT)
    val hrvL = daftString("training.hrv")
    val rhrL = daftString("training.restingHr")
    fun hrvLine(p: HealthTrendPoint) = if (smoothDays > 1) p.hrvSmooth else p.hrv
    fun rhrLine(p: HealthTrendPoint) = if (smoothDays > 1) p.restingHrSmooth else p.restingHr
    // Filled in while drawing: the cursor is read there only, so moving it doesn't compose the card again.
    val averageLine = daftString("chart.avgLine", mapOf("n" to smoothDays, "what" to "{what}"))
    fun average(p: HealthTrendPoint): String? = listOfNotNull(
        p.hrvSmooth?.let { "$hrvL ${it.roundToInt()} ms" },
        p.restingHrSmooth?.let { "$rhrL ${it.roundToInt()} bpm" },
    ).takeIf { smoothDays > 1 && it.isNotEmpty() }?.let { averageLine.replace("{what}", it.joinToString(" · ")) }

    Canvas(
        modifier = modifier
            .background(colors.recessed, shape)
            .pointerInput(points.size) {
                detectTapGestures { offset ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(((offset.x - AXIS_L.toPx()) / (size.width - 2 * AXIS_L.toPx())).coerceIn(0f, 1f), points.size)
                    }
                }
            }
            .pointerInput(points.size) {
                detectHorizontalDragGestures { change, _ ->
                    if (points.isNotEmpty() && size.width > 0) {
                        cursorState.setFromFraction(((change.position.x - AXIS_L.toPx()) / (size.width - 2 * AXIS_L.toPx())).coerceIn(0f, 1f), points.size)
                    }
                }
            },
    ) {
        val padL = AXIS_L.toPx()
        val padR = AXIS_L.toPx()
        val padT = 18.dp.toPx()
        val padB = 16.dp.toPx()
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)
        if (points.isEmpty()) return@Canvas

        fun xOf(i: Int): Float = if (points.size <= 1) padL + drawW * 0.5f else padL + (i.toFloat() / (points.size - 1)) * drawW
        drawDayAxis(measurer, points.map { it.day }, ::xOf, padT + drawH + padB / 2f, colors.muted)

        // HRV normal range band + line
        val hrvVals = points.flatMap { listOfNotNull(hrvLine(it), it.hrvNormalLow, it.hrvNormalHigh) }
        if (hrvVals.isNotEmpty()) {
            val minH = (hrvVals.minOrNull() ?: 20.0) - 5.0
            val maxH = (hrvVals.maxOrNull() ?: 100.0) + 5.0
            val spanH = (maxH - minH).coerceAtLeast(1.0)
            fun yH(v: Double): Float = padT + (1f - ((v - minH) / spanH).toFloat().coerceIn(0f, 1f)) * drawH
            for (t in ChartFrame.ticks(minH, maxH, 3)) {
                val y = yH(t)
                drawLine(colors.line.copy(alpha = 0.5f), Offset(padL, y), Offset(padL + drawW, y), 1f)
                with(ChartFrame) { label(measurer, ChartFrame.format(t), padL - 4.dp.toPx(), y, colors.goodFill, 10f, align = 1) }
            }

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
                val v = hrvLine(p) ?: return@forEachIndexed
                val x = xOf(idx)
                val y = yH(v)
                if (!started) { hrvPath.moveTo(x, y); started = true } else hrvPath.lineTo(x, y)
                count += 1
            }
            if (count == 1) {
                val idx = points.indexOfFirst { hrvLine(it) != null }
                drawCircle(colors.goodFill, radius = 4f, center = Offset(xOf(idx), yH(hrvLine(points[idx])!!)))
            } else if (count >= 2) {
                drawPath(hrvPath, colors.goodFill, style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        // Resting HR secondary trend
        val rhrVals = points.mapNotNull(::rhrLine)
        if (rhrVals.isNotEmpty()) {
            val minR = rhrVals.minOrNull()!! - 2.0
            val maxR = rhrVals.maxOrNull()!! + 2.0
            val spanR = (maxR - minR).coerceAtLeast(1.0)
            fun yR(v: Double): Float = padT + (1f - ((v - minR) / spanR).toFloat().coerceIn(0f, 1f)) * drawH
            for (t in ChartFrame.ticks(minR, maxR, 3)) {
                with(ChartFrame) { label(measurer, ChartFrame.format(t), padL + drawW + 4.dp.toPx(), yR(t), colors.chartHr, 10f, align = -1) }
            }
            val p = Path()
            var started = false
            var count = 0
            points.forEachIndexed { idx, pt ->
                val v = rhrLine(pt) ?: return@forEachIndexed
                if (!started) { p.moveTo(xOf(idx), yR(v)); started = true } else p.lineTo(xOf(idx), yR(v))
                count += 1
            }
            if (count >= 2) {
                drawPath(p, colors.chartHr, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        cursorState.activeIndex?.takeIf { it in points.indices }?.let { i ->
            val cx = xOf(i)
            drawLine(colors.ink, Offset(cx, padT), Offset(cx, padT + drawH), strokeWidth = 1f)
            val p = points[i]
            val parts = buildList {
                add(shortDay(p.day))
                p.hrv?.let { add("$hrvL ${ChartFrame.format(it)} ms") }
                p.restingHr?.let { add("$rhrL ${ChartFrame.format(it)} bpm") }
            }
            with(ChartFrame) { label(measurer, parts.joinToString(" · "), padL, padT / 2f, colors.ink, 11f, align = -1) }
            average(p)?.let { with(ChartFrame) { label(measurer, it, padL + 2.dp.toPx(), padT + 7.dp.toPx(), colors.muted, 10f, align = -1) } }
        }
    }
}

private val AXIS_L = 30.dp

/** More than a chart has labels, so moving the cursor doesn't measure them all again. */
private const val LABELS_KEPT = 32

/** "2026-12-21" as "21/12" for a narrow axis. */
fun shortDay(day: String): String = if (day.length >= 10) "${day.substring(8, 10).trimStart('0')}/${day.substring(5, 7)}" else day

/** About five day labels along the foot of a day chart. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDayAxis(
    measurer: androidx.compose.ui.text.TextMeasurer,
    days: List<String>,
    xOf: (Int) -> Float,
    y: Float,
    color: androidx.compose.ui.graphics.Color,
) {
    if (days.isEmpty()) return
    val step = maxOf(1, (days.size + 4) / 5)
    var i = 0
    while (i < days.size) {
        with(ChartFrame) { label(measurer, shortDay(days[i]), xOf(i), y, color, 10f, align = if (i == 0) -1 else 0) }
        i += step
    }
}
