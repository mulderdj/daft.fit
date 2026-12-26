package fit.daft.ui.charts

import fit.daft.ui.designsystem.tiles.daftChartHeight
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.DaftThemeTokens

/** One stacked part of a bar (a sport, a zone). */
data class BarPart(val value: Double, val color: Color, val label: String)

/** One line of a trend: its values per period, colour, name, unit and axis side. */
data class TrendSeries(
    val label: String,
    val values: List<Double?>,
    val color: Color,
    val unit: String = "",
    val right: Boolean = false,
    val dashed: Boolean = false,
    val digits: Int = 0,
    /** Draw each value as a dot instead of joining them (per-ride values). */
    val dots: Boolean = false,
    /** Join across missing values instead of breaking the line. */
    val spanGaps: Boolean = false,
)

/**
 * The Progress cards' bar chart (Capacitor training cards): a stacked bar per period with the
 * value axis on the left, period labels along the foot, an optional line on its own right axis,
 * a legend, and a read-out of the period under the finger.
 */
@Composable
fun PeriodBarsChart(
    labels: List<String>,
    bars: List<List<BarPart>>,
    unit: String,
    modifier: Modifier = Modifier,
    digits: Int = 0,
    line: TrendSeries? = null,
    height: Dp = 170.dp,
) {
    val colors = DaftThemeTokens.colors
    val measurer = rememberTextMeasurer()
    var at by remember(labels) { mutableStateOf<Int?>(null) }
    val n = labels.size
    val maxV = (bars.maxOfOrNull { b -> b.sumOf { it.value } }?.takeIf { it > 0 } ?: 1.0) * 1.08
    val lineNums = line?.values?.filterNotNull().orEmpty()
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().daftChartHeight(height)
                .semantics { contentDescription = labels.indices.joinToString("; ") { i -> "${labels[i]}: ${ChartFrame.format(bars.getOrNull(i)?.sumOf { it.value } ?: 0.0, digits)} $unit" } }
                .pointerInput(n) { detectTapGestures { o -> at = indexAt(o.x, size.width.toFloat(), n, line != null) } }
                .pointerInput(n) { detectHorizontalDragGestures { c, _ -> at = indexAt(c.position.x, size.width.toFloat(), n, line != null) } },
        ) {
            if (n == 0) return@Canvas
            val l = 32.sp.toPx(); val r = if (line != null) 30.sp.toPx() else 6.sp.toPx()
            val t = 18.sp.toPx(); val b = 16.sp.toPx()
            val w = size.width - l - r; val h = size.height - t - b
            fun y(v: Double) = t + h * (1f - (v / maxV).toFloat().coerceIn(0f, 1f))
            val barTicks = ChartFrame.ticks(0.0, maxV, 4)
            for (tick in barTicks) {
                drawLine(colors.line.copy(alpha = 0.5f), Offset(l, y(tick)), Offset(l + w, y(tick)), 1f)
                with(ChartFrame) { label(measurer, ChartFrame.format(tick, tickDigits(barTicks)), l - 4.dp.toPx(), y(tick), colors.muted, 10f, align = 1) }
            }
            with(ChartFrame) { label(measurer, unit, l - 4.dp.toPx(), t - 10.sp.toPx(), colors.muted, 9f, align = 1) }
            val slot = w / n
            val bw = (slot * 0.62f).coerceAtLeast(2f)
            bars.forEachIndexed { i, parts ->
                var base = 0.0
                val x = l + slot * i + (slot - bw) / 2
                for (p in parts) {
                    if (p.value <= 0) continue
                    val top = y(base + p.value); val bottom = y(base)
                    drawRect(p.color.copy(alpha = if (at == null || at == i) 1f else 0.55f), Offset(x, top), Size(bw, (bottom - top).coerceAtLeast(1f)))
                    base += p.value
                }
            }
            val step = maxOf(1, (n + 5) / 6)
            for (i in 0 until n step step) {
                with(ChartFrame) { label(measurer, labels[i], l + slot * (i + 0.5f), size.height - b / 2f, colors.muted, 10f, align = 0) }
            }
            if (line != null && lineNums.isNotEmpty()) {
                val lo = 0.0; val hi = lineNums.max().coerceAtLeast(1e-6) * 1.08
                fun yl(v: Double) = t + h * (1f - ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f))
                val path = Path(); var pen = false
                line.values.forEachIndexed { i, v ->
                    if (v == null) { pen = false; return@forEachIndexed }
                    val px = l + slot * (i + 0.5f)
                    if (pen) path.lineTo(px, yl(v)) else path.moveTo(px, yl(v)); pen = true
                    drawCircle(line.color, 2.5.dp.toPx(), Offset(px, yl(v)))
                }
                drawPath(path, line.color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                val lineTicks = ChartFrame.ticks(lo, hi, 3)
                for (tick in lineTicks) {
                    with(ChartFrame) { label(measurer, ChartFrame.format(tick, tickDigits(lineTicks, line.digits)), l + w + 4.dp.toPx(), yl(tick), line.color, 10f, align = -1) }
                }
            }
            at?.takeIf { it in 0 until n }?.let { i ->
                val parts = bars.getOrNull(i).orEmpty()
                val text = buildString {
                    append(labels[i]).append(" · ").append(ChartFrame.format(parts.sumOf { it.value }, digits)).append(' ').append(unit)
                    line?.values?.getOrNull(i)?.let { append(" · ").append(line.label).append(' ').append(ChartFrame.format(it, line.digits)).append(' ').append(line.unit) }
                }
                with(ChartFrame) { label(measurer, text, l, t / 2f - 2.dp.toPx(), colors.ink, 11f, align = -1) }
            }
        }
        val legend = bars.flatten().distinctBy { it.label }.filter { it.label.isNotEmpty() }.map { it.color to it.label } +
            listOfNotNull(line?.let { it.color to it.label })
        if (legend.size > 1) ChartLegend(legend)
    }
}

