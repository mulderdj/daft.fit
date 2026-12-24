package fit.daft.ui.charts

import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.takeOrElse
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.abs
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
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits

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
    /** Metres along the ride (Dist axis); null where the file has none. */
    val distanceM: Double? = null,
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

/** The activity chart's x axis: elapsed time or distance (Capacitor's Time | Dist switch). */
enum class ChartXMode { TIME, DISTANCE }

/** One line of the activity chart: its pane, scale, look and read-out format. */
private class ChartLine(
    val key: String,
    val label: String,
    val unit: String,
    val raw: List<Double?>,
    val color: Color,
    val top: Boolean,
    val scale: String,
    val width: Float = 1.5f,
    val dashed: Boolean = false,
    val fill: Boolean = false,
    val smooth: Boolean = false,
    val zoned: Boolean = false,
    val digits: Int = 0,
    /** For a pace: turns a speed (m/s) into what is drawn. It is smoothed as speed, so [raw] is kept as speed too. */
    val fromSpeed: ((Double) -> Double?)? = null,
) {
    val isPace: Boolean get() = scale == PACE

    /** The values to draw, averaged over [win] samples. */
    fun drawn(win: Int): List<Double?> {
        val v = if (smooth) ChartFrame.smooth(raw, win) else raw
        return fromSpeed?.let { f -> v.map { it?.let(f) } } ?: v
    }

    fun at(i: Int): Double? = raw[i]?.let { v -> if (fromSpeed != null) fromSpeed.invoke(v) else v }
    fun text(v: Double): String = if (isPace) "${ChartFrame.pace(v)} $unit" else "${ChartFrame.format(v, digits)} $unit"
}

private const val PACE = "pace"