/**
 * The Progress cards' trend chart: one line per series over the periods, left and right value
 * axes, period labels along the foot, a legend, and a read-out under the finger.
 */
@Composable
fun TrendChart(
    labels: List<String>,
    series: List<TrendSeries>,
    modifier: Modifier = Modifier,
    height: Dp = 170.dp,
    /** Keep 0 at the foot of both axes (volumes, loads); off for values that live far from zero. */
    fromZero: Boolean = false,
    /** Numeric x positions (a scatter), with [xFormat] for the foot ticks; else evenly spaced [labels]. */
    xs: List<Double>? = null,
    xFormat: (Double) -> String = { ChartFrame.format(it, 0) },
    /** Fixed foot ticks for [xs] (e.g. 1 min, 5 min, 20 min on a log axis); null = nice ticks. */
    xTicks: List<Double>? = null,
    /** Left-axis and read-out text (pace as m:ss); null = numbers. */
    yFormat: ((Double) -> String)? = null,
    /** Larger values at the bottom on the left axis (pace: faster is up). */
    invert: Boolean = false,
) {
    val colors = DaftThemeTokens.colors
    val measurer = rememberTextMeasurer()
    val n = labels.size
    var at by remember(labels) { mutableStateOf<Int?>(null) }
    val hasRight = series.any { it.right }
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().daftChartHeight(height)
                .pointerInput(n) { detectTapGestures { o -> at = if (xs != null) scatterIndexAt(o.x, size.width.toFloat(), xs, hasRight) else indexAt(o.x, size.width.toFloat(), n, hasRight, edges = true) } }
                .pointerInput(n) { detectHorizontalDragGestures { c, _ -> at = if (xs != null) scatterIndexAt(c.position.x, size.width.toFloat(), xs, hasRight) else indexAt(c.position.x, size.width.toFloat(), n, hasRight, edges = true) } },
        ) {
            if (n == 0) return@Canvas
            val l = 32.sp.toPx(); val r = if (hasRight) 32.sp.toPx() else 8.sp.toPx()
            val t = 18.sp.toPx(); val b = 16.sp.toPx()
            val w = size.width - l - r; val h = size.height - t - b
            val xLo = xs?.minOrNull() ?: 0.0
            val xHi = xs?.maxOrNull()?.takeIf { it > xLo } ?: (xLo + 1.0)
            fun xAt(v: Double) = l + w * ((v - xLo) / (xHi - xLo)).toFloat()
            fun x(i: Int) = when {
                xs != null -> xAt(xs[i])
                n == 1 -> l + w / 2
                else -> l + w * i / (n - 1)
            }
            fun range(side: Boolean): Pair<Double, Double>? {
                val nums = series.filter { it.right == side }.flatMap { it.values.filterNotNull() }
                if (nums.isEmpty()) return null
                var lo = if (fromZero) 0.0 else nums.min(); var hi = nums.max()
                // a flat line stays flat: at least 2 % of the value either way, so noise doesn't fill the card
                val pad = maxOf((hi - lo) * 0.08, if (hi - lo < kotlin.math.abs(hi) * 0.02) maxOf(0.5, kotlin.math.abs(hi) * 0.02) else 0.0)
                if (!fromZero) lo -= pad
                hi += pad
                return lo to hi
            }
            val left = range(false); val right = range(true)
            fun y(v: Double, rg: Pair<Double, Double>): Float {
                val f = ((v - rg.first) / (rg.second - rg.first)).toFloat().coerceIn(0f, 1f)
                return t + h * (if (invert && rg === left) f else 1f - f)
            }
            left?.let { rg ->
                val unit = series.firstOrNull { !it.right }?.unit.orEmpty()
                val leftTicks = ChartFrame.ticks(rg.first, rg.second, 4)
                val fine = maxOf(1, series.filter { !it.right }.maxOfOrNull { it.digits } ?: 1)
                for (tick in leftTicks) {
                    drawLine(colors.line.copy(alpha = 0.5f), Offset(l, y(tick, rg)), Offset(l + w, y(tick, rg)), 1f)
                    with(ChartFrame) { label(measurer, yFormat?.invoke(tick) ?: ChartFrame.format(tick, tickDigits(leftTicks, fine)), l - 4.dp.toPx(), y(tick, rg), colors.muted, 10f, align = 1) }
                }
                with(ChartFrame) { label(measurer, unit, l - 4.dp.toPx(), t - 10.sp.toPx(), colors.muted, 9f, align = 1) }
            }
            right?.let { rg ->
                val s0 = series.first { it.right }
                val rightTicks = ChartFrame.ticks(rg.first, rg.second, 3)
                for (tick in rightTicks) {
                    with(ChartFrame) { label(measurer, ChartFrame.format(tick, tickDigits(rightTicks, maxOf(1, s0.digits))), l + w + 4.dp.toPx(), y(tick, rg), s0.color, 10f, align = -1) }
                }
                with(ChartFrame) { label(measurer, s0.unit, l + w + 4.dp.toPx(), t - 10.sp.toPx(), s0.color, 9f, align = -1) }
            }
            if (xs != null) {
                for (tick in xTicks?.filter { it in xLo..xHi } ?: ChartFrame.ticks(xLo, xHi, 5)) {
                    with(ChartFrame) { label(measurer, xFormat(tick), xAt(tick), size.height - b / 2f, colors.muted, 10f, align = 0) }
                }
            } else {
                val step = maxOf(1, (n + 5) / 6)
                for (i in 0 until n step step) {
                    with(ChartFrame) { label(measurer, labels[i], x(i), size.height - b / 2f, colors.muted, 10f, align = if (i == 0) -1 else 0) }
                }
            }
            for (s in series) {
                val rg = (if (s.right) right else left) ?: continue
                val path = Path(); var pen = false
                s.values.forEachIndexed { i, v ->
                    if (v == null) { if (!s.spanGaps) pen = false; return@forEachIndexed }
                    if (s.dots) { drawCircle(s.color, 3.dp.toPx(), Offset(x(i), y(v, rg))); return@forEachIndexed }
                    if (pen) path.lineTo(x(i), y(v, rg)) else path.moveTo(x(i), y(v, rg)); pen = true
                    if (!s.dashed && s.values.count { it != null } <= 16) drawCircle(s.color, 2.dp.toPx(), Offset(x(i), y(v, rg)))
                }
                if (!s.dots) drawPath(path, s.color, style = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null))
            }
            at?.takeIf { it in 0 until n }?.let { i ->
                drawLine(colors.ink.copy(alpha = 0.7f), Offset(x(i), t), Offset(x(i), t + h), 1f)
                val text = (listOf(labels[i]) + series.mapNotNull { s -> s.values.getOrNull(i)?.let { "${s.label} ${if (!s.right && yFormat != null) yFormat(it) else ChartFrame.format(it, s.digits)}${if (s.unit.isNotEmpty()) " " + s.unit else ""}" } }).joinToString(" · ")
                with(ChartFrame) { label(measurer, text, l, t / 2f - 2.dp.toPx(), colors.ink, 11f, align = -1) }
            }
        }
        if (series.size > 1) ChartLegend(series.map { it.color to it.label })
    }
}

/** A row of colour keys under a chart. */
@Composable
fun ChartLegend(items: List<Pair<Color, String>>) {
    val colors = DaftThemeTokens.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEach { (c, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(8.dp).background(c))
                Text(label, fontSize = 12.sp, color = colors.muted)
            }
        }
    }
}

/** Whole numbers when every tick is whole, else [fine] digits. */
private fun tickDigits(ticks: List<Double>, fine: Int = 1): Int {
    if (ticks.all { kotlin.math.abs(it - kotlin.math.round(it)) < 1e-9 }) return 0
    var d = fine
    while (d < 3 && ticks.map { ChartFrame.format(it, d) }.distinct().size < ticks.size) d++
    return d
}

private fun androidx.compose.ui.unit.Density.indexAt(x: Float, width: Float, n: Int, right: Boolean, edges: Boolean = false): Int? {
    if (n <= 0) return null
    val l = 32.sp.toPx(); val r = if (right) (if (edges) 32.sp else 30.sp).toPx() else (if (edges) 8.sp else 6.sp).toPx()
    val w = width - l - r
    val f = ((x - l) / w).coerceIn(0f, 1f)
    return if (edges) (f * (n - 1)).let { kotlin.math.round(it).toInt() } else (f * n).toInt().coerceIn(0, n - 1)
}

private fun androidx.compose.ui.unit.Density.scatterIndexAt(x: Float, width: Float, xs: List<Double>, right: Boolean): Int? {
    if (xs.isEmpty()) return null
    val l = 32.sp.toPx(); val r = (if (right) 32.sp else 8.sp).toPx()
    val lo = xs.min(); val hi = xs.max().takeIf { it > lo } ?: (lo + 1.0)
    val v = lo + (hi - lo) * ((x - l) / (width - l - r)).coerceIn(0f, 1f)
    return xs.indices.minByOrNull { kotlin.math.abs(xs[it] - v) }
}