/**
 * The activity chart as in the Capacitor app (ride-chart.js): stacked panes (Power and Target on
 * top, heart rate and the rest below) sharing one x axis, cursor and zoom, or one combined pane;
 * axes with units, a read-out above the chart, power as a line coloured by zone, a rolling mean
 * that sharpens as you zoom, work intervals and climbs shaded. Pinch or long-press and drag to zoom,
 * drag or tap to read, double-tap to reset. x is time or distance.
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
    climbBands: List<IntervalHighlightBand> = emptyList(),
    xMode: ChartXMode = ChartXMode.TIME,
    combined: Boolean = false,
    /** A run: pace and GAP on top, faster up, in place of speed; cadence in steps a minute (the file keeps strides). */
    isRun: Boolean = false,
    /** A tap on the chart, with the sample under it. */
    onPick: ((Int) -> Unit)? = null,
) {
    val currentPick by rememberUpdatedState(onPick)
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val measurer = rememberTextMeasurer()
    val safeFtp = ftp.takeIf { it.isFinite() && it > 0.0 } ?: 250.0
    val names = ChartNames(
        power = daftString("analysis.power"), target = daftString("ride.target"), hr = daftString("analysis.heartRate"),
        cadence = daftString("analysis.cadence"), speed = daftString(if (isRun) "analysis.pace" else "rc.speed"), elevation = daftString("analysis.elevation"),
        wbal = daftString("rc.wbal"), coreTemp = daftString("kmp.analysis.coreTemp"), gap = daftString("analysis.gap"),
    )
    val avgLabel = daftString("rc.avgS", mapOf("n" to "{n}"))
    val pausedLabel = daftString("rc.paused")
    val units = LocalDaftUnits.current
    val lines = remember(samples, toggles, names, colors, isRun, units) { chartLines(samples, toggles, names, colors, units.takeIf { isRun }) }
    val xs = remember(samples, xMode) { xValues(samples, xMode) }
    val n = samples.size
    val x0 = xs.firstOrNull() ?: 0.0
    val xN = xs.lastOrNull() ?: 1.0
    val xSpan = (xN - x0).coerceAtLeast(1e-9)
    fun fracOf(i: Int): Float = ((xs[i] - x0) / xSpan).toFloat()
    fun indexAtFrac(f: Float): Int {
        if (n <= 1) return 0
        val target = x0 + f.coerceIn(0f, 1f) * xSpan
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (xs[mid] < target) lo = mid else hi = mid }
        return if (kotlin.math.abs(xs[lo] - target) <= kotlin.math.abs(xs[hi] - target)) lo else hi
    }
    val topLines = lines.filter { it.top }
    val otherLines = lines.filter { !it.top }
    val split = !combined && topLines.isNotEmpty() && otherLines.isNotEmpty()
    var selection by remember { mutableStateOf<Pair<Float, Float>?>(null) }

    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // What can be seen above the chart: up to the edge of the page, or of the card it is in.
    fun roomAbove(): Float = place?.takeIf { it.isAttached }?.let { roomAbove(it) } ?: 0f

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { place = it }
            .background(colors.recessed, shape)
            .pointerInput(n, viewportState, xMode) {
                detectTapGestures(
                    onDoubleTap = { viewportState.reset() },
                    onTap = { o ->
                        if (n > 0 && size.width > 0) {
                            val i = indexAtFrac(viewportState.viewFractionToDataFraction(o.x / size.width))
                            cursorState.setFromIndex(i, n)
                            currentPick?.invoke(i)
                        }
                    },
                )
            }
            .pointerInput(n, viewportState, xMode) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { o -> val f = (o.x / size.width).coerceIn(0f, 1f); selection = f to f },
                    onDragEnd = {
                        selection?.let { (a, b) ->
                            val lo = viewportState.viewFractionToDataFraction(minOf(a, b))
                            val hi = viewportState.viewFractionToDataFraction(maxOf(a, b))
                            if (hi - lo > 0.002f) viewportState.focusFractions(lo, hi)
                        }
                        selection = null
                    },
                    onDragCancel = { selection = null },
                ) { change, _ -> selection = selection?.let { it.first to (change.position.x / size.width).coerceIn(0f, 1f) } }
            }
            .pointerInput(n, viewportState, xMode) {
                detectChartGestures { centroid, pan, zoom ->
                    if (size.width <= 0) return@detectChartGestures
                    if (zoom != 1f) viewportState.zoomAt(zoom, (centroid.x / size.width).coerceIn(0f, 1f))
                    if (pan.x != 0f && viewportState.zoom > 1f) {
                        viewportState.panBy((-pan.x / size.width) * viewportState.visibleSpan)
                    } else if (n > 0 && zoom == 1f) {
                        cursorState.setFromIndex(indexAtFrac(viewportState.viewFractionToDataFraction(centroid.x / size.width)), n)
                    }
                }
            },
    ) {
        val narrow = maxWidth < 600.dp
        val density = LocalDensity.current
        val gutter = with(density) { ((if (narrow) 26.dp else 32.dp) + if (lines.any { it.isPace }) 6.dp else 0.dp).toPx() }
        // the visible window, and the smoothing for it
        val pan = viewportState.panOffset
        val span = viewportState.visibleSpan
        val visStart = if (n == 0) 0 else (indexAtFrac(pan) - 1).coerceAtLeast(0)
        val visEnd = if (n == 0) 0 else (indexAtFrac(pan + span) + 2).coerceAtMost(n)
        val win = ChartFrame.smoothWindow((visEnd - visStart).toDouble())
        val shown = remember(lines, win) { lines.associateWith { it.drawn(win) } }
        val slowEnd = remember(shown, visStart, visEnd) {
            lines.filter { it.isPace }.associateWith { l ->
                shown.getValue(l).subList(visStart, visEnd).filterNotNull().sorted().let { it.getOrNull(((it.size - 1) * 0.97).toInt()) }
            }
        }
        val panes: List<List<ChartLine>> = if (split) listOf(topLines, otherLines) else listOf(lines)
        val anyRight = panes.any { rightLineOf(it, split) != null }
        val rightG = if (anyRight) gutter else with(density) { 4.dp.toPx() }
        val leftG = gutter

        Canvas(Modifier.fillMaxSize()) {
            if (n == 0) return@Canvas
            val titleH = 16.dp.toPx()
            val axisH = 16.dp.toPx()
            val gap = 6.dp.toPx()
            val plotW = (size.width - leftG - rightG).coerceAtLeast(1f)
            val totalH = size.height - axisH
            val heights = if (panes.size == 2) listOf(totalH * 0.54f, totalH * 0.46f) else listOf(totalH)
            fun xOf(i: Int): Float = leftG + viewportState.dataFractionToViewFraction(fracOf(i)) * plotW
            var top = 0f
            val gridColor = colors.line.copy(alpha = 0.5f)
            val maxBuckets = (plotW / 1.5f).toInt().coerceIn(24, 1200)
            panes.forEachIndexed { pi, pane ->
                val paneTop = top + titleH
                val paneBottom = top + heights[pi] - if (pi < panes.size - 1) gap else 0f
                val ph = (paneBottom - paneTop).coerceAtLeast(1f)
                clipRect(leftG, paneTop, leftG + plotW, paneBottom) {
                    // work intervals shaded; climbs a light band with a line on top
                    for (b in climbBands) {
                        val xa = xOf(b.startIndex.coerceIn(0, n - 1)); val xb = xOf(b.endIndex.coerceIn(0, n - 1))
                        drawRect(colors.warn.copy(alpha = 0.12f), Offset(xa, paneTop), Size((xb - xa).coerceAtLeast(1f), ph))
                        drawRect(colors.warn.copy(alpha = 0.9f), Offset(xa, paneTop), Size((xb - xa).coerceAtLeast(1f), 3.dp.toPx()))
                    }
                    for (b in intervalBands) {
                        val xa = xOf(b.startIndex.coerceIn(0, n - 1)); val xb = xOf(b.endIndex.coerceIn(0, n - 1))
                        drawRect(colors.band, Offset(xa, paneTop), Size((xb - xa).coerceAtLeast(2f), ph))
                    }
                }
                // scales over the visible window (power from 0, others padded)
                val ranges = HashMap<String, Pair<Double, Double>>()
                for (l in pane) {
                    var lo = Double.POSITIVE_INFINITY; var hi = Double.NEGATIVE_INFINITY
                    val vs = shown.getValue(l)
                    for (i in visStart until visEnd) { val v = vs[i] ?: continue; if (v < lo) lo = v; if (v > hi) hi = v }
                    if (lo > hi) continue
                    // a few steps walked at a stop leave through the foot; the running keeps the height
                    slowEnd[l]?.let { hi = it }
                    val prev = ranges[l.scale]
                    if (prev != null) { lo = minOf(lo, prev.first); hi = maxOf(hi, prev.second) }
                    ranges[l.scale] = lo to hi
                }
                val scaled = ranges.mapValues { (k, r) ->
                    if (k == "w") 0.0 to (maxOf(r.second, 1.0) * 1.05)
                    else { val pad = maxOf((r.second - r.first) * 0.05, if (k == PACE) 5.0 else 0.5); (r.first - pad) to (r.second + pad) }
                }
                fun yOf(scale: String, v: Double): Float {
                    val (lo, hi) = scaled[scale] ?: return paneBottom
                    val up = ((v - lo) / (hi - lo).coerceAtLeast(1e-9)).toFloat()
                    return if (scale == PACE) paneTop + up * ph else paneBottom - up * ph
                }
                val left = leftLineOf(pane)
                val right = rightLineOf(pane, split)
                // left axis with grid
                left?.let { l ->
                    scaled[l.scale]?.let { (lo, hi) ->
                        val target = if (ph < 120.dp.toPx()) 3 else 4
                        for (t in if (l.isPace) ChartFrame.timeTicks(lo, hi, target) else ChartFrame.ticks(lo, hi, target)) {
                            val y = yOf(l.scale, t)
                            if (y < paneTop - 1 || y > paneBottom + 1) continue
                            drawLine(gridColor, Offset(leftG, y), Offset(leftG + plotW, y), 1f)
                            with(ChartFrame) { label(measurer, if (l.isPace) ChartFrame.pace(t) else ChartFrame.format(t, if (hi - lo < 5) 1 else 0), leftG - 4.dp.toPx(), y, colors.muted, if (narrow) 10f else 11f, align = 1) }
                        }
                    }
                    with(ChartFrame) { label(measurer, "${l.label} (${l.unit})", leftG, top + titleH / 2f, colors.muted, 11f, align = -1) }
                }
                right?.let { r ->
                    scaled[r.scale]?.let { (lo, hi) ->
                        for (t in ChartFrame.ticks(lo, hi, if (ph < 120.dp.toPx()) 3 else 4)) {
                            val y = yOf(r.scale, t)
                            if (y < paneTop - 1 || y > paneBottom + 1) continue
                            with(ChartFrame) { label(measurer, ChartFrame.format(t, if (hi - lo < 5) 1 else 0), leftG + plotW + 4.dp.toPx(), y, colors.muted, if (narrow) 10f else 11f, align = -1) }
                        }
                    }
                    with(ChartFrame) { label(measurer, "${r.label} (${r.unit})", leftG + plotW, top + titleH / 2f, colors.muted, 11f, align = 1) }
                }
                clipRect(leftG, paneTop, leftG + plotW, paneBottom) {
                    for (l in pane) {
                        if (scaled[l.scale] == null) continue
                        val buckets = ChartMath.minMaxDecimate(shown.getValue(l), maxBuckets, visStart, visEnd)
                        if (buckets.isEmpty()) continue
                        val path = Path()
                        var started = false
                        var lastX = 0f
                        var firstX = 0f
                        for (b in buckets) {
                            val pts = if (b.minIndex <= b.maxIndex) listOf(b.minIndex to b.minValue, b.maxIndex to b.maxValue) else listOf(b.maxIndex to b.maxValue, b.minIndex to b.minValue)
                            for ((i, v) in pts) {
                                val x = xOf(i); val y = yOf(l.scale, v)
                                if (!started) { path.moveTo(x, y); firstX = x; started = true } else path.lineTo(x, y)
                                lastX = x
                            }
                        }
                        if (l.fill) {
                            val area = Path().apply { addPath(path); lineTo(lastX, paneBottom); lineTo(firstX, paneBottom); close() }
                            drawPath(area, l.color.copy(alpha = 0.18f))
                        }
                        val stroke = Stroke(
                            width = l.width.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null,
                        )
                        if (l.zoned) {
                            drawPath(path, zoneBrush(safeFtp, { w -> yOf(l.scale, w) }, paneTop, paneBottom, zones), style = stroke)
                        } else {
                            drawPath(path, l.color, style = stroke)
                        }
                    }
                }
                top += heights[pi]
            }
            // the x axis along the foot, with its grid
            val bottom = size.height - axisH
            val visLo = x0 + pan * xSpan
            val visHi = x0 + (pan + span) * xSpan
            val ticks = if (xMode == ChartXMode.DISTANCE) ChartFrame.ticks(visLo / 1000.0, visHi / 1000.0, if (narrow) 4 else 6).map { it * 1000.0 }
            else ChartFrame.timeTicks(visLo, visHi, if (narrow) 4 else 6)
            val withSeconds = xMode == ChartXMode.TIME && ticks.size >= 2 && ticks[1] - ticks[0] < 60
            for (t in ticks) {
                val x = leftG + (((t - x0) / xSpan).toFloat() - pan) / span * plotW
                if (x < leftG - 1 || x > leftG + plotW + 1) continue
                drawLine(gridColor.copy(alpha = 0.3f), Offset(x, titleH), Offset(x, bottom), 1f)
                val text = if (xMode == ChartXMode.DISTANCE) ChartFrame.kmLabel(t / 1000.0) else ChartFrame.clock(t, withSeconds)
                with(ChartFrame) { label(measurer, text, x, bottom + axisH / 2f, colors.muted, if (narrow) 10f else 11f, align = 0) }
            }
            // where the finger is
            cursorState.activeIndex?.takeIf { it in 0 until n }?.let { i ->
                val x = xOf(i)
                if (x in leftG..(leftG + plotW)) drawLine(colors.ink.copy(alpha = 0.8f), Offset(x, titleH), Offset(x, bottom), 1.dp.toPx())
            }
            selection?.let { (a, b) ->
                val xa = leftG + minOf(a, b) * plotW; val xb = leftG + maxOf(a, b) * plotW
                drawRect(colors.accent.copy(alpha = 0.18f), Offset(xa, 0f), Size((xb - xa).coerceAtLeast(1f), bottom))
            }
        }

        // the read-out above the chart, so it covers no data; beside the cursor where there is no room (tooltip.js)
        val ci = cursorState.activeIndex
        if (ci != null && ci in 0 until n && cursorState.readOut) {
            val plotWdp = maxWidth - with(density) { (leftG + rightG).toDp() }
            val cxDp = with(density) { leftG.toDp() } + plotWdp * viewportState.dataFractionToViewFraction(fracOf(ci))
            val rows = lines.filter { it.at(ci) != null }
            val dist = samples[ci].distanceM
            val title = ChartFrame.exactClock(ci.toDouble()) + (dist?.let { " · ${ChartFrame.format(it / 1000.0, 1)} km" } ?: "")
            val avg = if (win > 1) avgLabel.replace("{n}", win.toString()) else null
            Column(
                Modifier
                    .layout { m, c ->
                        val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
                        val cx = cxDp.roundToPx()
                        val maxX = (c.maxWidth - p.width).coerceAtLeast(0)
                        val gap = 8.dp.roundToPx()
                        layout(c.maxWidth, 0) {
                            if (roomAbove() >= p.height + gap) p.place((cx - p.width / 2).coerceIn(0, maxX), -p.height - gap)
                            else p.place((if (cx + gap + p.width > c.maxWidth) cx - gap - p.width else cx + gap).coerceIn(0, maxX), gap)
                        }
                    }
                    .shadow(6.dp, RoundedCornerShape(6.dp))
                    .background(colors.surface2, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 12.sp, color = colors.ink)
                    if (avg != null) Text("  $avg", fontSize = 12.sp, color = colors.muted)
                }
                if (rows.isEmpty()) Text(pausedLabel, fontSize = 12.sp, color = colors.muted)
                // Two columns once one would be too high for the space above the chart.
                val columns = if (rows.size > 3) rows.chunked((rows.size + 1) / 2) else listOf(rows)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    columns.forEach { column ->
                        Column {
                            column.forEach { l ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(7.dp).background(l.color, CircleShape))
                                    Text(l.label, fontSize = 12.sp, color = colors.muted, maxLines = 1)
                                    Text(l.text(l.at(ci)!!), fontSize = 12.sp, color = colors.ink, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Pinch, and drags that start sideways. One finger that starts up or down is left to the page, which
 * would otherwise stop scrolling on every chart.
 */
private suspend fun PointerInputScope.detectChartGestures(onGesture: (centroid: Offset, pan: Offset, zoom: Float) -> Unit) = awaitEachGesture {
    val first = awaitFirstDown(requireUnconsumed = false)
    var ours = false
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.any { it.isConsumed }) break
        val down = event.changes.filter { it.pressed }
        if (down.isEmpty()) break
        if (!ours) {
            val moved = down.first().position - first.position
            if (down.size > 1) ours = true
            else if (moved.getDistance() > viewConfiguration.touchSlop) {
                if (abs(moved.y) > abs(moved.x)) break
                ours = true
            }
        }
        if (ours) {
            onGesture(event.calculateCentroid(useCurrent = true).takeOrElse { down.first().position }, event.calculatePan(), event.calculateZoom())
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
    }
}

/** From the top of the window to the chart, in pixels. */
private fun roomAbove(chart: LayoutCoordinates): Float = chart.positionInWindow().y

private data class ChartNames(
    val power: String, val target: String, val hr: String, val cadence: String, val speed: String,
    val elevation: String, val wbal: String, val coreTemp: String, val gap: String,
)

private fun chartLines(samples: List<RideAnalysisSample>, t: RideSeriesToggles, n: ChartNames, c: fit.daft.ui.designsystem.DaftColorTokens, paceIn: DaftUnits?): List<ChartLine> {
    fun has(f: (RideAnalysisSample) -> Double?) = samples.count { f(it) != null } >= 2
    val out = ArrayList<ChartLine>()
    if (t.power && has { it.power }) out += ChartLine("power", n.power, "W", samples.map { it.power }, c.accent, top = true, scale = "w", width = 1.5f, smooth = true, zoned = true)
    if (t.target && has { it.targetPower }) out += ChartLine("target", n.target, "W", samples.map { it.targetPower }, c.muted, top = true, scale = "w", width = 1.25f, dashed = true)
    if (t.heartRate && has { it.heartRate?.takeIf { v -> v > 0 } }) out += ChartLine("hr", n.hr, "bpm", samples.map { it.heartRate?.takeIf { v -> v > 0 } }, c.chartHr, top = false, scale = "bpm")
    if (t.cadence && has { it.cadence?.takeIf { v -> v > 0 } }) out += ChartLine("cadence", n.cadence, if (paceIn != null) "spm" else "rpm", samples.map { it.cadence?.takeIf { v -> v > 0 }?.let { v -> if (paceIn != null) v * 2 else v } }, c.chartCadence, top = false, scale = "rpm", width = 1f, smooth = true)
    if (t.wbal && has { it.wbalJ }) out += ChartLine("wbal", n.wbal, "kJ", samples.map { it.wbalJ?.div(1000.0) }, c.chartWbal, top = false, scale = "kj", digits = 1)
    if (paceIn != null) {
        val pace = { mps: Double -> ChartFrame.paceOf(mps)?.let(paceIn::ofSecPerKm) }
        if (t.speed && has { it.speedMps }) out += ChartLine("speed", n.speed, paceIn.pace, samples.map { it.speedMps }, c.accent, top = true, scale = PACE, smooth = true, fromSpeed = pace)
        if (t.gap && has { it.gapSpeedMps }) out += ChartLine("gap", n.gap, paceIn.pace, samples.map { it.gapSpeedMps }, c.muted, top = true, scale = PACE, width = 1f, dashed = true, smooth = true, fromSpeed = pace)
    } else if (t.speed && has { it.speedMps }) out += ChartLine("speed", n.speed, "km/h", samples.map { it.speedMps?.times(3.6) }, Color(0xFF4C9AFF), top = false, scale = "kmh", width = 1f, smooth = true, digits = 1)
    if (t.smo2 && has { it.smo2Pct }) out += ChartLine("smo2", "SmO2", "%", samples.map { it.smo2Pct }, c.goodFill, top = false, scale = "pct", width = 1.25f, smooth = true)
    if (t.coreTemp && has { it.coreTempC }) out += ChartLine("core", n.coreTemp, "°C", samples.map { it.coreTempC }, c.warnFill, top = false, scale = "degc", width = 1.25f, digits = 1)
    if (t.elevation && has { it.elevationM }) out += ChartLine("alt", n.elevation, "m", samples.map { it.elevationM }, c.muted, top = false, scale = "m", width = 1f, fill = true)
    return out
}

/** Left scale of a pane: pace, else power, else heart rate, else its first line. */
private fun leftLineOf(pane: List<ChartLine>): ChartLine? =
    pane.firstOrNull { it.isPace } ?: pane.firstOrNull { it.scale == "w" } ?: pane.firstOrNull { it.scale == "bpm" } ?: pane.firstOrNull()

/** Right scale: heart rate beside power in one pane; W′bal (kJ) in the lower pane. */
private fun rightLineOf(pane: List<ChartLine>, split: Boolean): ChartLine? {
    val left = leftLineOf(pane) ?: return null
    return if (!split) pane.firstOrNull { it.scale == "bpm" && left.scale != "bpm" }
    else pane.firstOrNull { it.scale == "kj" && left.scale != "kj" }
}

/** x of each sample: seconds, or metres along (carried over gaps); time when the file has no distance. */
private fun xValues(samples: List<RideAnalysisSample>, mode: ChartXMode): DoubleArray {
    val n = samples.size
    val time = DoubleArray(n) { it.toDouble() }
    if (mode == ChartXMode.TIME) return time
    val d = DoubleArray(n)
    var last = 0.0
    for (i in 0 until n) {
        val v = samples[i].distanceM
        if (v != null && v.isFinite() && v >= last) last = v
        d[i] = last
    }
    return if (n >= 2 && d[n - 1] - d[0] >= 100.0) d else time
}

/** True when the samples carry a distance the Dist axis can use. */
fun hasDistanceAxis(samples: List<RideAnalysisSample>): Boolean {
    val ds = samples.mapNotNull { it.distanceM }
    return ds.size >= 2 && ds.last() - ds.first() >= 100.0
}

/** A vertical brush that colours a power line by zone at each height (chart-color.js zoneStroke). */
private fun zoneBrush(ftp: Double, yOf: (Double) -> Float, top: Float, bottom: Float, zones: fit.daft.ui.designsystem.DaftZonePalette): Brush {
    val h = (bottom - top).coerceAtLeast(1f)
    val stops = ArrayList<Pair<Float, Color>>()
    // from the bottom (zone 1) up, each zone's colour between its bounds
    var prevFrac = 1f
    for (z in 1..7) {
        val upper = if (z <= ChartMath.POWER_ZONE_BOUNDS.size) ChartMath.POWER_ZONE_BOUNDS[z - 1] * ftp else Double.POSITIVE_INFINITY
        val yUpper = if (upper.isInfinite()) top else yOf(upper).coerceIn(top, bottom)
        val frac = ((yUpper - top) / h).coerceIn(0f, 1f)
        val col = zones.textColor(z)
        stops += prevFrac to col
        stops += frac to col
        prevFrac = frac
        if (frac <= 0f) break
    }
    val sorted = stops.sortedBy { it.first }.toTypedArray()
    return Brush.verticalGradient(colorStops = sorted, startY = top, endY = bottom)
}
